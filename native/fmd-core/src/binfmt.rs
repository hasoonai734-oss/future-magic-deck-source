//! Test 22 (K1): untrusted binary formats ported from Kotlin with Kotlin's exact integer semantics
//! (32-bit wrapping where the Kotlin code narrows with `toInt()`):
//! - [`elf_seccomp_patch`] = runtime/ElfSeccompPatch.patch
//! - [`elf_runpath`] = runtime/ElfRunpath.read
//! - [`pe_version_info`] = frontend/PeVersionInfo.read
//!
//! `Err(Fallback)` means "the Kotlin code would throw here": the caller then runs the Kotlin code,
//! which throws the same exception, so behaviour is unchanged.
use std::fs::File;
use std::os::unix::fs::FileExt;

use crate::text::{java_utf8, kotlin_trim};

#[derive(Debug, PartialEq, Eq)]
pub struct Fallback;

fn le_i32(d: &[u8], at: usize) -> i32 {
    i32::from_le_bytes([d[at], d[at + 1], d[at + 2], d[at + 3]])
}
fn le_i64(d: &[u8], at: usize) -> i64 {
    let mut b = [0u8; 8];
    b.copy_from_slice(&d[at..at + 8]);
    i64::from_le_bytes(b)
}
fn le_u16(d: &[u8], at: usize) -> i32 {
    i32::from(u16::from_le_bytes([d[at], d[at + 1]]))
}

const SVC: i32 = 0xd400_0001_u32 as i32;
const NOP: i32 = 0xd503_201f_u32 as i32;
const MOV_X0_ENOSYS: i32 = 0x9280_04a0_u32 as i32;
const MOV_X8_SET_ROBUST_LIST: i32 = 0xd280_0c68_u32 as i32;
const MOV_X8_CLONE3: i32 = 0xd280_3668_u32 as i32;
const MOV_X8_RSEQ: i32 = 0xd280_24a8_u32 as i32;
const WINDOW: i32 = 16;

/// Patches `data` in place; the number of call sites changed.
pub fn elf_seccomp_patch(data: &mut [u8]) -> Result<i32, Fallback> {
    if data.len() < 64 || data[0] != 0x7f || data[1] != b'E' || data[4] != 2 || data[5] != 1 {
        return Ok(0);
    }
    let size = i32::try_from(data.len()).map_err(|_| Fallback)?;
    if i16::from_le_bytes([data[18], data[19]]) != 183 {
        return Ok(0);
    }
    let phoff = le_i64(data, 32) as i32;
    let phentsize = le_u16(data, 54);
    let phnum = le_u16(data, 56);
    // ByteBuffer.getInt/getLong bounds, as Kotlin's would throw
    let get_i32 = |d: &[u8], at: i32| -> Result<i32, Fallback> {
        if at < 0 || at > size - 4 { Err(Fallback) } else { Ok(le_i32(d, at as usize)) }
    };
    let mut patched = 0;
    for i in 0..phnum {
        let at = phoff.wrapping_add(i.wrapping_mul(phentsize));
        if at.wrapping_add(56) > size {
            break;
        }
        if at < 0 || at > size - 56 {
            return Err(Fallback);
        }
        let au = at as usize;
        if le_i32(data, au) != 1 || (le_i32(data, au + 4) & 1) == 0 {
            continue;
        }
        let offset = le_i64(data, au + 8) as i32;
        let filesz = le_i64(data, au + 32) as i32;
        let start = offset.wrapping_add(3) & !3;
        let end = size.min(offset.wrapping_add(filesz)) & !3;
        let mut pos = start;
        while pos.wrapping_add(4) <= end {
            let replacement = match get_i32(data, pos)? {
                MOV_X8_SET_ROBUST_LIST => Some(NOP),
                MOV_X8_CLONE3 | MOV_X8_RSEQ => Some(MOV_X0_ENOSYS),
                _ => None,
            };
            if let Some(replacement) = replacement {
                let mut next = pos + 4;
                let limit = end.min(pos + 4 + WINDOW * 4);
                while next < limit {
                    let insn = get_i32(data, next)?;
                    if insn == SVC {
                        data[next as usize..next as usize + 4].copy_from_slice(&replacement.to_le_bytes());
                        patched += 1;
                        break;
                    }
                    if insn == MOV_X0_ENOSYS || (insn & 0x1f) == 8 {
                        break;
                    }
                    next += 4;
                }
            }
            pos = pos.wrapping_add(4);
        }
    }
    Ok(patched)
}

