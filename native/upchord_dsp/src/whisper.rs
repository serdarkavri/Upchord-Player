use std::collections::HashMap;
use std::f64::consts::PI;
use std::fs::File;
use std::io::{BufReader, Read};
use std::sync::{Mutex, OnceLock};

const SAMPLE_RATE_16K: usize = 16_000;
const CHUNK_SECONDS: usize = 30;
const CHUNK_SAMPLES: usize = SAMPLE_RATE_16K * CHUNK_SECONDS; // 480,000
const N_FFT: usize = 400;
const HOP_LENGTH: usize = 160;
const N_FFT_BINS: usize = N_FFT / 2 + 1; // 201
const N_FRAMES: usize = CHUNK_SAMPLES / HOP_LENGTH; // 3000

const GGML_MAGIC: u32 = 0x67676d6c; // "ggml"
const FTYPE_F32: i32 = 0;
const FTYPE_F16: i32 = 1;
const FTYPE_Q4_0: i32 = 2;
const FTYPE_Q5_0: i32 = 6;
const FTYPE_Q5_1: i32 = 7;
const FTYPE_Q8_0: i32 = 8;

#[derive(Clone, Debug)]
pub struct WhisperSegment {
    pub start_ms: i64,
    pub end_ms: i64,
    pub text: String,
}

#[derive(Clone, Debug)]
struct HParams {
    n_vocab: usize,
    n_audio_ctx: usize,
    n_audio_state: usize,
    n_audio_head: usize,
    n_audio_layer: usize,
    n_text_ctx: usize,
    n_text_state: usize,
    n_text_head: usize,
    n_text_layer: usize,
    n_mels: usize,
    _ftype: i32,
}

struct Tensor {
    ftype: i32,
    dims: Vec<usize>,
    data: Vec<u8>,
}

impl Tensor {
    fn ne0(&self) -> usize {
        self.dims.first().copied().unwrap_or(1)
    }

    fn ne1(&self) -> usize {
        self.dims.get(1).copied().unwrap_or(1)
    }

    fn ne2(&self) -> usize {
        self.dims.get(2).copied().unwrap_or(1)
    }

    fn to_f32_vec(&self) -> Vec<f32> {
        let n_elem: usize = self.dims.iter().product();
        let mut out = vec![0.0f32; n_elem];
        dequantize_into(self.ftype, &self.data, &mut out);
        out
    }

    fn row_f32(&self, row: usize, out: &mut [f32]) {
        let cols = self.ne0();
        debug_assert_eq!(out.len(), cols);
        match self.ftype {
            FTYPE_F32 => {
                let start = row * cols * 4;
                for (i, dst) in out.iter_mut().enumerate() {
                    let b = &self.data[start + i * 4..start + i * 4 + 4];
                    *dst = f32::from_le_bytes([b[0], b[1], b[2], b[3]]);
                }
            }
            FTYPE_F16 => {
                let start = row * cols * 2;
                for (i, dst) in out.iter_mut().enumerate() {
                    let b = &self.data[start + i * 2..start + i * 2 + 2];
                    *dst = f16_to_f32(u16::from_le_bytes([b[0], b[1]]));
                }
            }
            FTYPE_Q8_0 => {
                let blocks_per_row = cols / 32;
                let row_bytes = blocks_per_row * 34;
                let start = row * row_bytes;
                dequantize_q8_0(&self.data[start..start + row_bytes], out);
            }
            _ => {
                let all = self.to_f32_vec();
                let start = row * cols;
                out.copy_from_slice(&all[start..start + cols]);
            }
        }
    }
}

pub struct WhisperModel {
    hparams: HParams,
    mel_filters: Vec<f32>,
    vocab: Vec<String>,
    tensors: HashMap<String, Tensor>,
    // Special token IDs
    tok_eot: usize,
    tok_sot: usize,
    tok_transcribe: usize,
    tok_no_speech: usize,
    tok_no_timestamps: usize,
    tok_timestamp_begin: usize,
    is_multilingual: bool,
}

static MODEL_CACHE: Mutex<Option<(String, WhisperModel)>> = Mutex::new(None);

pub fn transcribe_chunk_with_cached_model(
    model_path: &str,
    samples: &[f32],
    sample_rate: u32,
    channels: usize,
    chunk_offset_ms: i64,
    language_code: Option<&str>,
) -> Result<Vec<WhisperSegment>, String> {
    let mut guard = MODEL_CACHE
        .lock()
        .map_err(|_| "Whisper model cache lock poisoned".to_string())?;
    let needs_load = match guard.as_ref() {
        Some((path, _)) => path != model_path,
        None => true,
    };
    if needs_load {
        let model = WhisperModel::load(model_path)?;
        *guard = Some((model_path.to_string(), model));
    }
    let (_, model) = guard.as_ref().unwrap();
    Ok(model.transcribe_chunk(samples, sample_rate, channels, chunk_offset_ms, language_code))
}

pub fn clear_cached_model() {
    if let Ok(mut guard) = MODEL_CACHE.lock() {
        *guard = None;
    }
}

