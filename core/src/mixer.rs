//! Mixes several PCM 16-bit sources (for example internal audio and the
//! microphone) into one interleaved stream for the AAC encoder.
//!
//! Each source pushes whatever its AudioRecord returned. `pull` hands out
//! fixed-size frames once every source has enough data. A source that falls
//! more than `max_lag` frames behind the others is padded with silence so a
//! stalled microphone never freezes the recording.

use std::collections::VecDeque;

#[derive(Debug, Clone)]
struct Source {
    channels: usize,
    gain: f32,
    buf: VecDeque<i16>, // already converted to the output channel count
    muted: bool,
}

#[derive(Debug, Clone)]
pub struct Mixer {
    out_channels: usize,
    sources: Vec<Source>,
    /// Output frames a source may lag behind before it is padded.
    max_lag_frames: usize,
}

impl Mixer {
    pub fn new(out_channels: usize, max_lag_frames: usize) -> Self {
        assert!(out_channels == 1 || out_channels == 2);
        Self { out_channels, sources: Vec::new(), max_lag_frames }
    }

    pub fn out_channels(&self) -> usize {
        self.out_channels
    }

    /// Adds a source and returns its index.
    pub fn add_source(&mut self, channels: usize, gain: f32) -> usize {
        assert!(channels == 1 || channels == 2);
        self.sources.push(Source { channels, gain, buf: VecDeque::new(), muted: false });
        self.sources.len() - 1
    }

    pub fn source_count(&self) -> usize {
        self.sources.len()
    }

    pub fn set_gain(&mut self, src: usize, gain: f32) {
        if let Some(s) = self.sources.get_mut(src) {
            s.gain = gain.clamp(0.0, 4.0);
        }
    }

    /// A muted source still feeds the timeline but contributes silence.
    pub fn set_muted(&mut self, src: usize, muted: bool) {
        if let Some(s) = self.sources.get_mut(src) {
            s.muted = muted;
        }
    }

    /// Drops everything buffered (used on pause, so audio from before the
    /// pause doesn't play after it).
    pub fn clear(&mut self) {
        for s in &mut self.sources {
            s.buf.clear();
        }
    }

    pub fn push(&mut self, src: usize, pcm: &[i16]) {
        let out_ch = self.out_channels;
        let Some(s) = self.sources.get_mut(src) else { return };
        match (s.channels, out_ch) {
            (a, b) if a == b => s.buf.extend(pcm.iter().copied()),
            (1, 2) => {
                for &v in pcm {
                    s.buf.push_back(v);
                    s.buf.push_back(v);
                }
            }
            (2, 1) => {
                for pair in pcm.chunks_exact(2) {
                    s.buf.push_back(((pair[0] as i32 + pair[1] as i32) / 2) as i16);
                }
            }
            _ => unreachable!(),
        }
        // Keep memory bounded if nobody pulls (about 10 s at 48 kHz stereo).
        let cap = 48_000 * 2 * 10;
        while s.buf.len() > cap {
            s.buf.pop_front();
        }
    }

    /// Returns one mixed frame of `frame_len` sample frames (so
    /// `frame_len * out_channels` values), or `None` if not enough audio yet.
    pub fn pull(&mut self, frame_len: usize) -> Option<Vec<i16>> {
        if self.sources.is_empty() {
            return None;
        }
        let need = frame_len * self.out_channels;
        let most = self.sources.iter().map(|s| s.buf.len()).max().unwrap_or(0);
        let least = self.sources.iter().map(|s| s.buf.len()).min().unwrap_or(0);
        let lag_limit = need + self.max_lag_frames * self.out_channels;
        if least < need && most < lag_limit {
            return None;
        }
        if most < need {
            return None;
        }
        let mut acc = vec![0f32; need];
        for s in &mut self.sources {
            let take = need.min(s.buf.len());
            let gain = if s.muted { 0.0 } else { s.gain };
            for (i, v) in s.buf.drain(..take).enumerate() {
                acc[i] += v as f32 * gain;
            }
        }
        let active = self.sources.iter().filter(|s| !s.muted).count().max(1) as f32;
        Some(acc.into_iter().map(|v| soft_clip(v, active)).collect())
    }
}

