use jni::objects::{JByteArray, JClass, JFloatArray, JIntArray, JString, ReleaseMode};
use jni::sys::{jboolean, jbyteArray, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use nnnoiseless::DenoiseState;
use std::f64::consts::PI;
use std::sync::OnceLock;

mod audiophile;
mod karaoke;
mod resampler;
mod spectrum;
mod shazam;
mod whisper;

use audiophile::AudiophileDspState;
use karaoke::KaraokeVocalReducer;
use resampler::RustPolyphaseResampler;
use spectrum::{LiveSpectrumAnalyzer, SPECTRUM_OUT_LEN};

/// Four phases between each pair of samples (matches TruePeakLimiter.kt).
const OVERSAMPLE: usize = 4;

/// Sixteen-tap Hann-windowed sinc interpolator (matches TruePeakLimiter.kt).
const TAPS: usize = 16;
const FIRST_TAP: isize = -((TAPS as isize) / 2 - 1); // -7
const LAST_TAP: isize = FIRST_TAP + (TAPS as isize) - 1; // +8
pub(crate) const DENORMAL_FLOOR: f32 = 1e-20;
const MAX_CHANNELS: usize = 8;
const NN_FRAME: usize = DenoiseState::FRAME_SIZE;

static SINC_TABLE: OnceLock<[f32; OVERSAMPLE * TAPS]> = OnceLock::new();

fn sinc_table() -> &'static [f32; OVERSAMPLE * TAPS] {
    SINC_TABLE.get_or_init(|| {
        let mut table = [0.0f32; OVERSAMPLE * TAPS];
        for phase in 0..OVERSAMPLE {
            let t = (phase as f64) / (OVERSAMPLE as f64);
            let mut row = [0.0f64; TAPS];
            let mut sum = 0.0f64;
            for tap in 0..TAPS {
                let k = (FIRST_TAP + tap as isize) as f64;
                let distance = t - k;
                let sinc = if distance == 0.0 {
                    1.0
                } else {
                    (PI * distance).sin() / (PI * distance)
                };
                let window = 0.5 - 0.5 * (2.0 * PI * (tap as f64 + 0.5) / (TAPS as f64)).cos();
                let coeff = sinc * window;
                row[tap] = coeff;
                sum += coeff;
            }
            let base = phase * TAPS;
            for tap in 0..TAPS {
                table[base + tap] = (row[tap] / sum) as f32;
            }
        }
        table
    })
}

/// Computes the 4x oversampled true peak of every frame in an interleaved
/// Float32 PCM block, writing the per-frame peak into `out_peaks`.
pub fn compute_true_peak_block(
    samples: &[f32],
    frame_count: usize,
    channels: usize,
    out_peaks: &mut [f32],
) {
    if frame_count == 0 || channels == 0 {
        return;
    }
    let table = sinc_table();
    let last = (frame_count - 1) as isize;
    let p1 = &table[TAPS..2 * TAPS];
    let p2 = &table[2 * TAPS..3 * TAPS];
    let p3 = &table[3 * TAPS..4 * TAPS];

    let edge_start = (-FIRST_TAP) as usize;
    let edge_end = frame_count.saturating_sub(LAST_TAP as usize);

    for frame in 0..frame_count {
        let mut peak = 0.0f32;
        if frame >= edge_start && frame < edge_end {
            let start_frame = frame - edge_start;
            for ch in 0..channels {
                peak = peak.max(samples[frame * channels + ch].abs());
                let (mut acc1, mut acc2, mut acc3) = (0.0f32, 0.0f32, 0.0f32);
                let mut idx = start_frame * channels + ch;
                for tap in 0..TAPS {
                    let v = samples[idx];
                    acc1 += p1[tap] * v;
                    acc2 += p2[tap] * v;
                    acc3 += p3[tap] * v;
                    idx += channels;
                }
                peak = peak.max(acc1.abs()).max(acc2.abs()).max(acc3.abs());
            }
        } else {
            let f_isize = frame as isize;
            for ch in 0..channels {
                peak = peak.max(samples[frame * channels + ch].abs());
                let (mut acc1, mut acc2, mut acc3) = (0.0f32, 0.0f32, 0.0f32);
                for tap in 0..TAPS {
                    let clamped = (f_isize + FIRST_TAP + tap as isize).clamp(0, last) as usize;
                    let v = samples[clamped * channels + ch];
                    acc1 += p1[tap] * v;
                    acc2 += p2[tap] * v;
                    acc3 += p3[tap] * v;
                }
                peak = peak.max(acc1.abs()).max(acc2.abs()).max(acc3.abs());
            }
        }
        out_peaks[frame] = peak;
    }
}

/// Processes one trapezoidal State-Variable Filter equalizer sub-block in-place
/// (exact mathematical match to EqualizerProcessor.kt).
#[allow(clippy::too_many_arguments)]
pub fn process_eq_svf_sub_block(
    samples: &mut [f32],
    frame_offset: usize,
    sub_block: usize,
    channels: usize,
    total_slots: usize,
    active_slots: &[i32],
    active_count: usize,
    a1: &[f32],
    a2: &[f32],
    a3: &[f32],
    m0: &[f32],
    m1: &[f32],
    m2: &[f32],
    state: &mut [f32],
    channel_gain: &[f32],
) {
    for f in 0..sub_block {
        let base_idx = (frame_offset + f) * channels;
        for ch in 0..channels {
            let mut sample = samples[base_idx + ch];
            let ch_slot_base = ch * total_slots;
            for idx in 0..active_count {
                let slot = active_slots[idx] as usize;
                let si = (ch_slot_base + slot) * 2;
                let ic1 = state[si];
                let ic2 = state[si + 1];
                let v3 = sample - ic2;
                let v1 = a1[slot] * ic1 + a2[slot] * v3;
                let v2 = ic2 + a2[slot] * ic1 + a3[slot] * v3;
                state[si] = 2.0 * v1 - ic1;
                state[si + 1] = 2.0 * v2 - ic2;
                sample = m0[slot] * sample + m1[slot] * v1 + m2[slot] * v2;
            }
            samples[base_idx + ch] = sample * channel_gain[ch];
        }
    }
    // Flush subnormal integrator states to zero
    for idx in 0..active_count {
        let slot = active_slots[idx] as usize;
        for ch in 0..channels {
            let si = (ch * total_slots + slot) * 2;
            if state[si].abs() < DENORMAL_FLOOR {
                state[si] = 0.0;
            }
            if state[si + 1].abs() < DENORMAL_FLOOR {
                state[si + 1] = 0.0;
            }
        }
    }
}

#[derive(Clone, Copy)]
struct BiquadCoeffs {
    b0: f32,
    b1: f32,
    b2: f32,
    a1: f32,
    a2: f32,
}

impl BiquadCoeffs {
    fn peaking(sr: f32, freq: f32, gain_db: f32, q: f32) -> Self {
        let fc = freq.clamp(20.0, sr * 0.45);
        let a = 10.0f32.powf(gain_db / 40.0);
        let omega = 2.0 * std::f32::consts::PI * fc / sr;
        let cos_w = omega.cos();
        let sin_w = omega.sin();
        let alpha = sin_w / (2.0 * q.max(0.1));

        let b0 = 1.0 + alpha * a;
        let b1 = -2.0 * cos_w;
        let b2 = 1.0 - alpha * a;
        let a0 = 1.0 + alpha / a;
        let a1 = -2.0 * cos_w;
        let a2 = 1.0 - alpha / a;
        let inv_a0 = 1.0 / a0;

        Self {
            b0: b0 * inv_a0,
            b1: b1 * inv_a0,
            b2: b2 * inv_a0,
            a1: a1 * inv_a0,
            a2: a2 * inv_a0,
        }
    }

    fn high_shelf(sr: f32, freq: f32, gain_db: f32) -> Self {
        let fc = freq.clamp(20.0, sr * 0.45);
        let a = 10.0f32.powf(gain_db / 40.0);
        let omega = 2.0 * std::f32::consts::PI * fc / sr;
        let cos_w = omega.cos();
        let sin_w = omega.sin();
        let alpha = sin_w * std::f32::consts::FRAC_1_SQRT_2;
        let two_sqrt_a_alpha = 2.0 * a.sqrt() * alpha;

        let b0 = a * ((a + 1.0) + (a - 1.0) * cos_w + two_sqrt_a_alpha);
        let b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cos_w);
        let b2 = a * ((a + 1.0) + (a - 1.0) * cos_w - two_sqrt_a_alpha);
        let a0 = (a + 1.0) - (a - 1.0) * cos_w + two_sqrt_a_alpha;
        let a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cos_w);
        let a2 = (a + 1.0) - (a - 1.0) * cos_w - two_sqrt_a_alpha;
        let inv_a0 = 1.0 / a0;

        Self {
            b0: b0 * inv_a0,
            b1: b1 * inv_a0,
            b2: b2 * inv_a0,
            a1: a1 * inv_a0,
            a2: a2 * inv_a0,
        }
    }
}

#[derive(Clone, Copy)]
struct BiquadState {
    z1: f32,
    z2: f32,
}

impl BiquadState {
    fn zero() -> Self {
        Self { z1: 0.0, z2: 0.0 }
    }

    #[inline]
    fn process(&mut self, x: f32, c: BiquadCoeffs) -> f32 {
        let y = c.b0 * x + self.z1;
        let z1 = c.b1 * x - c.a1 * y + self.z2;
        let z2 = c.b2 * x - c.a2 * y;
        self.z1 = if z1.abs() < DENORMAL_FLOOR { 0.0 } else { z1 };
        self.z2 = if z2.abs() < DENORMAL_FLOOR { 0.0 } else { z2 };
        y
    }
}

