//! Animated GIF encoder tuned for screen recordings.
//!
//! * Each frame gets its own palette (median cut, up to 255 colours).
//! * Only the rectangle that changed since the previous frame is stored, and
//!   unchanged pixels inside it are transparent, which keeps files small for
//!   mostly static screens.
//! * Identical frames are merged into one longer frame.

use std::collections::HashMap;
use std::io::{self, Write};

const TOLERANCE: i32 = 6;

pub struct GifWriter<W: Write> {
    w: W,
    width: u16,
    height: u16,
    delay_cs: u16,
    canvas: Option<Vec<[u8; 3]>>,
    pending: Option<(Vec<u8>, u16, Option<u8>)>, // (image data, delay, transparent index)
    frames: u32,
}

impl<W: Write> GifWriter<W> {
    pub fn new(mut w: W, width: u16, height: u16, delay_cs: u16, repeat: bool) -> io::Result<Self> {
        assert!(width > 0 && height > 0);
        w.write_all(b"GIF89a")?;
        w.write_all(&width.to_le_bytes())?;
        w.write_all(&height.to_le_bytes())?;
        w.write_all(&[0x70, 0, 0])?; // no global table, 8-bit colour resolution
        if repeat {
            w.write_all(&[0x21, 0xFF, 0x0B])?;
            w.write_all(b"NETSCAPE2.0")?;
            w.write_all(&[0x03, 0x01, 0x00, 0x00, 0x00])?;
        }
        Ok(Self { w, width, height, delay_cs: delay_cs.max(2), canvas: None, pending: None, frames: 0 })
    }

    pub fn frames(&self) -> u32 {
        self.frames
    }

    /// Adds one frame of RGBA pixels (width * height * 4 bytes).
    pub fn add_frame_rgba(&mut self, rgba: &[u8]) -> io::Result<()> {
        let (w, h) = (self.width as usize, self.height as usize);
        if rgba.len() < w * h * 4 {
            return Err(io::Error::new(io::ErrorKind::InvalidInput, "frame too small"));
        }
        let px: Vec<[u8; 3]> = rgba.chunks_exact(4).take(w * h).map(|p| [p[0], p[1], p[2]]).collect();

        let (x0, y0, x1, y1, transparent) = match &self.canvas {
            None => (0, 0, w - 1, h - 1, false),
            Some(prev) => match changed_box(prev, &px, w, h) {
                None => {
                    if let Some(p) = &mut self.pending {
                        p.1 = p.1.saturating_add(self.delay_cs);
                    }
                    self.frames += 1;
                    return Ok(());
                }
                Some((a, b, c, d)) => (a, b, c, d, true),
            },
        };
        let (rw, rh) = (x1 - x0 + 1, y1 - y0 + 1);

        // Pixels that must be drawn.
        let mut changed = Vec::with_capacity(rw * rh);
        let mut mask = vec![true; rw * rh];
        for y in 0..rh {
            for x in 0..rw {
                let i = (y0 + y) * w + x0 + x;
                let keep = match &self.canvas {
                    Some(prev) if transparent => !differs(prev[i], px[i]),
                    _ => false,
                };
                if keep {
                    mask[y * rw + x] = false;
                } else {
                    changed.push(px[i]);
                }
            }
        }
        let max_colors = if transparent { 255 } else { 256 };
        let palette = median_cut(&changed, max_colors);
        let trans_index = palette.len() as u8; // only used when transparent
        let table_len = (palette.len() + transparent as usize).max(2).next_power_of_two();
        let bits = table_len.trailing_zeros().max(1) as u8;

        let mut lookup = Nearest::new(&palette);
        let canvas = self.canvas.get_or_insert_with(|| vec![[0, 0, 0]; w * h]);
        let mut indices = Vec::with_capacity(rw * rh);
        for y in 0..rh {
            for x in 0..rw {
                let i = (y0 + y) * w + x0 + x;
                if mask[y * rw + x] {
                    let k = lookup.index(px[i]);
                    canvas[i] = palette[k as usize];
                    indices.push(k);
                } else {
                    indices.push(trans_index);
                }
            }
        }

        let mut img = Vec::new();
        img.push(0x2C);
        img.extend_from_slice(&(x0 as u16).to_le_bytes());
        img.extend_from_slice(&(y0 as u16).to_le_bytes());
        img.extend_from_slice(&(rw as u16).to_le_bytes());
        img.extend_from_slice(&(rh as u16).to_le_bytes());
        img.push(0x80 | (bits - 1)); // local colour table
        for i in 0..table_len {
            let c = palette.get(i).copied().unwrap_or([0, 0, 0]);
            img.extend_from_slice(&c);
        }
        let min_code = bits.max(2);
        img.push(min_code);
        let data = lzw_encode(&indices, min_code);
        for chunk in data.chunks(255) {
            img.push(chunk.len() as u8);
            img.extend_from_slice(chunk);
        }
        img.push(0);

        self.flush_pending()?;
        self.pending = Some((img, self.delay_cs, transparent.then_some(trans_index)));
        self.frames += 1;
        Ok(())
    }

