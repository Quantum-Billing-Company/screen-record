use std::ffi::{c_char, CStr, CString};

use ndk_sys::{AMediaFormat, AMediaFormat_delete, AMediaFormat_getInt32, AMediaFormat_getInt64, AMediaFormat_getString, AMediaFormat_new, AMediaFormat_setInt32, AMediaFormat_setString};

pub fn log(prio: i32, msg: &str) {
    let tag = c"QRecCore";
    let text = CString::new(msg.replace('\0', " ")).unwrap_or_default();
    unsafe {
        ndk_sys::__android_log_write(prio as _, tag.as_ptr(), text.as_ptr());
    }
}

pub fn info(msg: &str) {
    log(4, msg);
}

pub fn warn(msg: &str) {
    log(5, msg);
}

/// CLOCK_MONOTONIC in microseconds, the clock surface frames are stamped with.
pub fn now_us() -> i64 {
    let mut ts = libc::timespec { tv_sec: 0, tv_nsec: 0 };
    unsafe {
        libc::clock_gettime(libc::CLOCK_MONOTONIC, &mut ts);
    }
    ts.tv_sec as i64 * 1_000_000 + ts.tv_nsec as i64 / 1000
}

/// Owned AMediaFormat.
pub struct Format(pub *mut AMediaFormat);

impl Format {
    pub fn new() -> Self {
        Format(unsafe { AMediaFormat_new() })
    }
    pub fn from_raw(p: *mut AMediaFormat) -> Option<Self> {
        if p.is_null() {
            None
        } else {
            Some(Format(p))
        }
    }
    pub fn set_i32(&self, key: &CStr, v: i32) -> &Self {
        unsafe { AMediaFormat_setInt32(self.0, key.as_ptr(), v) };
        self
    }
    pub fn set_str(&self, key: &CStr, v: &CStr) -> &Self {
        unsafe { AMediaFormat_setString(self.0, key.as_ptr(), v.as_ptr()) };
        self
    }
    pub fn get_i32(&self, key: &CStr) -> Option<i32> {
        let mut v = 0i32;
        if unsafe { AMediaFormat_getInt32(self.0, key.as_ptr(), &mut v) } {
            Some(v)
        } else {
            None
        }
    }
    #[allow(dead_code)]
    pub fn get_i64(&self, key: &CStr) -> Option<i64> {
        let mut v = 0i64;
        if unsafe { AMediaFormat_getInt64(self.0, key.as_ptr(), &mut v) } {
            Some(v)
        } else {
            None
        }
    }
    pub fn get_str(&self, key: &CStr) -> Option<String> {
        let mut p: *const c_char = std::ptr::null();
        if unsafe { AMediaFormat_getString(self.0, key.as_ptr(), &mut p) } && !p.is_null() {
            Some(unsafe { CStr::from_ptr(p) }.to_string_lossy().into_owned())
        } else {
            None
        }
    }
}

impl Drop for Format {
    fn drop(&mut self) {
        if !self.0.is_null() {
            unsafe { AMediaFormat_delete(self.0) };
        }
    }
}

/// Size of the file behind a descriptor.
pub fn fd_len(fd: i32) -> i64 {
    let mut st: libc::stat = unsafe { std::mem::zeroed() };
    if unsafe { libc::fstat(fd, &mut st) } == 0 {
        st.st_size as i64
    } else {
        -1
    }
}
