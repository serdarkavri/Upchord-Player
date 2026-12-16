use crate::{fft_1024_magnitudes, AI_FFT_BINS, AI_FFT_HOP, AI_FFT_SIZE};

/// Number of logarithmic frequency bands exported to the UI (45 Hz .. 16 kHz).
pub const SPECTRUM_BANDS: usize = 16;
/// Output layout: `[0..16] = 16 log bands`, `[16] = bass beat energy`, `[17] = RMS`.
pub const SPECTRUM_OUT_LEN: usize = 18;

const BAND_EDGES_HZ: [f32; SPECTRUM_BANDS + 1] = [
    45.0, 70.0, 105.0, 155.0, 230.0, 340.0, 500.0, 740.0,
    1_100.0, 1_650.0, 2_450.0, 3_600.0, 5_300.0, 7_800.0, 11_200.0, 14_000.0, 16_500.0,
];

/// Lock-free single-threaded live 1024-pt FFT spectrum & beat energy analyzer.
///
/// Feeds real audio into Dynamic Island equalizer bars and AGSL mesh beat pulse
/// with fast attack / smooth decay ballistics and zero heap allocation per block.
pub struct LiveSpectrumAnalyzer {
    sample_rate: f32,
    ring: [f32; AI_FFT_SIZE],
    ring_pos: usize,
    filled: usize,
    hop_accum: usize,
    smoothed: [f32; SPECTRUM_BANDS],
    bass_avg: f32,
    bass_pulse: f32,
    rms_smooth: f32,
}

impl LiveSpectrumAnalyzer {
    pub fn new() -> Self {
        Self {
            sample_rate: 48_000.0,
            ring: [0.0; AI_FFT_SIZE],
            ring_pos: 0,
            filled: 0,
            hop_accum: 0,
            smoothed: [0.0; SPECTRUM_BANDS],
            bass_avg: 0.0,
            bass_pulse: 0.0,
            rms_smooth: 0.0,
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

    pub fn feed_block(
        &mut self,
        samples: &[f32],
        frame_count: usize,
        channels: usize,
        out: &mut [f32],
    ) -> bool {
        if frame_count == 0 || channels == 0 || out.len() < SPECTRUM_OUT_LEN {
            return false;
        }
        let mut updated = false;
        let inv_ch = 1.0f32 / (channels as f32);
        for frame in 0..frame_count {
            let base = frame * channels;
            let mut mono = 0.0f32;
            for c in 0..channels {
                mono += samples[base + c];
            }
            mono *= inv_ch;
            self.ring[self.ring_pos] = mono;
            self.ring_pos = (self.ring_pos + 1) & (AI_FFT_SIZE - 1);
            if self.filled < AI_FFT_SIZE {
                self.filled += 1;
            }
            self.hop_accum += 1;
            if self.filled >= AI_FFT_SIZE && self.hop_accum >= AI_FFT_HOP {
                self.hop_accum = 0;
                self.compute_hop();
                updated = true;
            }
        }
        out[..SPECTRUM_BANDS].copy_from_slice(&self.smoothed);
        out[16] = self.bass_pulse;
        out[17] = self.rms_smooth;
        updated
    }

    fn compute_hop(&mut self) {
        let sr = self.sample_rate.max(8_000.0);
        let mut sq = 0.0f32;
        for &s in &self.ring {
            sq += s * s;
        }
        let rms = (sq / (AI_FFT_SIZE as f32)).sqrt().clamp(0.0, 1.0);
        let rms_alpha = if rms > self.rms_smooth { 0.45f32 } else { 0.16f32 };
        self.rms_smooth += rms_alpha * (rms - self.rms_smooth);

        let mut mag = [0.0f32; AI_FFT_BINS];
        fft_1024_magnitudes(&self.ring, self.ring_pos, &mut mag);

        let bin_hz = sr / (AI_FFT_SIZE as f32);
        for band in 0..SPECTRUM_BANDS {
            let lo = ((BAND_EDGES_HZ[band] / bin_hz).floor() as usize).clamp(1, AI_FFT_BINS - 1);
            let hi = ((BAND_EDGES_HZ[band + 1] / bin_hz).ceil() as usize).clamp(lo, AI_FFT_BINS - 1);
            let mut peak = 0.0f32;
            let mut sum = 0.0f32;
            let count = (hi - lo + 1) as f32;
            for k in lo..=hi {
                let m = mag[k];
                if m > peak {
                    peak = m;
                }
                sum += m;
            }
            let avg = sum / count;
            // Blend peak & mean with mild HF tilt so treble bars read naturally on music
            let tilt = 1.0f32 + (band as f32) * 0.14f32;
            let raw = (0.65f32 * peak + 0.35f32 * avg) * tilt;
            let db = 20.0f32 * (raw + 1e-6f32).log10();
            // Map -58 dB .. -8 dB -> 0.0 .. 1.0
            let norm = ((db + 58.0f32) / 50.0f32).clamp(0.0, 1.0);
            let prev = self.smoothed[band];
            let alpha = if norm > prev { 0.58f32 } else { 0.20f32 };
            self.smoothed[band] = prev + alpha * (norm - prev);
        }

        // Bass beat transient energy from lowest 3 bands (45..155 Hz)
        let bass_now = (self.smoothed[0] + self.smoothed[1] + self.smoothed[2]) / 3.0f32;
        self.bass_avg += 0.06f32 * (bass_now - self.bass_avg);
        let onset = ((bass_now - self.bass_avg * 0.85f32) * 2.2f32).clamp(0.0, 1.0);
        let pulse_target = (0.55f32 * bass_now + 0.45f32 * onset).clamp(0.0, 1.0);
        let pulse_alpha = if pulse_target > self.bass_pulse { 0.50f32 } else { 0.14f32 };
        self.bass_pulse += pulse_alpha * (pulse_target - self.bass_pulse);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn spectrum_responds_to_bass_and_treble_tones() {
        let mut st = LiveSpectrumAnalyzer::new();
        st.reset(48_000);
        let frames = 2048usize;
        let mut buf = vec![0.0f32; frames * 2];
        for i in 0..frames {
            let t = (i as f32) / 48_000.0;
            let v = 0.5 * (2.0 * std::f32::consts::PI * 90.0 * t).sin()
                + 0.3 * (2.0 * std::f32::consts::PI * 4_500.0 * t).sin();
            buf[i * 2] = v;
            buf[i * 2 + 1] = v;
        }
        let mut out = [0.0f32; SPECTRUM_OUT_LEN];
        assert!(st.feed_block(&buf, frames, 2, &mut out));
        assert!(out[1] > 0.45, "90 Hz bass band should energize: {}", out[1]);
        assert!(out[11] > 0.35, "4.5 kHz treble band should energize: {}", out[11]);
        assert!(out[16] > 0.25, "bass beat pulse should rise: {}", out[16]);
        assert!(out[17] > 0.15, "RMS should be active: {}", out[17]);
    }
}