    fn flush_pending(&mut self) -> io::Result<()> {
        if let Some((img, delay, trans)) = self.pending.take() {
            // Graphic control: disposal 1 (keep), optional transparency.
            let packed = 0x04 | trans.is_some() as u8;
            self.w.write_all(&[0x21, 0xF9, 0x04, packed])?;
            self.w.write_all(&delay.to_le_bytes())?;
            self.w.write_all(&[trans.unwrap_or(0), 0x00])?;
            self.w.write_all(&img)?;
        }
        Ok(())
    }

    pub fn finish(mut self) -> io::Result<W> {
        self.flush_pending()?;
        self.w.write_all(&[0x3B])?;
        self.w.flush()?;
        Ok(self.w)
    }
}

fn differs(a: [u8; 3], b: [u8; 3]) -> bool {
    (a[0] as i32 - b[0] as i32).abs() > TOLERANCE
        || (a[1] as i32 - b[1] as i32).abs() > TOLERANCE
        || (a[2] as i32 - b[2] as i32).abs() > TOLERANCE
}

fn changed_box(prev: &[[u8; 3]], cur: &[[u8; 3]], w: usize, h: usize) -> Option<(usize, usize, usize, usize)> {
    let (mut x0, mut y0, mut x1, mut y1) = (usize::MAX, usize::MAX, 0, 0);
    for y in 0..h {
        for x in 0..w {
            let i = y * w + x;
            if differs(prev[i], cur[i]) {
                x0 = x0.min(x);
                y0 = y0.min(y);
                x1 = x1.max(x);
                y1 = y1.max(y);
            }
        }
    }
    if x0 == usize::MAX {
        None
    } else {
        Some((x0, y0, x1, y1))
    }
}

/// Median-cut colour quantiser. Returns at most `max` colours (at least 1).
pub fn median_cut(px: &[[u8; 3]], max: usize) -> Vec<[u8; 3]> {
    if px.is_empty() {
        return vec![[0, 0, 0]];
    }
    // Sample big frames so quantising stays fast.
    let step = (px.len() / 60_000).max(1);
    let sample: Vec<[u8; 3]> = px.iter().step_by(step).copied().collect();
    let mut boxes: Vec<Vec<[u8; 3]>> = vec![sample];
    while boxes.len() < max {
        // Split the box with the widest channel range (weighted by size).
        let mut best = None;
        let mut best_score = 0u64;
        for (i, b) in boxes.iter().enumerate() {
            if b.len() < 2 {
                continue;
            }
            let (ch, range) = widest(b);
            let score = range as u64 * (b.len() as u64).max(1);
            if range > 0 && score > best_score {
                best_score = score;
                best = Some((i, ch));
            }
        }
        let Some((i, ch)) = best else { break };
        let mut b = boxes.swap_remove(i);
        b.sort_unstable_by_key(|c| c[ch]);
        let mid = b.len() / 2;
        let hi = b.split_off(mid);
        boxes.push(b);
        boxes.push(hi);
    }
    let mut pal: Vec<[u8; 3]> = boxes
        .iter()
        .filter(|b| !b.is_empty())
        .map(|b| {
            let mut s = [0u64; 3];
            for c in b {
                for k in 0..3 {
                    s[k] += c[k] as u64;
                }
            }
            let n = b.len() as u64;
            [(s[0] / n) as u8, (s[1] / n) as u8, (s[2] / n) as u8]
        })
        .collect();
    pal.sort_unstable();
    pal.dedup();
    pal
}

