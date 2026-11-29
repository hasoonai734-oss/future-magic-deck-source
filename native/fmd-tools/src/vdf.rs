//! The token-level Valve KeyValues (VDF) editing the Python helpers share (steam-language,
//! steam-ui-scale, ...): tokens are quoted strings (kept with their quotes) and braces.
use regex::Regex;
use std::sync::OnceLock;

fn token_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    // Python: \s*(?:"((?:[^"\\]|\\.)*)"|([{}])|//[^\n]*)   (\s also covers \x1c-\x1f there)
    RE.get_or_init(|| Regex::new(&format!(r#"^{}*(?:"((?:[^"\\]|\\.)*)"|([{{}}])|//[^\n]*)"#, crate::pyunicode::re_s())).expect("regex"))
}

pub fn tokenize(text: &str) -> Vec<String> {
    let mut tokens = Vec::new();
    let mut pos = 0;
    while pos < text.len() {
        let Some(m) = token_re().captures(&text[pos..]) else { break };
        let end = m.get(0).expect("whole").end();
        if end == 0 {
            break;
        }
        pos += end;
        if let Some(b) = m.get(2) {
            tokens.push(b.as_str().to_string());
        } else if let Some(s) = m.get(1) {
            tokens.push(format!("\"{}\"", s.as_str()));
        }
    }
    tokens
}

pub fn serialize(tokens: &[String]) -> String {
    let mut out: Vec<String> = Vec::new();
    let mut depth: i64 = 0;
    let mut i = 0;
    let tabs = |d: i64| "\t".repeat(d.max(0) as usize);
    while i < tokens.len() {
        let t = &tokens[i];
        if t == "}" {
            depth -= 1;
            out.push(format!("{}}}", tabs(depth)));
            i += 1;
        } else if i + 1 < tokens.len() && tokens[i + 1] == "{" {
            out.push(format!("{}{t}", tabs(depth)));
            out.push(format!("{}{{", tabs(depth)));
            depth += 1;
            i += 2;
        } else {
            let v = if i + 1 < tokens.len() { tokens[i + 1].as_str() } else { "\"\"" };
            out.push(format!("{}{t}\t\t{v}", tabs(depth)));
            i += 2;
        }
    }
    out.join("\n") + "\n"
}

pub fn block_end(tokens: &[String], start: usize) -> usize {
    let mut depth = 0i64;
    for (i, t) in tokens.iter().enumerate().skip(start) {
        if t == "{" {
            depth += 1;
        } else if t == "}" {
            depth -= 1;
            if depth == 0 {
                return i;
            }
        }
    }
    tokens.len()
}

fn quoted_lower(name: &str) -> String {
    format!("\"{}\"", name.to_lowercase())
}

/// Index of the `{` of child block `name` within [start, end).
pub fn child(tokens: &[String], start: usize, end: usize, name: &str) -> Option<usize> {
    let want = quoted_lower(name);
    let mut i = start;
    while i < end {
        if tokens[i] == "{" || tokens[i] == "}" {
            i += 1;
            continue;
        }
        if i + 1 < end && tokens[i + 1] == "{" {
            if tokens[i].to_lowercase() == want {
                return Some(i + 1);
            }
            i = block_end(tokens, i + 1) + 1;
        } else {
            i += 2;
        }
    }
    None
}

/// Make the nested blocks of `path` exist; the index of the innermost `{`.
pub fn ensure_block(tokens: &mut Vec<String>, path: &[&str]) -> usize {
    let (mut start, mut end) = (0usize, tokens.len());
    for name in path {
        let found = match child(tokens, start, end, name) {
            Some(f) => f,
            None => {
                let at = end;
                tokens.splice(at..at, [format!("\"{name}\""), "{".to_string(), "}".to_string()]);
                at + 1
            }
        };
        start = found + 1;
        end = block_end(tokens, found);
    }
    start - 1
}

pub fn set_value(tokens: &mut Vec<String>, opening: usize, key: &str, value: &str) {
    let (start, end) = (opening + 1, block_end(tokens, opening));
    let want = quoted_lower(key);
    let mut i = start;
    while i < end {
        if i + 1 < end && tokens[i + 1] == "{" {
            i = block_end(tokens, i + 1) + 1;
            continue;
        }
        if tokens[i].to_lowercase() == want && i + 1 < end {
            tokens[i + 1] = format!("\"{value}\"");
            return;
        }
        i += 2;
    }
    tokens.splice(end..end, [format!("\"{key}\""), format!("\"{value}\"")]);
}
