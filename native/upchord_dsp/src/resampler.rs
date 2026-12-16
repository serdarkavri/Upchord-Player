use std::f64::consts::PI;

const ZERO_CROSSINGS: usize = 64;
const CUTOFF: f64 = 0.96;
const KAISER_BETA: f64 = 10.06;

fn gcd(mut a: usize, mut b: usize) -> usize {
    while b != 0 {
        let next = a % b;
        a = b;
        b = next;
    }
    a.max(1)
}

fn sinc(x: f64) -> f64 {
    if x == 0.0 {
        1.0
    } else {
        (PI * x).sin() / (PI * x)
    }
}

fn bessel_i0(x: f64) -> f64 {
    let mut sum = 1.0f64;
    let mut term = 1.0f64;
    let mut k = 1usize;
    while term > sum * 1e-12 {
        let ratio = x / (2.0 * k as f64);
        term *= ratio * ratio;
        sum += term;
        k += 1;
    }
    sum
}

/// Rational-ratio 128+-tap Kaiser-windowed sinc polyphase resampler matching
/// `StreamingResampler.kt`, compiled with `-O3` + LTO for NEON SIMD throughput.
///
/// Stores history in planar per-channel rings so each FIR inner dot-product
/// reads contiguous `f32` slices (ideal for ARM64 NEON vectorization).
pub struct RustPolyphaseResampler {
    channels: usize,
    up_factor: usize,
    down_factor: usize,
    half_taps: usize,
    taps: usize,
    table: Vec<f32>,
    /// Planar history: `channels` vectors of contiguous samples.
    history: Vec<Vec<f32>>,
    filled: usize,
    start: usize,
    phase: usize,
}

impl RustPolyphaseResampler {
    pub fn new(input_rate: usize, output_rate: usize, channels: usize, max_input_frames: usize) -> Self {
        let ch = channels.clamp(1, 8);
        let in_r = input_rate.max(8_000);
        let out_r = output_rate.max(8_000);
        let div = gcd(in_r, out_r);
        let up_factor = out_r / div;
        let down_factor = in_r / div;

        let ratio = (down_factor as f64 / up_factor as f64).max(1.0);
        let half_taps = ((ZERO_CROSSINGS as f64) * ratio).ceil() as usize;
        let taps = half_taps * 2;

        let table = Self::build_table(up_factor, down_factor, half_taps, taps);
        let cap = taps + max_input_frames.max(256) + 16;
        let history = vec![vec![0.0f32; cap]; ch];

        Self {
            channels: ch,
            up_factor,
            down_factor,
            half_taps,
            taps,
            table,
            history,
            filled: half_taps.saturating_sub(1),
            start: 0,
            phase: 0,
        }
    }

    fn build_table(up_factor: usize, down_factor: usize, half_taps: usize, taps: usize) -> Vec<f32> {
        let mut table = vec![0.0f32; up_factor * taps];
        let cutoff = 0.5 * CUTOFF * (up_factor as f64 / down_factor as f64).min(1.0);
        let window_div = bessel_i0(KAISER_BETA);
        let mut row_buf = vec![0.0f64; taps];

        for row in 0..up_factor {
            let phase_offset = (row as f64) / (up_factor as f64);
            let mut sum = 0.0f64;
            for tap in 0..taps {
                let distance = phase_offset - ((tap as isize - (half_taps as isize - 1)) as f64);
                let position = distance / (half_taps as f64);
                let arg = (1.0 - position * position).max(0.0).sqrt();
                let window = bessel_i0(KAISER_BETA * arg) / window_div;
                let value = sinc(2.0 * cutoff * distance) * window;
                row_buf[tap] = value;
                sum += value;
            }
            let inv_sum = if sum.abs() > 1e-12 { 1.0 / sum } else { 1.0 };
            let base = row * taps;
            for tap in 0..taps {
                table[base + tap] = (row_buf[tap] * inv_sum) as f32;
            }
        }
        table
    }

    pub fn reset(&mut self) {
        for ch in &mut self.history {
            ch.fill(0.0);
        }
        self.filled = self.half_taps.saturating_sub(1);
        self.start = 0;
        self.phase = 0;
    }

