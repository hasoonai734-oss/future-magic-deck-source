//! Python-style signal handling for the ported daemons: handlers only record the signal; the main
//! loop notices it after the current step (CPython runs a handler between bytecodes) or when a
//! sleep is interrupted.
use std::sync::atomic::{AtomicBool, AtomicI32, Ordering};
use std::time::{Duration, Instant};

static PENDING: [AtomicBool; 65] = [const { AtomicBool::new(false) }; 65];
static LAST: AtomicI32 = AtomicI32::new(0);

extern "C" fn record(signum: i32) {
    if (1..65).contains(&signum) {
        PENDING[signum as usize].store(true, Ordering::SeqCst);
        LAST.store(signum, Ordering::SeqCst);
    }
}

/// `signal.signal(sig, handler)` for each of `signals` (no SA_RESTART, like CPython).
pub fn catch(signals: &[i32]) {
    for &signum in signals {
        // SAFETY: the handler only stores to atomics.
        unsafe {
            let mut sa: libc::sigaction = std::mem::zeroed();
            sa.sa_sigaction = record as *const () as usize;
            libc::sigemptyset(&mut sa.sa_mask);
            libc::sigaction(signum, &sa, std::ptr::null_mut());
        }
    }
}

/// `signal.signal(sig, SIG_IGN)`
pub fn ignore(signum: i32) {
    // SAFETY: setting a disposition.
    unsafe { libc::signal(signum, libc::SIG_IGN) };
}

/// The lowest-numbered pending signal, cleared (CPython runs handlers in signal-number order).
pub fn take() -> Option<i32> {
    (1..65).find(|&s| PENDING[s].swap(false, Ordering::SeqCst)).map(|s| s as i32)
}

pub fn any_pending() -> bool {
    PENDING.iter().any(|p| p.load(Ordering::SeqCst))
}

/// `time.sleep(d)`, cut short by a caught signal (returns false then).
pub fn sleep(d: Duration) -> bool {
    let end = Instant::now() + d;
    loop {
        if any_pending() {
            return false;
        }
        let now = Instant::now();
        if now >= end {
            return true;
        }
        let left = end - now;
        let ts = libc::timespec { tv_sec: left.as_secs() as libc::time_t, tv_nsec: left.subsec_nanos() as _ };
        // SAFETY: plain nanosleep; EINTR returns early and we re-check.
        unsafe { libc::nanosleep(&ts, std::ptr::null_mut()) };
    }
}
