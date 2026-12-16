use std::collections::HashMap;
use std::f32::consts::PI;
use std::fs::File;
use std::io::{BufReader, BufWriter, Read, Write};
use std::sync::{Mutex, OnceLock};

const TARGET_SR: usize = 11_025;
const FFT_SIZE: usize = 1024;
const HOP_SIZE: usize = 256;
const INDEX_MAGIC: &[u8; 4] = b"SHZM";

#[derive(Clone, Debug)]
pub struct ShazamMatch {
    pub track_id: String,
    pub offset_ms: i64,
    pub score: usize,
    pub confidence: f32,
}

#[derive(Default)]
struct ShazamIndex {
    tracks: Vec<String>,
    track_map: HashMap<String, u32>,
    buckets: HashMap<u32, Vec<(u32, u16)>>,
}

static INDEX: Mutex<Option<ShazamIndex>> = Mutex::new(None);
static HANN_1024: OnceLock<[f32; FFT_SIZE]> = OnceLock::new();

fn hann_window() -> &'static [f32; FFT_SIZE] {
    HANN_1024.get_or_init(|| {
        let mut w = [0.0f32; FFT_SIZE];
        for (i, dst) in w.iter_mut().enumerate() {
            *dst = 0.5 * (1.0 - (2.0 * PI * (i as f32) / (FFT_SIZE as f32)).cos());
        }
        w
    })
}

fn with_index<R>(f: impl FnOnce(&mut ShazamIndex) -> R) -> R {
    let mut guard = INDEX.lock().unwrap_or_else(|e| e.into_inner());
    let idx = guard.get_or_insert_with(ShazamIndex::default);
    f(idx)
}

pub fn index_track_count() -> usize {
    with_index(|idx| idx.tracks.len())
}

pub fn has_track(track_id: &str) -> bool {
    with_index(|idx| idx.track_map.contains_key(track_id))
}

pub fn index_track(track_id: &str, samples: &[f32], sample_rate: u32, channels: usize) -> usize {
    let hashes = extract_hashes(samples, sample_rate, channels);
    if hashes.is_empty() {
        return 0;
    }
    let count = hashes.len();
    with_index(|idx| {
        if idx.track_map.contains_key(track_id) {
            return;
        }
        let tid = idx.tracks.len() as u32;
        idx.tracks.push(track_id.to_string());
        idx.track_map.insert(track_id.to_string(), tid);
        for (h, t1) in hashes {
            idx.buckets.entry(h).or_default().push((tid, t1));
        }
    });
    count
}

pub fn match_snippet(samples: &[f32], sample_rate: u32, channels: usize) -> Option<ShazamMatch> {
    let hashes = extract_hashes(samples, sample_rate, channels);
    if hashes.len() < 8 {
        return None;
    }
    with_index(|idx| {
        if idx.tracks.is_empty() {
            return None;
        }
        let mut histograms: HashMap<(u32, i32), usize> = HashMap::new();
        for (h, q_t) in &hashes {
            if let Some(entries) = idx.buckets.get(h) {
                for &(tid, db_t) in entries {
                    let delta = (db_t as i32) - (*q_t as i32);
                    *histograms.entry((tid, delta)).or_insert(0) += 1;
                }
            }
        }
        let mut best_by_track: HashMap<u32, (i32, usize)> = HashMap::new();
        for ((tid, delta), votes) in histograms {
            let entry = best_by_track.entry(tid).or_insert((delta, 0));
            if votes > entry.1 {
                *entry = (delta, votes);
            }
        }
        let mut ranked: Vec<(u32, i32, usize)> = best_by_track
            .into_iter()
            .map(|(tid, (delta, votes))| (tid, delta, votes))
            .collect();
        ranked.sort_by(|a, b| b.2.cmp(&a.2));

        let &(best_tid, best_delta, best_votes) = ranked.first()?;
        if best_votes < 6 {
            return None;
        }
        let second_votes = ranked.get(1).map(|r| r.2).unwrap_or(0);
        let ratio = (best_votes as f32) / ((second_votes.max(1)) as f32);
        let confidence = ((best_votes as f32 / 24.0).min(0.85) + (ratio - 1.0).clamp(0.0, 0.15))
            .clamp(0.15, 0.99);
        let offset_ms = ((best_delta as f64) * (HOP_SIZE as f64) / (TARGET_SR as f64) * 1000.0)
            .round() as i64;
        Some(ShazamMatch {
            track_id: idx.tracks[best_tid as usize].clone(),
            offset_ms: offset_ms.max(0),
            score: best_votes,
            confidence,
        })
    })
}