    #[inline]
    fn ready(&self) -> bool {
        self.start + self.taps <= self.filled
    }

    fn ensure_room(&mut self, incoming: usize) {
        let cap = self.history[0].len();
        if self.filled + incoming <= cap {
            return;
        }
        let remain = self.filled.saturating_sub(self.start);
        if remain + incoming > cap {
            let new_cap = (remain + incoming + self.taps + 64).max(cap * 2);
            for ch in &mut self.history {
                ch.copy_within(self.start..self.filled, 0);
                ch.resize(new_cap, 0.0);
            }
        } else {
            for ch in &mut self.history {
                ch.copy_within(self.start..self.filled, 0);
            }
        }
        self.filled = remain;
        self.start = 0;
    }

    #[inline]
    fn pull_frame(&mut self, out: &mut [f32], out_offset: usize) {
        let row_start = self.phase * self.taps;
        let coeffs = &self.table[row_start..row_start + self.taps];
        let s = self.start;
        let e = s + self.taps;

        for c in 0..self.channels {
            let hist = &self.history[c][s..e];
            // Contiguous slice dot-product: LLVM auto-vectorizes cleanly to NEON vfmaq_f32
            let mut sum = 0.0f32;
            for tap in 0..self.taps {
                sum += coeffs[tap] * hist[tap];
            }
            out[out_offset + c] = sum;
        }

        self.phase += self.down_factor;
        self.start += self.phase / self.up_factor;
        self.phase %= self.up_factor;
    }

    pub fn process(
        &mut self,
        input: &[f32],
        in_frames: usize,
        out: &mut [f32],
        out_capacity_frames: usize,
    ) -> usize {
        if out_capacity_frames == 0 || out.len() < out_capacity_frames * self.channels {
            return 0;
        }
        let mut out_frames = 0usize;
        while self.ready() && out_frames < out_capacity_frames {
            self.pull_frame(out, out_frames * self.channels);
            out_frames += 1;
        }
        if in_frames > 0 && input.len() >= in_frames * self.channels {
            self.ensure_room(in_frames);
            for frame in 0..in_frames {
                let base = frame * self.channels;
                for c in 0..self.channels {
                    self.history[c][self.filled] = input[base + c];
                }
                self.filled += 1;
                while self.ready() && out_frames < out_capacity_frames {
                    self.pull_frame(out, out_frames * self.channels);
                    out_frames += 1;
                }
            }
        }
        out_frames
    }

    pub fn flush(&mut self, out: &mut [f32], out_capacity_frames: usize) -> usize {
        if out_capacity_frames == 0 || out.len() < out_capacity_frames * self.channels {
            return 0;
        }
        let pad = self.half_taps + 1;
        self.ensure_room(pad);
        let mut out_frames = 0usize;
        for _ in 0..pad {
            for c in 0..self.channels {
                self.history[c][self.filled] = 0.0;
            }
            self.filled += 1;
            while self.ready() && out_frames < out_capacity_frames {
                self.pull_frame(out, out_frames * self.channels);
                out_frames += 1;
            }
        }
        while self.ready() && out_frames < out_capacity_frames {
            self.pull_frame(out, out_frames * self.channels);
            out_frames += 1;
        }
        out_frames
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn resampler_44100_to_48000_preserves_dc_and_frame_ratio() {
        let mut r = RustPolyphaseResampler::new(44_100, 48_000, 2, 1024);
        let in_frames = 4410usize;
        let input = vec![0.5f32; in_frames * 2];
        let mut out = vec![0.0f32; 6000 * 2];
        let mut total = r.process(&input, in_frames, &mut out, 6000);
        let mut tail = vec![0.0f32; 1024 * 2];
        total += r.flush(&mut tail, 1024);
        assert!((total as isize - 4800).abs() <= 4, "unexpected resampled frame count: {total}");
        // Interior samples must stay at unity DC = 0.5
        let mid = out[2000 * 2];
        assert!((mid - 0.5).abs() < 1e-3, "DC drift in resampler: {mid}");
    }
}
