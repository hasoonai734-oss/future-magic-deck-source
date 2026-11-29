//! A ZIP reader that follows CPython 3.13's `zipfile` (reading side): the same end-of-central-
//! directory search, zip64 records, name decoding (UTF-8 flag or cp437, NUL truncation, 0x7075
//! unicode path), overlap check, stored/deflate members truncated to `file_size`, CRC check, and
//! the same exception classes and messages. bzip2/lzma members (methods 12/14) are reported as
//! unsupported, where CPython would decompress them.

/// A Python exception: class name and `str()`.
#[derive(Clone, Debug, PartialEq)]
pub struct PyErr {
    pub class: &'static str,
    pub message: String,
}

impl PyErr {
    pub fn new(class: &'static str, message: impl Into<String>) -> Self {
        PyErr { class, message: message.into() }
    }
    fn bad(message: impl Into<String>) -> Self {
        PyErr::new("zipfile.BadZipFile", message)
    }
}

const CP437_HIGH: &str = "ÇüéâäàåçêëèïîìÄÅÉæÆôöòûùÿÖÜ¢£¥₧ƒáíóúñÑªº¿⌐¬½¼¡«»░▒▓│┤╡╢╖╕╣║╗╝╜╛┐└┴┬├─┼╞╟╚╔╩╦╠═╬╧╨╤╥╙╘╒╓╫╪┘┌█▄▌▐▀αßΓπΣσµτΦΘΩδ∞φε∩≡±≥≤⌠⌡÷≈°∙·√ⁿ²■ ";

pub fn cp437(bytes: &[u8]) -> String {
    let high: Vec<char> = CP437_HIGH.chars().collect();
    bytes.iter().map(|b| if *b < 128 { *b as char } else { high[(*b - 128) as usize] }).collect()
}

#[derive(Clone, Debug)]
pub struct ZipInfo {
    pub filename: String,
    pub orig_filename: String,
    pub flag_bits: u16,
    pub compress_type: u16,
    pub date_time: (u32, u32, u32, u32, u32, u32),
    pub crc: u32,
    pub compress_size: u64,
    pub file_size: u64,
    pub external_attr: u32,
    pub header_offset: i64,
    end_offset: Option<i64>,
}

fn u16le(b: &[u8], i: usize) -> u16 {
    u16::from_le_bytes([b[i], b[i + 1]])
}
fn u32le(b: &[u8], i: usize) -> u32 {
    u32::from_le_bytes([b[i], b[i + 1], b[i + 2], b[i + 3]])
}
fn u64le(b: &[u8], i: usize) -> u64 {
    let mut a = [0u8; 8];
    a.copy_from_slice(&b[i..i + 8]);
    u64::from_le_bytes(a)
}

/// `bytes.decode('utf-8')` (strict) as a UnicodeDecodeError.
fn utf8(b: &[u8]) -> Result<String, PyErr> {
    crate::pyjson::decode_utf8(b).map(str::to_string).map_err(|m| PyErr::new("UnicodeDecodeError", m))
}

fn sanitize(name: &str) -> String {
    match name.find('\0') {
        Some(i) => name[..i].to_string(),
        None => name.to_string(),
    }
}

fn slice(data: &[u8], start: usize, len: usize) -> &[u8] {
    let s = start.min(data.len());
    &data[s..(s + len).min(data.len())]
}

const EOCD: &[u8] = b"PK\x05\x06";

struct EndRec {
    sig64: bool,
    size_cd: u64,
    offset_cd: u64,
    location: i64,
}