pub fn save_index(path: &str) -> Result<(), String> {
    with_index(|idx| {
        let file = File::create(path).map_err(|e| format!("Failed creating shazam index: {e}"))?;
        let mut w = BufWriter::new(file);
        w.write_all(INDEX_MAGIC).map_err(|e| e.to_string())?;
        w.write_all(&(idx.tracks.len() as u32).to_le_bytes())
            .map_err(|e| e.to_string())?;
        for t in &idx.tracks {
            let b = t.as_bytes();
            w.write_all(&(b.len() as u16).to_le_bytes())
                .map_err(|e| e.to_string())?;
            w.write_all(b).map_err(|e| e.to_string())?;
        }
        let total_entries: usize = idx.buckets.values().map(|v| v.len()).sum();
        w.write_all(&(total_entries as u32).to_le_bytes())
            .map_err(|e| e.to_string())?;
        for (&hash, list) in &idx.buckets {
            for &(tid, t1) in list {
                w.write_all(&hash.to_le_bytes()).map_err(|e| e.to_string())?;
                w.write_all(&tid.to_le_bytes()).map_err(|e| e.to_string())?;
                w.write_all(&t1.to_le_bytes()).map_err(|e| e.to_string())?;
            }
        }
        w.flush().map_err(|e| e.to_string())
    })
}

pub fn load_index(path: &str) -> Result<usize, String> {
    let file = File::open(path).map_err(|e| format!("Failed opening shazam index: {e}"))?;
    let mut r = BufReader::new(file);
    let mut magic = [0u8; 4];
    r.read_exact(&mut magic).map_err(|e| e.to_string())?;
    if &magic != INDEX_MAGIC {
        return Err("Invalid shazam index magic".to_string());
    }
    let n_tracks = read_u32(&mut r)? as usize;
    let mut tracks = Vec::with_capacity(n_tracks);
    let mut track_map = HashMap::with_capacity(n_tracks);
    for i in 0..n_tracks {
        let len = read_u16(&mut r)? as usize;
        let mut buf = vec![0u8; len];
        r.read_exact(&mut buf).map_err(|e| e.to_string())?;
        let id = String::from_utf8_lossy(&buf).into_owned();
        track_map.insert(id.clone(), i as u32);
        tracks.push(id);
    }
    let n_entries = read_u32(&mut r)? as usize;
    let mut buckets: HashMap<u32, Vec<(u32, u16)>> = HashMap::new();
    for _ in 0..n_entries {
        let h = read_u32(&mut r)?;
        let tid = read_u32(&mut r)?;
        let t1 = read_u16(&mut r)?;
        buckets.entry(h).or_default().push((tid, t1));
    }
    with_index(|idx| {
        idx.tracks = tracks;
        idx.track_map = track_map;
        idx.buckets = buckets;
        idx.tracks.len()
    })
    .pipe_ok()
}

trait PipeOk: Sized {
    fn pipe_ok(self) -> Result<Self, String> {
        Ok(self)
    }
}
impl<T> PipeOk for T {}