/// Soft limiter: linear up to 80 % of full scale, then a smooth knee, so two
/// loud sources don't produce harsh clipping.
fn soft_clip(v: f32, _active: f32) -> i16 {
    const FULL: f32 = 32767.0;
    const KNEE: f32 = 0.8 * FULL;
    let a = v.abs();
    let out = if a <= KNEE {
        a
    } else {
        let over = (a - KNEE) / (FULL - KNEE);
        KNEE + (FULL - KNEE) * (over / (1.0 + over))
    };
    (out.min(FULL) * v.signum()) as i16
}

/// Converts little-endian PCM bytes to samples.
pub fn bytes_to_i16(bytes: &[u8]) -> Vec<i16> {
    bytes.chunks_exact(2).map(|b| i16::from_le_bytes([b[0], b[1]])).collect()
}

/// Peak level of a frame in 0..=1, for the level meter.
pub fn peak(pcm: &[i16]) -> f32 {
    pcm.iter().map(|v| (*v as i32).unsigned_abs()).max().unwrap_or(0) as f32 / 32768.0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn single_source_passthrough() {
        let mut m = Mixer::new(2, 4);
        let s = m.add_source(2, 1.0);
        m.push(s, &[100, -100, 200, -200]);
        assert_eq!(m.pull(2), Some(vec![100, -100, 200, -200]));
        assert_eq!(m.pull(1), None);
    }

    #[test]
    fn mono_is_upmixed() {
        let mut m = Mixer::new(2, 4);
        let s = m.add_source(1, 1.0);
        m.push(s, &[5, 6]);
        assert_eq!(m.pull(2), Some(vec![5, 5, 6, 6]));
    }

    #[test]
    fn stereo_is_downmixed() {
        let mut m = Mixer::new(1, 4);
        let s = m.add_source(2, 1.0);
        m.push(s, &[10, 20, -10, -30]);
        assert_eq!(m.pull(2), Some(vec![15, -20]));
    }

    #[test]
    fn two_sources_are_summed_and_waited_for() {
        let mut m = Mixer::new(1, 100);
        let a = m.add_source(1, 1.0);
        let b = m.add_source(1, 1.0);
        m.push(a, &[1000, 1000]);
        assert_eq!(m.pull(2), None, "waits for the second source");
        m.push(b, &[500, -500]);
        assert_eq!(m.pull(2), Some(vec![1500, 500]));
    }

    #[test]
    fn lagging_source_is_padded() {
        let mut m = Mixer::new(1, 4);
        let a = m.add_source(1, 1.0);
        let _b = m.add_source(1, 1.0);
        m.push(a, &[7; 6]);
        assert_eq!(m.pull(2), Some(vec![7, 7]), "6 >= 2 + 4 lag");
    }

    #[test]
    fn mute_and_gain() {
        let mut m = Mixer::new(1, 0);
        let a = m.add_source(1, 2.0);
        let b = m.add_source(1, 1.0);
        m.set_muted(b, true);
        m.push(a, &[100]);
        m.push(b, &[9999]);
        assert_eq!(m.pull(1), Some(vec![200]));
    }

    #[test]
    fn loud_mix_does_not_wrap() {
        let mut m = Mixer::new(1, 0);
        let a = m.add_source(1, 1.0);
        let b = m.add_source(1, 1.0);
        m.push(a, &[30000, -30000]);
        m.push(b, &[30000, -30000]);
        let out = m.pull(2).unwrap();
        assert!(out[0] > 26000 && out[0] <= 32767);
        assert!(out[1] < -26000);
    }

    #[test]
    fn helpers() {
        assert_eq!(bytes_to_i16(&[1, 0, 0xff, 0xff]), vec![1, -1]);
        assert!((peak(&[0, -16384, 100]) - 0.5).abs() < 1e-3);
        let mut m = Mixer::new(2, 0);
        let s = m.add_source(2, 1.0);
        m.push(s, &[1, 2]);
        m.clear();
        assert_eq!(m.pull(1), None);
    }
}
