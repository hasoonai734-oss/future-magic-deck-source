//! A JSON reader/writer that matches CPython's `json` module, so ported helpers rewrite files
//! byte-for-byte like the Python originals: insertion-ordered objects with last-wins duplicates,
//! arbitrary-size integers kept as text, `NaN`/`Infinity`, `repr()` floats, `ensure_ascii`, and
//! Python's error messages (`Expecting value: line 1 column 1 (char 0)`).
//!
//! Known difference: a lone UTF-16 surrogate escape (`"\ud800"`) is rejected instead of kept.

use std::fmt::Write as _;

#[derive(Clone, Debug, PartialEq)]
pub enum Value {
    Null,
    Bool(bool),
    /// An integer in Python's canonical text form (no leading zeros, no `-0`).
    Int(String),
    Float(f64),
    Str(String),
    Array(Vec<Value>),
    Object(Object),
}

/// A Python dict: insertion ordered; assigning an existing key keeps its position.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Object(pub Vec<(String, Value)>);

impl Object {
    pub fn new() -> Self {
        Object(Vec::new())
    }
    pub fn get(&self, key: &str) -> Option<&Value> {
        self.0.iter().find(|(k, _)| k == key).map(|(_, v)| v)
    }
    pub fn get_mut(&mut self, key: &str) -> Option<&mut Value> {
        self.0.iter_mut().find(|(k, _)| k == key).map(|(_, v)| v)
    }
    pub fn contains(&self, key: &str) -> bool {
        self.get(key).is_some()
    }
    /// `d[key] = value`
    pub fn insert(&mut self, key: &str, value: Value) {
        match self.get_mut(key) {
            Some(slot) => *slot = value,
            None => self.0.push((key.to_string(), value)),
        }
    }
    /// `d.pop(key, None)`
    pub fn remove(&mut self, key: &str) -> Option<Value> {
        let i = self.0.iter().position(|(k, _)| k == key)?;
        Some(self.0.remove(i).1)
    }
    /// `d.setdefault(key, default)`
    pub fn setdefault(&mut self, key: &str, default: Value) -> &mut Value {
        if !self.contains(key) {
            self.0.push((key.to_string(), default));
        }
        self.get_mut(key).expect("present")
    }
    pub fn is_empty(&self) -> bool {
        self.0.is_empty()
    }
    pub fn len(&self) -> usize {
        self.0.len()
    }
}

impl Value {
    pub fn as_object(&self) -> Option<&Object> {
        match self {
            Value::Object(o) => Some(o),
            _ => None,
        }
    }
    pub fn as_object_mut(&mut self) -> Option<&mut Object> {
        match self {
            Value::Object(o) => Some(o),
            _ => None,
        }
    }
    pub fn as_str(&self) -> Option<&str> {
        match self {
            Value::Str(s) => Some(s),
            _ => None,
        }
    }
    pub fn as_bool(&self) -> Option<bool> {
        match self {
            Value::Bool(b) => Some(*b),
            _ => None,
        }
    }
    pub fn as_array(&self) -> Option<&Vec<Value>> {
        match self {
            Value::Array(a) => Some(a),
            _ => None,
        }
    }
    /// Python truthiness.
    pub fn truthy(&self) -> bool {
        match self {
            Value::Null => false,
            Value::Bool(b) => *b,
            Value::Int(s) => s != "0",
            Value::Float(f) => *f != 0.0,
            Value::Str(s) => !s.is_empty(),
            Value::Array(a) => !a.is_empty(),
            Value::Object(o) => !o.is_empty(),
        }
    }
    /// Python `type(value).__name__`.
    pub fn type_name(&self) -> &'static str {
        match self {
            Value::Null => "NoneType",
            Value::Bool(_) => "bool",
            Value::Int(_) => "int",
            Value::Float(_) => "float",
            Value::Str(_) => "str",
            Value::Array(_) => "list",
            Value::Object(_) => "dict",
        }
    }
}

/// `json.JSONDecodeError` (its `str()` is the full message).
#[derive(Clone, Debug, PartialEq)]
pub struct DecodeError(pub String);

impl std::fmt::Display for DecodeError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(&self.0)
    }
}

