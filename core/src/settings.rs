//! Turns the user's recording settings and the screen size into encoder
//! settings, plus small helpers (file names, size estimates).

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Orientation {
    Auto,
    Portrait,
    Landscape,
}

impl Orientation {
    pub fn from_i32(v: i32) -> Self {
        match v {
            1 => Orientation::Portrait,
            2 => Orientation::Landscape,
            _ => Orientation::Auto,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct EncodeConfig {
    pub width: i32,
    pub height: i32,
    pub fps: i32,
    pub bitrate: i32,
    pub iframe_interval_s: i32,
}

/// `short_side` is the wanted size of the shorter edge (1080, 720 ...), or 0
/// for the screen's own size. `bitrate_kbps` 0 means automatic.
pub fn compute(
    screen_w: i32,
    screen_h: i32,
    short_side: i32,
    fps: i32,
    bitrate_kbps: i32,
    orientation: Orientation,
) -> EncodeConfig {
    let (mut w, mut h) = (screen_w.max(2), screen_h.max(2));
    match orientation {
        Orientation::Portrait if w > h => std::mem::swap(&mut w, &mut h),
        Orientation::Landscape if h > w => std::mem::swap(&mut w, &mut h),
        _ => {}
    }
    let short = w.min(h);
    if short_side > 0 && short_side < short {
        let scale = short_side as f64 / short as f64;
        w = (w as f64 * scale).round() as i32;
        h = (h as f64 * scale).round() as i32;
    }
    let w = even(w);
    let h = even(h);
    let fps = fps.clamp(1, 120);
    let bitrate = if bitrate_kbps > 0 {
        bitrate_kbps.saturating_mul(1000)
    } else {
        auto_bitrate(w, h, fps)
    };
    EncodeConfig { width: w, height: h, fps, bitrate, iframe_interval_s: 1 }
}

/// Settings to try, best first. Some hardware encoders refuse sizes that are
/// not multiples of 16, or very large sizes, so the recorder walks this list
/// until one configures.
pub fn candidates(c: EncodeConfig) -> Vec<EncodeConfig> {
    let mut out = vec![c];
    let a16 = EncodeConfig { width: align_down(c.width, 16), height: align_down(c.height, 16), ..c };
    if a16 != c {
        out.push(a16);
    }
    let short = c.width.min(c.height);
    for target in [1080, 720] {
        if short > target {
            let s = target as f64 / short as f64;
            let w = align_down((c.width as f64 * s) as i32, 16);
            let h = align_down((c.height as f64 * s) as i32, 16);
            let fps = c.fps.min(30);
            let cfg = EncodeConfig { width: w, height: h, fps, bitrate: auto_bitrate(w, h, fps).min(c.bitrate), ..c };
            if !out.contains(&cfg) {
                out.push(cfg);
            }
        }
    }
    out
}

/// About 0.12 bits per pixel at 30 fps, growing more slowly than the frame
/// rate, kept between 1 and 40 Mbps.
pub fn auto_bitrate(w: i32, h: i32, fps: i32) -> i32 {
    let pixels = w as f64 * h as f64;
    let rate = pixels * 30.0 * 0.12 * (fps as f64 / 30.0).powf(0.75);
    rate.clamp(1_000_000.0, 40_000_000.0) as i32
}

/// Megabytes per minute for a video bitrate plus an audio bitrate.
pub fn mb_per_minute(video_bps: i32, audio_bps: i32) -> f64 {
    (video_bps as f64 + audio_bps as f64) * 60.0 / 8.0 / 1_000_000.0
}

fn even(v: i32) -> i32 {
    (v / 2 * 2).max(2)
}

fn align_down(v: i32, a: i32) -> i32 {
    (v / a * a).max(a)
}

/// "Screen_2026-12-29_10-15-30" for a Unix time and the local offset.
pub fn file_stem(prefix: &str, unix_secs: i64, utc_offset_secs: i64) -> String {
    let t = unix_secs + utc_offset_secs;
    let days = t.div_euclid(86_400);
    let secs = t.rem_euclid(86_400);
    let (y, m, d) = civil_from_days(days);
    format!(
        "{}_{:04}-{:02}-{:02}_{:02}-{:02}-{:02}",
        prefix,
        y,
        m,
        d,
        secs / 3600,
        secs % 3600 / 60,
        secs % 60
    )
}

/// Howard Hinnant's days-to-civil algorithm.
fn civil_from_days(z: i64) -> (i64, u32, u32) {
    let z = z + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let m = if mp < 10 { mp + 3 } else { mp - 9 } as u32;
    (if m <= 2 { y + 1 } else { y }, m, d)
}

/// Makes a user-typed name safe as a file name (keeps Arabic letters).
pub fn sanitize_name(name: &str) -> String {
    let cleaned: String = name
        .trim()
        .chars()
        .map(|c| if c.is_control() || "/\\:*?\"<>|".contains(c) { '_' } else { c })
        .collect();
    let cleaned = cleaned.trim_matches(|c| c == '.' || c == ' ').to_string();
    let mut out: String = cleaned.chars().take(100).collect();
    if out.is_empty() {
        out.push_str("recording");
    }
    out
}

/// "1:05:09" or "4:07" for a duration in milliseconds.
pub fn format_duration(ms: i64) -> String {
    let s = ms.max(0) / 1000;
    let (h, m, s) = (s / 3600, s % 3600 / 60, s % 60);
    if h > 0 {
        format!("{}:{:02}:{:02}", h, m, s)
    } else {
        format!("{}:{:02}", m, s)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn native_size_kept() {
        let c = compute(1080, 2400, 0, 30, 0, Orientation::Auto);
        assert_eq!((c.width, c.height, c.fps), (1080, 2400, 30));
        assert!(c.bitrate > 5_000_000 && c.bitrate < 12_000_000, "{}", c.bitrate);
    }

    #[test]
    fn scaled_to_720() {
        let c = compute(1440, 3200, 720, 60, 8000, Orientation::Auto);
        assert_eq!((c.width, c.height), (720, 1600));
        assert_eq!(c.bitrate, 8_000_000);
    }

    #[test]
    fn never_upscales() {
        let c = compute(720, 1280, 1080, 30, 0, Orientation::Auto);
        assert_eq!((c.width, c.height), (720, 1280));
    }

    #[test]
    fn orientation_forced() {
        let c = compute(1080, 2400, 0, 30, 0, Orientation::Landscape);
        assert_eq!((c.width, c.height), (2400, 1080));
        let c = compute(2400, 1080, 0, 30, 0, Orientation::Portrait);
        assert_eq!((c.width, c.height), (1080, 2400));
    }

    #[test]
    fn sizes_are_even() {
        let c = compute(1081, 2341, 0, 30, 0, Orientation::Auto);
        assert_eq!(c.width % 2, 0);
        assert_eq!(c.height % 2, 0);
    }

    #[test]
    fn candidate_list() {
        let c = compute(1440, 3120, 0, 60, 0, Orientation::Auto);
        let list = candidates(c);
        assert_eq!(list[0], c);
        assert!(list.iter().skip(1).all(|x| x.width % 16 == 0 && x.height % 16 == 0));
        assert!(list.iter().any(|x| x.width.min(x.height) <= 720));
        assert!(list.last().unwrap().fps <= 30);
    }

    #[test]
    fn bitrate_bounds() {
        assert_eq!(auto_bitrate(10, 10, 30), 1_000_000);
        assert_eq!(auto_bitrate(4000, 4000, 120), 40_000_000);
        assert!((mb_per_minute(8_000_000, 128_000) - 60.96).abs() < 0.01);
    }

    #[test]
    fn file_names() {
        // 2026-12-29 10:15:30 in Riyadh (UTC+3) is 07:15:30 UTC.
        let unix = 1_798_528_530; // 2026-12-29T07:15:30Z
        assert_eq!(file_stem("Screen", unix, 3 * 3600), "Screen_2026-12-29_10-15-30");
        assert_eq!(file_stem("S", 0, 0), "S_1970-01-01_00-00-00");
        assert_eq!(file_stem("S", 951_782_400, 0), "S_2000-02-29_00-00-00");
    }

    #[test]
    fn names_sanitized() {
        assert_eq!(sanitize_name("  my/vid:1  "), "my_vid_1");
        assert_eq!(sanitize_name("تسجيل الشاشة"), "تسجيل الشاشة");
        assert_eq!(sanitize_name(" .. "), "recording");
    }

    #[test]
    fn durations() {
        assert_eq!(format_duration(0), "0:00");
        assert_eq!(format_duration(247_000), "4:07");
        assert_eq!(format_duration(3_909_000), "1:05:09");
    }
}