/// Stateful per-sink Rust audio enhancer:
/// 0) AI Neural GRU Denoiser (48 kHz nnnoiseless RNNoise, phase-aligned music-safe blend)
/// 1) De-Crackle / De-Click: DC-offset blocker + 3-sample impulse slew suppressor
/// 2) Noise Reduction: adaptive dual-band soft-knee downward expander (hiss + broadband)
/// 3) AI Clean & Punchy Mastering: sub-sonic HP + sub-bass harmonic punch + clarity EQ + glue comp
/// 4) Audio Booster: glided gain + RMS-linked soft-knee compressor + analog tanh ceiling
pub struct AudioEnhancerState {
    sample_rate: f32,
    // DC blocker state per channel
    dc_prev_in: [f32; MAX_CHANNELS],
    dc_prev_out: [f32; MAX_CHANNELS],
    // De-crackle history & adaptive slew envelope per channel
    prev1: [f32; MAX_CHANNELS],
    prev2: [f32; MAX_CHANNELS],
    slew_env: [f32; MAX_CHANNELS],
    // Dual-band 1-pole crossover low-pass state (~2.4 kHz)
    lp_state: [f32; MAX_CHANNELS],
    // Adaptive noise floor & expander envelopes
    broad_env: f32,
    hiss_env: f32,
    broad_floor: f32,
    hiss_floor: f32,
    nr_broad_gain: f32,
    nr_hiss_gain: f32,
    // Lazy-allocated 48 kHz neural GRU denoiser (stereo L/R)
    ai_denoisers: Option<[Box<DenoiseState<'static>>; 2]>,
    ai_in_buf: [[f32; NN_FRAME]; 2],
    ai_dry_aligned: [[f32; NN_FRAME]; 2],
    ai_out_buf: [[f32; NN_FRAME]; 2],
    ai_in_pos: usize,
    ai_primed: bool,
    ai_vad_smooth: f32,
    ai_blend_cur: f32,
    // AI Clean & Punchy psychoacoustic mastering filters & compressor
    ai_hp_prev_in: [f32; MAX_CHANNELS],
    ai_hp_prev_out: [f32; MAX_CHANNELS],
    ai_sub_lp: [f32; MAX_CHANNELS],
    ai_mud_coeffs: BiquadCoeffs,
    ai_pres_coeffs: BiquadCoeffs,
    ai_air_coeffs: BiquadCoeffs,
    ai_mud_state: [BiquadState; MAX_CHANNELS],
    ai_pres_state: [BiquadState; MAX_CHANNELS],
    ai_air_state: [BiquadState; MAX_CHANNELS],
    ai_comp_env: f32,
    // Audio Booster glided gain & RMS compressor envelope
    boost_gain_cur: f32,
    comp_env: f32,
}

impl AudioEnhancerState {
    pub fn new() -> Self {
        let sr = 48_000.0;
        Self {
            sample_rate: sr,
            dc_prev_in: [0.0; MAX_CHANNELS],
            dc_prev_out: [0.0; MAX_CHANNELS],
            prev1: [0.0; MAX_CHANNELS],
            prev2: [0.0; MAX_CHANNELS],
            slew_env: [0.02; MAX_CHANNELS],
            lp_state: [0.0; MAX_CHANNELS],
            broad_env: 0.0,
            hiss_env: 0.0,
            broad_floor: 0.002,
            hiss_floor: 0.001,
            nr_broad_gain: 1.0,
            nr_hiss_gain: 1.0,
            ai_denoisers: None,
            ai_in_buf: [[0.0; NN_FRAME]; 2],
            ai_dry_aligned: [[0.0; NN_FRAME]; 2],
            ai_out_buf: [[0.0; NN_FRAME]; 2],
            ai_in_pos: 0,
            ai_primed: false,
            ai_vad_smooth: 0.5,
            ai_blend_cur: 0.0,
            ai_hp_prev_in: [0.0; MAX_CHANNELS],
            ai_hp_prev_out: [0.0; MAX_CHANNELS],
            ai_sub_lp: [0.0; MAX_CHANNELS],
            ai_mud_coeffs: BiquadCoeffs::peaking(sr, 280.0, -2.2, 1.1),
            ai_pres_coeffs: BiquadCoeffs::peaking(sr, 3_200.0, 1.8, 0.9),
            ai_air_coeffs: BiquadCoeffs::high_shelf(sr, 10_500.0, 1.4),
            ai_mud_state: [BiquadState::zero(); MAX_CHANNELS],
            ai_pres_state: [BiquadState::zero(); MAX_CHANNELS],
            ai_air_state: [BiquadState::zero(); MAX_CHANNELS],
            ai_comp_env: 0.0,
            boost_gain_cur: 1.0,
            comp_env: 0.0,
        }
    }

    pub fn reset(&mut self, sample_rate: i32) {
        self.sample_rate = if sample_rate > 0 {
            sample_rate as f32
        } else {
            48_000.0
        };
        let sr = self.sample_rate.max(8_000.0);
        self.dc_prev_in = [0.0; MAX_CHANNELS];
        self.dc_prev_out = [0.0; MAX_CHANNELS];
        self.prev1 = [0.0; MAX_CHANNELS];
        self.prev2 = [0.0; MAX_CHANNELS];
        self.slew_env = [0.02; MAX_CHANNELS];
        self.lp_state = [0.0; MAX_CHANNELS];
        self.broad_env = 0.0;
        self.hiss_env = 0.0;
        self.broad_floor = 0.002;
        self.hiss_floor = 0.001;
        self.nr_broad_gain = 1.0;
        self.nr_hiss_gain = 1.0;
        self.ai_denoisers = None;
        self.ai_in_buf = [[0.0; NN_FRAME]; 2];
        self.ai_dry_aligned = [[0.0; NN_FRAME]; 2];
        self.ai_out_buf = [[0.0; NN_FRAME]; 2];
        self.ai_in_pos = 0;
        self.ai_primed = false;
        self.ai_vad_smooth = 0.5;
        self.ai_blend_cur = 0.0;
        self.ai_hp_prev_in = [0.0; MAX_CHANNELS];
        self.ai_hp_prev_out = [0.0; MAX_CHANNELS];
        self.ai_sub_lp = [0.0; MAX_CHANNELS];
        self.ai_mud_coeffs = BiquadCoeffs::peaking(sr, 280.0, -2.2, 1.1);
        self.ai_pres_coeffs = BiquadCoeffs::peaking(sr, 3_200.0, 1.8, 0.9);
        self.ai_air_coeffs = BiquadCoeffs::high_shelf(sr, 10_500.0, 1.4);
        self.ai_mud_state = [BiquadState::zero(); MAX_CHANNELS];
        self.ai_pres_state = [BiquadState::zero(); MAX_CHANNELS];
        self.ai_air_state = [BiquadState::zero(); MAX_CHANNELS];
        self.ai_comp_env = 0.0;
        self.boost_gain_cur = 1.0;
        self.comp_env = 0.0;
    }