/// Positional reads: a file, or bytes (fuzzing and tests).
pub trait Source {
    fn read_at(&self, buf: &mut [u8], pos: u64) -> std::io::Result<usize>;
}
impl Source for File {
    fn read_at(&self, buf: &mut [u8], pos: u64) -> std::io::Result<usize> {
        FileExt::read_at(self, buf, pos)
    }
}
impl Source for [u8] {
    fn read_at(&self, buf: &mut [u8], pos: u64) -> std::io::Result<usize> {
        let start = usize::try_from(pos).unwrap_or(usize::MAX).min(self.len());
        let n = buf.len().min(self.len() - start);
        buf[..n].copy_from_slice(&self[start..start + n]);
        Ok(n)
    }
}

/// `FileChannel.read(buffer, position)` into a zeroed buffer: bytes read (-1 at EOF).
fn channel_read(file: &(impl Source + ?Sized), buf: &mut [u8], position: i64) -> Result<i64, Fallback> {
    if position < 0 {
        return Err(Fallback); // IllegalArgumentException
    }
    if buf.is_empty() {
        return Ok(0);
    }
    let mut total = 0usize;
    loop {
        match file.read_at(&mut buf[total..], (position as u64).saturating_add(total as u64)) {
            Ok(0) => break,
            Ok(n) => {
                total += n;
                // FileChannel.read returns after one successful pread; regular files fill fully
                if total == buf.len() {
                    break;
                }
            }
            Err(e) if e.kind() == std::io::ErrorKind::Interrupted => continue,
            Err(_) => return Err(Fallback),
        }
    }
    Ok(if total == 0 { -1 } else { total as i64 })
}

/// The absolute RUNPATH/RPATH directories (UTF-16, as Kotlin Strings).
pub fn elf_runpath(path: &str) -> Result<Vec<Vec<u16>>, Fallback> {
    // file.length(): 0 for a missing file
    let len = std::fs::metadata(path).map(|m| m.len()).unwrap_or(0);
    if len < 64 {
        return Ok(Vec::new());
    }
    let file = File::open(path).map_err(|_| Fallback)?;
    if file.metadata().map_err(|_| Fallback)?.is_dir() {
        return Err(Fallback); // RandomAccessFile refuses a directory
    }
    elf_runpath_from(&file)
}

/// [`elf_runpath`] on an open source of at least 64 bytes.
pub fn elf_runpath_from(file: &(impl Source + ?Sized)) -> Result<Vec<Vec<u16>>, Fallback> {
    let mut header = [0u8; 64];
    channel_read(file, &mut header, 0)?;
    if le_i32(&header, 0) != 0x464c_457f || header[4] != 2 || header[5] != 1 {
        return Ok(Vec::new());
    }
    let phoff = le_i64(&header, 32);
    let phentsize = le_u16(&header, 54);
    let phnum = le_u16(&header, 56);
    if phnum == 0 || phnum > 128 || phentsize < 56 {
        return Ok(Vec::new());
    }
    let mut table = vec![0u8; (phentsize * phnum) as usize];
    channel_read(file, &mut table, phoff)?;
    let mut loads: Vec<(i64, i64, i64)> = Vec::new();
    let (mut dyn_offset, mut dyn_size) = (-1i64, 0i64);
    for i in 0..phnum {
        let at = (i * phentsize) as usize;
        let kind = le_i32(&table, at);
        let offset = le_i64(&table, at + 8);
        let vaddr = le_i64(&table, at + 16);
        let filesz = le_i64(&table, at + 32);
        if kind == 1 {
            loads.push((vaddr, offset, filesz));
        }
        if kind == 2 {
            dyn_offset = offset;
            dyn_size = filesz;
        }
    }
    if dyn_offset < 0 || dyn_size <= 0 || dyn_size > 1 << 20 {
        return Ok(Vec::new());
    }
    let mut dynamic = vec![0u8; dyn_size as usize];
    channel_read(file, &mut dynamic, dyn_offset)?;
    let mut strtab = -1i64;
    let mut names: Vec<i64> = Vec::new();
    let mut at = 0usize;
    while at + 16 <= dynamic.len() {
        let tag = le_i64(&dynamic, at);
        let value = le_i64(&dynamic, at + 8);
        if tag == 0 {
            break;
        }
        if tag == 5 {
            strtab = value;
        }
        if tag == 15 || tag == 29 {
            names.push(value);
        }
        at += 16;
    }
    if strtab < 0 || names.is_empty() {
        return Ok(Vec::new());
    }
    let Some(strtab_offset) = loads
        .iter()
        .find(|(vaddr, _, size)| strtab >= *vaddr && strtab < vaddr.wrapping_add(*size))
        .map(|(vaddr, offset, _)| strtab.wrapping_sub(*vaddr).wrapping_add(*offset))
    else {
        return Ok(Vec::new());
    };
    let mut result = Vec::new();
    for name in names {
        let mut buffer = vec![0u8; 4096];
        let n = channel_read(file, &mut buffer, strtab_offset.wrapping_add(name))?;
        if n <= 0 {
            continue;
        }
        let n = n as usize;
        let end = buffer[..n].iter().position(|b| *b == 0).unwrap_or(n);
        let text = java_utf8(&buffer[..end]);
        for part in text.split(|c| *c == u16::from(b':')) {
            if part.first() == Some(&u16::from(b'/')) {
                let mut p = part.to_vec();
                while p.last() == Some(&u16::from(b'/')) {
                    p.pop();
                }
                result.push(p);
            }
        }
    }
    Ok(result)
}