impl WhisperModel {
    pub fn load(path: &str) -> Result<Self, String> {
        let file = File::open(path).map_err(|e| format!("Failed to open model: {e}"))?;
        let mut r = BufReader::with_capacity(1 << 20, file);

        let magic = read_u32(&mut r)?;
        if magic != GGML_MAGIC {
            return Err(format!("Invalid GGML magic: 0x{magic:08x}"));
        }

        let hparams = HParams {
            n_vocab: read_i32(&mut r)? as usize,
            n_audio_ctx: read_i32(&mut r)? as usize,
            n_audio_state: read_i32(&mut r)? as usize,
            n_audio_head: read_i32(&mut r)? as usize,
            n_audio_layer: read_i32(&mut r)? as usize,
            n_text_ctx: read_i32(&mut r)? as usize,
            n_text_state: read_i32(&mut r)? as usize,
            n_text_head: read_i32(&mut r)? as usize,
            n_text_layer: read_i32(&mut r)? as usize,
            n_mels: read_i32(&mut r)? as usize,
            _ftype: read_i32(&mut r)?,
        };

        let mel_rows = read_i32(&mut r)? as usize;
        let mel_cols = read_i32(&mut r)? as usize;
        let mut mel_filters = vec![0.0f32; mel_rows * mel_cols];
        for v in &mut mel_filters {
            *v = read_f32(&mut r)?;
        }

        let n_vocab_stored = read_i32(&mut r)? as usize;
        let mut vocab = Vec::with_capacity(hparams.n_vocab);
        for _ in 0..n_vocab_stored {
            let len = read_i32(&mut r)? as usize;
            let mut buf = vec![0u8; len];
            r.read_exact(&mut buf)
                .map_err(|e| format!("Failed reading vocab token: {e}"))?;
            vocab.push(String::from_utf8_lossy(&buf).into_owned());
        }
        while vocab.len() < hparams.n_vocab {
            vocab.push(String::new());
        }

        let mut tensors = HashMap::new();
        loop {
            let n_dims = match read_i32_eof(&mut r)? {
                Some(d) => d as usize,
                None => break,
            };
            if n_dims == 0 || n_dims > 4 {
                return Err(format!("Unexpected tensor n_dims: {n_dims}"));
            }
            let name_len = read_i32(&mut r)? as usize;
            let ftype = read_i32(&mut r)?;
            let mut dims = Vec::with_capacity(n_dims);
            for _ in 0..n_dims {
                dims.push(read_i32(&mut r)? as usize);
            }
            let mut name_bytes = vec![0u8; name_len];
            r.read_exact(&mut name_bytes)
                .map_err(|e| format!("Failed reading tensor name: {e}"))?;
            let name = String::from_utf8_lossy(&name_bytes).into_owned();

            let n_elem: usize = dims.iter().product();
            let byte_len = tensor_byte_len(ftype, n_elem)?;
            let mut data = vec![0u8; byte_len];
            r.read_exact(&mut data)
                .map_err(|e| format!("Failed reading tensor {name}: {e}"))?;

            tensors.insert(name, Tensor { ftype, dims, data });
        }

        let is_multilingual = hparams.n_vocab >= 51865;
        let (tok_eot, tok_sot, tok_transcribe, tok_no_speech, tok_no_timestamps, tok_timestamp_begin) =
            if is_multilingual {
                (50257, 50258, 50359, 50362, 50363, 50364)
            } else {
                (50256, 50257, 50358, 50361, 50362, 50363)
            };

        Ok(Self {
            hparams,
            mel_filters,
            vocab,
            tensors,
            tok_eot,
            tok_sot,
            tok_transcribe,
            tok_no_speech,
            tok_no_timestamps,
            tok_timestamp_begin,
            is_multilingual,
        })
    }

    pub fn transcribe_chunk(
        &self,
        samples: &[f32],
        sample_rate: u32,
        channels: usize,
        chunk_offset_ms: i64,
        language_code: Option<&str>,
    ) -> Vec<WhisperSegment> {
        let pcm16k = prepare_whisper_pcm_16k(samples, sample_rate, channels);
        if pcm16k.iter().all(|&s| s.abs() < 1e-4) {
            return Vec::new();
        }
        let mel = compute_log_mel(&pcm16k, &self.mel_filters, self.hparams.n_mels);
        let enc_out = self.encode(&mel);
        let tokens = self.decode(&enc_out, language_code);
        self.tokens_to_segments(&tokens, chunk_offset_ms)
    }

    fn tensor(&self, name: &str) -> &Tensor {
        self.tensors
            .get(name)
            .unwrap_or_else(|| panic!("Missing Whisper tensor: {name}"))
    }

    fn encode(&self, mel: &[f32]) -> Vec<f32> {
        let d = self.hparams.n_audio_state;
        let n_mels = self.hparams.n_mels;

        // conv1: [n_mels, N_FRAMES] -> [d, N_FRAMES], kernel=3, stride=1, pad=1
        let c1_w = self.tensor("encoder.conv1.weight").to_f32_vec();
        let c1_b = self.tensor("encoder.conv1.bias").to_f32_vec();
        let mut x = conv1d_k3(mel, n_mels, N_FRAMES, &c1_w, &c1_b, d, 1);
        gelu_inplace(&mut x);

        // conv2: [d, N_FRAMES] -> [d, N_FRAMES/2], kernel=3, stride=2, pad=1
        let c2_w = self.tensor("encoder.conv2.weight").to_f32_vec();
        let c2_b = self.tensor("encoder.conv2.bias").to_f32_vec();
        let seq = N_FRAMES / 2; // 1500
        let x2 = conv1d_k3(&x, d, N_FRAMES, &c2_w, &c2_b, d, 2);

        // Transpose [d, seq] -> [seq, d] + positional_embedding + GELU
        let pos = self.tensor("encoder.positional_embedding").to_f32_vec();
        let mut hidden = vec![0.0f32; seq * d];
        for t in 0..seq {
            for c in 0..d {
                let v = gelu(x2[c * seq + t]) + pos[t * d + c];
                hidden[t * d + c] = v;
            }
        }

        let n_heads = self.hparams.n_audio_head;
        for layer in 0..self.hparams.n_audio_layer {
            let p = format!("encoder.blocks.{layer}");
            let mut normed = vec![0.0f32; seq * d];
            layer_norm_rows(
                &hidden,
                seq,
                d,
                &self.tensor(&format!("{p}.attn_ln.weight")).to_f32_vec(),
                &self.tensor(&format!("{p}.attn_ln.bias")).to_f32_vec(),
                &mut normed,
            );

            let q = linear_proj_biased(
                &normed,
                seq,
                d,
                self.tensor(&format!("{p}.attn.query.weight")),
                Some(self.tensor(&format!("{p}.attn.query.bias"))),
            );
            let k = linear_proj_biased(
                &normed,
                seq,
                d,
                self.tensor(&format!("{p}.attn.key.weight")),
                None,
            );
            let v = linear_proj_biased(
                &normed,
                seq,
                d,
                self.tensor(&format!("{p}.attn.value.weight")),
                Some(self.tensor(&format!("{p}.attn.value.bias"))),
            );
            let attn = multi_head_attention(&q, &k, &v, seq, seq, d, n_heads, false);
            let attn_out = linear_proj_biased(
                &attn,
                seq,
                d,
                self.tensor(&format!("{p}.attn.out.weight")),
                Some(self.tensor(&format!("{p}.attn.out.bias"))),
            );
            for i in 0..hidden.len() {
                hidden[i] += attn_out[i];
            }

            layer_norm_rows(
                &hidden,
                seq,
                d,
                &self.tensor(&format!("{p}.mlp_ln.weight")).to_f32_vec(),
                &self.tensor(&format!("{p}.mlp_ln.bias")).to_f32_vec(),
                &mut normed,
            );
            let mut fc1 = linear_proj_biased(
                &normed,
                seq,
                d,
                self.tensor(&format!("{p}.mlp.0.weight")),
                Some(self.tensor(&format!("{p}.mlp.0.bias"))),
            );
            gelu_inplace(&mut fc1);
            let fc2 = linear_proj_biased(
                &fc1,
                seq,
                d * 4,
                self.tensor(&format!("{p}.mlp.2.weight")),
                Some(self.tensor(&format!("{p}.mlp.2.bias"))),
            );
            for i in 0..hidden.len() {
                hidden[i] += fc2[i];
            }
        }

        let mut out = vec![0.0f32; seq * d];
        layer_norm_rows(
            &hidden,
            seq,
            d,
            &self.tensor("encoder.ln_post.weight").to_f32_vec(),
            &self.tensor("encoder.ln_post.bias").to_f32_vec(),
            &mut out,
        );
        out
    }

