use crate::DENORMAL_FLOOR;

const REVERB_MAX_DELAY: usize = 8192; // Covers up to 192 kHz comfortably
const CROSSFEED_MAX_DELAY: usize = 64;

/// Audiophile Rust DSP suite bundled cleanly into one stateful object:
/// 1) **Bauer/Meier Headphone Crossfeed** (~700 Hz LP + ~280 us ITD opposite mix)
/// 2) **Night Mode** (RMS dynamic-range compressor lifting quiet passages & taming peaks)
/// 3) **Studio / Slowed Reverb** (4-line Householder FDN + LP damping)
pub struct AudiophileDspState {
    sample_rate: f32,
    // Bauer/Meier Crossfeed state
    cf_lp_l: f32,
    cf_lp_r: f32,
    cf_delay_l: [f32; CROSSFEED_MAX_DELAY],
    cf_delay_r: [f32; CROSSFEED_MAX_DELAY],
    cf_pos: usize,
    // Night Mode dynamic-range compressor state
    night_env: f32,
    night_gain: f32,
    // 4-line stereo Householder FDN Reverb state
    rev_buf: [[f32; REVERB_MAX_DELAY]; 4],
    rev_idx: [usize; 4],
    rev_len: [usize; 4],
    rev_lp: [f32; 4],
}

impl AudiophileDspState {
    pub fn new() -> Self {
        let mut st = Self {
            sample_rate: 48_000.0,
            cf_lp_l: 0.0,
            cf_lp_r: 0.0,
            cf_delay_l: [0.0; CROSSFEED_MAX_DELAY],
            cf_delay_r: [0.0; CROSSFEED_MAX_DELAY],
            cf_pos: 0,
            night_env: 0.0,
            night_gain: 1.0,
            rev_buf: [[0.0; REVERB_MAX_DELAY]; 4],
            rev_idx: [0; 4],
            rev_len: [1499, 1931, 2417, 2953],
            rev_lp: [0.0; 4],
        };
        st.update_delay_lengths(48_000.0);
        st
    }

    pub fn reset(&mut self, sample_rate: i32) {
        let sr = if sample_rate > 0 { sample_rate as f32 } else { 48_000.0 };
        self.sample_rate = sr;
        self.cf_lp_l = 0.0;
        self.cf_lp_r = 0.0;
        self.cf_delay_l.fill(0.0);
        self.cf_delay_r.fill(0.0);
        self.cf_pos = 0;
        self.night_env = 0.0;
        self.night_gain = 1.0;
        for line in &mut self.rev_buf {
            line.fill(0.0);
        }
        self.rev_idx = [0; 4];
        self.rev_lp = [0.0; 4];
        self.update_delay_lengths(sr);
    }

    fn update_delay_lengths(&mut self, sr: f32) {
        let scale = (sr / 48_000.0).clamp(0.25, 2.5);
        let base_ms = [1499.0f32, 1931.0f32, 2417.0f32, 2953.0f32];
        for i in 0..4 {
            self.rev_len[i] = ((base_ms[i] * scale).round() as usize).clamp(256, REVERB_MAX_DELAY - 1);
        }
    }