// ---- PeVersionInfo ----------------------------------------------------------------------------

const RT_VERSION: i64 = 16;
const MAX_RES_SECTION: i32 = 64 * 1024 * 1024;

fn u8_at(b: &[u8], off: i32) -> i32 {
    if off < 0 || off as usize >= b.len() { 0 } else { i32::from(b[off as usize]) }
}
fn u16_at(b: &[u8], off: i32) -> i32 {
    u8_at(b, off) | (u8_at(b, off.wrapping_add(1)) << 8)
}
fn u32_at(b: &[u8], off: i32) -> i64 {
    i64::from(u8_at(b, off))
        | (i64::from(u8_at(b, off.wrapping_add(1))) << 8)
        | (i64::from(u8_at(b, off.wrapping_add(2))) << 16)
        | (i64::from(u8_at(b, off.wrapping_add(3))) << 24)
}
fn align4(x: i32) -> i32 {
    x.wrapping_add(3) & !3
}

/// PeVersionInfo.read: the version strings, or None (Kotlin catches every Throwable as null).
pub fn pe_version_info(path: &str) -> Option<Vec<(Vec<u16>, Vec<u16>)>> {
    let file = File::open(path).ok()?;
    if file.metadata().ok()?.is_dir() {
        return None;
    }
    let file_len = i64::try_from(file.metadata().ok()?.len()).ok()?;
    let read = |pos: i64, len: i32| -> Option<Vec<u8>> {
        if len <= 0 || pos < 0 || pos >= file_len {
            return None;
        }
        let n = i64::from(len).min(file_len - pos) as usize;
        if n == 0 {
            return None;
        }
        let mut buf = vec![0u8; n];
        file.read_exact_at(&mut buf, pos as u64).ok()?;
        Some(buf)
    };
    let blob = version_resource_bytes(&read)?;
    let map = parse_string_file_info(&blob);
    if map.is_empty() { None } else { Some(map) }
}

/// [`pe_version_info`] on the bytes of a file.
pub fn pe_version_info_bytes(data: &[u8]) -> Option<Vec<(Vec<u16>, Vec<u16>)>> {
    let file_len = data.len() as i64;
    let read = |pos: i64, len: i32| -> Option<Vec<u8>> {
        if len <= 0 || pos < 0 || pos >= file_len {
            return None;
        }
        let n = i64::from(len).min(file_len - pos) as usize;
        if n == 0 {
            return None;
        }
        Some(data[pos as usize..pos as usize + n].to_vec())
    };
    let blob = version_resource_bytes(&read)?;
    let map = parse_string_file_info(&blob);
    if map.is_empty() { None } else { Some(map) }
}