struct Parser<'a> {
    s: &'a [char],
}

impl Parser<'_> {
    fn err(&self, msg: &str, pos: usize) -> DecodeError {
        let lineno = self.s[..pos].iter().filter(|c| **c == '\n').count() + 1;
        let colno = match self.s[..pos].iter().rposition(|c| *c == '\n') {
            Some(nl) => pos - nl,
            None => pos + 1,
        };
        DecodeError(format!("{msg}: line {lineno} column {colno} (char {pos})"))
    }

    fn ws(&self, mut i: usize) -> usize {
        while i < self.s.len() && matches!(self.s[i], ' ' | '\t' | '\n' | '\r') {
            i += 1;
        }
        i
    }

    fn starts(&self, i: usize, lit: &str) -> bool {
        lit.chars().enumerate().all(|(k, c)| self.s.get(i + k) == Some(&c))
    }

    fn value(&self, i: usize, depth: usize) -> Result<(Value, usize), DecodeError> {
        if depth > 900 {
            // CPython raises RecursionError (not a ValueError) around here; report it as a decode error.
            return Err(DecodeError("maximum recursion depth exceeded while decoding a JSON document".into()));
        }
        let Some(&c) = self.s.get(i) else { return Err(self.err("Expecting value", i)) };
        match c {
            '"' => self.string(i + 1).map(|(s, j)| (Value::Str(s), j)),
            '{' => self.object(i + 1, depth),
            '[' => self.array(i + 1, depth),
            'n' if self.starts(i, "null") => Ok((Value::Null, i + 4)),
            't' if self.starts(i, "true") => Ok((Value::Bool(true), i + 4)),
            'f' if self.starts(i, "false") => Ok((Value::Bool(false), i + 5)),
            'N' if self.starts(i, "NaN") => Ok((Value::Float(f64::NAN), i + 3)),
            'I' if self.starts(i, "Infinity") => Ok((Value::Float(f64::INFINITY), i + 8)),
            '-' if self.starts(i, "-Infinity") => Ok((Value::Float(f64::NEG_INFINITY), i + 9)),
            _ => self.number(i).ok_or_else(|| self.err("Expecting value", i)),
        }
    }

    fn digits(&self, mut i: usize) -> usize {
        while i < self.s.len() && self.s[i].is_ascii_digit() {
            i += 1;
        }
        i
    }

    /// `(-?(?:0|[1-9]\d*))(\.\d+)?([eE][-+]?\d+)?`
    fn number(&self, start: usize) -> Option<(Value, usize)> {
        let mut i = start;
        let neg = self.s.get(i) == Some(&'-');
        if neg {
            i += 1;
        }
        match self.s.get(i) {
            Some('0') => i += 1,
            Some(c) if c.is_ascii_digit() => i = self.digits(i),
            _ => return None,
        }
        let int_end = i;
        let mut is_float = false;
        if self.s.get(i) == Some(&'.') && self.s.get(i + 1).is_some_and(|c| c.is_ascii_digit()) {
            i = self.digits(i + 1);
            is_float = true;
        }
        if matches!(self.s.get(i), Some('e' | 'E')) {
            let mut j = i + 1;
            if matches!(self.s.get(j), Some('+' | '-')) {
                j += 1;
            }
            if self.s.get(j).is_some_and(|c| c.is_ascii_digit()) {
                i = self.digits(j);
                is_float = true;
            }
        }
        let text: String = self.s[start..i].iter().collect();
        if is_float {
            return Some((Value::Float(text.parse().ok()?), i));
        }
        let digits: String = self.s[if neg { start + 1 } else { start }..int_end].iter().collect();
        let canon = if neg && digits != "0" { format!("-{digits}") } else { digits };
        Some((Value::Int(canon), i))
    }

    fn hex4(&self, i: usize) -> Option<u32> {
        if i + 4 > self.s.len() {
            return None;
        }
        let mut v = 0u32;
        for c in &self.s[i..i + 4] {
            v = v * 16 + c.to_digit(16)?;
        }
        Some(v)
    }

    /// Scan a string body; `i` is just after the opening quote.
    fn string(&self, i: usize) -> Result<(String, usize), DecodeError> {
        let begin = i - 1;
        let mut out = String::new();
        let mut i = i;
        loop {
            let Some(&c) = self.s.get(i) else { return Err(self.err("Unterminated string starting at", begin)) };
            match c {
                '"' => return Ok((out, i + 1)),
                '\\' => {
                    let Some(&e) = self.s.get(i + 1) else {
                        return Err(self.err("Unterminated string starting at", begin));
                    };
                    let simple = match e {
                        '"' => Some('"'),
                        '\\' => Some('\\'),
                        '/' => Some('/'),
                        'b' => Some('\u{8}'),
                        'f' => Some('\u{c}'),
                        'n' => Some('\n'),
                        'r' => Some('\r'),
                        't' => Some('\t'),
                        _ => None,
                    };
                    if let Some(ch) = simple {
                        out.push(ch);
                        i += 2;
                        continue;
                    }
                    if e != 'u' {
                        return Err(self.err("Invalid \\escape", i));
                    }
                    let Some(mut u) = self.hex4(i + 2) else { return Err(self.err("Invalid \\uXXXX escape", i + 1)) };
                    i += 6;
                    if (0xd800..0xdc00).contains(&u) && self.s.get(i) == Some(&'\\') && self.s.get(i + 1) == Some(&'u') {
                        if let Some(low) = self.hex4(i + 2) {
                            if (0xdc00..0xe000).contains(&low) {
                                u = 0x10000 + (((u - 0xd800) << 10) | (low - 0xdc00));
                                i += 6;
                            }
                        }
                    }
                    match char::from_u32(u) {
                        Some(ch) => out.push(ch),
                        None => return Err(self.err("Unsupported lone surrogate escape", i - 6)),
                    }
                }
                c if (c as u32) < 0x20 => return Err(self.err("Invalid control character at", i)),
                c => {
                    out.push(c);
                    i += 1;
                }
            }
        }
    }

    fn object(&self, i: usize, depth: usize) -> Result<(Value, usize), DecodeError> {
        let mut obj = Object::new();
        let mut i = self.ws(i);
        if self.s.get(i) == Some(&'}') {
            return Ok((Value::Object(obj), i + 1));
        }
        loop {
            if self.s.get(i) != Some(&'"') {
                return Err(self.err("Expecting property name enclosed in double quotes", i));
            }
            let (key, j) = self.string(i + 1)?;
            i = self.ws(j);
            if self.s.get(i) != Some(&':') {
                return Err(self.err("Expecting ':' delimiter", i));
            }
            i = self.ws(i + 1);
            let (value, j) = self.value(i, depth + 1)?;
            obj.insert(&key, value);
            i = self.ws(j);
            match self.s.get(i) {
                Some('}') => return Ok((Value::Object(obj), i + 1)),
                Some(',') => {}
                _ => return Err(self.err("Expecting ',' delimiter", i)),
            }
            let comma = i;
            i = self.ws(i + 1);
            if self.s.get(i) != Some(&'"') {
                if self.s.get(i) == Some(&'}') {
                    return Err(self.err("Illegal trailing comma before end of object", comma));
                }
                return Err(self.err("Expecting property name enclosed in double quotes", i));
            }
        }
    }

    fn array(&self, i: usize, depth: usize) -> Result<(Value, usize), DecodeError> {
        let mut items = Vec::new();
        let mut i = self.ws(i);
        if self.s.get(i) == Some(&']') {
            return Ok((Value::Array(items), i + 1));
        }
        loop {
            let (value, j) = self.value(i, depth + 1)?;
            items.push(value);
            i = self.ws(j);
            match self.s.get(i) {
                Some(']') => return Ok((Value::Array(items), i + 1)),
                Some(',') => {}
                _ => return Err(self.err("Expecting ',' delimiter", i)),
            }
            let comma = i;
            i = self.ws(i + 1);
            if self.s.get(i) == Some(&']') {
                return Err(self.err("Illegal trailing comma before end of array", comma));
            }
        }
    }
}

