use crate::{ai_fft_tables, AI_FFT_SIZE};

const STFT_HOP: usize = 256; // 75% overlap for artifact-free Hann overlap-add
const OLA_NORM: f32 = 1.0 / 1.5; // Sum of Hann^2 at 75% overlap = 1.5

fn fft_1024_inplace(re: &mut [f32; AI_FFT_SIZE], im: &mut [f32; AI_FFT_SIZE], inverse: bool) {
    let tbl = ai_fft_tables();
    let mut r2 = [0.0f32; AI_FFT_SIZE];
    let mut i2 = [0.0f32; AI_FFT_SIZE];
    for i in 0..AI_FFT_SIZE {
        let dst = tbl.bitrev[i] as usize;
        r2[dst] = re[i];
        i2[dst] = im[i];
    }
    *re = r2;
    *im = i2;

    let sin_sign = if inverse { -1.0f32 } else { 1.0f32 };
    let mut len = 2usize;
    while len <= AI_FFT_SIZE {
        let half = len >> 1;
        let step = AI_FFT_SIZE / len;
        let mut i = 0usize;
        while i < AI_FFT_SIZE {
            for j in 0..half {
                let tw = j * step;
                let wr = tbl.cos[tw];
                let wi = tbl.sin[tw] * sin_sign;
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

    if inverse {
        let scale = 1.0f32 / (AI_FFT_SIZE as f32);
        for k in 0..AI_FFT_SIZE {
            re[k] *= scale;
            im[k] *= scale;
        }
    }
}

/// Real-time 1024-pt 75%-overlap STFT Karaoke / Vocal Reducer.
///
/// Unlike naive `L - R` subtraction (which destroys kick drum and bass), this
/// computes per-bin center coherence in the `220 Hz .. 6.8 kHz` vocal band and
/// attenuates only center-panned vocal energy while keeping `< 220 Hz` bass and
/// stereo accompaniment intact.
pub struct KaraokeVocalReducer {
    sample_rate: f32,
    in_l: [f32; AI_FFT_SIZE],
    in_r: [f32; AI_FFT_SIZE],
    ola_l: [f32; AI_FFT_SIZE],
    ola_r: [f32; AI_FFT_SIZE],
    out_fifo_l: [f32; AI_FFT_SIZE],
    out_fifo_r: [f32; AI_FFT_SIZE],
    in_pos: usize,
    out_read: usize,
    out_avail: usize,
}

impl KaraokeVocalReducer {
    pub fn new() -> Self {
        Self {
            sample_rate: 48_000.0,
            in_l: [0.0; AI_FFT_SIZE],
            in_r: [0.0; AI_FFT_SIZE],
            ola_l: [0.0; AI_FFT_SIZE],
            ola_r: [0.0; AI_FFT_SIZE],
            out_fifo_l: [0.0; AI_FFT_SIZE],
            out_fifo_r: [0.0; AI_FFT_SIZE],
            in_pos: 0,
            out_read: 0,
            out_avail: 0,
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

    pub fn process_block(&mut self, samples: &mut [f32], frame_count: usize, channels: usize) {
        if frame_count == 0 || channels < 2 {
            return;
        }
        for frame in 0..frame_count {
            let base = frame * channels;
            let l = samples[base];
            let r = samples[base + 1];

            // Shift input window by storing into tail of 1024 buffer via sliding hop counter
            self.in_l[AI_FFT_SIZE - STFT_HOP + self.in_pos] = l;
            self.in_r[AI_FFT_SIZE - STFT_HOP + self.in_pos] = r;
            self.in_pos += 1;

            if self.out_avail > 0 {
                samples[base] = self.out_fifo_l[self.out_read];
                samples[base + 1] = self.out_fifo_r[self.out_read];
                self.out_read = (self.out_read + 1) & (AI_FFT_SIZE - 1);
                self.out_avail -= 1;
            } else {
                // Initial latency fill (~5 ms)
                samples[base] = 0.0;
                samples[base + 1] = 0.0;
            }

            if self.in_pos >= STFT_HOP {
                self.in_pos = 0;
                self.process_stft_frame();
                // Slide input buffer left by STFT_HOP
                self.in_l.copy_within(STFT_HOP..AI_FFT_SIZE, 0);
                self.in_r.copy_within(STFT_HOP..AI_FFT_SIZE, 0);
            }
        }
    }

    fn process_stft_frame(&mut self) {
        let tbl = ai_fft_tables();
        let sr = self.sample_rate.max(8_000.0);
        let bin_hz = sr / (AI_FFT_SIZE as f32);

        let mut l_re = [0.0f32; AI_FFT_SIZE];
        let mut l_im = [0.0f32; AI_FFT_SIZE];
        let mut r_re = [0.0f32; AI_FFT_SIZE];
        let mut r_im = [0.0f32; AI_FFT_SIZE];

        for i in 0..AI_FFT_SIZE {
            let w = tbl.hann[i];
            l_re[i] = self.in_l[i] * w;
            r_re[i] = self.in_r[i] * w;
        }

        fft_1024_inplace(&mut l_re, &mut l_im, false);
        fft_1024_inplace(&mut r_re, &mut r_im, false);

        let nyq = AI_FFT_SIZE / 2;
        for k in 0..=nyq {
            let freq = (k as f32) * bin_hz;
            // Band weight: 0.0 below 190 Hz (bass untouched), ramps to 1.0 by 320 Hz,
            // stays full through vocal formants up to 6.0 kHz, eases down by 8.2 kHz
            let band_weight = if freq < 190.0 {
                0.0f32
            } else if freq < 320.0 {
                (freq - 190.0) / 130.0
            } else if freq <= 6_000.0 {
                1.0f32
            } else if freq < 8_200.0 {
                1.0f32 - (freq - 6_000.0) / 2_200.0
            } else {
                0.0f32
            };

            if band_weight > 0.0 {
                let m_re = 0.5f32 * (l_re[k] + r_re[k]);
                let m_im = 0.5f32 * (l_im[k] + r_im[k]);
                let s_re = 0.5f32 * (l_re[k] - r_re[k]);
                let s_im = 0.5f32 * (l_im[k] - r_im[k]);

                let mid_p = m_re * m_re + m_im * m_im;
                let side_p = s_re * s_re + s_im * s_im;
                // Center dominance ratio in [0..1]
                let center_ratio = (mid_p / (mid_p + side_p + 1e-12f32)).clamp(0.0, 1.0);
                // Smooth soft mask: strongly suppresses center-locked vocal bins
                let mask = ((center_ratio - 0.35f32) / 0.50f32).clamp(0.0, 1.0);
                let mid_gain = 1.0f32 - 0.88f32 * band_weight * mask * mask;

                let new_m_re = m_re * mid_gain;
                let new_m_im = m_im * mid_gain;
                let new_l_re = new_m_re + s_re;
                let new_l_im = new_m_im + s_im;
                let new_r_re = new_m_re - s_re;
                let new_r_im = new_m_im - s_im;

                l_re[k] = new_l_re;
                l_im[k] = new_l_im;
                r_re[k] = new_r_re;
                r_im[k] = new_r_im;

                if k > 0 && k < nyq {
                    let mirror = AI_FFT_SIZE - k;
                    l_re[mirror] = new_l_re;
                    l_im[mirror] = -new_l_im;
                    r_re[mirror] = new_r_re;
                    r_im[mirror] = -new_r_im;
                }
            }
        }

        fft_1024_inplace(&mut l_re, &mut l_im, true);
        fft_1024_inplace(&mut r_re, &mut r_im, true);

        for i in 0..AI_FFT_SIZE {
            let w = tbl.hann[i] * OLA_NORM;
            self.ola_l[i] += l_re[i] * w;
            self.ola_r[i] += r_re[i] * w;
        }

        // Push ready hop into output FIFO
        let write_start = (self.out_read + self.out_avail) & (AI_FFT_SIZE - 1);
        for i in 0..STFT_HOP {
            let idx = (write_start + i) & (AI_FFT_SIZE - 1);
            self.out_fifo_l[idx] = self.ola_l[i].clamp(-1.5, 1.5);
            self.out_fifo_r[idx] = self.ola_r[i].clamp(-1.5, 1.5);
        }
        self.out_avail = (self.out_avail + STFT_HOP).min(AI_FFT_SIZE);

        self.ola_l.copy_within(STFT_HOP..AI_FFT_SIZE, 0);
        self.ola_r.copy_within(STFT_HOP..AI_FFT_SIZE, 0);
        self.ola_l[AI_FFT_SIZE - STFT_HOP..].fill(0.0);
        self.ola_r[AI_FFT_SIZE - STFT_HOP..].fill(0.0);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn karaoke_attenuates_center_vocal_while_preserving_bass_and_stereo_side() {
        let mut kr = KaraokeVocalReducer::new();
        kr.reset(48_000);
        let frames = 8192usize;
        let mut buf = vec![0.0f32; frames * 2];
        for i in 0..frames {
            let t = (i as f32) / 48_000.0;
            let bass = 0.40 * (2.0 * std::f32::consts::PI * 90.0 * t).sin();
            let vocal = 0.45 * (2.0 * std::f32::consts::PI * 1_000.0 * t).sin();
            let side_guitar = 0.30 * (2.0 * std::f32::consts::PI * 1_600.0 * t).sin();
            buf[i * 2] = bass + vocal + side_guitar;
            buf[i * 2 + 1] = bass + vocal - side_guitar;
        }
        kr.process_block(&mut buf, frames, 2);

        // Measure 90 Hz bass (mid), 1000 Hz vocal (mid), and 1600 Hz side in settled tail
        let start = 3072usize;
        let n = (frames - start) as f32;
        let mut bass_re = 0.0f32;
        let mut bass_im = 0.0f32;
        let mut voc_re = 0.0f32;
        let mut voc_im = 0.0f32;
        let mut side_re = 0.0f32;
        let mut side_im = 0.0f32;
        for i in start..frames {
            let t = (i as f32) / 48_000.0;
            let m = 0.5 * (buf[i * 2] + buf[i * 2 + 1]);
            let s = 0.5 * (buf[i * 2] - buf[i * 2 + 1]);
            let ab = 2.0 * std::f32::consts::PI * 90.0 * t;
            let av = 2.0 * std::f32::consts::PI * 1_000.0 * t;
            let as_ = 2.0 * std::f32::consts::PI * 1_600.0 * t;
            bass_re += m * ab.cos();
            bass_im += m * ab.sin();
            voc_re += m * av.cos();
            voc_im += m * av.sin();
            side_re += s * as_.cos();
            side_im += s * as_.sin();
        }
        let bass_amp = 2.0 * bass_re.hypot(bass_im) / n;
        let voc_amp = 2.0 * voc_re.hypot(voc_im) / n;
        let side_amp = 2.0 * side_re.hypot(side_im) / n;
        assert!(bass_amp > 0.30, "bass must stay intact: {bass_amp}");
        assert!(side_amp > 0.22, "stereo side instrument must stay intact: {side_amp}");
        assert!(voc_amp < 0.14, "center vocal must be strongly attenuated: {voc_amp}");
    }
}
