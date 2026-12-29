//! Maps raw monotonic timestamps (microseconds) to recording time, leaving out
//! the time spent paused. Used for both the video and the audio track so they
//! stay in sync across pause and resume.

#[derive(Debug, Default, Clone)]
pub struct PauseClock {
    start_us: Option<i64>,
    paused_since: Option<i64>,
    /// Finished pauses as (start, end) in raw time, in order.
    pauses: Vec<(i64, i64)>,
}

impl PauseClock {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn start(&mut self, now_us: i64) {
        if self.start_us.is_none() {
            self.start_us = Some(now_us);
        }
    }

    pub fn started(&self) -> bool {
        self.start_us.is_some()
    }

    pub fn is_paused(&self) -> bool {
        self.paused_since.is_some()
    }

    pub fn pause(&mut self, now_us: i64) {
        if self.start_us.is_some() && self.paused_since.is_none() {
            self.paused_since = Some(now_us);
        }
    }

    pub fn resume(&mut self, now_us: i64) {
        if let Some(p) = self.paused_since.take() {
            if now_us > p {
                self.pauses.push((p, now_us));
            }
        }
    }

    /// Recording time for a raw timestamp, or `None` if the timestamp is
    /// before the start or inside a pause.
    pub fn map(&self, raw_us: i64) -> Option<i64> {
        let start = self.start_us?;
        if raw_us < start {
            return None;
        }
        if let Some(p) = self.paused_since {
            if raw_us >= p {
                return None;
            }
        }
        let mut paused = 0i64;
        for &(a, b) in &self.pauses {
            if raw_us >= b {
                paused += b - a;
            } else if raw_us >= a {
                return None;
            } else {
                break;
            }
        }
        Some(raw_us - start - paused)
    }

    /// Recorded length so far (excludes pauses).
    pub fn elapsed(&self, now_us: i64) -> i64 {
        let Some(start) = self.start_us else { return 0 };
        let end = self.paused_since.unwrap_or(now_us);
        let paused: i64 = self.pauses.iter().map(|(a, b)| b - a).sum();
        (end - start - paused).max(0)
    }
}

/// Keeps a track's timestamps strictly increasing, as the MP4 writer needs.
#[derive(Debug, Default, Clone)]
pub struct Monotonic {
    last: Option<i64>,
}

impl Monotonic {
    pub fn next(&mut self, t: i64) -> i64 {
        let v = match self.last {
            Some(l) if t <= l => l + 1,
            _ => t,
        };
        self.last = Some(v);
        v
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn maps_without_pause() {
        let mut c = PauseClock::new();
        assert_eq!(c.map(5), None);
        c.start(1_000);
        assert_eq!(c.map(999), None);
        assert_eq!(c.map(1_000), Some(0));
        assert_eq!(c.map(3_500), Some(2_500));
    }

    #[test]
    fn skips_paused_time() {
        let mut c = PauseClock::new();
        c.start(0);
        c.pause(10_000);
        assert!(c.is_paused());
        assert_eq!(c.map(9_000), Some(9_000));
        assert_eq!(c.map(12_000), None);
        assert_eq!(c.elapsed(50_000), 10_000);
        c.resume(30_000);
        assert_eq!(c.map(30_000), Some(10_000));
        assert_eq!(c.map(31_000), Some(11_000));
        assert_eq!(c.map(20_000), None);
        c.pause(40_000);
        c.resume(45_000);
        assert_eq!(c.map(46_000), Some(21_000));
        assert_eq!(c.elapsed(46_000), 21_000);
    }

    #[test]
    fn double_pause_and_resume_are_ignored() {
        let mut c = PauseClock::new();
        c.pause(5); // not started
        assert!(!c.is_paused());
        c.start(0);
        c.resume(10); // not paused
        c.pause(100);
        c.pause(200);
        c.resume(300);
        assert_eq!(c.map(300), Some(100));
    }

    #[test]
    fn monotonic_never_repeats() {
        let mut m = Monotonic::default();
        assert_eq!(m.next(10), 10);
        assert_eq!(m.next(10), 11);
        assert_eq!(m.next(5), 12);
        assert_eq!(m.next(100), 100);
    }
}