fn version_resource_bytes(read: &dyn Fn(i64, i32) -> Option<Vec<u8>>) -> Option<Vec<u8>> {
    let dos = read(0, 0x40)?;
    if u8_at(&dos, 0) != 0x4D || u8_at(&dos, 1) != 0x5A {
        return None;
    }
    let pe_off = u32_at(&dos, 0x3C) as i32;
    let coff = read(i64::from(pe_off), 24)?;
    if u8_at(&coff, 0) != 0x50 || u8_at(&coff, 1) != 0x45 || u8_at(&coff, 2) != 0 || u8_at(&coff, 3) != 0 {
        return None;
    }
    let num_sections = u16_at(&coff, 6);
    let size_opt = u16_at(&coff, 20);
    if num_sections <= 0 || num_sections > 96 || size_opt <= 0 {
        return None;
    }
    let opt_off = i64::from(pe_off) + 24;
    let opt = read(opt_off, size_opt)?;
    let magic = u16_at(&opt, 0);
    let dd_off = if magic == 0x20B { 112 } else { 96 };
    let res_dir_entry = dd_off + 2 * 8;
    if res_dir_entry + 8 > opt.len() as i32 {
        return None;
    }
    let res_rva = u32_at(&opt, res_dir_entry) as i32;
    let res_size = u32_at(&opt, res_dir_entry + 4) as i32;
    if res_rva == 0 || res_size == 0 {
        return None;
    }
    let sec_tab = read(opt_off + i64::from(size_opt), num_sections * 40)?;
    let (mut sec_va, mut sec_ptr, mut sec_raw, mut found) = (0i32, 0i64, 0i32, false);
    for i in 0..num_sections {
        let o = i * 40;
        if o + 40 > sec_tab.len() as i32 {
            break;
        }
        let va = u32_at(&sec_tab, o + 12) as i32;
        let v_size = u32_at(&sec_tab, o + 8) as i32;
        let raw = u32_at(&sec_tab, o + 16) as i32;
        let p_raw = u32_at(&sec_tab, o + 20);
        let span = v_size.max(raw);
        if res_rva >= va && res_rva < va.wrapping_add(span) {
            sec_va = va;
            sec_ptr = p_raw;
            sec_raw = raw;
            found = true;
            break;
        }
    }
    if !found || sec_raw <= 0 || sec_raw > MAX_RES_SECTION {
        return None;
    }
    let res = read(sec_ptr, sec_raw)?;
    let res_dir_start = res_rva.wrapping_sub(sec_va);
    if res_dir_start < 0 || res_dir_start.wrapping_add(16) > res.len() as i32 {
        return None;
    }
    let ver_type_dir = find_id_subdir(&res, res_dir_start, RT_VERSION, res_dir_start)?;
    let ver_data = first_data_entry(&res, ver_type_dir, res_dir_start, 0)?;
    data_entry_bytes(&res, ver_data, sec_va)
}

fn find_id_subdir(res: &[u8], dir_idx: i32, want_id: i64, res_dir_start: i32) -> Option<i32> {
    let size = res.len() as i32;
    if dir_idx.wrapping_add(16) > size {
        return None;
    }
    let total = u16_at(res, dir_idx.wrapping_add(12)) + u16_at(res, dir_idx.wrapping_add(14));
    let start = dir_idx.wrapping_add(16);
    for i in 0..total {
        let e = start.wrapping_add(i * 8);
        if e.wrapping_add(8) > size {
            break;
        }
        let id = u32_at(res, e);
        let off = u32_at(res, e.wrapping_add(4));
        if id & 0x8000_0000 == 0 && (id as i32) == want_id as i32 {
            if off & 0x8000_0000 != 0 {
                return Some(res_dir_start.wrapping_add((off & 0x7FFF_FFFF) as i32));
            }
            return None;
        }
    }
    None
}

/// Kotlin recursion: a cycle of directory offsets ends in StackOverflowError, caught as null.
fn first_data_entry(res: &[u8], dir_idx: i32, res_dir_start: i32, depth: u32) -> Option<i32> {
    if depth > 4096 {
        return None;
    }
    let size = res.len() as i32;
    if dir_idx.wrapping_add(16) > size {
        return None;
    }
    if u16_at(res, dir_idx.wrapping_add(12)) + u16_at(res, dir_idx.wrapping_add(14)) == 0 {
        return None;
    }
    let e = dir_idx.wrapping_add(16);
    if e.wrapping_add(8) > size {
        return None;
    }
    let off = u32_at(res, e.wrapping_add(4));
    if off & 0x8000_0000 != 0 {
        first_data_entry(res, res_dir_start.wrapping_add((off & 0x7FFF_FFFF) as i32), res_dir_start, depth + 1)
    } else {
        Some(res_dir_start.wrapping_add(off as i32))
    }
}

fn data_entry_bytes(res: &[u8], entry_idx: i32, sec_va: i32) -> Option<Vec<u8>> {
    let size = res.len() as i32;
    if entry_idx < 0 || entry_idx.wrapping_add(8) > size {
        return None;
    }
    let rva = u32_at(res, entry_idx) as i32;
    let len = u32_at(res, entry_idx + 4) as i32;
    let start = rva.wrapping_sub(sec_va);
    let end = start.wrapping_add(len);
    if len <= 0 || start < 0 || end > size {
        return None;
    }
    if end < start {
        return None; // copyOfRange throws, caught as null
    }
    Some(res[start as usize..end as usize].to_vec())
}

fn utf16z_len(b: &[u8], off: i32) -> i32 {
    let mut i = off;
    while i.wrapping_add(1) < b.len() as i32 {
        if i >= 0 && b[i as usize] == 0 && b[i as usize + 1] == 0 {
            break;
        }
        if i < 0 {
            // b[i] with a negative index throws in Kotlin; callers never pass one (offsets >= 0)
            break;
        }
        i += 2;
    }
    (i - off) / 2
}