    fn decode(&self, enc_out: &[f32], language_code: Option<&str>) -> Vec<usize> {
        let d = self.hparams.n_text_state;
        let n_heads = self.hparams.n_text_head;
        let n_layers = self.hparams.n_text_layer;
        let enc_seq = self.hparams.n_audio_ctx;
        let max_ctx = self.hparams.n_text_ctx.min(224);

        let tok_emb = self.tensors.get("decoder.token_embedding.weight").unwrap_or_else(|| self.tensor("decoder.token_embedding"));
        let pos_emb = self.tensor("decoder.positional_embedding").to_f32_vec();
        let ln_w = self.tensor("decoder.ln.weight").to_f32_vec();
        let ln_b = self.tensor("decoder.ln.bias").to_f32_vec();

        // Precompute cross-attention K and V from enc_out once per chunk
        let mut cross_k = Vec::with_capacity(n_layers);
        let mut cross_v = Vec::with_capacity(n_layers);
        for layer in 0..n_layers {
            let p = format!("decoder.blocks.{layer}");
            cross_k.push(linear_proj_biased(
                enc_out,
                enc_seq,
                d,
                self.tensor(&format!("{p}.cross_attn.key.weight")),
                None,
            ));
            cross_v.push(linear_proj_biased(
                enc_out,
                enc_seq,
                d,
                self.tensor(&format!("{p}.cross_attn.value.weight")),
                Some(self.tensor(&format!("{p}.cross_attn.value.bias"))),
            ));
        }

        // Self-attention KV caches per layer: [seq_so_far * d]
        let mut self_k_cache: Vec<Vec<f32>> = vec![Vec::new(); n_layers];
        let mut self_v_cache: Vec<Vec<f32>> = vec![Vec::new(); n_layers];

        let mut tokens = Vec::with_capacity(max_ctx);
        let mut generated = Vec::new();

        // Initial prompt: SOT, (optional or detected language), TRANSCRIBE
        let mut prompt = vec![self.tok_sot];
        if self.is_multilingual {
            if let Some(lang_tok) = language_code.and_then(language_token_id) {
                prompt.push(lang_tok);
                prompt.push(self.tok_transcribe);
            }
        } else {
            prompt.push(self.tok_transcribe);
        }

        // Step through initial prompt (if multilingual & no explicit language, detect after SOT)
        let mut step_idx = 0usize;
        let mut lang_detected = !self.is_multilingual || language_code.is_some();

        for pos in 0..max_ctx {
            let tok = if step_idx < prompt.len() {
                let t = prompt[step_idx];
                step_idx += 1;
                tokens.push(t);
                t
            } else {
                *tokens.last().unwrap()
            };

            // Token + positional embedding for this single step
            let mut h = vec![0.0f32; d];
            tok_emb.row_f32(tok, &mut h);
            let p_off = pos * d;
            for i in 0..d {
                h[i] += pos_emb[p_off + i];
            }

            for layer in 0..n_layers {
                let p = format!("decoder.blocks.{layer}");
                let mut normed = vec![0.0f32; d];
                layer_norm_rows(
                    &h,
                    1,
                    d,
                    &self.tensor(&format!("{p}.attn_ln.weight")).to_f32_vec(),
                    &self.tensor(&format!("{p}.attn_ln.bias")).to_f32_vec(),
                    &mut normed,
                );

                let q = linear_proj_biased(
                    &normed,
                    1,
                    d,
                    self.tensor(&format!("{p}.attn.query.weight")),
                    Some(self.tensor(&format!("{p}.attn.query.bias"))),
                );
                let k_new = linear_proj_biased(
                    &normed,
                    1,
                    d,
                    self.tensor(&format!("{p}.attn.key.weight")),
                    None,
                );
                let v_new = linear_proj_biased(
                    &normed,
                    1,
                    d,
                    self.tensor(&format!("{p}.attn.value.weight")),
                    Some(self.tensor(&format!("{p}.attn.value.bias"))),
                );
                self_k_cache[layer].extend_from_slice(&k_new);
                self_v_cache[layer].extend_from_slice(&v_new);

                let kv_len = pos + 1;
                let sa = multi_head_attention(
                    &q,
                    &self_k_cache[layer],
                    &self_v_cache[layer],
                    1,
                    kv_len,
                    d,
                    n_heads,
                    false,
                );
                let sa_out = linear_proj_biased(
                    &sa,
                    1,
                    d,
                    self.tensor(&format!("{p}.attn.out.weight")),
                    Some(self.tensor(&format!("{p}.attn.out.bias"))),
                );
                for i in 0..d {
                    h[i] += sa_out[i];
                }

                // Cross attention
                layer_norm_rows(
                    &h,
                    1,
                    d,
                    &self.tensor(&format!("{p}.cross_attn_ln.weight")).to_f32_vec(),
                    &self.tensor(&format!("{p}.cross_attn_ln.bias")).to_f32_vec(),
                    &mut normed,
                );
                let cq = linear_proj_biased(
                    &normed,
                    1,
                    d,
                    self.tensor(&format!("{p}.cross_attn.query.weight")),
                    Some(self.tensor(&format!("{p}.cross_attn.query.bias"))),
                );
                let ca = multi_head_attention(
                    &cq,
                    &cross_k[layer],
                    &cross_v[layer],
                    1,
                    enc_seq,
                    d,
                    n_heads,
                    false,
                );
                let ca_out = linear_proj_biased(
                    &ca,
                    1,
                    d,
                    self.tensor(&format!("{p}.cross_attn.out.weight")),
                    Some(self.tensor(&format!("{p}.cross_attn.out.bias"))),
                );
                for i in 0..d {
                    h[i] += ca_out[i];
                }

                // MLP
                layer_norm_rows(
                    &h,
                    1,
                    d,
                    &self.tensor(&format!("{p}.mlp_ln.weight")).to_f32_vec(),
                    &self.tensor(&format!("{p}.mlp_ln.bias")).to_f32_vec(),
                    &mut normed,
                );
                let mut fc1 = linear_proj_biased(
                    &normed,
                    1,
                    d,
                    self.tensor(&format!("{p}.mlp.0.weight")),
                    Some(self.tensor(&format!("{p}.mlp.0.bias"))),
                );
                gelu_inplace(&mut fc1);
                let fc2 = linear_proj_biased(
                    &fc1,
                    1,
                    d * 4,
                    self.tensor(&format!("{p}.mlp.2.weight")),
                    Some(self.tensor(&format!("{p}.mlp.2.bias"))),
                );
                for i in 0..d {
                    h[i] += fc2[i];
                }
            }

            if step_idx < prompt.len() {
                continue;
            }

            let mut final_norm = vec![0.0f32; d];
            layer_norm_rows(&h, 1, d, &ln_w, &ln_b, &mut final_norm);
            let mut logits = linear_proj_biased(&final_norm, 1, d, tok_emb, None);

            // Auto-detect language right after SOT
            if !lang_detected {
                lang_detected = true;
                let lang_start = self.tok_sot + 1;
                let lang_end = self.tok_sot + 100; // 99 languages
                let mut best_lang = lang_start;
                let mut best_val = f32::NEG_INFINITY;
                for tid in lang_start..lang_end.min(logits.len()) {
                    if logits[tid] > best_val {
                        best_val = logits[tid];
                        best_lang = tid;
                    }
                }
                prompt.push(best_lang);
                prompt.push(self.tok_transcribe);
                continue;
            }

            // Suppress non-speech / special control tokens (except EOT and timestamps)
            logits[self.tok_sot] = f32::NEG_INFINITY;
            logits[self.tok_no_timestamps] = f32::NEG_INFINITY;
            logits[self.tok_no_speech] = f32::NEG_INFINITY;
            for tid in (self.tok_sot + 1)..self.tok_timestamp_begin {
                logits[tid] = f32::NEG_INFINITY;
            }
            if generated.is_empty() {
                // First generated token should be a timestamp
                for v in logits[..self.tok_timestamp_begin].iter_mut() {
                    *v = f32::NEG_INFINITY;
                }
            } else {
                // Enforce monotonic timestamps and avoid immediate repeat of last 4-gram
                let last_ts = generated
                    .iter()
                    .rev()
                    .find(|&&t| t >= self.tok_timestamp_begin)
                    .copied();
                if let Some(ts) = last_ts {
                    for tid in self.tok_timestamp_begin..=ts {
                        logits[tid] = f32::NEG_INFINITY;
                    }
                }
                if generated.len() >= 6 {
                    let tail = &generated[generated.len() - 3..];
                    for w in generated.windows(4) {
                        if &w[..3] == tail && w[3] < self.tok_timestamp_begin {
                            logits[w[3]] = f32::NEG_INFINITY;
                        }
                    }
                }
            }

            let next_tok = argmax(&logits);
            if next_tok == self.tok_eot {
                break;
            }
            generated.push(next_tok);
            tokens.push(next_tok);
        }

        generated
    }

