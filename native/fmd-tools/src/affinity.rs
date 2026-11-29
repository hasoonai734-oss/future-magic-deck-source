//! sched_{get,set}affinity / {get,set}priority as `os.*` does them.
use std::collections::BTreeSet;

pub type Cpus = BTreeSet<usize>;

fn err() -> std::io::Error {
    std::io::Error::last_os_error()
}

pub fn get(tid: i64) -> std::io::Result<Cpus> {
    // SAFETY: cpu_set_t is plain data; the kernel fills it.
    unsafe {
        let mut set: libc::cpu_set_t = std::mem::zeroed();
        if libc::sched_getaffinity(tid as libc::pid_t, std::mem::size_of::<libc::cpu_set_t>(), &mut set) != 0 {
            return Err(err());
        }
        Ok((0..libc::CPU_SETSIZE as usize).filter(|c| libc::CPU_ISSET(*c, &set)).collect())
    }
}

pub fn set(tid: i64, cpus: &Cpus) -> std::io::Result<()> {
    // SAFETY: as above.
    unsafe {
        let mut set: libc::cpu_set_t = std::mem::zeroed();
        for &c in cpus {
            if c >= libc::CPU_SETSIZE as usize {
                return Err(std::io::Error::from_raw_os_error(libc::EINVAL));
            }
            libc::CPU_SET(c, &mut set);
        }
        if libc::sched_setaffinity(tid as libc::pid_t, std::mem::size_of::<libc::cpu_set_t>(), &set) != 0 {
            return Err(err());
        }
    }
    Ok(())
}

pub fn getpriority(tid: i64) -> std::io::Result<i32> {
    // SAFETY: errno is reset first, as getpriority may legitimately return -1.
    unsafe {
        *libc::__errno_location() = 0;
        let v = libc::getpriority(libc::PRIO_PROCESS, tid as libc::id_t);
        if v == -1 && *libc::__errno_location() != 0 {
            return Err(err());
        }
        Ok(v)
    }
}

pub fn setpriority(tid: i64, nice: i32) -> std::io::Result<()> {
    // SAFETY: plain syscall.
    if unsafe { libc::setpriority(libc::PRIO_PROCESS, tid as libc::id_t, nice) } != 0 {
        return Err(err());
    }
    Ok(())
}

/// `os.cpu_count()`
pub fn cpu_count() -> usize {
    // SAFETY: sysconf query.
    let n = unsafe { libc::sysconf(libc::_SC_NPROCESSORS_CONF) };
    if n > 0 { n as usize } else { 0 }
}