fn end_rec64(data: &[u8], offset: i64, mut rec: EndRec) -> Result<EndRec, PyErr> {
    let mut offset = offset - 20;
    if offset < 0 {
        return Ok(rec);
    }
    let loc = slice(data, offset as usize, 20);
    if loc.len() != 20 {
        return Err(PyErr::new("OSError", "Unknown I/O error"));
    }
    if &loc[..4] != b"PK\x06\x07" {
        return Ok(rec);
    }
    let diskno = u32le(loc, 4);
    let reloff = u64le(loc, 8);
    let disks = u32le(loc, 16);
    if diskno != 0 || disks > 1 {
        return Err(PyErr::bad("zipfiles that span multiple disks are not supported"));
    }
    offset -= 56;
    if reloff as i128 > offset as i128 {
        return Err(PyErr::bad("Corrupt zip64 end of central directory locator"));
    }
    let mut extrasz = offset - reloff as i64;
    let mut rec64 = slice(data, reloff as usize, 56);
    if rec64.len() != 56 {
        return Err(PyErr::new("OSError", "Unknown I/O error"));
    }
    if !rec64.starts_with(b"PK\x06\x06") && reloff as i64 != offset {
        extrasz = 0;
        rec64 = slice(data, offset as usize, 56);
        if rec64.len() != 56 {
            return Err(PyErr::new("OSError", "Unknown I/O error"));
        }
    }
    if !rec64.starts_with(b"PK\x06\x06") {
        return Err(PyErr::bad("Zip64 end of central directory record not found"));
    }
    let sz = u64le(rec64, 4);
    let dirsize = u64le(rec64, 40);
    let diroffset = u64le(rec64, 48);
    if diroffset as u128 + dirsize as u128 != reloff as u128 || sz as i128 + 12 != 56 + extrasz as i128 {
        return Err(PyErr::bad("Corrupt zip64 end of central directory record"));
    }
    rec.sig64 = true;
    rec.size_cd = dirsize;
    rec.offset_cd = diroffset;
    rec.location = offset - extrasz;
    Ok(rec)
}

fn end_rec(data: &[u8]) -> Result<Option<EndRec>, PyErr> {
    let filesize = data.len();
    if filesize < 22 {
        return Ok(None);
    }
    let tail = &data[filesize - 22..];
    let parse = |r: &[u8], location: usize| EndRec {
        sig64: false,
        size_cd: u32le(r, 12) as u64,
        offset_cd: u32le(r, 16) as u64,
        location: location as i64,
    };
    if &tail[..4] == EOCD && &tail[20..] == b"\0\0" {
        return end_rec64(data, (filesize - 22) as i64, parse(tail, filesize - 22)).map(Some);
    }
    let max_comment_start = filesize.saturating_sub(65535 + 22);
    let window = &data[max_comment_start..];
    let Some(start) = window.windows(4).rposition(|w| w == EOCD) else { return Ok(None) };
    let rec = slice(window, start, 22);
    if rec.len() != 22 {
        return Ok(None);
    }
    end_rec64(data, (max_comment_start + start) as i64, parse(rec, max_comment_start + start)).map(Some)
}

pub struct ZipFile<'a> {
    data: &'a [u8],
    pub infolist: Vec<ZipInfo>,
}

impl<'a> ZipFile<'a> {
    /// `zipfile.ZipFile(io.BytesIO(data))`
    pub fn new(data: &'a [u8]) -> Result<Self, PyErr> {
        let rec = match end_rec(data) {
            Ok(Some(r)) => r,
            Ok(None) => return Err(PyErr::bad("File is not a zip file")),
            Err(e) if e.class == "OSError" => return Err(PyErr::bad("File is not a zip file")),
            Err(e) => return Err(e),
        };
        let mut concat = rec.location as i128 - rec.size_cd as i128 - rec.offset_cd as i128;
        if rec.sig64 {
            concat -= 56 + 20;
        }
        let start_dir = rec.offset_cd as i128 + concat;
        if start_dir < 0 {
            return Err(PyErr::bad("Bad offset for central directory"));
        }
        let cd: &[u8] = if start_dir as u128 >= data.len() as u128 {
            &[]
        } else {
            slice(data, start_dir as usize, rec.size_cd.min(usize::MAX as u64) as usize)
        };
        let mut infolist = Vec::new();
        let mut pos = 0usize;
        let mut total: u128 = 0;
        while total < rec.size_cd as u128 {
            let centdir = slice(cd, pos, 46);
            if centdir.len() != 46 {
                return Err(PyErr::bad("Truncated central directory"));
            }
            if &centdir[..4] != b"PK\x01\x02" {
                return Err(PyErr::bad("Bad magic number for central directory"));
            }
            let name_len = u16le(centdir, 28) as usize;
            let extra_len = u16le(centdir, 30) as usize;
            let comment_len = u16le(centdir, 32) as usize;
            pos += 46;
            let raw_name = slice(cd, pos, name_len);
            pos += raw_name.len();
            let name_crc = crc32fast::hash(raw_name);
            let flags = u16le(centdir, 8);
            let decoded = if flags & 0x800 != 0 { utf8(raw_name)? } else { cp437(raw_name) };
            let name = sanitize(&decoded);
            let extra = slice(cd, pos, extra_len).to_vec();
            pos += extra.len();
            pos += slice(cd, pos, comment_len).len();
            let extract_version = centdir[6];
            if extract_version > 63 {
                return Err(PyErr::new("NotImplementedError", format!("zip file version {:.1}", extract_version as f64 / 10.0)));
            }
            let t = u16le(centdir, 12) as u32;
            let d = u16le(centdir, 14) as u32;
            let mut info = ZipInfo {
                filename: name.clone(),
                orig_filename: name,
                flag_bits: flags,
                compress_type: u16le(centdir, 10),
                date_time: ((d >> 9) + 1980, (d >> 5) & 0xF, d & 0x1F, t >> 11, (t >> 5) & 0x3F, (t & 0x1F) * 2),
                crc: u32le(centdir, 16),
                compress_size: u32le(centdir, 20) as u64,
                file_size: u32le(centdir, 24) as u64,
                external_attr: u32le(centdir, 38),
                header_offset: u32le(centdir, 42) as i64,
                end_offset: None,
            };
            decode_extra(&mut info, &extra, name_crc)?;
            info.header_offset = (info.header_offset as i128 + concat) as i64;
            infolist.push(info);
            total += 46 + name_len as u128 + extra_len as u128 + comment_len as u128;
        }
        let mut order: Vec<usize> = (0..infolist.len()).collect();
        order.sort_by_key(|i| infolist[*i].header_offset);
        let mut end_offset = start_dir as i64;
        for i in order.into_iter().rev() {
            infolist[i].end_offset = Some(end_offset);
            end_offset = infolist[i].header_offset;
        }
        Ok(ZipFile { data, infolist })
    }