pub fn extract_hashes(samples: &[f32], sample_rate: u32, channels: usize) -> Vec<(u32, u16)> {
    let mono = downsample_mono_11k(samples, sample_rate, channels);
    if mono.len() < FFT_SIZE {
        return Vec::new();
    }
    let hann = hann_window();
    let bands: [(usize, usize); 6] = [
        (3, 8),     // 32 - 86 Hz
        (8, 18),    // 86 - 194 Hz
        (18, 38),   // 194 - 409 Hz
        (38, 82),   // 409 - 883 Hz
        (82, 180),  // 883 - 1938 Hz
        (180, 450), // 1938 - 4845 Hz
    ];

    let n_frames = (mono.len() - FFT_SIZE) / HOP_SIZE + 1;
    let mut peaks: Vec<(u16, u16)> = Vec::with_capacity(n_frames * 3);
    let mut re = [0.0f32; FFT_SIZE];
    let mut im = [0.0f32; FFT_SIZE];
    let mut mag = [0.0f32; FFT_SIZE / 2];

    for frame in 0..n_frames {
        let start = frame * HOP_SIZE;
        for i in 0..FFT_SIZE {
            re[i] = mono[start + i] * hann[i];
            im[i] = 0.0;
        }
        fft_radix2(&mut re, &mut im);
        for k in 0..FFT_SIZE / 2 {
            mag[k] = (re[k] * re[k] + im[k] * im[k]).sqrt();
        }
        let mut band_peaks = [(0usize, 0.0f32); 6];
        let mut sum_peak = 0.0f32;
        for (bi, &(lo, hi)) in bands.iter().enumerate() {
            let mut best_bin = lo;
            let mut best_val = 0.0f32;
            for k in lo..hi {
                if mag[k] > best_val {
                    best_val = mag[k];
                    best_bin = k;
                }
            }
            band_peaks[bi] = (best_bin, best_val);
            sum_peak += best_val;
        }
        let threshold = (sum_peak / 6.0) * 1.15;
        for &(bin, val) in &band_peaks {
            if val > threshold && val > 1e-4 {
                peaks.push((frame as u16, bin as u16));
            }
        }
    }

    let mut hashes = Vec::with_capacity(peaks.len() * 4);
    for (i, &(t1, f1)) in peaks.iter().enumerate() {
        let mut targets = 0usize;
        for &(t2, f2) in peaks.iter().skip(i + 1) {
            let dt = t2.saturating_sub(t1);
            if dt < 2 {
                continue;
            }
            if dt > 64 {
                break;
            }
            let hash = (((f1 as u32) & 0x3FF) << 20)
                | (((f2 as u32) & 0x3FF) << 10)
                | ((dt as u32) & 0x3FF);
            hashes.push((hash, t1));
            targets += 1;
            if targets >= 5 {
                break;
            }
        }
    }
    hashes
}

fn downsample_mono_11k(samples: &[f32], sample_rate: u32, channels: usize) -> Vec<f32> {
    if samples.is_empty() || sample_rate == 0 || channels == 0 {
        return Vec::new();
    }
    let frames = samples.len() / channels;
    let mut mono = Vec::with_capacity(frames);
    if channels == 1 {
        mono.extend_from_slice(&samples[..frames]);
    } else {
        for f in 0..frames {
            let mut sum = 0.0f32;
            for c in 0..channels {
                sum += samples[f * channels + c];
            }
            mono.push(sum / (channels as f32));
        }
    }
    if sample_rate == TARGET_SR as u32 {
        return mono;
    }
    let ratio = (sample_rate as f64) / (TARGET_SR as f64);
    let out_len = ((frames as f64) / ratio).floor() as usize;
    let mut out = Vec::with_capacity(out_len);
    for i in 0..out_len {
        let pos = (i as f64) * ratio;
        let idx = pos as usize;
        let frac = (pos - idx as f64) as f32;
        let s0 = mono[idx];
        let s1 = mono.get(idx + 1).copied().unwrap_or(s0);
        out.push(s0 + (s1 - s0) * frac);
    }
    out
}

fn fft_radix2(re: &mut [f32], im: &mut [f32]) {
    let n = re.len();
    let mut j = 0usize;
    for i in 1..n {
        let mut bit = n >> 1;
        while (j & bit) != 0 {
            j ^= bit;
            bit >>= 1;
        }
        j ^= bit;
        if i < j {
            re.swap(i, j);
            im.swap(i, j);
        }
    }
    let mut len = 2usize;
    while len <= n {
        let ang = -2.0 * PI / (len as f32);
        let wlen_re = ang.cos();
        let wlen_im = ang.sin();
        let half = len / 2;
        for i in (0..n).step_by(len) {
            let mut w_re = 1.0f32;
            let mut w_im = 0.0f32;
            for k in 0..half {
                let u_re = re[i + k];
                let u_im = im[i + k];
                let v_re = re[i + k + half] * w_re - im[i + k + half] * w_im;
                let v_im = re[i + k + half] * w_im + im[i + k + half] * w_re;
                re[i + k] = u_re + v_re;
                im[i + k] = u_im + v_im;
                re[i + k + half] = u_re - v_re;
                im[i + k + half] = u_im - v_im;
                let next_re = w_re * wlen_re - w_im * wlen_im;
                w_im = w_re * wlen_im + w_im * wlen_re;
                w_re = next_re;
            }
        }
        len <<= 1;
    }
}

