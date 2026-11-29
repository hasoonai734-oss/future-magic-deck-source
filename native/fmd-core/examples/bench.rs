//! Native benchmark: the Rust parsers without JNI, with heap allocations counted.
//! Usage: cargo run --release --example bench -- <inputs file written by FmdCoreBenchTest>
use std::alloc::{GlobalAlloc, Layout, System};
use std::collections::BTreeMap;
use std::io::Read;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::time::Instant;

struct Counting;
static BYTES: AtomicUsize = AtomicUsize::new(0);
static PEAK: AtomicUsize = AtomicUsize::new(0);
static LIVE: AtomicUsize = AtomicUsize::new(0);

// SAFETY: forwards to the system allocator unchanged and only updates counters.
unsafe impl GlobalAlloc for Counting {
    unsafe fn alloc(&self, l: Layout) -> *mut u8 {
        BYTES.fetch_add(l.size(), Ordering::Relaxed);
        let live = LIVE.fetch_add(l.size(), Ordering::Relaxed) + l.size();
        PEAK.fetch_max(live, Ordering::Relaxed);
        // SAFETY: same layout contract as the caller's.
        unsafe { System.alloc(l) }
    }
    unsafe fn dealloc(&self, p: *mut u8, l: Layout) {
        LIVE.fetch_sub(l.size(), Ordering::Relaxed);
        // SAFETY: p came from System.alloc with this layout.
        unsafe { System.dealloc(p, l) }
    }
}

#[global_allocator]
static A: Counting = Counting;

fn read_inputs(path: &str) -> BTreeMap<String, Vec<Vec<u16>>> {
    let mut data = Vec::new();
    std::fs::File::open(path).and_then(|mut f| f.read_to_end(&mut data)).unwrap_or_else(|e| panic!("{path}: {e}"));
    let mut out: BTreeMap<String, Vec<Vec<u16>>> = BTreeMap::new();
    let mut i = 0;
    while i + 2 <= data.len() {
        let n = u16::from_be_bytes([data[i], data[i + 1]]) as usize;
        let kind = String::from_utf8_lossy(&data[i + 2..i + 2 + n]).into_owned();
        i += 2 + n;
        let len = u32::from_be_bytes([data[i], data[i + 1], data[i + 2], data[i + 3]]) as usize;
        i += 4;
        let s: Vec<u16> = data[i..i + 2 * len].as_chunks::<2>().0.iter().map(|c| u16::from_be_bytes(*c)).collect();
        i += 2 * len;
        out.entry(kind).or_default().push(s);
    }
    out
}

fn bench(name: &str, inputs: &[Vec<u16>], f: impl Fn(&[u16]) -> usize) {
    let mut sink = 0usize;
    for _ in 0..3 {
        for t in inputs {
            sink = sink.wrapping_add(f(t));
        }
    }
    let mut times = Vec::new();
    let mut bytes = 0.0;
    for _ in 0..7 {
        let b0 = BYTES.load(Ordering::Relaxed);
        let t0 = Instant::now();
        for t in inputs {
            sink = sink.wrapping_add(f(t));
        }
        times.push(t0.elapsed().as_nanos() as f64 / inputs.len() as f64);
        bytes = (BYTES.load(Ordering::Relaxed) - b0) as f64 / inputs.len() as f64;
    }
    times.sort_by(|a, b| a.total_cmp(b));
    println!("| {name} | {} | {:.0} | {:.0} | {sink_mod} |", inputs.len(), times[3], bytes, sink_mod = sink % 7);
}

fn main() {
    let path = std::env::args().nth(1).unwrap_or_else(|| "/workspace/fmd/rust/bench-inputs.bin".into());
    let inputs = read_inputs(&path);
    println!("| Function (native, no JNI) | Inputs | ns/call | heap bytes allocated/call | - |\n|---|---|---|---|---|");
    for kind in ["manifest", "manifest_big", "manifest_gen"] {
        if let Some(v) = inputs.get(kind) {
            bench(&format!("manifest ({kind})"), v, |t| fmd_core::vdf::manifest(t).name.len());
        }
    }
    if let Some(v) = inputs.get("prefetch") {
        bench("prefetch parse", v, |t| fmd_core::prefetch::parse(t).map_or(0, |p| p.0 as usize));
    }
    if let Some(v) = inputs.get("focus") {
        bench("focus clean", v, |t| fmd_core::focus::clean(t).len());
        bench("focus isCode", v, |t| usize::from(fmd_core::focus::is_code(t)));
    }
    println!("peak live heap during the run: {} bytes", PEAK.load(Ordering::Relaxed));
}