    #[allow(clippy::too_many_arguments)]
    pub fn process_block(
        &mut self,
        samples: &mut [f32],
        frame_count: usize,
        channels: usize,
        noise_reduction: bool,
        de_crackle: bool,
        boost_db: i32,
        ai_clean_punchy: bool,
    ) {
        if frame_count == 0 || channels == 0 || channels > MAX_CHANNELS {
            return;
        }
        let clamped_boost = boost_db.clamp(0, 12);
        if !noise_reduction
            && !de_crackle
            && !ai_clean_punchy
            && clamped_boost == 0
            && (self.boost_gain_cur - 1.0).abs() < 1e-4
            && self.ai_blend_cur < 1e-4
        {
            return;
        }

        let sr = self.sample_rate.max(8_000.0);

        // --- Stage 0: Pure-Rust 48 kHz Neural GRU Denoiser (nnnoiseless) ---
        // Phase-aligned dry/wet blend prevents comb filtering while preserving
        // cymbals, room tail, and stereo width on music streams.
        if ai_clean_punchy && (sr - 48_000.0).abs() < 1.0 && channels <= 2 {
            let denoisers = self
                .ai_denoisers
                .get_or_insert_with(|| [DenoiseState::new(), DenoiseState::new()]);
            let mut tmp_out = [0.0f32; NN_FRAME];
            let mut pos = self.ai_in_pos;
            let mut primed = self.ai_primed;
            let mut vad_smooth = self.ai_vad_smooth;

            for frame in 0..frame_count {
                let base = frame * channels;
                let neural_mix = (0.54 - 0.18 * vad_smooth).clamp(0.34, 0.56);

                for ch in 0..channels {
                    let x = samples[base + ch];
                    let out_sample = if primed {
                        let dry_s = self.ai_dry_aligned[ch][pos];
                        let wet_s = self.ai_out_buf[ch][pos];
                        dry_s + (wet_s - dry_s) * neural_mix
                    } else {
                        x
                    };
                    self.ai_in_buf[ch][pos] = (x * 32768.0).clamp(-32768.0, 32767.0);
                    samples[base + ch] = out_sample;
                }

                pos += 1;
                if pos == NN_FRAME {
                    let mut vad_acc = 0.0f32;
                    for ch in 0..channels {
                        let vad = denoisers[ch].process_frame(&mut tmp_out, &self.ai_in_buf[ch]);
                        vad_acc += vad;
                        for k in 0..NN_FRAME {
                            self.ai_dry_aligned[ch][k] = self.ai_in_buf[ch][k] * (1.0 / 32768.0);
                            self.ai_out_buf[ch][k] = tmp_out[k] * (1.0 / 32768.0);
                        }
                    }
                    let frame_vad = vad_acc / (channels as f32);
                    vad_smooth += (frame_vad - vad_smooth) * 0.25;
                    pos = 0;
                    primed = true;
                }
            }

            self.ai_in_pos = pos;
            self.ai_primed = primed;
            self.ai_vad_smooth = vad_smooth;
        } else if !ai_clean_punchy && self.ai_primed {
            self.ai_in_pos = 0;
            self.ai_primed = false;
        }

        // Filter & envelope coefficients derived from sample rate
        let dc_r = 1.0 - (2.0 * std::f32::consts::PI * 30.0 / sr).min(0.05);
        let xover_alpha = (1.0 - (-2.0 * std::f32::consts::PI * 2_400.0 / sr).exp()).clamp(0.05, 0.85);
        let env_atk = 1.0 - (-1.0 / (0.005 * sr)).exp();
        let env_rel = 1.0 - (-1.0 / (0.085 * sr)).exp();
        let floor_rise = 1.0 - (-1.0 / (1.8 * sr)).exp();
        let floor_fall = 1.0 - (-1.0 / (0.05 * sr)).exp();
        let slew_rel = 1.0 - (-1.0 / (0.015 * sr)).exp();
        let boost_glide = 1.0 - (-1.0 / (0.025 * sr)).exp();
        let comp_atk = 1.0 - (-1.0 / (0.008 * sr)).exp();
        let comp_rel = 1.0 - (-1.0 / (0.120 * sr)).exp();

        let ai_hp_r = 1.0 - (2.0 * std::f32::consts::PI * 28.0 / sr).min(0.05);
        let ai_sub_alpha = (1.0 - (-2.0 * std::f32::consts::PI * 110.0 / sr).exp()).clamp(0.003, 0.25);
        let ai_comp_atk = 1.0 - (-1.0 / (0.012 * sr)).exp();
        let ai_comp_rel = 1.0 - (-1.0 / (0.095 * sr)).exp();
        let target_ai_blend = if ai_clean_punchy { 1.0f32 } else { 0.0f32 };
        let mud_c = self.ai_mud_coeffs;
        let pres_c = self.ai_pres_coeffs;
        let air_c = self.ai_air_coeffs;

        let target_boost = 10.0f32.powf((clamped_boost as f32) / 20.0);

        for frame in 0..frame_count {
            let base = frame * channels;

            // --- Stage 1: De-Crackle & DC Blocker ---
            if de_crackle {
                for ch in 0..channels {
                    let raw = samples[base + ch];
                    // 1st-order DC blocker
                    let dc_clean = raw - self.dc_prev_in[ch] + dc_r * self.dc_prev_out[ch];
                    self.dc_prev_in[ch] = raw;
                    self.dc_prev_out[ch] = if dc_clean.abs() < DENORMAL_FLOOR { 0.0 } else { dc_clean };

                    // 3-sample impulse crackle detector on prev1 (1-sample lookahead)
                    let x0 = self.prev2[ch];
                    let x1 = self.prev1[ch];
                    let x2 = dc_clean;
                    let d_left = x1 - x0;
                    let d_right = x1 - x2;
                    let thresh = 5.5 * self.slew_env[ch] + 0.045;
                    let out = if d_left.abs() > thresh
                        && d_right.abs() > thresh
                        && d_left * d_right > 0.0
                    {
                        // Genuine isolated spike: linearly interpolate across neighbours
                        0.5 * (x0 + x2)
                    } else {
                        let slew = (x2 - x1).abs();
                        self.slew_env[ch] += (slew - self.slew_env[ch]) * slew_rel;
                        x1
                    };
                    self.prev2[ch] = out;
                    self.prev1[ch] = x2;
                    samples[base + ch] = out;
                }
            }

            // --- Stage 2: Adaptive Dual-Band Noise Reduction ---
            if noise_reduction {
                let mut frame_broad = 0.0f32;
                let mut frame_hiss = 0.0f32;
                let mut lows = [0.0f32; MAX_CHANNELS];
                let mut highs = [0.0f32; MAX_CHANNELS];

                for ch in 0..channels {
                    let x = samples[base + ch];
                    let lp = self.lp_state[ch] + xover_alpha * (x - self.lp_state[ch]);
                    self.lp_state[ch] = if lp.abs() < DENORMAL_FLOOR { 0.0 } else { lp };
                    let hp = x - lp;
                    lows[ch] = lp;
                    highs[ch] = hp;
                    frame_broad = frame_broad.max(x.abs());
                    frame_hiss = frame_hiss.max(hp.abs());
                }

                // Signal envelopes
                let b_coef = if frame_broad > self.broad_env { env_atk } else { env_rel };
                self.broad_env += (frame_broad - self.broad_env) * b_coef;
                let h_coef = if frame_hiss > self.hiss_env { env_atk } else { env_rel };
                self.hiss_env += (frame_hiss - self.hiss_env) * h_coef;

                // Adaptive noise floor (capped at -42 dBFS ~ 0.008 so quiet music stays intact)
                let b_fl_coef = if self.broad_env < self.broad_floor { floor_fall } else { floor_rise };
                self.broad_floor = (self.broad_floor + (self.broad_env - self.broad_floor) * b_fl_coef).clamp(0.0004, 0.008);
                let h_fl_coef = if self.hiss_env < self.hiss_floor { floor_fall } else { floor_rise };
                self.hiss_floor = (self.hiss_floor + (self.hiss_env - self.hiss_floor) * h_fl_coef).clamp(0.0002, 0.006);

                // Soft-knee downward expander gains
                let broad_thresh = self.broad_floor * 2.2;
                let target_b = if self.broad_env < broad_thresh && broad_thresh > 1e-6 {
                    let ratio = (self.broad_env / broad_thresh).clamp(0.0, 1.0);
                    (0.32 + 0.68 * ratio * ratio).clamp(0.32, 1.0)
                } else {
                    1.0
                };
                let hiss_thresh = self.hiss_floor * 2.6;
                let target_h = if self.hiss_env < hiss_thresh && hiss_thresh > 1e-6 {
                    let ratio = (self.hiss_env / hiss_thresh).clamp(0.0, 1.0);
                    (0.20 + 0.80 * ratio * ratio).clamp(0.20, 1.0)
                } else {
                    1.0
                };

                self.nr_broad_gain += (target_b - self.nr_broad_gain) * env_rel;
                self.nr_hiss_gain += (target_h - self.nr_hiss_gain) * env_rel;

                for ch in 0..channels {
                    samples[base + ch] = lows[ch] * self.nr_broad_gain + highs[ch] * self.nr_hiss_gain;
                }
            }

            // --- Stage 3: AI Clean & Punchy ("Temiz & Tok Ses") Psychoacoustic Mastering ---
            if ai_clean_punchy || self.ai_blend_cur >= 1e-4 {
                self.ai_blend_cur += (target_ai_blend - self.ai_blend_cur) * boost_glide;
                let mut ai_wet = [0.0f32; MAX_CHANNELS];
                let mut ai_peak = 0.0f32;

                for ch in 0..channels {
                    let dry = samples[base + ch];
                    // 1) Sub-sonic rumble cleanup (28 Hz high-pass)
                    let hp = dry - self.ai_hp_prev_in[ch] + ai_hp_r * self.ai_hp_prev_out[ch];
                    self.ai_hp_prev_in[ch] = dry;
                    self.ai_hp_prev_out[ch] = if hp.abs() < DENORMAL_FLOOR { 0.0 } else { hp };

                    // 2) Sub-bass punch & warm harmonic exciter (<= 110 Hz)
                    let sub = self.ai_sub_lp[ch] + ai_sub_alpha * (hp - self.ai_sub_lp[ch]);
                    self.ai_sub_lp[ch] = if sub.abs() < DENORMAL_FLOOR { 0.0 } else { sub };
                    let punch_harm = (sub * 1.65).tanh() * 0.60 - sub * 0.60;
                    let mut x = hp + sub * 0.28 + punch_harm * 0.42;

                    // 3) Studio clarity EQ: 280 Hz mud cut + 3.2 kHz vocal presence + 10.5 kHz air
                    x = self.ai_mud_state[ch].process(x, mud_c);
                    x = self.ai_pres_state[ch].process(x, pres_c);
                    x = self.ai_air_state[ch].process(x, air_c);

                    ai_wet[ch] = x;
                    ai_peak = ai_peak.max(x.abs());
                }

                // 4) Linked soft-knee glue punch compressor + smooth headroom ceiling
                let c_coef = if ai_peak > self.ai_comp_env { ai_comp_atk } else { ai_comp_rel };
                self.ai_comp_env += (ai_peak - self.ai_comp_env) * c_coef;
                let glue_gain = if self.ai_comp_env > 0.48 {
                    let over = self.ai_comp_env / 0.48;
                    let compressed = 0.48 * over.powf(1.0 / 2.2);
                    (compressed / self.ai_comp_env).min(1.0)
                } else {
                    1.0
                };
                let makeup = 1.16 * glue_gain;
                let blend = self.ai_blend_cur.clamp(0.0, 1.0);

                for ch in 0..channels {
                    let y = ai_wet[ch] * makeup;
                    let abs_y = y.abs();
                    let mastered = if abs_y > 0.90 {
                        let knee = 0.085;
                        y.signum() * (0.90 + knee * ((abs_y - 0.90) / knee).tanh())
                    } else {
                        y
                    };
                    let dry = samples[base + ch];
                    samples[base + ch] = dry + (mastered - dry) * blend;
                }
            }

            // --- Stage 4: Professional Audio Booster (Glided Gain + Soft Compressor + Soft-Clip) ---
            if clamped_boost > 0 || (self.boost_gain_cur - 1.0).abs() >= 1e-4 {
                self.boost_gain_cur += (target_boost - self.boost_gain_cur) * boost_glide;

                // Measure boosted frame peak for linked soft-knee mastering compression
                let mut boosted_peak = 0.0f32;
                for ch in 0..channels {
                    boosted_peak = boosted_peak.max((samples[base + ch] * self.boost_gain_cur).abs());
                }
                let c_coef = if boosted_peak > self.comp_env { comp_atk } else { comp_rel };
                self.comp_env += (boosted_peak - self.comp_env) * c_coef;

                // Soft-knee compression above 0.55 (~ -5.2 dBFS), ratio 3:1
                let comp_gain = if self.comp_env > 0.55 {
                    let over = self.comp_env / 0.55;
                    let compressed = 0.55 * over.powf(1.0 / 3.0);
                    (compressed / self.comp_env).min(1.0)
                } else {
                    1.0
                };

                let total_gain = self.boost_gain_cur * comp_gain;
                for ch in 0..channels {
                    let y = samples[base + ch] * total_gain;
                    // Smooth analog-style tanh saturation above 0.88 (ceiling 0.985)
                    let abs_y = y.abs();
                    samples[base + ch] = if abs_y > 0.88 {
                        let knee = 0.105;
                        y.signum() * (0.88 + knee * ((abs_y - 0.88) / knee).tanh())
                    } else {
                        y
                    };
                }
            }
        }
    }
}


/// Lightweight pure-Rust real-time AI track forensics analyzer.
pub(crate) const AI_FFT_SIZE: usize = 1024;
pub(crate) const AI_FFT_HOP: usize = 512;
pub(crate) const AI_FFT_BINS: usize = AI_FFT_SIZE / 2 + 1;

pub(crate) struct AiFftTables {
    pub(crate) hann: [f32; AI_FFT_SIZE],
    pub(crate) bitrev: [u16; AI_FFT_SIZE],
    pub(crate) cos: [f32; AI_FFT_SIZE / 2],
    pub(crate) sin: [f32; AI_FFT_SIZE / 2],
}

static AI_FFT_TABLES: OnceLock<AiFftTables> = OnceLock::new();

pub(crate) fn ai_fft_tables() -> &'static AiFftTables {
    AI_FFT_TABLES.get_or_init(|| {
        let mut hann = [0.0f32; AI_FFT_SIZE];
        let mut bitrev = [0u16; AI_FFT_SIZE];
        let mut cos = [0.0f32; AI_FFT_SIZE / 2];
        let mut sin = [0.0f32; AI_FFT_SIZE / 2];
        let bits = AI_FFT_SIZE.trailing_zeros();
        for i in 0..AI_FFT_SIZE {
            hann[i] = (0.5 - 0.5 * (2.0 * PI * i as f64 / AI_FFT_SIZE as f64).cos()) as f32;
            let mut r = 0usize;
            let mut x = i;
            for _ in 0..bits {
                r = (r << 1) | (x & 1);
                x >>= 1;
            }
            bitrev[i] = r as u16;
        }
        for k in 0..(AI_FFT_SIZE / 2) {
            let angle = -2.0 * PI * k as f64 / AI_FFT_SIZE as f64;
            cos[k] = angle.cos() as f32;
            sin[k] = angle.sin() as f32;
        }
        AiFftTables { hann, bitrev, cos, sin }
    })
}

pub(crate) fn fft_1024_magnitudes(
    ring: &[f32; AI_FFT_SIZE],
    write_pos: usize,
    out_mag: &mut [f32; AI_FFT_BINS],
) {
    let tbl = ai_fft_tables();
    let mut re = [0.0f32; AI_FFT_SIZE];
    let mut im = [0.0f32; AI_FFT_SIZE];

    for i in 0..AI_FFT_SIZE {
        let src = (write_pos + i) & (AI_FFT_SIZE - 1);
        let dst = tbl.bitrev[i] as usize;
        re[dst] = ring[src] * tbl.hann[i];
    }

    let mut len = 2usize;
    while len <= AI_FFT_SIZE {
        let half = len >> 1;
        let step = AI_FFT_SIZE / len;
        let mut i = 0usize;
        while i < AI_FFT_SIZE {
            for j in 0..half {
                let tw = j * step;
                let wr = tbl.cos[tw];
                let wi = tbl.sin[tw];
                let u_re = re[i + j];
                let u_im = im[i + j];
                let t_re = re[i + j + half];
                let t_im = im[i + j + half];
                let v_re = t_re * wr - t_im * wi;
                let v_im = t_re * wi + t_im * wr;
                re[i + j] = u_re + v_re;
                im[i + j] = u_im + v_im;
                re[i + j + half] = u_re - v_re;
                im[i + j + half] = u_im - v_im;
            }
            i += len;
        }
        len <<= 1;
    }

    let norm = 1.0 / (AI_FFT_SIZE as f32);
    for k in 0..AI_FFT_BINS {
        out_mag[k] = (re[k] * re[k] + im[k] * im[k]).sqrt() * norm;
    }
}

#[derive(Clone, Copy, Debug)]
pub struct AiForensicsMetrics {
    pub combined_score: i32,
    pub cover_score: i32,
    pub gen_score: i32,
    pub vocal_windows: i32,
}

/// Dual-channel (Mid/Side) 1024-pt FFT real-time AI & AI Cover forensics analyzer.
///
/// Tracks two independent branches across up to ~40 seconds of active audio so
/// instrumental intros never blind the detector:
///
/// 1) **AI Cover Vocal Branch (`cover_score`)** — runs strictly on vocal-active
///    center-dominant windows (`300–3400 Hz`, `Mid > Side * 1.15`):
///    - Mid-vs-Side HF Cover Seam (`14.5–20 kHz` vs `9–14.5 kHz` mismatch between
///      the RVC/SVC center vocal and the real stereo instrumental)
///    - HiFi-GAN / neural vocoder checkerboard comb roughness & metallic flatness (`3.5–8.5 kHz`)
///    - Vocal formant / spectral-flux rigidity (`300–3400 Hz`)
///    - Vocal-on vs instrumental-only upper-band (`10–15 kHz`) discontinuity
///
/// 2) **Full Generative Branch (`gen_score` — Suno / Udio / Riffusion)**:
///    - Micro-dynamic envelope flatness (`rms_cv`)
///    - Spectral centroid steadiness (`centroid_cv`)
///    - Sharp FFT ultrasonic brickwall (`15.5–20.5 kHz` vs `10.5–15 kHz`)
///    - Stereo phase / side-energy extremes
pub struct AiTrackAnalyzer {
    sample_rate: f32,
    mid_ring: [f32; AI_FFT_SIZE],
    side_ring: [f32; AI_FFT_SIZE],
    prev_vocal_spec: [f32; 96],
    has_prev_vocal_spec: bool,
    ring_pos: usize,
    filled: usize,
    hop_accum: usize,
    had_stereo: bool,