/// `json.loads(text)`
pub fn loads(text: &str) -> Result<Value, DecodeError> {
    let chars: Vec<char> = text.chars().collect();
    let p = Parser { s: &chars };
    if chars.first() == Some(&'\u{feff}') {
        return Err(p.err("Unexpected UTF-8 BOM (decode using utf-8-sig)", 0));
    }
    let start = p.ws(0);
    let (value, end) = p.value(start, 0)?;
    let end = p.ws(end);
    if end != chars.len() {
        return Err(p.err("Extra data", end));
    }
    Ok(value)
}

/// Python's message for bytes that are not valid UTF-8 (`UnicodeDecodeError`).
pub fn decode_utf8(bytes: &[u8]) -> Result<&str, String> {
    std::str::from_utf8(bytes).map_err(|e| {
        let pos = e.valid_up_to();
        let b = bytes[pos];
        let reason = match e.error_len() {
            None => "unexpected end of data",
            Some(_) if (0x80..0xc2).contains(&b) || b > 0xf4 => "invalid start byte",
            Some(_) => "invalid continuation byte",
        };
        match (e.error_len(), reason) {
            (None, _) if pos + 1 < bytes.len() => format!("'utf-8' codec can't decode bytes in position {}-{}: {reason}", pos, bytes.len() - 1),
            _ => format!("'utf-8' codec can't decode byte 0x{b:02x} in position {pos}: {reason}"),
        }
    })
}