    fn tokens_to_segments(&self, tokens: &[usize], chunk_offset_ms: i64) -> Vec<WhisperSegment> {
        let mut segments = Vec::new();
        let mut cur_start_ms: Option<i64> = None;
        let mut cur_bytes: Vec<u8> = Vec::new();

        for &tok in tokens {
            if tok >= self.tok_timestamp_begin {
                let ts_ms = ((tok - self.tok_timestamp_begin) as i64) * 20;
                if let Some(start) = cur_start_ms {
                    if !cur_bytes.is_empty() {
                        let text = clean_transcript_text(&String::from_utf8_lossy(&cur_bytes));
                        if !text.is_empty() && ts_ms > start {
                            segments.push(WhisperSegment {
                                start_ms: chunk_offset_ms + start,
                                end_ms: chunk_offset_ms + ts_ms,
                                text,
                            });
                        }
                        cur_bytes.clear();
                        cur_start_ms = None;
                    } else {
                        cur_start_ms = Some(ts_ms);
                    }
                } else {
                    cur_start_ms = Some(ts_ms);
                }
            } else if tok < self.tok_eot {
                if cur_start_ms.is_none() {
                    cur_start_ms = Some(0);
                }
                cur_bytes.extend_from_slice(self.vocab[tok].as_bytes());
            }
        }

        if let Some(start) = cur_start_ms {
            if !cur_bytes.is_empty() {
                let text = clean_transcript_text(&String::from_utf8_lossy(&cur_bytes));
                if !text.is_empty() {
                    segments.push(WhisperSegment {
                        start_ms: chunk_offset_ms + start,
                        end_ms: chunk_offset_ms + start + 2500,
                        text,
                    });
                }
            }
        }

        segments
    }
}

fn clean_transcript_text(raw: &str) -> String {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return String::new();
    }
    // Skip bracketed sound descriptions like [Music], (applause), ♪
    if (trimmed.starts_with('[') && trimmed.ends_with(']'))
        || (trimmed.starts_with('(') && trimmed.ends_with(')'))
        || trimmed.chars().all(|c| c == '♪' || c == '♫' || c.is_whitespace())
    {
        return String::new();
    }
    trimmed.to_string()
}