    /// `ZipFile.read(info)`
    pub fn read(&self, info: &ZipInfo) -> Result<Vec<u8>, PyErr> {
        let at = |off: i64, len: usize| -> &[u8] { if off < 0 { &[] } else { slice(self.data, off as usize, len) } };
        let fheader = at(info.header_offset, 30);
        if fheader.len() != 30 {
            return Err(PyErr::bad("Truncated file header"));
        }
        if &fheader[..4] != b"PK\x03\x04" {
            return Err(PyErr::bad("Bad magic number for file header"));
        }
        let fname_len = u16le(fheader, 26) as usize;
        let extra_len = u16le(fheader, 28) as i64;
        let fname = at(info.header_offset + 30, fname_len);
        let pos = info.header_offset + 30 + fname.len() as i64 + extra_len;
        if info.flag_bits & 0x20 != 0 {
            return Err(PyErr::new("NotImplementedError", "compressed patched data (flag bit 5)"));
        }
        if info.flag_bits & 0x40 != 0 {
            return Err(PyErr::new("NotImplementedError", "strong encryption (flag bit 6)"));
        }
        let fname_str = if u16le(fheader, 6) & 0x800 != 0 { utf8(fname)? } else { cp437(fname) };
        if fname_str != info.orig_filename {
            return Err(PyErr::bad(format!(
                "File name in directory {} and header {} differ.",
                py_repr_str(&info.orig_filename),
                py_repr_bytes(fname)
            )));
        }
        if let Some(end) = info.end_offset {
            if pos as i128 + info.compress_size as i128 > end as i128 && end != info.header_offset {
                return Err(PyErr::bad(format!("Overlapped entries: {} (possible zip bomb)", py_repr_str(&info.orig_filename))));
            }
        }
        if info.flag_bits & 0x1 != 0 {
            return Err(PyErr::new("RuntimeError", format!("File {} is encrypted, password required for extraction", py_repr_str(&info.filename))));
        }
        let available = if pos < 0 || pos as u128 >= self.data.len() as u128 {
            &[][..]
        } else {
            &self.data[pos as usize..]
        };
        let csize = info.compress_size.min(usize::MAX as u64) as usize;
        let avail = &available[..available.len().min(csize)];
        let fsize = info.file_size.min(usize::MAX as u64) as usize;
        let mut out = match info.compress_type {
            0 => {
                if csize == 0 {
                    Vec::new()
                } else if avail.is_empty() {
                    return Err(PyErr::new("EOFError", ""));
                } else if avail.len() < csize && avail.len() < fsize {
                    return Err(PyErr::new("EOFError", ""));
                } else {
                    avail.to_vec()
                }
            }
            8 => {
                if csize > 0 && avail.is_empty() {
                    return Err(PyErr::new("EOFError", ""));
                }
                let (out, ended) = inflate(avail)?;
                if !ended && avail.len() < csize && out.len() < fsize {
                    return Err(PyErr::new("EOFError", ""));
                }
                out
            }
            12 | 14 => {
                return Err(PyErr::new("NotImplementedError", "bzip2/lzma zip members are not supported by the Rust port"));
            }
            _ => return Err(PyErr::new("NotImplementedError", "That compression method is not supported")),
        };
        out.truncate(fsize);
        if crc32fast::hash(&out) != info.crc {
            return Err(PyErr::bad(format!("Bad CRC-32 for file {}", py_repr_str(&info.filename))));
        }
        Ok(out)
    }
}