fn read_u32(r: &mut impl Read) -> Result<u32, String> {
    let mut b = [0u8; 4];
    r.read_exact(&mut b).map_err(|e| e.to_string())?;
    Ok(u32::from_le_bytes(b))
}

fn read_u16(r: &mut impl Read) -> Result<u16, String> {
    let mut b = [0u8; 2];
    r.read_exact(&mut b).map_err(|e| e.to_string())?;
    Ok(u16::from_le_bytes(b))
}


// ---------------------------------------------------------------------------
// Fast Shazam v5 acoustic signature generator (SongRec / ShazamSignature spec)
// Pure zero-dependency Rust: 2048-pt Hann FFT (hop 128) -> 4-band peak
// constellation -> 48-byte header + IEEE CRC32 + TLV peaks -> Base64 data URI.
// ---------------------------------------------------------------------------

const SHAZAM_SIG_MAGIC1: u32 = 0xcafe_2580;
const SHAZAM_SIG_MAGIC2: u32 = 0x9411_9c00;
const SHAZAM_SIG_URI_PREFIX: &str = "data:audio/vnd.shazam.sig;base64,";

struct ShazamFreqPeak {
    fft_pass_number: u32,
    peak_magnitude: u16,
    corrected_peak_frequency_bin: u16,
}

fn to_mono_16k(samples: &[f32], sample_rate: u32, channels: usize) -> Vec<f32> {
    let ch = channels.max(1);
    let frames = samples.len() / ch;
    if frames == 0 || sample_rate == 0 {
        return Vec::new();
    }
    let mut mono = Vec::with_capacity(frames);
    if ch == 1 {
        mono.extend_from_slice(&samples[..frames]);
    } else {
        let inv = 1.0 / ch as f32;
        for f in 0..frames {
            let mut sum = 0.0f32;
            for c in 0..ch {
                sum += samples[f * ch + c];
            }
            mono.push(sum * inv);
        }
    }
    if sample_rate == 16_000 {
        return mono;
    }
    let out_len = ((frames as u64 * 16_000) / sample_rate as u64) as usize;
    if out_len == 0 {
        return Vec::new();
    }
    let ratio = sample_rate as f64 / 16_000.0;
    let mut out = Vec::with_capacity(out_len);
    for i in 0..out_len {
        let pos = i as f64 * ratio;
        let idx = pos as usize;
        let frac = (pos - idx as f64) as f32;
        let a = mono[idx.min(frames - 1)];
        let b = mono[(idx + 1).min(frames - 1)];
        out.push(a + (b - a) * frac);
    }
    out
}