/// `repr(float)`
pub fn float_repr(f: f64) -> String {
    if f.is_nan() {
        return "nan".into();
    }
    if f.is_infinite() {
        return if f > 0.0 { "inf".into() } else { "-inf".into() };
    }
    // Rust gives the shortest round-trip digits; when two shortest candidates are equally close
    // (a decimal tie) CPython takes the even one. Rust's exact fixed-precision formatting rounds
    // half-to-even, so re-render at the same length and keep it when it still round-trips.
    let shortest = format!("{f:e}");
    let ndigits = shortest.split_once('e').map_or(1, |(m, _)| m.chars().filter(char::is_ascii_digit).count());
    let exact = format!("{:.*e}", ndigits.saturating_sub(1), f);
    let e = if exact.parse::<f64>().ok() == Some(f) { exact } else { shortest };
    let (mant, exp) = e.split_once('e').expect("LowerExp has an exponent");
    let exp: i32 = exp.parse().expect("exponent");
    let (neg, mant) = match mant.strip_prefix('-') {
        Some(m) => (true, m),
        None => (false, mant),
    };
    let digits: String = mant.chars().filter(|c| *c != '.').collect();
    let n = digits.len() as i32;
    let mut out = String::new();
    if neg {
        out.push('-');
    }
    if (-4..16).contains(&exp) {
        let decpt = exp + 1;
        if decpt <= 0 {
            out.push_str("0.");
            out.push_str(&"0".repeat((-decpt) as usize));
            out.push_str(&digits);
        } else if decpt >= n {
            out.push_str(&digits);
            out.push_str(&"0".repeat((decpt - n) as usize));
            out.push_str(".0");
        } else {
            out.push_str(&digits[..decpt as usize]);
            out.push('.');
            out.push_str(&digits[decpt as usize..]);
        }
    } else {
        out.push_str(&digits[..1]);
        if n > 1 {
            out.push('.');
            out.push_str(&digits[1..]);
        }
        let _ = write!(out, "e{}{:02}", if exp < 0 { '-' } else { '+' }, exp.abs());
    }
    out
}

/// `json.dumps` options this code base uses.
#[derive(Clone, Debug)]
pub struct Dump {
    /// `indent=` (None: single line).
    pub indent: Option<usize>,
    /// `separators=`; default `(', ', ': ')`, or `(',', ': ')` with an indent.
    pub separators: Option<(&'static str, &'static str)>,
    pub ensure_ascii: bool,
    pub sort_keys: bool,
}

impl Default for Dump {
    fn default() -> Self {
        Dump { indent: None, separators: None, ensure_ascii: true, sort_keys: false }
    }
}

impl Dump {
    pub fn indent(n: usize) -> Self {
        Dump { indent: Some(n), ..Dump::default() }
    }
}

