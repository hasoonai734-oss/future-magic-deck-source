//! `urllib.parse.urlsplit` (CPython 3.13) as far as the ported tools use it: scheme, netloc and
//! `hostname`, with the same ValueError cases.
use unicode_normalization::UnicodeNormalization;

pub struct Split {
    pub scheme: String,
    pub netloc: String,
}

fn is_scheme_char(c: char) -> bool {
    c.is_ascii_alphanumeric() || matches!(c, '+' | '-' | '.')
}

/// Err is the ValueError message.
pub fn urlsplit(url: &str) -> Result<Split, String> {
    let url = url.trim_start_matches(|c: char| (c as u32) <= 0x20);
    let mut url: String = url.chars().filter(|c| !matches!(c, '\t' | '\r' | '\n')).collect();
    let mut scheme = String::new();
    let mut netloc = String::new();
    if let Some(i) = url.find(':') {
        let first = url.chars().next().expect("non-empty");
        if i > 0 && first.is_ascii_alphabetic() && url[..i].chars().all(is_scheme_char) {
            scheme = url[..i].to_lowercase();
            url = url[i + 1..].to_string();
        }
    }
    if url.starts_with("//") {
        let delim = ['/', '?', '#'].iter().filter_map(|c| url[2..].find(*c).map(|p| p + 2)).min().unwrap_or(url.len());
        netloc = url[2..delim].to_string();
        let (open, close) = (netloc.contains('['), netloc.contains(']'));
        if open != close {
            return Err("Invalid IPv6 URL".into());
        }
        if open && close {
            check_bracketed_netloc(&netloc)?;
        }
    }
    check_netloc(&netloc)?;
    Ok(Split { scheme, netloc })
}

fn check_netloc(netloc: &str) -> Result<(), String> {
    if netloc.is_empty() || netloc.is_ascii() {
        return Ok(());
    }
    let n: String = netloc.chars().filter(|c| !matches!(c, '@' | ':' | '#' | '?')).collect();
    let normal: String = n.nfkc().collect();
    if n == normal {
        return Ok(());
    }
    if normal.chars().any(|c| matches!(c, '/' | '?' | '#' | '@' | ':')) {
        return Err(format!("netloc '{netloc}' contains invalid characters under NFKC normalization"));
    }
    Ok(())
}

fn rpartition_at(netloc: &str) -> &str {
    match netloc.rfind('@') {
        Some(i) => &netloc[i + 1..],
        None => netloc,
    }
}

fn check_bracketed_netloc(netloc: &str) -> Result<(), String> {
    let host_port = rpartition_at(netloc);
    let hostname = match host_port.find('[') {
        Some(b) => {
            if b > 0 {
                return Err("Invalid IPv6 URL".into());
            }
            let bracketed = &host_port[b + 1..];
            let (hostname, port) = match bracketed.find(']') {
                Some(e) => (&bracketed[..e], &bracketed[e + 1..]),
                None => (bracketed, ""),
            };
            if !port.is_empty() && !port.starts_with(':') {
                return Err("Invalid IPv6 URL".into());
            }
            hostname
        }
        None => host_port.split(':').next().unwrap_or(""),
    };
    check_bracketed_host(hostname)
}

fn check_bracketed_host(hostname: &str) -> Result<(), String> {
    if let Some(rest) = hostname.strip_prefix('v') {
        // \Av[a-fA-F0-9]+\..+\Z
        let hex = rest.chars().take_while(|c| c.is_ascii_hexdigit()).count();
        let ok = hex > 0 && rest[hex..].starts_with('.') && rest.len() > hex + 1 && !rest[hex + 1..].contains('\n');
        return if ok { Ok(()) } else { Err("IPvFuture address is invalid".into()) };
    }
    if hostname.parse::<std::net::Ipv4Addr>().is_ok() {
        return Err("An IPv4 address cannot be in brackets".into());
    }
    let (addr, scope) = match hostname.split_once('%') {
        Some((a, s)) => (a, Some(s)),
        None => (hostname, None),
    };
    if scope.is_some_and(|s| s.is_empty() || s.contains('%')) || addr.parse::<std::net::Ipv6Addr>().is_err() {
        return Err(format!("{} does not appear to be an IPv4 or IPv6 address", crate::common::py_repr(std::ffi::OsStr::new(hostname))));
    }
    Ok(())
}

/// `SplitResult.hostname`
pub fn hostname(netloc: &str) -> Option<String> {
    let host_info = rpartition_at(netloc);
    let host = match host_info.find('[') {
        Some(b) => {
            let bracketed = &host_info[b + 1..];
            bracketed.split(']').next().unwrap_or("")
        }
        None => host_info.split(':').next().unwrap_or(""),
    };
    if host.is_empty() {
        return None;
    }
    Some(match host.split_once('%') {
        Some((h, zone)) => format!("{}%{zone}", h.to_lowercase()),
        None => host.to_lowercase(),
    })
}