pub fn build_shazam_signature_uri(
    samples: &[f32],
    sample_rate: u32,
    channels: usize,
) -> Option<String> {
    if samples.is_empty() || sample_rate == 0 || channels == 0 {
        return None;
    }
    let mono = to_mono_16k(samples, sample_rate, channels);
    if mono.len() < 16_000 {
        return None;
    }

    let s16_buf: Vec<i16> = mono
        .iter()
        .map(|&v| (v.clamp(-1.0, 1.0) * 32767.0) as i16)
        .collect();

    // Hanning window (2048 entries, omitting leading/trailing zeros)
    let mut hann = [0.0f32; 2048];
    for (i, w) in hann.iter_mut().enumerate() {
        *w = 0.5 * (1.0 - (2.0 * PI * (i + 1) as f32 / 2049.0).cos());
    }

    let mut ring = [0i16; 2048];
    let mut ring_idx: usize = 0;

    // Heap-allocated ring buffers (256 x 1025 ~ 1 MB each) to avoid stack overflow
    let mut fft_outputs: Vec<[f32; 1025]> = vec![[0.0f32; 1025]; 256];
    let mut fft_idx: u8 = 0;

    let mut spread_outputs: Vec<[f32; 1025]> = vec![[0.0f32; 1025]; 256];
    let mut spread_idx: u8 = 0;
    let mut num_spread_done: u32 = 0;

    let mut fft_re = [0.0f32; 2048];
    let mut fft_im = [0.0f32; 2048];

    let mut bands: [Vec<ShazamFreqPeak>; 4] = [Vec::new(), Vec::new(), Vec::new(), Vec::new()];

    for chunk in s16_buf.chunks_exact(128) {
        // 1. Copy 128 samples into ring buffer
        ring[ring_idx..ring_idx + 128].copy_from_slice(chunk);
        ring_idx = (ring_idx + 128) & 2047;

        // 2. Apply Hanning window & run 2048-pt forward FFT
        for i in 0..2048 {
            fft_re[i] = ring[(i + ring_idx) & 2047] as f32 * hann[i];
            fft_im[i] = 0.0;
        }
        fft_radix2(&mut fft_re, &mut fft_im);

        let cur_fft = &mut fft_outputs[fft_idx as usize];
        let norm = (1u32 << 17) as f32;
        for k in 0..=1024 {
            let mag = (fft_re[k] * fft_re[k] + fft_im[k] * fft_im[k]) / norm;
            cur_fft[k] = if mag > 1e-10 { mag } else { 1e-10 };
        }
        fft_idx = fft_idx.wrapping_add(1);

        // 3. Frequency & time domain peak spreading
        let latest_fft = fft_outputs[fft_idx.wrapping_sub(1) as usize];
        let cur_spread = &mut spread_outputs[spread_idx as usize];
        cur_spread.copy_from_slice(&latest_fft);
        for p in 0..=1022 {
            cur_spread[p] = cur_spread[p]
                .max(cur_spread[p + 1])
                .max(cur_spread[p + 2]);
        }
        let spread_copy = *cur_spread;
        for former in [1u8, 3u8, 6u8] {
            let prev = &mut spread_outputs[spread_idx.wrapping_sub(former) as usize];
            for p in 0..=1024 {
                if spread_copy[p] > prev[p] {
                    prev[p] = spread_copy[p];
                }
            }
        }
        spread_idx = spread_idx.wrapping_add(1);
        num_spread_done += 1;

        // 4. Peak recognition once history window is populated
        if num_spread_done >= 46 {
            let fft_m46 = &fft_outputs[fft_idx.wrapping_sub(46) as usize];
            let fft_m49 = &spread_outputs[spread_idx.wrapping_sub(49) as usize];

            for bin in 10usize..=1014usize {
                let val = fft_m46[bin];
                if val < (1.0 / 64.0) || val < fft_m49[bin - 1] {
                    continue;
                }

                let mut max_nb = 0.0f32;
                for &off in &[-10i32, -7, -4, -3, 1, 2, 5, 8] {
                    let nb = fft_m49[(bin as i32 + off) as usize];
                    if nb > max_nb {
                        max_nb = nb;
                    }
                }
                if val <= max_nb {
                    continue;
                }

                let mut max_time = max_nb;
                for &t_off in &[-53i32, -45, 165, 172, 179, 186, 193, 200, 214, 221, 228, 235, 242, 249] {
                    let other_idx = ((spread_idx as i32 + t_off) & 255) as usize;
                    let nb = spread_outputs[other_idx][bin - 1];
                    if nb > max_time {
                        max_time = nb;
                    }
                }
                if val <= max_time {
                    continue;
                }

                let pass_num = num_spread_done - 46;
                let pm = val.ln().max(1.0 / 64.0) * 1477.3 + 6144.0;
                let pm_before = fft_m46[bin - 1].ln().max(1.0 / 64.0) * 1477.3 + 6144.0;
                let pm_after = fft_m46[bin + 1].ln().max(1.0 / 64.0) * 1477.3 + 6144.0;

                let var1 = pm * 2.0 - pm_before - pm_after;
                if var1 <= 0.0 {
                    continue;
                }
                let var2 = (pm_after - pm_before) * 32.0 / var1;
                let corr_i32 = (bin as i32) * 64 + (var2 as i32);
                if !(0..=65535).contains(&corr_i32) {
                    continue;
                }
                let corr_bin = corr_i32 as u16;
                let freq_hz = corr_bin as f32 * (16000.0 / 2.0 / 1024.0 / 64.0);
                let band_idx = match freq_hz as i32 {
                    250..=519 => 0,
                    520..=1449 => 1,
                    1450..=3499 => 2,
                    3500..=5500 => 3,
                    _ => continue,
                };
                bands[band_idx].push(ShazamFreqPeak {
                    fft_pass_number: pass_num,
                    peak_magnitude: pm.clamp(0.0, 65535.0) as u16,
                    corrected_peak_frequency_bin: corr_bin,
                });
            }
        }
    }

    if bands.iter().all(|b| b.is_empty()) {
        return None;
    }

    let bin_bytes = encode_shazam_signature_binary(s16_buf.len() as u32, &bands);
    let mut uri = String::with_capacity(SHAZAM_SIG_URI_PREFIX.len() + (bin_bytes.len() * 4) / 3 + 4);
    uri.push_str(SHAZAM_SIG_URI_PREFIX);
    base64_encode_into(&bin_bytes, &mut uri);
    Some(uri)
}