    // Whole-mix generative stats
    active_hops: u32,
    rms_sum: f64,
    rms_sq_sum: f64,
    centroid_sum: f64,
    centroid_sq_sum: f64,
    gen_cliff_sum: f64,
    side_ratio_sum: f64,

    // Vocal-active AI cover stats
    vocal_hops: u32,
    non_vocal_hops: u32,
    seam_delta_sum: f64,
    seam_samples: u32,
    comb_sum: f64,
    flatness_sum: f64,
    vocal_flux_sum: f64,
    vocal_flux_sq_sum: f64,
    vocal_flux_count: u32,
    vocal_upper_ratio_sum: f64,
    non_vocal_upper_ratio_sum: f64,

    latest_metrics: AiForensicsMetrics,
}

impl AiTrackAnalyzer {
    pub fn new() -> Self {
        Self {
            sample_rate: 48_000.0,
            mid_ring: [0.0; AI_FFT_SIZE],
            side_ring: [0.0; AI_FFT_SIZE],
            prev_vocal_spec: [0.0; 96],
            has_prev_vocal_spec: false,
            ring_pos: 0,
            filled: 0,
            hop_accum: 0,
            had_stereo: false,
            active_hops: 0,
            rms_sum: 0.0,
            rms_sq_sum: 0.0,
            centroid_sum: 0.0,
            centroid_sq_sum: 0.0,
            gen_cliff_sum: 0.0,
            side_ratio_sum: 0.0,
            vocal_hops: 0,
            non_vocal_hops: 0,
            seam_delta_sum: 0.0,
            seam_samples: 0,
            comb_sum: 0.0,
            flatness_sum: 0.0,
            vocal_flux_sum: 0.0,
            vocal_flux_sq_sum: 0.0,
            vocal_flux_count: 0,
            vocal_upper_ratio_sum: 0.0,
            non_vocal_upper_ratio_sum: 0.0,
            latest_metrics: AiForensicsMetrics {
                combined_score: -1,
                cover_score: -1,
                gen_score: -1,
                vocal_windows: 0,
            },
        }
    }

    pub fn reset(&mut self, sample_rate: i32) {
        *self = Self::new();
        self.sample_rate = if sample_rate > 0 {
            sample_rate as f32
        } else {
            48_000.0
        };
    }

    #[inline]
    fn freq_to_bin(freq_hz: f32, sr: f32) -> usize {
        (((freq_hz * AI_FFT_SIZE as f32) / sr).round() as usize).clamp(1, AI_FFT_BINS - 1)
    }

    fn analyze_hop(&mut self) {
        const MAX_ACTIVE_HOPS: u32 = 3_800; // ~40 s at 48 kHz
        const MAX_VOCAL_HOPS: u32 = 240;
        if self.active_hops >= MAX_ACTIVE_HOPS || (self.active_hops >= 600 && self.vocal_hops >= MAX_VOCAL_HOPS) {
            return;
        }

        let sr = self.sample_rate.max(8_000.0);

        // Compute time-domain RMS for Mid & Side over the current 1024-sample window
        let mut mid_sq = 0.0f64;
        let mut side_sq = 0.0f64;
        for i in 0..AI_FFT_SIZE {
            let m = self.mid_ring[i] as f64;
            let s = self.side_ring[i] as f64;
            mid_sq += m * m;
            side_sq += s * s;
        }
        let mid_rms = (mid_sq / AI_FFT_SIZE as f64).sqrt();
        if mid_rms <= 0.012 {
            return;
        }
        let side_rms = (side_sq / AI_FFT_SIZE as f64).sqrt();
        let side_ratio = side_rms / (mid_rms + 1e-9);

        let mut mid_mag = [0.0f32; AI_FFT_BINS];
        fft_1024_magnitudes(&self.mid_ring, self.ring_pos, &mut mid_mag);

        let mut side_mag = [0.0f32; AI_FFT_BINS];
        if self.had_stereo {
            fft_1024_magnitudes(&self.side_ring, self.ring_pos, &mut side_mag);
        }

        let b_300 = Self::freq_to_bin(300.0, sr);
        let b_3400 = Self::freq_to_bin(3_400.0, sr).max(b_300 + 2);
        let b_3500 = Self::freq_to_bin(3_500.0, sr);
        let b_8500 = Self::freq_to_bin(8_500.0, sr).max(b_3500 + 4);
        let b_9000 = Self::freq_to_bin(9_000.0, sr);
        let b_10500 = Self::freq_to_bin(10_500.0, sr);
        let b_14500 = Self::freq_to_bin(14_500.0, sr).max(b_9000 + 2);
        let b_15000 = Self::freq_to_bin(15_000.0, sr).max(b_10500 + 2);
        let b_15500 = Self::freq_to_bin(15_500.0, sr);
        let b_20000 = Self::freq_to_bin(20_000.0, sr).max(b_15500 + 1);

        let mut total_e = 0.0f64;
        let mut weighted_freq = 0.0f64;
        let mut vocal_mid_e = 0.0f64;
        let mut vocal_side_e = 0.0f64;
        for k in 1..AI_FFT_BINS {
            let p = (mid_mag[k] as f64) * (mid_mag[k] as f64);
            total_e += p;
            weighted_freq += (k as f64) * p;
            if k >= b_300 && k <= b_3400 {
                vocal_mid_e += p;
                if self.had_stereo {
                    let sp = (side_mag[k] as f64) * (side_mag[k] as f64);
                    vocal_side_e += sp;
                }
            }
        }
        if total_e <= 1e-12 {
            return;
        }
        let centroid_norm = (weighted_freq / total_e) / (AI_FFT_BINS as f64);

        // Generative HF brickwall ratio (15.5-20 kHz vs 10.5-15 kHz)
        let mut e_105_150 = 0.0f64;
        let mut e_155_200 = 0.0f64;
        if sr >= 44_000.0 {
            for k in b_10500..=b_15000 {
                let p = mid_mag[k] as f64;
                e_105_150 += p * p;
            }
            for k in b_15500..=b_20000 {
                let p = mid_mag[k] as f64;
                e_155_200 += p * p;
            }
        }
        let gen_cliff = if e_105_150 > 1e-12 {
            (e_155_200 / (e_105_150 + 1e-12)).sqrt()
        } else {
            0.5
        };

        self.active_hops += 1;
        self.rms_sum += mid_rms;
        self.rms_sq_sum += mid_rms * mid_rms;
        self.centroid_sum += centroid_norm;
        self.centroid_sq_sum += centroid_norm * centroid_norm;
        self.gen_cliff_sum += gen_cliff;
        self.side_ratio_sum += side_ratio;

        // Upper-band mid ratio (10-15 kHz vs total) for vocal-on vs vocal-off delta
        let upper_ratio = (e_105_150 / (total_e + 1e-12)).sqrt();

        // Vocal activity gate: center-dominant vocal band energy
        let vocal_share = vocal_mid_e / total_e;
        let center_dominant = !self.had_stereo || vocal_mid_e > vocal_side_e * 1.15;
        let is_vocal_hop = vocal_share > 0.22 && center_dominant;

        if is_vocal_hop && self.vocal_hops < MAX_VOCAL_HOPS {
            self.vocal_hops += 1;
            self.vocal_upper_ratio_sum += upper_ratio;

            // 1) Mid-vs-Side HF Cover Seam (14.5-20 kHz vs 9-14.5 kHz)
            if self.had_stereo && sr >= 44_000.0 {
                let mut m_lo = 0.0f64;
                let mut m_hi = 0.0f64;
                let mut s_lo = 0.0f64;
                let mut s_hi = 0.0f64;
                for k in b_9000..=b_14500 {
                    let mp = mid_mag[k] as f64;
                    let sp = side_mag[k] as f64;
                    m_lo += mp * mp;
                    s_lo += sp * sp;
                }
                for k in (b_14500 + 1)..=b_20000 {
                    let mp = mid_mag[k] as f64;
                    let sp = side_mag[k] as f64;
                    m_hi += mp * mp;
                    s_hi += sp * sp;
                }
                if m_lo > 1e-12 && s_lo > 1e-12 {
                    let m_ratio = (m_hi / (m_lo + 1e-12)).sqrt();
                    let s_ratio = (s_hi / (s_lo + 1e-12)).sqrt();
                    if s_ratio > 0.22 {
                        // Positive seam delta = stereo instrumental has strong air while center vocal drops sharply
                        let seam_gap = if m_ratio < s_ratio * 0.50 {
                            ((s_ratio - m_ratio) / (s_ratio + 0.05)).clamp(0.0, 1.0)
                        } else {
                            0.0
                        };
                        self.seam_delta_sum += seam_gap;
                        self.seam_samples += 1;
                    }
                }
            }

            // 2) HiFi-GAN checkerboard comb roughness + sibilance flatness in 3.5-8.5 kHz
            let mut comb_num = 0.0f64;
            let mut comb_den = 0.0f64;
            let mut log_sum = 0.0f64;
            let mut lin_sum = 0.0f64;
            let mut band_n = 0u32;
            let start = b_3500.max(2);
            let end = b_8500.min(AI_FFT_BINS - 2);
            for k in start..=end {
                let c = mid_mag[k] as f64;
                let avg_neighbors = 0.5 * ((mid_mag[k - 1] as f64) + (mid_mag[k + 1] as f64));
                comb_num += (c - avg_neighbors).abs();
                comb_den += c;
                let p = c * c + 1e-14;
                log_sum += p.ln();
                lin_sum += p;
                band_n += 1;
            }
            if band_n > 4 && comb_den > 1e-9 {
                let comb = (comb_num / comb_den).clamp(0.0, 2.0);
                let geo = (log_sum / band_n as f64).exp();
                let arith = lin_sum / band_n as f64;
                let flatness = (geo / (arith + 1e-14)).clamp(0.0, 1.0);
                self.comb_sum += comb;
                self.flatness_sum += flatness;
            }

            // 3) Vocal-band normalized spectral flux rigidity (300-3400 Hz compressed into 96 bins)
            let span = (b_3400 - b_300 + 1).min(96);
            let inv_v = 1.0 / (vocal_mid_e.sqrt() as f32 + 1e-7);
            if self.has_prev_vocal_spec {
                let mut flux = 0.0f64;
                for i in 0..span {
                    let cur = mid_mag[b_300 + i] * inv_v;
                    let diff = (cur - self.prev_vocal_spec[i]).abs() as f64;
                    flux += diff;
                    self.prev_vocal_spec[i] = cur;
                }
                let flux_norm = flux / (span as f64);
                self.vocal_flux_sum += flux_norm;
                self.vocal_flux_sq_sum += flux_norm * flux_norm;
                self.vocal_flux_count += 1;
            } else {
                for i in 0..span {
                    self.prev_vocal_spec[i] = mid_mag[b_300 + i] * inv_v;
                }
                self.has_prev_vocal_spec = true;
            }
        } else if !is_vocal_hop && self.non_vocal_hops < 600 {
            self.non_vocal_hops += 1;
            self.non_vocal_upper_ratio_sum += upper_ratio;
        }

        self.recompute_metrics();
    }