fn widest(b: &[[u8; 3]]) -> (usize, u8) {
    let mut lo = [255u8; 3];
    let mut hi = [0u8; 3];
    for c in b {
        for k in 0..3 {
            lo[k] = lo[k].min(c[k]);
            hi[k] = hi[k].max(c[k]);
        }
    }
    let r = [hi[0] - lo[0], hi[1] - lo[1], hi[2] - lo[2]];
    let ch = if r[0] >= r[1] && r[0] >= r[2] { 0 } else if r[1] >= r[2] { 1 } else { 2 };
    (ch, r[ch])
}

/// Nearest palette colour with a cache keyed by 5-bit-per-channel colour.
struct Nearest<'a> {
    pal: &'a [[u8; 3]],
    cache: HashMap<u16, u8>,
}

impl<'a> Nearest<'a> {
    fn new(pal: &'a [[u8; 3]]) -> Self {
        Self { pal, cache: HashMap::with_capacity(4096) }
    }

    fn index(&mut self, c: [u8; 3]) -> u8 {
        let key = ((c[0] as u16 >> 3) << 10) | ((c[1] as u16 >> 3) << 5) | (c[2] as u16 >> 3);
        if let Some(&i) = self.cache.get(&key) {
            return i;
        }
        let mut best = 0usize;
        let mut best_d = i32::MAX;
        for (i, p) in self.pal.iter().enumerate() {
            let d = sq(c[0], p[0]) * 2 + sq(c[1], p[1]) * 4 + sq(c[2], p[2]) * 3;
            if d < best_d {
                best_d = d;
                best = i;
            }
        }
        self.cache.insert(key, best as u8);
        best as u8
    }
}

fn sq(a: u8, b: u8) -> i32 {
    let d = a as i32 - b as i32;
    d * d
}

/// GIF-flavoured LZW with variable code size up to 12 bits.
pub fn lzw_encode(indices: &[u8], min_code: u8) -> Vec<u8> {
    let clear = 1u16 << min_code;
    let eoi = clear + 1;
    let mut out = BitWriter::default();
    let mut dict: HashMap<(u16, u8), u16> = HashMap::with_capacity(4096);
    let mut size = min_code + 1;
    let mut next = eoi + 1;
    out.write(clear, size);
    let mut iter = indices.iter();
    let Some(&first) = iter.next() else {
        out.write(eoi, size);
        return out.finish();
    };
    let mut prefix = first as u16;
    for &k in iter {
        if let Some(&code) = dict.get(&(prefix, k)) {
            prefix = code;
            continue;
        }
        out.write(prefix, size);
        if next < 4096 {
            dict.insert((prefix, k), next);
            if next == (1 << size) && size < 12 {
                size += 1;
            }
            next += 1;
        } else {
            out.write(clear, size);
            dict.clear();
            size = min_code + 1;
            next = eoi + 1;
        }
        prefix = k as u16;
    }
    out.write(prefix, size);
    out.write(eoi, size);
    out.finish()
}

#[derive(Default)]
struct BitWriter {
    bytes: Vec<u8>,
    acc: u32,
    n: u8,
}