pub fn quote(s: &str, ensure_ascii: bool, out: &mut String) {
    out.push('"');
    for c in s.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            '\u{8}' => out.push_str("\\b"),
            '\u{c}' => out.push_str("\\f"),
            c if (c as u32) < 0x20 || (ensure_ascii && (c as u32) > 0x7e) => {
                if !ensure_ascii || (c as u32) < 0x10000 {
                    let _ = write!(out, "\\u{:04x}", c as u32);
                } else {
                    let v = c as u32 - 0x10000;
                    let _ = write!(out, "\\u{:04x}\\u{:04x}", 0xd800 | (v >> 10), 0xdc00 | (v & 0x3ff));
                }
            }
            c => out.push(c),
        }
    }
    out.push('"');
}

/// `json.dumps(str)` for text carrying surrogateescape bytes (argv, environment, paths):
/// undecodable bytes become `\\udcXX`, as CPython's ensure_ascii writes lone surrogates.
pub fn quote_os(b: &[u8], out: &mut String) {
    let mut body = String::new();
    for chunk in b.utf8_chunks() {
        let mut part = String::new();
        quote(chunk.valid(), true, &mut part);
        body.push_str(&part[1..part.len() - 1]);
        for x in chunk.invalid() {
            body.push_str(&format!("\\udc{x:02x}"));
        }
    }
    out.push('"');
    out.push_str(&body);
    out.push('"');
}

fn float_json(f: f64) -> String {
    if f.is_nan() {
        "NaN".into()
    } else if f.is_infinite() {
        if f > 0.0 { "Infinity".into() } else { "-Infinity".into() }
    } else {
        float_repr(f)
    }
}

/// `json.dumps(value, ...)`
pub fn dumps(value: &Value, opts: &Dump) -> String {
    let mut out = String::new();
    let (item_sep, key_sep) = opts.separators.unwrap_or(if opts.indent.is_some() { (",", ": ") } else { (", ", ": ") });
    write_value(value, opts, item_sep, key_sep, 0, &mut out);
    out
}

fn newline(opts: &Dump, level: usize, out: &mut String) {
    if let Some(n) = opts.indent {
        out.push('\n');
        out.push_str(&" ".repeat(n * level));
    }
}

fn write_value(v: &Value, opts: &Dump, item: &str, key: &str, level: usize, out: &mut String) {
    match v {
        Value::Null => out.push_str("null"),
        Value::Bool(true) => out.push_str("true"),
        Value::Bool(false) => out.push_str("false"),
        Value::Int(s) => out.push_str(s),
        Value::Float(f) => out.push_str(&float_json(*f)),
        Value::Str(s) => quote(s, opts.ensure_ascii, out),
        Value::Array(a) => {
            if a.is_empty() {
                out.push_str("[]");
                return;
            }
            out.push('[');
            for (i, x) in a.iter().enumerate() {
                if i > 0 {
                    out.push_str(item);
                }
                newline(opts, level + 1, out);
                write_value(x, opts, item, key, level + 1, out);
            }
            newline(opts, level, out);
            out.push(']');
        }
        Value::Object(o) => {
            if o.is_empty() {
                out.push_str("{}");
                return;
            }
            out.push('{');
            let mut entries: Vec<&(String, Value)> = o.0.iter().collect();
            if opts.sort_keys {
                // Python sorts str keys by code point, which is Rust's `str` ordering.
                entries.sort_by(|a, b| a.0.cmp(&b.0));
            }
            for (i, (k, x)) in entries.into_iter().enumerate() {
                if i > 0 {
                    out.push_str(item);
                }
                newline(opts, level + 1, out);
                quote(k, opts.ensure_ascii, out);
                out.push_str(key);
                write_value(x, opts, item, key, level + 1, out);
            }
            newline(opts, level, out);
            out.push('}');
        }
    }
}