/// Downmixes to vocal-focused mono, applies an 80 Hz high-pass filter to reduce
/// bass kick interference, and resamples to 16 kHz.
pub(crate) fn prepare_whisper_pcm_16k(
    samples: &[f32],
    sample_rate: u32,
    channels: usize,
) -> Vec<f32> {
    if samples.is_empty() || sample_rate == 0 || channels == 0 {
        return vec![0.0f32; CHUNK_SAMPLES];
    }

    let in_frames = samples.len() / channels;
    let mut mono = Vec::with_capacity(in_frames);
    if channels == 1 {
        mono.extend_from_slice(&samples[..in_frames]);
    } else {
        for f in 0..in_frames {
            let base = f * channels;
            let l = samples[base];
            let r = samples[base + 1];
            // Center vocal emphasis: mid-channel sum
            mono.push(0.5 * (l + r));
        }
    }

    // 1st-order 80 Hz high-pass filter to attenuate sub-bass / kick drums
    let rc = 1.0 / (2.0 * PI * 80.0);
    let dt = 1.0 / (sample_rate as f64);
    let alpha = (rc / (rc + dt)) as f32;
    let mut prev_x = 0.0f32;
    let mut prev_y = 0.0f32;
    for s in &mut mono {
        let y = alpha * (prev_y + *s - prev_x);
        prev_x = *s;
        prev_y = y;
        *s = y;
    }

    // Resample to 16 kHz and pad/truncate to CHUNK_SAMPLES (30s)
    let mut out = vec![0.0f32; CHUNK_SAMPLES];
    let ratio = sample_rate as f64 / SAMPLE_RATE_16K as f64;
    let target_len = ((in_frames as f64) / ratio).floor() as usize;
    let count = target_len.min(CHUNK_SAMPLES);
    for i in 0..count {
        let src_pos = (i as f64) * ratio;
        let idx = src_pos as usize;
        let frac = (src_pos - idx as f64) as f32;
        let s0 = mono[idx];
        let s1 = mono.get(idx + 1).copied().unwrap_or(s0);
        out[i] = s0 + (s1 - s0) * frac;
    }
    out
}

struct DftTables {
    hann: [f32; N_FFT],
    cos_t: Vec<f32>, // [N_FFT_BINS * N_FFT]
    sin_t: Vec<f32>, // [N_FFT_BINS * N_FFT]
}

static DFT_TABLES: OnceLock<DftTables> = OnceLock::new();

fn dft_tables() -> &'static DftTables {
    DFT_TABLES.get_or_init(|| {
        let mut hann = [0.0f32; N_FFT];
        for (i, h) in hann.iter_mut().enumerate() {
            *h = (0.5 * (1.0 - (2.0 * PI * i as f64 / N_FFT as f64).cos())) as f32;
        }
        let mut cos_t = vec![0.0f32; N_FFT_BINS * N_FFT];
        let mut sin_t = vec![0.0f32; N_FFT_BINS * N_FFT];
        for k in 0..N_FFT_BINS {
            let row = k * N_FFT;
            for n in 0..N_FFT {
                let angle = 2.0 * PI * (k as f64) * (n as f64) / (N_FFT as f64);
                cos_t[row + n] = angle.cos() as f32;
                sin_t[row + n] = -(angle.sin() as f32);
            }
        }
        DftTables { hann, cos_t, sin_t }
    })
}

pub(crate) fn compute_log_mel(pcm16k: &[f32], mel_filters: &[f32], n_mels: usize) -> Vec<f32> {
    let tables = dft_tables();
    let mut mel = vec![0.0f32; n_mels * N_FRAMES];
    let half_fft = N_FFT / 2;

    // Parallelize across frames using up to 4 threads
    let n_threads = std::thread::available_parallelism()
        .map(|n| n.get().clamp(1, 4))
        .unwrap_or(2);
    let frames_per_chunk = N_FRAMES.div_ceil(n_threads);

    // Build [N_FRAMES, n_mels] per-frame slices first, then transpose into [n_mels, N_FRAMES]
    let mut frame_mels = vec![0.0f32; N_FRAMES * n_mels];
    std::thread::scope(|s| {
        for (t_idx, chunk) in frame_mels.chunks_mut(frames_per_chunk * n_mels).enumerate() {
            let start_frame = t_idx * frames_per_chunk;
            s.spawn(move || {
                let mut windowed = [0.0f32; N_FFT];
                let mut power = [0.0f32; N_FFT_BINS];
                for (local_f, dst_mel) in chunk.chunks_mut(n_mels).enumerate() {
                    let frame = start_frame + local_f;
                    let center = frame * HOP_LENGTH;
                    for i in 0..N_FFT {
                        let signed_idx = center as isize + i as isize - half_fft as isize;
                        let sample = if signed_idx < 0 {
                            let refl = (-signed_idx) as usize;
                            pcm16k.get(refl).copied().unwrap_or(0.0)
                        } else if (signed_idx as usize) >= pcm16k.len() {
                            0.0
                        } else {
                            pcm16k[signed_idx as usize]
                        };
                        windowed[i] = sample * tables.hann[i];
                    }
                    for k in 0..N_FFT_BINS {
                        let row = k * N_FFT;
                        let mut re = 0.0f32;
                        let mut im = 0.0f32;
                        for n in 0..N_FFT {
                            let w = windowed[n];
                            re += w * tables.cos_t[row + n];
                            im += w * tables.sin_t[row + n];
                        }
                        power[k] = re * re + im * im;
                    }
                    for m in 0..n_mels {
                        let f_row = &mel_filters[m * N_FFT_BINS..(m + 1) * N_FFT_BINS];
                        let mut sum = 0.0f32;
                        for k in 0..N_FFT_BINS {
                            sum += f_row[k] * power[k];
                        }
                        dst_mel[m] = sum.max(1e-10).log10();
                    }
                }
            });
        }
    });

    let mut max_val = f32::NEG_INFINITY;
    for &v in &frame_mels {
        if v > max_val {
            max_val = v;
        }
    }
    let clamp_min = max_val - 8.0;
    for f in 0..N_FRAMES {
        for m in 0..n_mels {
            let v = frame_mels[f * n_mels + m].max(clamp_min);
            mel[m * N_FRAMES + f] = (v + 4.0) / 4.0;
        }
    }
    mel
}