/// Raw deflate like `zlib.decompressobj(-15)` + flush: (output, reached the end of the stream).
fn inflate(input: &[u8]) -> Result<(Vec<u8>, bool), PyErr> {
    use miniz_oxide::inflate::core::{decompress, inflate_flags, DecompressorOxide};
    use miniz_oxide::inflate::TINFLStatus;
    let mut state = Box::<DecompressorOxide>::default();
    let mut out = vec![0u8; 64 * 1024];
    let mut in_pos = 0;
    let mut out_pos = 0;
    loop {
        // All input is present, so no TINFL_FLAG_HAS_MORE_INPUT: a truncated stream ends as
        // FailedCannotMakeProgress with the output so far (what decompressobj + flush returns).
        let flags = inflate_flags::TINFL_FLAG_USING_NON_WRAPPING_OUTPUT_BUF;
        let (status, consumed, written) = decompress(&mut state, &input[in_pos..], &mut out, out_pos, flags);
        in_pos += consumed;
        out_pos += written;
        match status {
            TINFLStatus::Done => {
                out.truncate(out_pos);
                return Ok((out, true));
            }
            TINFLStatus::HasMoreOutput => {
                let n = out.len();
                out.resize(n * 2, 0);
            }
            TINFLStatus::NeedsMoreInput | TINFLStatus::FailedCannotMakeProgress => {
                out.truncate(out_pos);
                return Ok((out, false));
            }
            _ => return Err(PyErr::new("zlib.error", "Error -3 while decompressing data: invalid data")),
        }
    }
}

fn decode_extra(info: &mut ZipInfo, extra: &[u8], name_crc: u32) -> Result<(), PyErr> {
    let mut extra = extra;
    while extra.len() >= 4 {
        let tp = u16le(extra, 0);
        let ln = u16le(extra, 2) as usize;
        if ln + 4 > extra.len() {
            return Err(PyErr::bad(format!("Corrupt extra field {tp:04x} (size={ln})")));
        }
        let mut data = &extra[4..ln + 4];
        if tp == 0x0001 {
            let mut take = |field: &str| -> Result<u64, PyErr> {
                if data.len() < 8 {
                    return Err(PyErr::bad(format!("Corrupt zip64 extra field. {field} not found.")));
                }
                let v = u64le(data, 0);
                data = &data[8..];
                Ok(v)
            };
            if info.file_size == 0xFFFF_FFFF_FFFF_FFFF || info.file_size == 0xFFFF_FFFF {
                info.file_size = take("File size")?;
            }
            if info.compress_size == 0xFFFF_FFFF {
                info.compress_size = take("Compress size")?;
            }
            if info.header_offset == 0xFFFF_FFFF {
                info.header_offset = take("Header offset")? as i64;
            }
        } else if tp == 0x7075 {
            if data.len() < 5 {
                return Err(PyErr::bad("Corrupt unicode path extra field (0x7075)"));
            }
            if data[0] == 1 && u32le(data, 1) == name_crc {
                let name = crate::pyjson::decode_utf8(&data[5..])
                    .map_err(|_| PyErr::bad("Corrupt unicode path extra field (0x7075): invalid utf-8 bytes"))?;
                if !name.is_empty() {
                    info.filename = sanitize(name);
                }
            }
        }
        extra = &extra[ln + 4..];
    }
    Ok(())
}

pub fn py_repr_str(s: &str) -> String {
    crate::common::py_repr(std::ffi::OsStr::new(s))
}

/// `repr(bytes)`
pub fn py_repr_bytes(b: &[u8]) -> String {
    let quote = if b.contains(&b'\'') && !b.contains(&b'"') { '"' } else { '\'' };
    let mut out = format!("b{quote}");
    for &c in b {
        match c {
            b'\\' => out.push_str("\\\\"),
            b'\n' => out.push_str("\\n"),
            b'\r' => out.push_str("\\r"),
            b'\t' => out.push_str("\\t"),
            c if c as char == quote => {
                out.push('\\');
                out.push(c as char);
            }
            0x20..=0x7e => out.push(c as char),
            c => out.push_str(&format!("\\x{c:02x}")),
        }
    }
    out.push(quote);
    out
}