    fn recompute_metrics(&mut self) {
        let sr = self.sample_rate.max(8_000.0);

        // Full generative branch (ready after ~3.4 s of active audio = 320 hops)
        let gen_score = if self.active_hops >= 320 {
            let w = self.active_hops as f64;
            let rms_mean = self.rms_sum / w;
            let rms_var = (self.rms_sq_sum / w - rms_mean * rms_mean).max(0.0);
            let rms_cv = rms_var.sqrt() / (rms_mean + 1e-6);

            let c_mean = self.centroid_sum / w;
            let c_var = (self.centroid_sq_sum / w - c_mean * c_mean).max(0.0);
            let c_cv = c_var.sqrt() / (c_mean + 1e-6);

            let avg_cliff = self.gen_cliff_sum / w;
            let avg_side = self.side_ratio_sum / w;

            let flat_score = ((0.24 - rms_cv) / 0.14).clamp(0.0, 1.0);
            let steady_score = ((0.22 - c_cv) / 0.14).clamp(0.0, 1.0);
            let cliff_score = if sr >= 44_000.0 {
                if avg_cliff < 0.28 {
                    ((0.28 - avg_cliff) / 0.22).clamp(0.0, 1.0)
                } else if avg_cliff > 0.90 {
                    ((avg_cliff - 0.90) / 0.12).clamp(0.0, 1.0)
                } else {
                    0.0
                }
            } else {
                0.0
            };
            let stereo_score = if self.had_stereo {
                if avg_side < 0.04 {
                    ((0.04 - avg_side) / 0.035).clamp(0.0, 1.0)
                } else if avg_side > 0.72 {
                    ((avg_side - 0.72) / 0.20).clamp(0.0, 1.0)
                } else {
                    0.0
                }
            } else {
                0.0
            };

            let combined = 0.32 * flat_score
                + 0.26 * steady_score
                + 0.28 * cliff_score
                + 0.14 * stereo_score;
            (combined * 100.0).round().clamp(0.0, 100.0) as i32
        } else {
            -1
        };

        // AI Cover vocal branch: require >= 160 vocal-active hops (~1.7 s of actual singing)
        // and >= 420 active hops (~4.5 s) so a single held human vowel note never triggers false positives.
        let cover_score = if self.vocal_hops >= 160 && self.active_hops >= 420 {
            let vw = self.vocal_hops as f64;
            let avg_comb = self.comb_sum / vw;
            let avg_flat = self.flatness_sum / vw;

            // Natural bright female vocals & strings have comb ~0.35-0.50; HiFi-GAN aliasing sits higher
            let comb_part = ((avg_comb - 0.52) / 0.26).clamp(0.0, 1.0);
            let flat_part = ((avg_flat - 0.42) / 0.30).clamp(0.0, 1.0);
            let vocoder_score = (0.72 * comb_part + 0.28 * flat_part).clamp(0.0, 1.0);

            // Vocal spectral flux rigidity calibrated for 1.7s+ singing spans (avoids single held-note bias)
            let flux_score = if self.vocal_flux_count >= 80 {
                let fc = self.vocal_flux_count as f64;
                let f_mean = self.vocal_flux_sum / fc;
                let f_var = (self.vocal_flux_sq_sum / fc - f_mean * f_mean).max(0.0);
                let f_cv = f_var.sqrt() / (f_mean + 1e-6);
                let static_rigidity = ((0.0022 - f_mean) / 0.0018).clamp(0.0, 1.0);
                let uniform_rigidity = ((0.22 - f_cv) / 0.14).clamp(0.0, 1.0);
                static_rigidity.max(uniform_rigidity)
            } else {
                0.0
            };

            let mut weight_sum: f64 = 0.30 + 0.16;
            let mut acc: f64 = 0.30 * vocoder_score + 0.16 * flux_score;

            // Mid-vs-Side HF Cover Seam (requires steep RVC/So-VITS brickwall, not gentle studio de-essing)
            if self.seam_samples >= 40 {
                let avg_seam = self.seam_delta_sum / (self.seam_samples as f64);
                let seam_score = ((avg_seam - 0.50) / 0.35).clamp(0.0, 1.0);
                acc += 0.44 * seam_score;
                weight_sum += 0.44;
            }

            // Vocal-on vs instrumental-off upper-band jump
            if self.non_vocal_hops >= 30 {
                let v_up = self.vocal_upper_ratio_sum / vw;
                let nv_up = self.non_vocal_upper_ratio_sum / (self.non_vocal_hops as f64);
                let ratio_diff = ((nv_up - v_up).abs() / (nv_up.max(v_up) + 0.02)).clamp(0.0, 1.0);
                let jump_score = ((ratio_diff - 0.38) / 0.35).clamp(0.0, 1.0);
                acc += 0.10 * jump_score;
                weight_sum += 0.10;
            }

            let normalized = (acc / weight_sum.max(1e-6)).clamp(0.0, 1.0);
            (normalized * 100.0).round().clamp(0.0, 100.0) as i32
        } else {
            -1
        };

        let combined_score = match (gen_score >= 0, cover_score >= 0) {
            (false, false) => -1,
            (true, false) => gen_score,
            (false, true) => cover_score,
            (true, true) => gen_score.max(cover_score),
        };

        self.latest_metrics = AiForensicsMetrics {
            combined_score,
            cover_score,
            gen_score,
            vocal_windows: self.vocal_hops as i32,
        };
    }

    pub fn feed_block_detailed(
        &mut self,
        samples: &[f32],
        frame_count: usize,
        channels: usize,
    ) -> AiForensicsMetrics {
        if frame_count == 0 || channels == 0 {
            return self.latest_metrics;
        }
        if channels >= 2 {
            self.had_stereo = true;
        }

        for frame in 0..frame_count {
            let base = frame * channels;
            let (mid, side) = if channels >= 2 {
                let l = samples[base];
                let r = samples[base + 1];
                (0.5 * (l + r), 0.5 * (l - r))
            } else {
                (samples[base], 0.0)
            };

            self.mid_ring[self.ring_pos] = mid;
            self.side_ring[self.ring_pos] = side;
            self.ring_pos = (self.ring_pos + 1) & (AI_FFT_SIZE - 1);
            if self.filled < AI_FFT_SIZE {
                self.filled += 1;
            }
            self.hop_accum += 1;
            if self.filled >= AI_FFT_SIZE && self.hop_accum >= AI_FFT_HOP {
                self.hop_accum = 0;
                self.analyze_hop();
            }
        }

        self.latest_metrics
    }