fn conv1d_k3(
    input: &[f32], // [in_c, in_len]
    in_c: usize,
    in_len: usize,
    weight: &[f32], // [out_c, in_c, 3] (or ggml layout: [3, in_c, out_c] -> ne0=3, ne1=in_c, ne2=out_c)
    bias: &[f32],
    out_c: usize,
    stride: usize,
) -> Vec<f32> {
    let out_len = in_len / stride;
    let mut out = vec![0.0f32; out_c * out_len];
    let n_threads = std::thread::available_parallelism()
        .map(|n| n.get().clamp(1, 4))
        .unwrap_or(2);
    let oc_per_thread = out_c.div_ceil(n_threads);

    std::thread::scope(|s| {
        for (chunk_idx, out_chunk) in out.chunks_mut(oc_per_thread * out_len).enumerate() {
            let oc_start = chunk_idx * oc_per_thread;
            s.spawn(move || {
                for (local_oc, dst_row) in out_chunk.chunks_mut(out_len).enumerate() {
                    let oc = oc_start + local_oc;
                    let b = bias[oc];
                    let w_oc = &weight[oc * in_c * 3..(oc + 1) * in_c * 3];
                    for (t, dst) in dst_row.iter_mut().enumerate() {
                        let mut sum = b;
                        let center = t * stride;
                        for ic in 0..in_c {
                            let w0 = w_oc[ic * 3];
                            let w1 = w_oc[ic * 3 + 1];
                            let w2 = w_oc[ic * 3 + 2];
                            let in_row = &input[ic * in_len..(ic + 1) * in_len];
                            if center > 0 {
                                sum += in_row[center - 1] * w0;
                            }
                            sum += in_row[center] * w1;
                            if center + 1 < in_len {
                                sum += in_row[center + 1] * w2;
                            }
                        }
                        *dst = sum;
                    }
                }
            });
        }
    });
    out
}

fn linear_proj_biased(
    input: &[f32], // [seq, in_dim]
    seq: usize,
    in_dim: usize,
    weight: &Tensor, // [out_dim, in_dim] (ne0=in_dim, ne1=out_dim)
    bias: Option<&Tensor>,
) -> Vec<f32> {
    let out_dim = weight.ne1();
    let bias_vec = bias.map(|b| b.to_f32_vec());
    let mut out = vec![0.0f32; seq * out_dim];

    if seq == 1 {
        let x = &input[..in_dim];
        let n_threads = std::thread::available_parallelism()
            .map(|n| n.get().clamp(1, 4))
            .unwrap_or(2);
        let rows_per_thread = out_dim.div_ceil(n_threads);
        std::thread::scope(|s| {
            for (c_idx, out_chunk) in out.chunks_mut(rows_per_thread).enumerate() {
                let row_start = c_idx * rows_per_thread;
                let bias_ref = bias_vec.as_deref();
                s.spawn(move || {
                    for (local_r, dst) in out_chunk.iter_mut().enumerate() {
                        let row = row_start + local_r;
                        let mut sum = dot_tensor_row(weight, row, x);
                        if let Some(b) = bias_ref {
                            sum += b[row];
                        }
                        *dst = sum;
                    }
                });
            }
        });
        return out;
    }

    // seq > 1 (encoder): parallelize across output rows
    let n_threads = std::thread::available_parallelism()
        .map(|n| n.get().clamp(1, 4))
        .unwrap_or(2);
    let rows_per_thread = out_dim.div_ceil(n_threads);
    // For seq > 1, dequantize row-by-row inside each thread
    let mut transposed = vec![0.0f32; out_dim * seq];
    std::thread::scope(|s| {
        for (c_idx, t_chunk) in transposed.chunks_mut(rows_per_thread * seq).enumerate() {
            let row_start = c_idx * rows_per_thread;
            let bias_ref = bias_vec.as_deref();
            s.spawn(move || {
                let mut w_row = vec![0.0f32; in_dim];
                for (local_r, dst_seq) in t_chunk.chunks_mut(seq).enumerate() {
                    let row = row_start + local_r;
                    weight.row_f32(row, &mut w_row);
                    let b = bias_ref.map_or(0.0, |bv| bv[row]);
                    for t in 0..seq {
                        let x = &input[t * in_dim..(t + 1) * in_dim];
                        let mut sum = b;
                        for i in 0..in_dim {
                            sum += x[i] * w_row[i];
                        }
                        dst_seq[t] = sum;
                    }
                }
            });
        }
    });

    for t in 0..seq {
        for r in 0..out_dim {
            out[t * out_dim + r] = transposed[r * seq + t];
        }
    }
    out
}

fn dot_tensor_row(weight: &Tensor, row: usize, x: &[f32]) -> f32 {
    let cols = weight.ne0();
    match weight.ftype {
        FTYPE_F32 => {
            let start = row * cols * 4;
            let mut sum = 0.0f32;
            for i in 0..cols {
                let b = &weight.data[start + i * 4..start + i * 4 + 4];
                let w = f32::from_le_bytes([b[0], b[1], b[2], b[3]]);
                sum += w * x[i];
            }
            sum
        }
        FTYPE_F16 => {
            let start = row * cols * 2;
            let mut sum = 0.0f32;
            for i in 0..cols {
                let b = &weight.data[start + i * 2..start + i * 2 + 2];
                sum += f16_to_f32(u16::from_le_bytes([b[0], b[1]])) * x[i];
            }
            sum
        }
        FTYPE_Q8_0 => {
            let blocks = cols / 32;
            let start = row * blocks * 34;
            let mut sum = 0.0f32;
            for b in 0..blocks {
                let blk = &weight.data[start + b * 34..start + (b + 1) * 34];
                let scale = f16_to_f32(u16::from_le_bytes([blk[0], blk[1]]));
                let x_blk = &x[b * 32..(b + 1) * 32];
                let mut acc = 0.0f32;
                for i in 0..32 {
                    acc += (blk[2 + i] as i8 as f32) * x_blk[i];
                }
                sum += acc * scale;
            }
            sum
        }
        _ => {
            let mut row_buf = vec![0.0f32; cols];
            weight.row_f32(row, &mut row_buf);
            let mut sum = 0.0f32;
            for i in 0..cols {
                sum += row_buf[i] * x[i];
            }
            sum
        }
    }
}