fn utf16z(b: &[u8], off: i32, limit: i32) -> Vec<u16> {
    let mut out = Vec::new();
    let mut i = off;
    let end = limit.min(b.len() as i32);
    while i.wrapping_add(1) < end {
        let c = u8_at(b, i) | (u8_at(b, i + 1) << 8);
        if c == 0 {
            break;
        }
        out.push(c as u16);
        i += 2;
    }
    out
}

fn insert(out: &mut Vec<(Vec<u16>, Vec<u16>)>, key: Vec<u16>, value: Vec<u16>) {
    // LinkedHashMap.put: an existing key keeps its position
    if let Some(slot) = out.iter_mut().find(|(k, _)| *k == key) {
        slot.1 = value;
    } else {
        out.push((key, value));
    }
}

fn parse_string_file_info(b: &[u8]) -> Vec<(Vec<u16>, Vec<u16>)> {
    let mut out = Vec::new();
    if b.len() < 6 {
        return out;
    }
    let size = b.len() as i32;
    let root_len = u16_at(b, 0).min(size);
    let root_val_len = u16_at(b, 2);
    let mut pos = align4(6 + (utf16z_len(b, 6) + 1) * 2);
    pos = align4(pos + root_val_len);
    while pos + 6 <= root_len {
        let child_len = u16_at(b, pos);
        if child_len < 6 || pos + child_len > size {
            break;
        }
        let key = utf16z(b, pos + 6, size);
        if key == "StringFileInfo".encode_utf16().collect::<Vec<_>>() {
            parse_tables(b, pos, pos + child_len, &mut out);
        }
        pos = align4(pos + child_len);
        if child_len == 0 {
            break;
        }
    }
    out
}

fn parse_tables(b: &[u8], start: i32, end: i32, out: &mut Vec<(Vec<u16>, Vec<u16>)>) {
    let mut p = align4(start + 6 + (utf16z_len(b, start + 6) + 1) * 2);
    while p + 6 <= end {
        let table_len = u16_at(b, p);
        if table_len < 6 || p + table_len > end {
            break;
        }
        parse_strings(b, p, (p + table_len).min(end), out);
        p = align4(p + table_len);
        if table_len == 0 {
            break;
        }
    }
}

fn parse_strings(b: &[u8], start: i32, end: i32, out: &mut Vec<(Vec<u16>, Vec<u16>)>) {
    let size = b.len() as i32;
    let mut q = align4(start + 6 + (utf16z_len(b, start + 6) + 1) * 2);
    while q + 6 <= end {
        let str_len = u16_at(b, q);
        if str_len < 6 || q + str_len > end {
            break;
        }
        let key = utf16z(b, q + 6, size);
        let val_off = align4(q + 6 + (key.len() as i32 + 1) * 2);
        if !key.is_empty() && val_off < q + str_len {
            let value = kotlin_trim(&utf16z(b, val_off, q + str_len)).to_vec();
            if !value.is_empty() {
                insert(out, key, value);
            }
        }
        q = align4(q + str_len);
        if str_len == 0 {
            break;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn non_elf_is_left_alone() {
        let mut d = vec![0u8; 100];
        assert_eq!(elf_seccomp_patch(&mut d), Ok(0));
    }

    #[test]
    fn patches_a_robust_list_call() {
        let mut d = vec![0u8; 256];
        d[..6].copy_from_slice(&[0x7f, b'E', b'L', b'F', 2, 1]);
        d[18..20].copy_from_slice(&183u16.to_le_bytes());
        d[32..40].copy_from_slice(&64u64.to_le_bytes());
        d[54..56].copy_from_slice(&56u16.to_le_bytes());
        d[56..58].copy_from_slice(&1u16.to_le_bytes());
        d[64..68].copy_from_slice(&1u32.to_le_bytes());
        d[68..72].copy_from_slice(&5u32.to_le_bytes());
        d[72..80].copy_from_slice(&128u64.to_le_bytes());
        d[96..104].copy_from_slice(&128u64.to_le_bytes());
        d[128..132].copy_from_slice(&MOV_X8_SET_ROBUST_LIST.to_le_bytes());
        d[132..136].copy_from_slice(&SVC.to_le_bytes());
        assert_eq!(elf_seccomp_patch(&mut d), Ok(1));
        assert_eq!(le_i32(&d, 132), NOP);
        assert_eq!(elf_seccomp_patch(&mut d), Ok(0));
    }
}