/// Python `==` between two JSON-loaded values (bool/int/float compare numerically).
pub fn py_eq(a: &Value, b: &Value) -> bool {
    fn num(v: &Value) -> Option<Num> {
        match v {
            Value::Bool(b) => Some(Num::Int(if *b { 1 } else { 0 })),
            Value::Int(s) => Some(s.parse::<i128>().map(Num::Int).unwrap_or_else(|_| Num::Big(s.clone()))),
            Value::Float(f) => Some(Num::Float(*f)),
            _ => None,
        }
    }
    #[derive(PartialEq)]
    enum Num {
        Int(i128),
        Big(String),
        Float(f64),
    }
    if let (Some(x), Some(y)) = (num(a), num(b)) {
        return match (x, y) {
            (Num::Int(i), Num::Int(j)) => i == j,
            (Num::Big(s), Num::Big(t)) => s == t,
            (Num::Int(i), Num::Float(f)) | (Num::Float(f), Num::Int(i)) => f.fract() == 0.0 && f.is_finite() && (f as i128) == i && f.abs() < 1.7e38,
            (Num::Big(s), Num::Float(f)) | (Num::Float(f), Num::Big(s)) => f.is_finite() && f.fract() == 0.0 && format!("{f:.0}") == s,
            (Num::Float(f), Num::Float(g)) => f == g,
            _ => false,
        };
    }
    match (a, b) {
        (Value::Null, Value::Null) => true,
        (Value::Str(x), Value::Str(y)) => x == y,
        (Value::Array(x), Value::Array(y)) => x.len() == y.len() && x.iter().zip(y).all(|(p, q)| py_eq(p, q)),
        (Value::Object(x), Value::Object(y)) => {
            x.len() == y.len() && x.0.iter().all(|(k, v)| y.get(k).is_some_and(|w| py_eq(v, w)))
        }
        _ => false,
    }
}

/// `repr(value)` of a JSON-loaded value.
pub fn py_repr(v: &Value) -> String {
    match v {
        Value::Null => "None".into(),
        Value::Bool(true) => "True".into(),
        Value::Bool(false) => "False".into(),
        Value::Int(s) => s.clone(),
        Value::Float(f) => float_repr(*f),
        Value::Str(s) => crate::common::py_repr(std::ffi::OsStr::new(s)),
        Value::Array(a) => format!("[{}]", a.iter().map(py_repr).collect::<Vec<_>>().join(", ")),
        Value::Object(o) => format!(
            "{{{}}}",
            o.0.iter().map(|(k, x)| format!("{}: {}", crate::common::py_repr(std::ffi::OsStr::new(k)), py_repr(x))).collect::<Vec<_>>().join(", ")
        ),
    }
}

/// `str(value)` of a JSON-loaded value.
pub fn py_str(v: &Value) -> String {
    match v {
        Value::Str(s) => s.clone(),
        other => py_repr(other),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn floats_like_python_repr() {
        for (f, s) in [
            (1.0, "1.0"),
            (0.1, "0.1"),
            (1e-5, "1e-05"),
            (0.0001, "0.0001"),
            (1e16, "1e+16"),
            (1234567890123456.0, "1234567890123456.0"),
            (-0.0, "-0.0"),
            (1.5e300, "1.5e+300"),
            (123.456, "123.456"),
            (5e-324, "5e-324"),
            (957_988_103_950_831.2, "957988103950831.2"),
            (1e23, "1e+23"),
        ] {
            assert_eq!(float_repr(f), s);
        }
    }

    #[test]
    fn errors_like_python() {
        assert_eq!(loads("").unwrap_err().0, "Expecting value: line 1 column 1 (char 0)");
        assert_eq!(loads("invalid json").unwrap_err().0, "Expecting value: line 1 column 1 (char 0)");
        assert_eq!(loads("{\n \"a\" 1}").unwrap_err().0, "Expecting ':' delimiter: line 2 column 6 (char 7)");
        assert_eq!(loads("[1] x").unwrap_err().0, "Extra data: line 1 column 5 (char 4)");
    }

    #[test]
    fn dict_semantics() {
        let v = loads(r#"{"a": 1, "b": 2, "a": 3}"#).unwrap();
        assert_eq!(dumps(&v, &Dump::default()), r#"{"a": 3, "b": 2}"#);
        assert_eq!(dumps(&loads("[-0, 1E400, \"\u{e9}\u{1f600}\"]").unwrap(), &Dump::default()),
                   r#"[0, Infinity, "\u00e9\ud83d\ude00"]"#);
    }
}