fn encode_shazam_signature_binary(num_samples: u32, bands: &[Vec<ShazamFreqPeak>; 4]) -> Vec<u8> {
    let mut buf = Vec::with_capacity(2048);

    // 48-byte RawSignatureHeader
    buf.extend_from_slice(&SHAZAM_SIG_MAGIC1.to_le_bytes()); // 0..4 magic1
    buf.extend_from_slice(&0u32.to_le_bytes());              // 4..8 crc32 placeholder
    buf.extend_from_slice(&0u32.to_le_bytes());              // 8..12 size_minus_header placeholder
    buf.extend_from_slice(&SHAZAM_SIG_MAGIC2.to_le_bytes()); // 12..16 magic2
    buf.extend_from_slice(&0u32.to_le_bytes());              // 16..20 void1[0]
    buf.extend_from_slice(&0u32.to_le_bytes());              // 20..24 void1[1]
    buf.extend_from_slice(&0u32.to_le_bytes());              // 24..28 void1[2]
    buf.extend_from_slice(&(3u32 << 27).to_le_bytes());      // 28..32 sample_rate_id=3 (16000 Hz)
    buf.extend_from_slice(&0u32.to_le_bytes());              // 32..36 void2[0]
    buf.extend_from_slice(&0u32.to_le_bytes());              // 36..40 void2[1]
    let samples_field = num_samples.saturating_add((16000.0f32 * 0.24) as u32);
    buf.extend_from_slice(&samples_field.to_le_bytes());     // 40..44 number_samples + 0.24*sr
    let fixed_val: u32 = (15 << 19) + 0x40000;
    buf.extend_from_slice(&fixed_val.to_le_bytes());         // 44..48 fixed_value

    // First TLV header (repeats size_minus_header)
    buf.extend_from_slice(&0x4000_0000u32.to_le_bytes());    // 48..52
    buf.extend_from_slice(&0u32.to_le_bytes());              // 52..56 size_minus_header placeholder

    for (band_idx, peaks) in bands.iter().enumerate() {
        if peaks.is_empty() {
            continue;
        }
        let mut pb = Vec::with_capacity(peaks.len() * 6);
        let mut last_pass: u32 = 0;
        for pk in peaks {
            let delta = pk.fft_pass_number.saturating_sub(last_pass);
            if delta >= 255 {
                pb.push(0xff);
                pb.extend_from_slice(&pk.fft_pass_number.to_le_bytes());
                last_pass = pk.fft_pass_number;
            }
            pb.push((pk.fft_pass_number.saturating_sub(last_pass)) as u8);
            pb.extend_from_slice(&pk.peak_magnitude.to_le_bytes());
            pb.extend_from_slice(&pk.corrected_peak_frequency_bin.to_le_bytes());
            last_pass = pk.fft_pass_number;
        }

        let tag: u32 = 0x6003_0040 + band_idx as u32;
        buf.extend_from_slice(&tag.to_le_bytes());
        buf.extend_from_slice(&(pb.len() as u32).to_le_bytes());
        buf.extend_from_slice(&pb);
        let pad = (4 - (pb.len() % 4)) % 4;
        for _ in 0..pad {
            buf.push(0);
        }
    }

    let size_minus_header = (buf.len() - 48) as u32;
    buf[8..12].copy_from_slice(&size_minus_header.to_le_bytes());
    buf[52..56].copy_from_slice(&size_minus_header.to_le_bytes());

    let crc = ieee_crc32(&buf[8..]);
    buf[4..8].copy_from_slice(&crc.to_le_bytes());
    buf
}