    pub fn feed_block(&mut self, samples: &[f32], frame_count: usize, channels: usize) -> i32 {
        self.feed_block_detailed(samples, frame_count, channels).combined_score
    }
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeTruePeakBlock<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    samples: JFloatArray<'local>,
    frame_count: jint,
    channels: jint,
    out_peaks: JFloatArray<'local>,
) -> jboolean {
    if frame_count <= 0 || channels <= 0 {
        return JNI_TRUE;
    }
    let frames = frame_count as usize;
    let ch = channels as usize;
    let Some(needed_samples) = frames.checked_mul(ch) else {
        return JNI_FALSE;
    };

    let samples_guard = match unsafe { env.get_array_elements(&samples, ReleaseMode::NoCopyBack) } {
        Ok(g) => g,
        Err(_) => return JNI_FALSE,
    };
    let out_guard = match unsafe { env.get_array_elements(&out_peaks, ReleaseMode::CopyBack) } {
        Ok(g) => g,
        Err(_) => return JNI_FALSE,
    };

    if samples_guard.len() < needed_samples || out_guard.len() < frames {
        return JNI_FALSE;
    }

    let in_slice = unsafe { core::slice::from_raw_parts(samples_guard.as_ptr(), needed_samples) };
    let out_slice = unsafe { core::slice::from_raw_parts_mut(out_guard.as_ptr(), frames) };
    compute_true_peak_block(in_slice, frames, ch, out_slice);

    JNI_TRUE
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeEqSvfSubBlock<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    samples: JFloatArray<'local>,
    frame_offset: jint,
    sub_block: jint,
    channels: jint,
    total_slots: jint,
    active_slots: JIntArray<'local>,
    active_count: jint,
    coeff_a1: JFloatArray<'local>,
    coeff_a2: JFloatArray<'local>,
    coeff_a3: JFloatArray<'local>,
    mix_input: JFloatArray<'local>,
    mix_band: JFloatArray<'local>,
    mix_low: JFloatArray<'local>,
    state: JFloatArray<'local>,
    channel_gain: JFloatArray<'local>,
) -> jboolean {
    if sub_block <= 0 || channels <= 0 || total_slots <= 0 || frame_offset < 0 || active_count < 0 {
        return JNI_FALSE;
    }
    let fo = frame_offset as usize;
    let sb = sub_block as usize;
    let ch = channels as usize;
    let ts = total_slots as usize;
    let ac = active_count as usize;
    let Some(end_samples) = (fo + sb).checked_mul(ch) else {
        return JNI_FALSE;
    };
    let Some(needed_state) = ch.checked_mul(ts).and_then(|v| v.checked_mul(2)) else {
        return JNI_FALSE;
    };

    let samples_g = match unsafe { env.get_array_elements(&samples, ReleaseMode::CopyBack) } {
        Ok(g) => g,
        Err(_) => return JNI_FALSE,
    };
    let active_g = match unsafe { env.get_array_elements(&active_slots, ReleaseMode::NoCopyBack) } {
        Ok(g) => g,
        Err(_) => return JNI_FALSE,
    };
    let a1_g = match unsafe { env.get_array_elements(&coeff_a1, ReleaseMode::NoCopyBack) } {
        Ok(g) => g,
        Err(_) => return JNI_FALSE,
    };
    let a2_g = match unsafe { env.get_array_elements(&coeff_a2, ReleaseMode::NoCopyBack) } {
        Ok(g) => g,
        Err(_) => return JNI_FALSE,
    };
    let a3_g = match unsafe { env.get_array_elements(&coeff_a3, ReleaseMode::NoCopyBack) } {
        Ok(g) => g,
        Err(_) => return JNI_FALSE,
    };
    let m0_g = match unsafe { env.get_array_elements(&mix_input, ReleaseMode::NoCopyBack) } {
        Ok(g) => g,
        Err(_) => return JNI_FALSE,
    };
    let m1_g = match unsafe { env.get_array_elements(&mix_band, ReleaseMode::NoCopyBack) } {
        Ok(g) => g,
        Err(_) => return JNI_FALSE,
    };
    let m2_g = match unsafe { env.get_array_elements(&mix_low, ReleaseMode::NoCopyBack) } {
        Ok(g) => g,
        Err(_) => return JNI_FALSE,
    };
    let state_g = match unsafe { env.get_array_elements(&state, ReleaseMode::CopyBack) } {
        Ok(g) => g,
        Err(_) => return JNI_FALSE,
    };
    let gain_g = match unsafe { env.get_array_elements(&channel_gain, ReleaseMode::NoCopyBack) } {
        Ok(g) => g,
        Err(_) => return JNI_FALSE,
    };

    if samples_g.len() < end_samples
        || active_g.len() < ac
        || a1_g.len() < ts
        || a2_g.len() < ts
        || a3_g.len() < ts
        || m0_g.len() < ts
        || m1_g.len() < ts
        || m2_g.len() < ts
        || state_g.len() < needed_state
        || gain_g.len() < ch
    {
        return JNI_FALSE;
    }

    let samples_s = unsafe { core::slice::from_raw_parts_mut(samples_g.as_ptr(), samples_g.len()) };
    let active_s = unsafe { core::slice::from_raw_parts(active_g.as_ptr(), ac) };
    let a1_s = unsafe { core::slice::from_raw_parts(a1_g.as_ptr(), ts) };
    let a2_s = unsafe { core::slice::from_raw_parts(a2_g.as_ptr(), ts) };
    let a3_s = unsafe { core::slice::from_raw_parts(a3_g.as_ptr(), ts) };
    let m0_s = unsafe { core::slice::from_raw_parts(m0_g.as_ptr(), ts) };
    let m1_s = unsafe { core::slice::from_raw_parts(m1_g.as_ptr(), ts) };
    let m2_s = unsafe { core::slice::from_raw_parts(m2_g.as_ptr(), ts) };
    let state_s = unsafe { core::slice::from_raw_parts_mut(state_g.as_ptr(), needed_state) };
    let gain_s = unsafe { core::slice::from_raw_parts(gain_g.as_ptr(), ch) };

    for &slot in active_s {
        if slot < 0 || (slot as usize) >= ts {
            return JNI_FALSE;
        }
    }

    process_eq_svf_sub_block(
        samples_s, fo, sb, ch, ts, active_s, ac, a1_s, a2_s, a3_s, m0_s, m1_s, m2_s, state_s, gain_s,
    );
    JNI_TRUE
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeEnhancerCreate<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jlong {
    Box::into_raw(Box::new(AudioEnhancerState::new())) as jlong
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeEnhancerDestroy<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) {
    if handle != 0 {
        unsafe {
            drop(Box::from_raw(handle as *mut AudioEnhancerState));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeEnhancerReset<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    sample_rate: jint,
) {
    if handle != 0 {
        let state = unsafe { &mut *(handle as *mut AudioEnhancerState) };
        state.reset(sample_rate);
    }
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeEnhancerProcess<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    samples: JFloatArray<'local>,
    frame_count: jint,
    channels: jint,
    noise_reduction: jboolean,
    de_crackle: jboolean,
    boost_db: jint,
    ai_clean_punchy: jboolean,
) -> jboolean {
    if handle == 0 || frame_count <= 0 || channels <= 0 {
        return JNI_FALSE;
    }
    let frames = frame_count as usize;
    let ch = channels as usize;
    let Some(needed) = frames.checked_mul(ch) else {
        return JNI_FALSE;
    };

    let guard = match unsafe { env.get_array_elements(&samples, ReleaseMode::CopyBack) } {
        Ok(g) => g,
        Err(_) => return JNI_FALSE,
    };
    if guard.len() < needed {
        return JNI_FALSE;
    }

    let state = unsafe { &mut *(handle as *mut AudioEnhancerState) };
    let slice = unsafe { core::slice::from_raw_parts_mut(guard.as_ptr(), needed) };
    state.process_block(
        slice,
        frames,
        ch,
        noise_reduction != JNI_FALSE,
        de_crackle != JNI_FALSE,
        boost_db,
        ai_clean_punchy != JNI_FALSE,
    );
    JNI_TRUE
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeAiDetectorCreate<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jlong {
    Box::into_raw(Box::new(AiTrackAnalyzer::new())) as jlong
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeAiDetectorDestroy<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) {
    if handle != 0 {
        unsafe {
            drop(Box::from_raw(handle as *mut AiTrackAnalyzer));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeAiDetectorReset<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    sample_rate: jint,
) {
    if handle != 0 {
        let state = unsafe { &mut *(handle as *mut AiTrackAnalyzer) };
        state.reset(sample_rate);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeAiDetectorFeed<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    samples: JFloatArray<'local>,
    frame_count: jint,
    channels: jint,
) -> jint {
    if handle == 0 || frame_count <= 0 || channels <= 0 {
        return -1;
    }
    let frames = frame_count as usize;
    let ch = channels as usize;
    let Some(needed) = frames.checked_mul(ch) else {
        return -1;
    };
    let guard = match unsafe { env.get_array_elements(&samples, ReleaseMode::NoCopyBack) } {
        Ok(g) => g,
        Err(_) => return -1,
    };
    if guard.len() < needed {
        return -1;
    }
    let state = unsafe { &mut *(handle as *mut AiTrackAnalyzer) };
    let slice = unsafe { core::slice::from_raw_parts(guard.as_ptr(), needed) };
    state.feed_block(slice, frames, ch)
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeAiDetectorFeedDetailed<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    samples: JFloatArray<'local>,
    frame_count: jint,
    channels: jint,
    out_metrics: JIntArray<'local>,
) -> jboolean {
    if handle == 0 || frame_count <= 0 || channels <= 0 {
        return JNI_FALSE;
    }
    let frames = frame_count as usize;
    let ch = channels as usize;
    let Some(needed) = frames.checked_mul(ch) else {
        return JNI_FALSE;
    };
    let guard = match unsafe { env.get_array_elements(&samples, ReleaseMode::NoCopyBack) } {
        Ok(g) => g,
        Err(_) => return JNI_FALSE,
    };
    let out_guard = match unsafe { env.get_array_elements(&out_metrics, ReleaseMode::CopyBack) } {
        Ok(g) => g,
        Err(_) => return JNI_FALSE,
    };
    if guard.len() < needed || out_guard.len() < 4 {
        return JNI_FALSE;
    }
    let state = unsafe { &mut *(handle as *mut AiTrackAnalyzer) };
    let slice = unsafe { core::slice::from_raw_parts(guard.as_ptr(), needed) };
    let metrics = state.feed_block_detailed(slice, frames, ch);
    let out_slice = unsafe { core::slice::from_raw_parts_mut(out_guard.as_ptr(), 4) };
    out_slice[0] = metrics.combined_score;
    out_slice[1] = metrics.cover_score;
    out_slice[2] = metrics.gen_score;
    out_slice[3] = metrics.vocal_windows;
    JNI_TRUE
}


const BEAM_MAGIC: [u8; 4] = *b"UCRD";
const BEAM_VERSION: u8 = 1;

fn crc32_ieee(data: &[u8]) -> u32 {
    let mut crc: u32 = 0xFFFF_FFFF;
    for &b in data {
        crc ^= b as u32;
        for _ in 0..8 {
            let mask = (crc & 1).wrapping_neg();
            crc = (crc >> 1) ^ (0xEDB8_8320 & mask);
        }
    }
    !crc
}

fn push_trunc_str(out: &mut Vec<u8>, s: &str, max_bytes: usize) {
    let mut end = s.len().min(max_bytes).min(255);
    while end > 0 && !s.is_char_boundary(end) {
        end -= 1;
    }
    out.push(end as u8);
    out.extend_from_slice(&s.as_bytes()[..end]);
}

fn read_str<'a>(data: &'a [u8], pos: &mut usize) -> Option<&'a str> {
    if *pos >= data.len() {
        return None;
    }
    let len = data[*pos] as usize;
    *pos += 1;
    if *pos + len > data.len() {
        return None;
    }
    let s = core::str::from_utf8(&data[*pos..*pos + len]).ok()?;
    *pos += len;
    Some(s)
}

/// Encodes an UpChord NFC Tap-to-Share track handoff into a compact `UCRD` binary packet
/// protected by an IEEE 802.3 CRC-32 checksum.
pub fn encode_beam_packet(
    video_id: &str,
    title: &str,
    artist: &str,
    artwork_url: &str,
    position_ms: u64,
    local_endpoint: &str,
) -> Vec<u8> {
    let mut out = Vec::with_capacity(256);
    out.extend_from_slice(&BEAM_MAGIC);
    out.push(BEAM_VERSION);
    let flags: u8 = if local_endpoint.is_empty() { 0 } else { 1 };
    out.push(flags);
    out.extend_from_slice(&position_ms.to_be_bytes());
    push_trunc_str(&mut out, video_id, 32);
    push_trunc_str(&mut out, title, 96);
    push_trunc_str(&mut out, artist, 72);
    push_trunc_str(&mut out, artwork_url, 140);
    push_trunc_str(&mut out, local_endpoint, 64);
    let crc = crc32_ieee(&out);
    out.extend_from_slice(&crc.to_be_bytes());
    out
}

/// Verifies magic, version, and CRC-32 of a received `UCRD` NFC packet, returning a
/// `\x1F`-delimited string for Kotlin or `None` if corrupted/invalid.
pub fn decode_beam_packet(data: &[u8]) -> Option<String> {
    if data.len() < 18 {
        return None;
    }
    if data[0..4] != BEAM_MAGIC || data[4] != BEAM_VERSION {
        return None;
    }
    let body_len = data.len() - 4;
    let expected_crc = u32::from_be_bytes([
        data[body_len],
        data[body_len + 1],
        data[body_len + 2],
        data[body_len + 3],
    ]);
    if crc32_ieee(&data[..body_len]) != expected_crc {
        return None;
    }
    let body = &data[..body_len];
    let flags = body[5];
    let pos_ms = u64::from_be_bytes([
        body[6], body[7], body[8], body[9], body[10], body[11], body[12], body[13],
    ]);
    let mut cursor = 14usize;
    let video_id = read_str(body, &mut cursor)?;
    let title = read_str(body, &mut cursor)?;
    let artist = read_str(body, &mut cursor)?;
    let artwork_url = read_str(body, &mut cursor)?;
    let local_endpoint = read_str(body, &mut cursor)?;
    Some(format!(
        "{flags}\u{001F}{pos_ms}\u{001F}{video_id}\u{001F}{title}\u{001F}{artist}\u{001F}{artwork_url}\u{001F}{local_endpoint}"
    ))
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeBeamEncode<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    video_id: JString<'local>,
    title: JString<'local>,
    artist: JString<'local>,
    artwork_url: JString<'local>,
    position_ms: jlong,
    local_endpoint: JString<'local>,
) -> jbyteArray {
    let vid = env.get_string(&video_id).map(|s| s.to_string_lossy().into_owned()).unwrap_or_default();
    let tit = env.get_string(&title).map(|s| s.to_string_lossy().into_owned()).unwrap_or_default();
    let art = env.get_string(&artist).map(|s| s.to_string_lossy().into_owned()).unwrap_or_default();
    let img = env.get_string(&artwork_url).map(|s| s.to_string_lossy().into_owned()).unwrap_or_default();
    let loc = env.get_string(&local_endpoint).map(|s| s.to_string_lossy().into_owned()).unwrap_or_default();
    let bytes = encode_beam_packet(&vid, &tit, &art, &img, position_ms.max(0) as u64, &loc);
    match env.byte_array_from_slice(&bytes) {
        Ok(arr) => arr.into_raw(),
        Err(_) => core::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeBeamDecode<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    packet: JByteArray<'local>,
) -> jstring {
    let Ok(bytes) = env.convert_byte_array(&packet) else {
        return core::ptr::null_mut();
    };
    let Some(decoded) = decode_beam_packet(&bytes) else {
        return core::ptr::null_mut();
    };
    match env.new_string(decoded) {
        Ok(s) => s.into_raw(),
        Err(_) => core::ptr::null_mut(),
    }
}

#[no_mangle]

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeAiLyricsTranscribeChunk<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    model_path: JString<'local>,
    samples: JFloatArray<'local>,
    sample_rate: jint,
    channels: jint,
    chunk_offset_ms: jlong,
    language_code: JString<'local>,
) -> jstring {
    let Ok(path_j) = env.get_string(&model_path) else {
        return core::ptr::null_mut();
    };
    let path_str = path_j.to_string_lossy().into_owned();

    let lang_opt = env
        .get_string(&language_code)
        .ok()
        .map(|s| s.to_string_lossy().into_owned())
        .filter(|s| !s.trim().is_empty() && s.trim() != "auto");

    let Ok(elems) = (unsafe { env.get_array_elements(&samples, ReleaseMode::NoCopyBack) }) else {
        return core::ptr::null_mut();
    };
    let pcm = unsafe { core::slice::from_raw_parts(elems.as_ptr(), elems.len()) };

    let res = whisper::transcribe_chunk_with_cached_model(
        &path_str,
        pcm,
        sample_rate.max(1) as u32,
        channels.max(1) as usize,
        chunk_offset_ms as i64,
        lang_opt.as_deref(),
    );

    let out = match res {
        Ok(segments) => {
            let mut joined = String::new();
            for seg in segments {
                let clean = seg.text.replace(['\t', '\n', '\r'], " ");
                if !clean.is_empty() {
                    joined.push_str(&format!("{}\t{}\t{}\n", seg.start_ms, seg.end_ms, clean));
                }
            }
            joined
        }
        Err(err) => format!("ERR\t{err}"),
    };

    match env.new_string(&out) {
        Ok(s) => s.into_raw(),
        Err(_) => core::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeAiLyricsClearModel<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) {
    whisper::clear_cached_model();
}


#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeShazamIndexTrack<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    track_id: JString<'local>,
    samples: JFloatArray<'local>,
    sample_rate: jint,
    channels: jint,
) -> jint {
    let Ok(id_j) = env.get_string(&track_id) else {
        return 0;
    };
    let id_str = id_j.to_string_lossy().into_owned();
    let Ok(elems) = (unsafe { env.get_array_elements(&samples, ReleaseMode::NoCopyBack) }) else {
        return 0;
    };
    let pcm = unsafe { core::slice::from_raw_parts(elems.as_ptr(), elems.len()) };
    shazam::index_track(&id_str, pcm, sample_rate.max(1) as u32, channels.max(1) as usize) as jint
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeShazamHasTrack<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    track_id: JString<'local>,
) -> jboolean {
    let Ok(id_j) = env.get_string(&track_id) else {
        return JNI_FALSE;
    };
    let id_str = id_j.to_string_lossy().into_owned();
    if shazam::has_track(&id_str) { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeShazamMatchSnippet<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    samples: JFloatArray<'local>,
    sample_rate: jint,
    channels: jint,
) -> jstring {
    let Ok(elems) = (unsafe { env.get_array_elements(&samples, ReleaseMode::NoCopyBack) }) else {
        return core::ptr::null_mut();
    };
    let pcm = unsafe { core::slice::from_raw_parts(elems.as_ptr(), elems.len()) };
    let Some(m) = shazam::match_snippet(pcm, sample_rate.max(1) as u32, channels.max(1) as usize) else {
        return core::ptr::null_mut();
    };
    let out = format!("{}\t{}\t{}\t{:.3}", m.track_id, m.offset_ms, m.score, m.confidence);
    match env.new_string(&out) {
        Ok(s) => s.into_raw(),
        Err(_) => core::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeShazamBuildSignature<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    samples: JFloatArray<'local>,
    sample_rate: jint,
    channels: jint,
) -> jstring {
    let Ok(elems) = (unsafe { env.get_array_elements(&samples, ReleaseMode::NoCopyBack) }) else {
        return core::ptr::null_mut();
    };
    let pcm = unsafe { core::slice::from_raw_parts(elems.as_ptr(), elems.len()) };
    let Some(uri) = shazam::build_shazam_signature_uri(
        pcm,
        sample_rate.max(1) as u32,
        channels.max(1) as usize,
    ) else {
        return core::ptr::null_mut();
    };
    match env.new_string(&uri) {
        Ok(s) => s.into_raw(),
        Err(_) => core::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeShazamSaveIndex<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
) -> jboolean {
    let Ok(p_j) = env.get_string(&path) else {
        return JNI_FALSE;
    };
    let p_str = p_j.to_string_lossy().into_owned();
    if shazam::save_index(&p_str).is_ok() { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeShazamLoadIndex<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
) -> jint {
    let Ok(p_j) = env.get_string(&path) else {
        return -1;
    };
    let p_str = p_j.to_string_lossy().into_owned();
    match shazam::load_index(&p_str) {
        Ok(n) => n as jint,
        Err(_) => -1,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeShazamIndexCount<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jint {
    shazam::index_track_count() as jint
}

pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeVersion<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jstring {
    match env.new_string("upchord_dsp 0.7.0 (rust: true-peak + svf-eq + enhancer + ai-neural + ai-cover-fft + spectrum + resampler + karaoke + audiophile + nfc-beam)") {
        Ok(s) => s.into_raw(),
        Err(_) => core::ptr::null_mut(),
    }
}

// =========================================================================
// Live FFT Spectrum & Beat Energy JNI
// =========================================================================

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeSpectrumCreate<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jlong {
    Box::into_raw(Box::new(LiveSpectrumAnalyzer::new())) as jlong
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeSpectrumDestroy<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) {
    if handle != 0 {
        unsafe {
            drop(Box::from_raw(handle as *mut LiveSpectrumAnalyzer));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeSpectrumReset<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    sample_rate: jint,
) {
    if handle != 0 {
        let st = unsafe { &mut *(handle as *mut LiveSpectrumAnalyzer) };
        st.reset(sample_rate);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeSpectrumFeed<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    samples: JFloatArray<'local>,
    frame_count: jint,
    channels: jint,
    out_bands: JFloatArray<'local>,
) -> jboolean {
    if handle == 0 || frame_count <= 0 || channels <= 0 {
        return JNI_FALSE;
    }
    let frames = frame_count as usize;
    let ch = channels as usize;
    let Some(needed) = frames.checked_mul(ch) else {
        return JNI_FALSE;
    };
    let in_guard = match unsafe { env.get_array_elements(&samples, ReleaseMode::NoCopyBack) } {
        Ok(g) => g,
        Err(_) => return JNI_FALSE,
    };
    let out_guard = match unsafe { env.get_array_elements(&out_bands, ReleaseMode::CopyBack) } {
        Ok(g) => g,
        Err(_) => return JNI_FALSE,
    };
    if in_guard.len() < needed || out_guard.len() < SPECTRUM_OUT_LEN {
        return JNI_FALSE;
    }
    let st = unsafe { &mut *(handle as *mut LiveSpectrumAnalyzer) };
    let in_slice = unsafe { core::slice::from_raw_parts(in_guard.as_ptr(), needed) };
    let out_slice = unsafe { core::slice::from_raw_parts_mut(out_guard.as_ptr(), SPECTRUM_OUT_LEN) };
    if st.feed_block(in_slice, frames, ch, out_slice) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

// =========================================================================
// NEON SIMD 128-Tap Polyphase Resampler JNI
// =========================================================================

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeResamplerCreate<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    input_rate: jint,
    output_rate: jint,
    channels: jint,
    max_input_frames: jint,
) -> jlong {
    if input_rate <= 0 || output_rate <= 0 || channels <= 0 || max_input_frames <= 0 {
        return 0;
    }
    Box::into_raw(Box::new(RustPolyphaseResampler::new(
        input_rate as usize,
        output_rate as usize,
        channels as usize,
        max_input_frames as usize,
    ))) as jlong
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeResamplerDestroy<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) {
    if handle != 0 {
        unsafe {
            drop(Box::from_raw(handle as *mut RustPolyphaseResampler));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeResamplerReset<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) {
    if handle != 0 {
        let st = unsafe { &mut *(handle as *mut RustPolyphaseResampler) };
        st.reset();
    }
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeResamplerProcess<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    in_samples: JFloatArray<'local>,
    in_frames: jint,
    channels: jint,
    out_samples: JFloatArray<'local>,
    out_capacity_frames: jint,
) -> jint {
    if handle == 0 || in_frames < 0 || channels <= 0 || out_capacity_frames <= 0 {
        return -1;
    }
    let ch = channels as usize;
    let in_f = in_frames as usize;
    let out_cap = out_capacity_frames as usize;
    let Some(in_need) = in_f.checked_mul(ch) else {
        return -1;
    };
    let Some(out_need) = out_cap.checked_mul(ch) else {
        return -1;
    };
    let in_guard = match unsafe { env.get_array_elements(&in_samples, ReleaseMode::NoCopyBack) } {
        Ok(g) => g,
        Err(_) => return -1,
    };
    let out_guard = match unsafe { env.get_array_elements(&out_samples, ReleaseMode::CopyBack) } {
        Ok(g) => g,
        Err(_) => return -1,
    };
    if in_guard.len() < in_need || out_guard.len() < out_need {
        return -1;
    }
    let st = unsafe { &mut *(handle as *mut RustPolyphaseResampler) };
    let in_slice = unsafe { core::slice::from_raw_parts(in_guard.as_ptr(), in_need) };
    let out_slice = unsafe { core::slice::from_raw_parts_mut(out_guard.as_ptr(), out_need) };
    st.process(in_slice, in_f, out_slice, out_cap) as jint
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeResamplerFlush<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    channels: jint,
    out_samples: JFloatArray<'local>,
    out_capacity_frames: jint,
) -> jint {
    if handle == 0 || channels <= 0 || out_capacity_frames <= 0 {
        return -1;
    }
    let ch = channels as usize;
    let out_cap = out_capacity_frames as usize;
    let Some(out_need) = out_cap.checked_mul(ch) else {
        return -1;
    };
    let out_guard = match unsafe { env.get_array_elements(&out_samples, ReleaseMode::CopyBack) } {
        Ok(g) => g,
        Err(_) => return -1,
    };
    if out_guard.len() < out_need {
        return -1;
    }
    let st = unsafe { &mut *(handle as *mut RustPolyphaseResampler) };
    let out_slice = unsafe { core::slice::from_raw_parts_mut(out_guard.as_ptr(), out_need) };
    st.flush(out_slice, out_cap) as jint
}

// =========================================================================
// FFT Karaoke / Vocal Reducer JNI
// =========================================================================

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeKaraokeCreate<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jlong {
    Box::into_raw(Box::new(KaraokeVocalReducer::new())) as jlong
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeKaraokeDestroy<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) {
    if handle != 0 {
        unsafe {
            drop(Box::from_raw(handle as *mut KaraokeVocalReducer));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeKaraokeReset<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    sample_rate: jint,
) {
    if handle != 0 {
        let st = unsafe { &mut *(handle as *mut KaraokeVocalReducer) };
        st.reset(sample_rate);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeKaraokeProcess<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    samples: JFloatArray<'local>,
    frame_count: jint,
    channels: jint,
) -> jboolean {
    if handle == 0 || frame_count <= 0 || channels < 2 {
        return JNI_FALSE;
    }
    let frames = frame_count as usize;
    let ch = channels as usize;
    let Some(needed) = frames.checked_mul(ch) else {
        return JNI_FALSE;
    };
    let guard = match unsafe { env.get_array_elements(&samples, ReleaseMode::CopyBack) } {
        Ok(g) => g,
        Err(_) => return JNI_FALSE,
    };
    if guard.len() < needed {
        return JNI_FALSE;
    }
    let st = unsafe { &mut *(handle as *mut KaraokeVocalReducer) };
    let slice = unsafe { core::slice::from_raw_parts_mut(guard.as_ptr(), needed) };
    st.process_block(slice, frames, ch);
    JNI_TRUE
}

// =========================================================================
// Audiophile DSP (Crossfeed + Night Mode + Studio Reverb) JNI
// =========================================================================

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeAudiophileCreate<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jlong {
    Box::into_raw(Box::new(AudiophileDspState::new())) as jlong
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeAudiophileDestroy<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) {
    if handle != 0 {
        unsafe {
            drop(Box::from_raw(handle as *mut AudiophileDspState));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeAudiophileReset<
    'local,
>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    sample_rate: jint,
) {
    if handle != 0 {
        let st = unsafe { &mut *(handle as *mut AudiophileDspState) };
        st.reset(sample_rate);
    }
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_serdarkavri_upchord_playback_audio_RustDsp_nativeAudiophileProcess<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    samples: JFloatArray<'local>,
    frame_count: jint,
    channels: jint,
    crossfeed: jboolean,
    night_mode: jboolean,
    studio_reverb: jboolean,
) -> jboolean {
    if handle == 0 || frame_count <= 0 || channels <= 0 {
        return JNI_FALSE;
    }
    let frames = frame_count as usize;
    let ch = channels as usize;
    let Some(needed) = frames.checked_mul(ch) else {
        return JNI_FALSE;
    };
    let guard = match unsafe { env.get_array_elements(&samples, ReleaseMode::CopyBack) } {
        Ok(g) => g,
        Err(_) => return JNI_FALSE,
    };
    if guard.len() < needed {
        return JNI_FALSE;
    }
    let st = unsafe { &mut *(handle as *mut AudiophileDspState) };
    let slice = unsafe { core::slice::from_raw_parts_mut(guard.as_ptr(), needed) };
    st.process_block(
        slice,
        frames,
        ch,
        crossfeed != JNI_FALSE,
        night_mode != JNI_FALSE,
        studio_reverb != JNI_FALSE,
    );
    JNI_TRUE
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn silence_gives_zero_peaks() {
        let samples = vec![0.0f32; 64 * 2];
        let mut peaks = vec![1.0f32; 64];
        compute_true_peak_block(&samples, 64, 2, &mut peaks);
        assert!(peaks.iter().all(|&p| p == 0.0));
    }

    #[test]
    fn catches_intersample_peak_at_quarter_sample_rate() {
        let frames = 64;
        let mut samples = vec![0.0f32; frames * 2];
        for i in 0..frames {
            let v = ((i as f64) * PI / 2.0 + PI / 4.0).sin() as f32;
            samples[i * 2] = v;
            samples[i * 2 + 1] = v;
        }
        let mut peaks = vec![0.0f32; frames];
        compute_true_peak_block(&samples, frames, 2, &mut peaks);
        assert!(peaks[32] > 0.98 && peaks[32] < 1.03);
    }

    #[test]
    fn eq_svf_passthrough_preserves_signal() {
        let mut samples = vec![0.25f32, -0.5, 0.75, -0.25];
        let active = [0i32];
        let a1 = [0.0f32];
        let a2 = [0.0f32];
        let a3 = [0.0f32];
        let m0 = [1.0f32];
        let m1 = [0.0f32];
        let m2 = [0.0f32];
        let mut state = [0.0f32; 4];
        let gain = [1.0f32, 1.0f32];
        process_eq_svf_sub_block(
            &mut samples, 0, 2, 2, 1, &active, 1, &a1, &a2, &a3, &m0, &m1, &m2, &mut state, &gain,
        );
        assert!((samples[0] - 0.25).abs() < 1e-6);
        assert!((samples[3] + 0.25).abs() < 1e-6);
    }

    #[test]
    fn decrackle_suppresses_isolated_spike() {
        let mut st = AudioEnhancerState::new();
        st.reset(48_000);
        let mut buf = vec![0.0f32; 64 * 2];
        // Inject a sharp digital crackle impulse at frame 30 on left channel
        buf[30 * 2] = 0.9;
        st.process_block(&mut buf, 64, 2, false, true, 0, false);
        // Output is 1-sample delayed, so frame 31 corresponds to input frame 30
        assert!(buf[31 * 2].abs() < 0.15, "crackle spike was not suppressed: {}", buf[31 * 2]);
    }

    #[test]
    fn audio_booster_lifts_level_within_safe_ceiling() {
        let mut st = AudioEnhancerState::new();
        st.reset(48_000);
        let frames = 2048;
        let mut buf = vec![0.0f32; frames * 2];
        for i in 0..frames {
            let v = 0.25 * ((i as f32) * 0.05).sin();
            buf[i * 2] = v;
            buf[i * 2 + 1] = v;
        }
        st.process_block(&mut buf, frames, 2, false, false, 12, false);
        let tail_max = buf[frames..].iter().fold(0.0f32, |m, &v| m.max(v.abs()));
        assert!(tail_max > 0.45 && tail_max <= 0.99, "unexpected boosted peak: {tail_max}");
    }

    #[test]
    fn ai_clean_punchy_processes_48k_stereo_safely() {
        let mut st = AudioEnhancerState::new();
        st.reset(48_000);
        let frames = 2048;
        let mut buf = vec![0.0f32; frames * 2];
        for i in 0..frames {
            let t = (i as f32) / 48_000.0;
            let v = 0.22 * (2.0 * std::f32::consts::PI * 80.0 * t).sin()
                + 0.14 * (2.0 * std::f32::consts::PI * 1000.0 * t).sin();
            buf[i * 2] = v;
            buf[i * 2 + 1] = v;
        }
        st.process_block(&mut buf, frames, 2, false, false, 0, true);
        assert!(buf.iter().all(|v| v.is_finite()));
        let tail_max = buf[frames..].iter().fold(0.0f32, |m, &v| m.max(v.abs()));
        assert!(tail_max > 0.15 && tail_max <= 0.99, "unexpected ai peak: {tail_max}");
    }

    #[test]
    fn ai_detector_scores_active_signal_in_bounds() {
        let mut det = AiTrackAnalyzer::new();
        det.reset(48_000);
        let chunk = 2400usize; // 50 ms at 48 kHz
        let mut buf = vec![0.0f32; chunk * 2];
        let mut score = -1;
        for block in 0..105 {
            for i in 0..chunk {
                let t = ((block * chunk + i) as f32) / 48_000.0;
                let v = 0.25 * (2.0 * std::f32::consts::PI * 440.0 * t).sin();
                buf[i * 2] = v;
                buf[i * 2 + 1] = v;
            }
            score = det.feed_block(&buf, chunk, 2);
        }
        assert!((0..=100).contains(&score), "unexpected ai detector score: {score}");
    }

    #[test]
    fn ai_detector_catches_ai_cover_after_instrumental_intro() {
        let mut det = AiTrackAnalyzer::new();
        det.reset(48_000);
        let chunk = 2400usize; // 50 ms
        let mut buf = vec![0.0f32; chunk * 2];
        let mut metrics = AiForensicsMetrics {
            combined_score: -1,
            cover_score: -1,
            gen_score: -1,
            vocal_windows: 0,
        };
        // 0..5s: stereo instrumental intro (wide side + natural 16-19 kHz air)
        // 5..12s: center-panned AI cover vocal (mid vocal + sharp comb aliasing + mid HF brickwall)
        for block in 0..240 {
            let vocal_on = block >= 100;
            for i in 0..chunk {
                let n = block * chunk + i;
                let t = (n as f32) / 48_000.0;
                let side_inst = 0.18 * (2.0 * std::f32::consts::PI * 160.0 * t).sin()
                    + 0.08 * (2.0 * std::f32::consts::PI * 11_000.0 * t).sin()
                    + 0.07 * (2.0 * std::f32::consts::PI * 17_200.0 * t).sin();
                let mid_inst = 0.10 * (2.0 * std::f32::consts::PI * 110.0 * t).sin();
                let vocal = if vocal_on {
                    // Steady AI vocal formants + dense HiFi-GAN comb peaks 4-8 kHz, zero >14.5 kHz air
                    0.34 * (2.0 * std::f32::consts::PI * 620.0 * t).sin()
                        + 0.22 * (2.0 * std::f32::consts::PI * 1_450.0 * t).sin()
                        + 0.09 * (2.0 * std::f32::consts::PI * 4_300.0 * t).sin()
                        + 0.09 * (2.0 * std::f32::consts::PI * 5_200.0 * t).sin()
                        + 0.09 * (2.0 * std::f32::consts::PI * 6_100.0 * t).sin()
                        + 0.09 * (2.0 * std::f32::consts::PI * 7_000.0 * t).sin()
                        + 0.09 * (2.0 * std::f32::consts::PI * 7_900.0 * t).sin()
                        + 0.07 * (2.0 * std::f32::consts::PI * 11_500.0 * t).sin()
                } else {
                    0.0
                };
                let mid = mid_inst + vocal;
                buf[i * 2] = mid + side_inst;
                buf[i * 2 + 1] = mid - side_inst;
            }
            metrics = det.feed_block_detailed(&buf, chunk, 2);
        }
        assert!(metrics.vocal_windows >= 160, "expected >=160 vocal windows after intro, got {}", metrics.vocal_windows);
        assert!(metrics.cover_score >= 65, "expected elevated AI cover score, got {:?}", metrics);
    }

    #[test]
    fn ai_detector_keeps_natural_dynamic_stereo_track_low() {
        let mut det = AiTrackAnalyzer::new();
        det.reset(48_000);
        let chunk = 2400usize;
        let mut buf = vec![0.0f32; chunk * 2];
        let mut metrics = AiForensicsMetrics {
            combined_score: -1,
            cover_score: -1,
            gen_score: -1,
            vocal_windows: 0,
        };
        let mut lcg: u32 = 0x1234_5678;
        // Natural studio vocal with bright harmonics, gentle de-essing, and wide stereo cymbals
        for block in 0..220 {
            let env = if block % 5 == 0 { 0.45 } else if block % 3 == 0 { 0.14 } else { 0.28 };
            let f0 = 380.0 + ((block % 11) as f32) * 75.0;
            for i in 0..chunk {
                let t = ((block * chunk + i) as f32) / 48_000.0;
                lcg = lcg.wrapping_mul(1664525).wrapping_add(1013904223);
                let noise = (((lcg >> 16) as f32) / 32768.0 - 1.0) * 0.04;
                let mid = env * (
                    0.45 * (2.0 * std::f32::consts::PI * f0 * t).sin()
                        + 0.22 * (2.0 * std::f32::consts::PI * (f0 * 2.1) * t).sin()
                        + 0.12 * (2.0 * std::f32::consts::PI * (f0 * 4.2) * t).sin()
                        + 0.10 * (2.0 * std::f32::consts::PI * 11_200.0 * t).sin()
                        + 0.06 * (2.0 * std::f32::consts::PI * 16_800.0 * t).sin()
                ) + noise;
                let side = env * (
                    0.18 * (2.0 * std::f32::consts::PI * 520.0 * t).sin()
                        + 0.09 * (2.0 * std::f32::consts::PI * 11_800.0 * t).sin()
                        + 0.07 * (2.0 * std::f32::consts::PI * 17_800.0 * t).sin()
                );
                buf[i * 2] = mid + side;
                buf[i * 2 + 1] = mid - side;
            }
            metrics = det.feed_block_detailed(&buf, chunk, 2);
        }
        assert!(metrics.cover_score < 40, "natural track falsely flagged as cover: {:?}", metrics);
        assert!(metrics.gen_score < 45, "natural track falsely flagged as gen: {:?}", metrics);
    }

    #[test]
    fn beam_packet_roundtrips_and_rejects_corruption() {
        let mut pkt = encode_beam_packet("dQw4w9WgXcQ", "Test Şarkı", "Sanatçı", "https://example.com/a.jpg", 42_500, "");
        let decoded = decode_beam_packet(&pkt).expect("valid packet should decode");
        assert!(decoded.contains("dQw4w9WgXcQ") && decoded.contains("42500") && decoded.contains("Test Şarkı"));
        pkt[10] ^= 0xFF;
        assert!(decode_beam_packet(&pkt).is_none(), "corrupted packet must be rejected");
    }
}