fn multi_head_attention(
    q: &[f32], // [q_len, d]
    k: &[f32], // [kv_len, d]
    v: &[f32], // [kv_len, d]
    q_len: usize,
    kv_len: usize,
    d: usize,
    n_heads: usize,
    causal: bool,
) -> Vec<f32> {
    let head_dim = d / n_heads;
    let scale = 1.0 / (head_dim as f32).sqrt();
    let mut out = vec![0.0f32; q_len * d];

    for h in 0..n_heads {
        let h_off = h * head_dim;
        let mut scores = vec![0.0f32; kv_len];
        for qi in 0..q_len {
            let q_row = &q[qi * d + h_off..qi * d + h_off + head_dim];
            let max_kv = if causal { (qi + 1).min(kv_len) } else { kv_len };
            let mut max_s = f32::NEG_INFINITY;
            for ki in 0..max_kv {
                let k_row = &k[ki * d + h_off..ki * d + h_off + head_dim];
                let mut dot = 0.0f32;
                for j in 0..head_dim {
                    dot += q_row[j] * k_row[j];
                }
                let s = dot * scale;
                scores[ki] = s;
                if s > max_s {
                    max_s = s;
                }
            }
            let mut exp_sum = 0.0f32;
            for ki in 0..max_kv {
                let e = (scores[ki] - max_s).exp();
                scores[ki] = e;
                exp_sum += e;
            }
            let inv_sum = 1.0 / exp_sum.max(1e-12);
            let out_row = &mut out[qi * d + h_off..qi * d + h_off + head_dim];
            for ki in 0..max_kv {
                let w = scores[ki] * inv_sum;
                let v_row = &v[ki * d + h_off..ki * d + h_off + head_dim];
                for j in 0..head_dim {
                    out_row[j] += w * v_row[j];
                }
            }
        }
    }
    out
}

fn layer_norm_rows(
    x: &[f32],
    rows: usize,
    d: usize,
    weight: &[f32],
    bias: &[f32],
    out: &mut [f32],
) {
    for r in 0..rows {
        let src = &x[r * d..(r + 1) * d];
        let dst = &mut out[r * d..(r + 1) * d];
        let mean = src.iter().sum::<f32>() / (d as f32);
        let var = src
            .iter()
            .map(|&v| {
                let diff = v - mean;
                diff * diff
            })
            .sum::<f32>()
            / (d as f32);
        let inv_std = 1.0 / (var + 1e-5).sqrt();
        for i in 0..d {
            dst[i] = (src[i] - mean) * inv_std * weight[i] + bias[i];
        }
    }
}

#[inline]
fn gelu(x: f32) -> f32 {
    0.5 * x * (1.0 + (0.7978845608f32 * (x + 0.044715f32 * x * x * x)).tanh())
}

fn gelu_inplace(x: &mut [f32]) {
    for v in x.iter_mut() {
        *v = gelu(*v);
    }
}

fn argmax(vals: &[f32]) -> usize {
    let mut best_idx = 0;
    let mut best_val = f32::NEG_INFINITY;
    for (i, &v) in vals.iter().enumerate() {
        if v > best_val {
            best_val = v;
            best_idx = i;
        }
    }
    best_idx
}

fn language_token_id(code: &str) -> Option<usize> {
    const LANGS: [&str; 99] = [
        "en", "zh", "de", "es", "ru", "ko", "fr", "ja", "pt", "tr", "pl", "ca", "nl", "ar", "sv",
        "it", "id", "hi", "fi", "vi", "he", "uk", "el", "ms", "cs", "ro", "da", "hu", "ta", "no",
        "th", "ur", "hr", "bg", "lt", "la", "mi", "ml", "cy", "sk", "te", "fa", "lv", "bn", "sr",
        "az", "sl", "kn", "et", "mk", "br", "eu", "is", "hy", "ne", "mn", "bs", "kk", "sq", "sw",
        "gl", "mr", "pa", "si", "km", "sn", "yo", "so", "af", "oc", "ka", "be", "tg", "sd", "gu",
        "am", "yi", "lo", "uz", "fo", "ht", "ps", "tk", "nn", "mt", "sa", "lb", "my", "bo", "tl",
        "mg", "as", "tt", "haw", "ln", "ha", "ba", "jw", "su",
    ];
    let norm = code.trim().to_ascii_lowercase();
    LANGS.iter().position(|&l| l == norm).map(|idx| 50259 + idx)
}

#[inline]
fn f16_to_f32(h: u16) -> f32 {
    let s = ((h >> 15) & 1) as u32;
    let e = ((h >> 10) & 0x1f) as u32;
    let m = (h & 0x3ff) as u32;
    let bits = if e == 0 {
        if m == 0 {
            s << 31
        } else {
            let mut shift = 0u32;
            let mut mant = m;
            while (mant & 0x400) == 0 {
                mant <<= 1;
                shift += 1;
            }
            mant &= 0x3ff;
            let exp = 127 - 15 - shift + 1;
            (s << 31) | (exp << 23) | (mant << 13)
        }
    } else if e == 31 {
        (s << 31) | (0xff << 23) | (m << 13)
    } else {
        (s << 31) | ((e + 127 - 15) << 23) | (m << 13)
    };
    f32::from_bits(bits)
}

fn dequantize_q8_0(src: &[u8], out: &mut [f32]) {
    let blocks = out.len() / 32;
    for b in 0..blocks {
        let blk = &src[b * 34..(b + 1) * 34];
        let scale = f16_to_f32(u16::from_le_bytes([blk[0], blk[1]]));
        let dst = &mut out[b * 32..(b + 1) * 32];
        for i in 0..32 {
            dst[i] = (blk[2 + i] as i8 as f32) * scale;
        }
    }
}