    pub fn process_block(
        &mut self,
        samples: &mut [f32],
        frame_count: usize,
        channels: usize,
        crossfeed: bool,
        night_mode: bool,
        studio_reverb: bool,
    ) {
        if frame_count == 0 || channels == 0 || (!crossfeed && !night_mode && !studio_reverb) {
            return;
        }
        let sr = self.sample_rate.max(8_000.0);

        // 1) Bauer/Meier Headphone Crossfeed (stereo only)
        if crossfeed && channels >= 2 {
            let alpha = (1.0f32 - (-2.0f32 * std::f32::consts::PI * 700.0f32 / sr).exp()).clamp(0.02, 0.65);
            let itd_samples = ((sr * 0.00028f32).round() as usize).clamp(1, CROSSFEED_MAX_DELAY - 1);
            let feed_gain = 0.32f32;
            let direct_gain = 0.86f32;

            for frame in 0..frame_count {
                let base = frame * channels;
                let l = samples[base];
                let r = samples[base + 1];

                self.cf_delay_l[self.cf_pos] = l;
                self.cf_delay_r[self.cf_pos] = r;
                let read_pos = (self.cf_pos + CROSSFEED_MAX_DELAY - itd_samples) & (CROSSFEED_MAX_DELAY - 1);
                self.cf_pos = (self.cf_pos + 1) & (CROSSFEED_MAX_DELAY - 1);

                let dl = self.cf_delay_l[read_pos];
                let dr = self.cf_delay_r[read_pos];

                let lp_l = self.cf_lp_l + alpha * (dl - self.cf_lp_l);
                let lp_r = self.cf_lp_r + alpha * (dr - self.cf_lp_r);
                self.cf_lp_l = if lp_l.abs() < DENORMAL_FLOOR { 0.0 } else { lp_l };
                self.cf_lp_r = if lp_r.abs() < DENORMAL_FLOOR { 0.0 } else { lp_r };

                samples[base] = l * direct_gain + self.cf_lp_r * feed_gain;
                samples[base + 1] = r * direct_gain + self.cf_lp_l * feed_gain;
            }
        }

        // 2) Night Mode Dynamic Range Compressor (lifts quiet detail, tames sudden peaks)
        if night_mode {
            let atk = 1.0f32 - (-1.0f32 / (0.018f32 * sr)).exp();
            let rel = 1.0f32 - (-1.0f32 / (0.280f32 * sr)).exp();
            let smooth = 1.0f32 - (-1.0f32 / (0.012f32 * sr)).exp();

            for frame in 0..frame_count {
                let base = frame * channels;
                let mut peak = 0.0f32;
                for c in 0..channels {
                    let a = samples[base + c].abs();
                    if a > peak {
                        peak = a;
                    }
                }
                let coeff = if peak > self.night_env { atk } else { rel };
                self.night_env += coeff * (peak - self.night_env);
                if self.night_env < DENORMAL_FLOOR {
                    self.night_env = 0.0;
                }

                // Target compression curve: gentle upward lift on quiet audio (> -50 dBFS),
                // 4:1 downward compression above -16 dBFS (0.158)
                let target_gain = if self.night_env < 0.003f32 {
                    1.0f32
                } else if self.night_env < 0.16f32 {
                    // Upward lift up to +7 dB (2.24x)
                    let lift = (0.16f32 / self.night_env).powf(0.32f32);
                    lift.clamp(1.0, 2.24)
                } else {
                    // Downward 4:1 compression above 0.16
                    let compressed = 0.16f32 * (self.night_env / 0.16f32).powf(0.25f32);
                    (compressed / self.night_env).clamp(0.25, 1.0)
                };

                self.night_gain += smooth * (target_gain - self.night_gain);
                for c in 0..channels {
                    let v = samples[base + c] * self.night_gain;
                    samples[base + c] = if v.abs() > 0.88f32 {
                        0.96f32 * (v / 0.96f32).tanh()
                    } else {
                        v
                    };
                }
            }
        }

        // 3) Studio / Slowed Reverb (4-line Householder FDN with HF damping)
        if studio_reverb {
            let damp = (1.0f32 - (-2.0f32 * std::f32::consts::PI * 5_200.0f32 / sr).exp()).clamp(0.05, 0.85);
            let feedback = 0.72f32;
            let wet = 0.24f32;
            let dry = 0.90f32;

            for frame in 0..frame_count {
                let base = frame * channels;
                let (in_l, in_r) = if channels >= 2 {
                    (samples[base], samples[base + 1])
                } else {
                    (samples[base], samples[base])
                };

                let mut d = [0.0f32; 4];
                for i in 0..4 {
                    let raw = self.rev_buf[i][self.rev_idx[i]];
                    let lp = self.rev_lp[i] + damp * (raw - self.rev_lp[i]);
                    self.rev_lp[i] = if lp.abs() < DENORMAL_FLOOR { 0.0 } else { lp };
                    d[i] = self.rev_lp[i];
                }

                // Orthogonal Householder mixing matrix: H = I - 0.5 * 1*1^T
                let sum_half = 0.5f32 * (d[0] + d[1] + d[2] + d[3]);
                let inputs = [in_l, in_r, 0.7f32 * (in_l + in_r), 0.7f32 * (in_l - in_r)];
                for i in 0..4 {
                    let mixed = (d[i] - sum_half) * feedback + inputs[i] * 0.45f32;
                    self.rev_buf[i][self.rev_idx[i]] = mixed;
                    self.rev_idx[i] += 1;
                    if self.rev_idx[i] >= self.rev_len[i] {
                        self.rev_idx[i] = 0;
                    }
                }

                let wet_l = 0.5f32 * (d[0] + d[2] - d[3]);
                let wet_r = 0.5f32 * (d[1] + d[2] + d[3]);

                if channels >= 2 {
                    samples[base] = (in_l * dry + wet_l * wet).clamp(-1.0, 1.0);
                    samples[base + 1] = (in_r * dry + wet_r * wet).clamp(-1.0, 1.0);
                } else {
                    samples[base] = (in_l * dry + 0.5f32 * (wet_l + wet_r) * wet).clamp(-1.0, 1.0);
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn crossfeed_bleeds_hard_panned_low_frequency_to_opposite_ear() {
        let mut st = AudiophileDspState::new();
        st.reset(48_000);
        let frames = 1024usize;
        let mut buf = vec![0.0f32; frames * 2];
        for i in 0..frames {
            let t = (i as f32) / 48_000.0;
            buf[i * 2] = 0.5 * (2.0 * std::f32::consts::PI * 250.0 * t).sin();
            buf[i * 2 + 1] = 0.0;
        }
        st.process_block(&mut buf, frames, 2, true, false, false);
        let right_peak = buf[512 * 2..]
            .chunks_exact(2)
            .fold(0.0f32, |m, c| m.max(c[1].abs()));
        assert!(right_peak > 0.08, "crossfeed should feed opposite channel: {right_peak}");
    }

    #[test]
    fn night_mode_lifts_quiet_passage_and_tames_loud_peak() {
        let mut st = AudiophileDspState::new();
        st.reset(48_000);
        let frames = 4096usize;
        let mut quiet = vec![0.0f32; frames * 2];
        for i in 0..frames {
            let v = 0.04 * ((i as f32) * 0.05).sin();
            quiet[i * 2] = v;
            quiet[i * 2 + 1] = v;
        }
        st.process_block(&mut quiet, frames, 2, false, true, false);
        let q_tail = quiet[frames..].iter().fold(0.0f32, |m, &v| m.max(v.abs()));
        assert!(q_tail > 0.055, "night mode should lift quiet signal: {q_tail}");

        let mut loud = vec![0.0f32; frames * 2];
        for i in 0..frames {
            let v = 0.85 * ((i as f32) * 0.05).sin();
            loud[i * 2] = v;
            loud[i * 2 + 1] = v;
        }
        st.process_block(&mut loud, frames, 2, false, true, false);
        let l_tail = loud[frames..].iter().fold(0.0f32, |m, &v| m.max(v.abs()));
        assert!(l_tail < 0.65, "night mode should compress loud peak: {l_tail}");
    }

    #[test]
    fn studio_reverb_creates_decaying_tail_after_impulse() {
        let mut st = AudiophileDspState::new();
        st.reset(48_000);
        let frames = 6000usize;
        let mut buf = vec![0.0f32; frames * 2];
        buf[0] = 0.8;
        buf[1] = 0.8;
        st.process_block(&mut buf, frames, 2, false, false, true);
        let tail_energy: f32 = buf[2000 * 2..].iter().map(|v| v * v).sum();
        assert!(tail_energy > 1e-4, "reverb should produce audible tail: {tail_energy}");
        assert!(buf.iter().all(|v| v.is_finite()));
    }
}