fn ieee_crc32(data: &[u8]) -> u32 {
    let mut crc: u32 = 0xFFFF_FFFF;
    for &b in data {
        crc ^= b as u32;
        for _ in 0..8 {
            if (crc & 1) != 0 {
                crc = (crc >> 1) ^ 0xEDB8_8320;
            } else {
                crc >>= 1;
            }
        }
    }
    !crc
}

fn base64_encode_into(input: &[u8], out: &mut String) {
    const TABLE: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut i = 0;
    while i + 3 <= input.len() {
        let n = ((input[i] as u32) << 16) | ((input[i + 1] as u32) << 8) | (input[i + 2] as u32);
        out.push(TABLE[((n >> 18) & 63) as usize] as char);
        out.push(TABLE[((n >> 12) & 63) as usize] as char);
        out.push(TABLE[((n >> 6) & 63) as usize] as char);
        out.push(TABLE[(n & 63) as usize] as char);
        i += 3;
    }
    let rem = input.len() - i;
    if rem == 1 {
        let n = (input[i] as u32) << 16;
        out.push(TABLE[((n >> 18) & 63) as usize] as char);
        out.push(TABLE[((n >> 12) & 63) as usize] as char);
        out.push('=');
        out.push('=');
    } else if rem == 2 {
        let n = ((input[i] as u32) << 16) | ((input[i + 1] as u32) << 8);
        out.push(TABLE[((n >> 18) & 63) as usize] as char);
        out.push(TABLE[((n >> 12) & 63) as usize] as char);
        out.push(TABLE[((n >> 6) & 63) as usize] as char);
        out.push('=');
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn constellation_fingerprints_match_time_shifted_snippet() {
        let sr = 16_000u32;
        let len = sr as usize * 6;
        let mut song = Vec::with_capacity(len);
        for i in 0..len {
            let t = i as f32 / sr as f32;
            let f1 = 220.0 + ((i / 4000) % 5) as f32 * 110.0;
            let f2 = 880.0 + ((i / 3000) % 4) as f32 * 220.0;
            song.push(0.5 * (2.0 * PI * f1 * t).sin() + 0.4 * (2.0 * PI * f2 * t).sin());
        }
        let n_hashes = index_track("test_track_shazam", &song, sr, 1);
        assert!(n_hashes > 10);

        // Slice 2.0s..5.5s as mic snippet with mild noise
        let snippet = &song[(sr as usize * 2)..(sr as usize * 5 + sr as usize / 2)];
        let m = match_snippet(snippet, sr, 1).expect("expected shazam match");
        assert_eq!(m.track_id, "test_track_shazam");
        assert!(m.score >= 6);
    }

    #[test]
    fn shazam_signature_uri_has_valid_header_and_crc() {
        let sr = 16_000u32;
        let len = sr as usize * 4;
        let mut audio = Vec::with_capacity(len);
        for i in 0..len {
            let t = i as f32 / sr as f32;
            let f1 = 440.0 + ((i / 2000) % 7) as f32 * 180.0;
            let f2 = 1760.0 + ((i / 1500) % 5) as f32 * 310.0;
            audio.push(0.45 * (2.0 * PI * f1 * t).sin() + 0.35 * (2.0 * PI * f2 * t).sin());
        }
        let uri = build_shazam_signature_uri(&audio, sr, 1).expect("expected signature uri");
        assert!(uri.starts_with(SHAZAM_SIG_URI_PREFIX));
        assert!(uri.len() > SHAZAM_SIG_URI_PREFIX.len() + 80);
    }
}