fn dequantize_into(ftype: i32, src: &[u8], out: &mut [f32]) {
    match ftype {
        FTYPE_F32 => {
            for (i, dst) in out.iter_mut().enumerate() {
                let b = &src[i * 4..i * 4 + 4];
                *dst = f32::from_le_bytes([b[0], b[1], b[2], b[3]]);
            }
        }
        FTYPE_F16 => {
            for (i, dst) in out.iter_mut().enumerate() {
                let b = &src[i * 2..i * 2 + 2];
                *dst = f16_to_f32(u16::from_le_bytes([b[0], b[1]]));
            }
        }
        FTYPE_Q8_0 => dequantize_q8_0(src, out),
        FTYPE_Q4_0 => {
            let blocks = out.len() / 32;
            for b in 0..blocks {
                let blk = &src[b * 18..(b + 1) * 18];
                let scale = f16_to_f32(u16::from_le_bytes([blk[0], blk[1]]));
                let dst = &mut out[b * 32..(b + 1) * 32];
                for i in 0..16 {
                    let byte = blk[2 + i];
                    dst[i] = (((byte & 0x0f) as i32) - 8) as f32 * scale;
                    dst[i + 16] = (((byte >> 4) as i32) - 8) as f32 * scale;
                }
            }
        }
        FTYPE_Q5_0 => {
            let blocks = out.len() / 32;
            for b in 0..blocks {
                let blk = &src[b * 22..(b + 1) * 22];
                let scale = f16_to_f32(u16::from_le_bytes([blk[0], blk[1]]));
                let qh = u32::from_le_bytes([blk[2], blk[3], blk[4], blk[5]]);
                let dst = &mut out[b * 32..(b + 1) * 32];
                for i in 0..16 {
                    let byte = blk[6 + i];
                    let xh0 = ((qh >> i) & 1) << 4;
                    let xh1 = ((qh >> (i + 16)) & 1) << 4;
                    let q0 = ((byte & 0x0f) as u32 | xh0) as i32 - 16;
                    let q1 = ((byte >> 4) as u32 | xh1) as i32 - 16;
                    dst[i] = (q0 as f32) * scale;
                    dst[i + 16] = (q1 as f32) * scale;
                }
            }
        }
        FTYPE_Q5_1 => {
            let blocks = out.len() / 32;
            for b in 0..blocks {
                let blk = &src[b * 24..(b + 1) * 24];
                let scale = f16_to_f32(u16::from_le_bytes([blk[0], blk[1]]));
                let min_v = f16_to_f32(u16::from_le_bytes([blk[2], blk[3]]));
                let qh = u32::from_le_bytes([blk[4], blk[5], blk[6], blk[7]]);
                let dst = &mut out[b * 32..(b + 1) * 32];
                for i in 0..16 {
                    let byte = blk[8 + i];
                    let xh0 = ((qh >> i) & 1) << 4;
                    let xh1 = ((qh >> (i + 16)) & 1) << 4;
                    let q0 = ((byte & 0x0f) as u32 | xh0) as f32;
                    let q1 = ((byte >> 4) as u32 | xh1) as f32;
                    dst[i] = q0 * scale + min_v;
                    dst[i + 16] = q1 * scale + min_v;
                }
            }
        }
        _ => {}
    }
}

fn tensor_byte_len(ftype: i32, n_elem: usize) -> Result<usize, String> {
    match ftype {
        FTYPE_F32 => Ok(n_elem * 4),
        FTYPE_F16 => Ok(n_elem * 2),
        FTYPE_Q4_0 => Ok((n_elem / 32) * 18),
        FTYPE_Q5_0 => Ok((n_elem / 32) * 22),
        FTYPE_Q5_1 => Ok((n_elem / 32) * 24),
        FTYPE_Q8_0 => Ok((n_elem / 32) * 34),
        _ => Err(format!("Unsupported GGML tensor ftype: {ftype}")),
    }
}

fn read_u32(r: &mut impl Read) -> Result<u32, String> {
    let mut b = [0u8; 4];
    r.read_exact(&mut b).map_err(|e| format!("Read u32 failed: {e}"))?;
    Ok(u32::from_le_bytes(b))
}

fn read_i32(r: &mut impl Read) -> Result<i32, String> {
    let mut b = [0u8; 4];
    r.read_exact(&mut b).map_err(|e| format!("Read i32 failed: {e}"))?;
    Ok(i32::from_le_bytes(b))
}

fn read_i32_eof(r: &mut impl Read) -> Result<Option<i32>, String> {
    let mut b = [0u8; 4];
    let mut read = 0;
    while read < 4 {
        match r.read(&mut b[read..]) {
            Ok(0) if read == 0 => return Ok(None),
            Ok(0) => return Err("Unexpected EOF mid-i32".to_string()),
            Ok(n) => read += n,
            Err(e) => return Err(format!("Read i32 failed: {e}")),
        }
    }
    Ok(Some(i32::from_le_bytes(b)))
}

fn read_f32(r: &mut impl Read) -> Result<f32, String> {
    let mut b = [0u8; 4];
    r.read_exact(&mut b).map_err(|e| format!("Read f32 failed: {e}"))?;
    Ok(f32::from_le_bytes(b))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn f16_conversion_matches_ieee754() {
        assert_eq!(f16_to_f32(0x3C00), 1.0);
        assert_eq!(f16_to_f32(0xC000), -2.0);
        assert_eq!(f16_to_f32(0x0000), 0.0);
        assert!((f16_to_f32(0x3555) - 0.33325195).abs() < 1e-4);
    }

    #[test]
    fn q8_0_dequantization_roundtrip() {
        let mut blk = [0u8; 34];
        blk[0..2].copy_from_slice(&0x3C00u16.to_le_bytes()); // scale = 1.0
        for i in 0..32 {
            blk[2 + i] = (i as i8 - 16) as u8;
        }
        let mut out = [0.0f32; 32];
        dequantize_q8_0(&blk, &mut out);
        assert_eq!(out[0], -16.0);
        assert_eq!(out[16], 0.0);
        assert_eq!(out[31], 15.0);
    }

    #[test]
    fn pcm_16k_resampler_pads_to_30s() {
        let input = vec![0.5f32; 48_000 * 2]; // 1s stereo at 48 kHz
        let out = prepare_whisper_pcm_16k(&input, 48_000, 2);
        assert_eq!(out.len(), CHUNK_SAMPLES);
        // After 1 second (16_000 samples), remaining 29 seconds are zero-padded
        assert!(out[16_100..].iter().all(|&s| s == 0.0));
    }

    #[test]
    fn log_mel_shape_and_bounds() {
        let pcm = vec![0.01f32; CHUNK_SAMPLES];
        let filters = vec![1.0f32 / (N_FFT_BINS as f32); 80 * N_FFT_BINS];
        let mel = compute_log_mel(&pcm, &filters, 80);
        assert_eq!(mel.len(), 80 * N_FRAMES);
        assert!(mel.iter().all(|v| v.is_finite()));
    }

    #[test]
    fn language_token_lookup_finds_turkish_and_english() {
        assert_eq!(language_token_id("en"), Some(50259));
        assert_eq!(language_token_id("tr"), Some(50268));
        assert_eq!(language_token_id("TR"), Some(50268));
    }
}