impl BitWriter {
    fn write(&mut self, code: u16, size: u8) {
        self.acc |= (code as u32) << self.n;
        self.n += size;
        while self.n >= 8 {
            self.bytes.push(self.acc as u8);
            self.acc >>= 8;
            self.n -= 8;
        }
    }
    fn finish(mut self) -> Vec<u8> {
        if self.n > 0 {
            self.bytes.push(self.acc as u8);
        }
        self.bytes
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn frame(w: usize, h: usize, f: impl Fn(usize, usize) -> [u8; 3]) -> Vec<u8> {
        let mut v = Vec::with_capacity(w * h * 4);
        for y in 0..h {
            for x in 0..w {
                let c = f(x, y);
                v.extend_from_slice(&[c[0], c[1], c[2], 255]);
            }
        }
        v
    }

    fn decode(bytes: &[u8]) -> Vec<(Vec<u8>, u16)> {
        let mut opts = gif::DecodeOptions::new();
        opts.set_color_output(gif::ColorOutput::RGBA);
        let mut d = opts.read_info(bytes).unwrap();
        let mut out = Vec::new();
        // Compose frames onto a canvas like a viewer does.
        let (w, h) = (d.width() as usize, d.height() as usize);
        let mut canvas = vec![0u8; w * h * 4];
        while let Some(f) = d.read_next_frame().unwrap() {
            for y in 0..f.height as usize {
                for x in 0..f.width as usize {
                    let s = (y * f.width as usize + x) * 4;
                    if f.buffer[s + 3] == 0 {
                        continue;
                    }
                    let t = ((f.top as usize + y) * w + f.left as usize + x) * 4;
                    canvas[t..t + 4].copy_from_slice(&f.buffer[s..s + 4]);
                }
            }
            out.push((canvas.clone(), f.delay));
        }
        out
    }

    fn close(a: &[u8], b: &[u8], tol: i32) -> bool {
        a.iter().zip(b).all(|(x, y)| (*x as i32 - *y as i32).abs() <= tol)
    }

    #[test]
    fn round_trip_flat_colours_exact() {
        let (w, h) = (40, 30);
        let f1 = frame(w, h, |x, _| if x < 20 { [255, 0, 0] } else { [0, 0, 255] });
        let mut f2 = f1.clone();
        // A white square appears.
        for y in 5..10 {
            for x in 5..10 {
                let i = (y * w + x) * 4;
                f2[i..i + 3].copy_from_slice(&[255, 255, 255]);
            }
        }
        let mut g = GifWriter::new(Vec::new(), w as u16, h as u16, 10, true).unwrap();
        g.add_frame_rgba(&f1).unwrap();
        g.add_frame_rgba(&f1).unwrap(); // identical: merged
        g.add_frame_rgba(&f2).unwrap();
        assert_eq!(g.frames(), 3);
        let bytes = g.finish().unwrap();
        let frames = decode(&bytes);
        assert_eq!(frames.len(), 2, "identical frames merged");
        assert_eq!(frames[0].1, 20, "merged delay");
        assert!(close(&frames[0].0, &f1, 0));
        assert!(close(&frames[1].0, &f2, 0));
    }

    #[test]
    fn gradient_is_close() {
        let (w, h) = (64, 64);
        let f = frame(w, h, |x, y| [(x * 4) as u8, (y * 4) as u8, 128]);
        let mut g = GifWriter::new(Vec::new(), w as u16, h as u16, 5, false).unwrap();
        g.add_frame_rgba(&f).unwrap();
        let frames = decode(&g.finish().unwrap());
        assert_eq!(frames.len(), 1);
        assert!(close(&frames[0].0, &f, 24));
    }

    #[test]
    fn noisy_frames_round_trip() {
        // Many colours over several frames exercises dictionary resets.
        let (w, h) = (120, 90);
        let mut seed = 12345u32;
        let mut rnd = move || {
            seed ^= seed << 13;
            seed ^= seed >> 17;
            seed ^= seed << 5;
            seed
        };
        let mut g = GifWriter::new(Vec::new(), w as u16, h as u16, 10, true).unwrap();
        let mut last = Vec::new();
        for _ in 0..3 {
            let f: Vec<u8> = (0..w * h).flat_map(|_| { let r = rnd(); [r as u8, (r >> 8) as u8, (r >> 16) as u8, 255] }).collect();
            g.add_frame_rgba(&f).unwrap();
            last = f;
        }
        let frames = decode(&g.finish().unwrap());
        assert_eq!(frames.len(), 3);
        // Random colours can't all fit 255 entries; just check it decodes and is roughly right.
        let err: i64 = frames[2].0.iter().zip(&last).map(|(a, b)| (*a as i64 - *b as i64).abs()).sum();
        assert!(err / (w * h * 4) as i64 <= 40, "mean error {}", err / (w * h * 4) as i64);
    }

    #[test]
    fn lzw_small() {
        assert!(!lzw_encode(&[], 2).is_empty());
        assert!(!lzw_encode(&[0, 1, 2, 3, 0, 1], 2).is_empty());
        assert_eq!(median_cut(&[], 10), vec![[0, 0, 0]]);
        assert_eq!(median_cut(&[[1, 2, 3]; 50], 10), vec![[1, 2, 3]]);
    }
}
