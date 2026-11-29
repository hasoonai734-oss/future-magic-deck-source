#!/usr/bin/env python3
"""Move a ported guest script's Python original to usr/local/lib/fmd-py and put the Rust shim in
its place (Test 22). Usage: tools/fmd-tools/port.py droiddeck-<name> [...]"""
import shutil
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
BIN = ROOT / "linuxfs/overlay/usr/local/bin"
LIB = ROOT / "linuxfs/overlay/usr/local/lib/fmd-py"
SHIM = (Path(__file__).with_name("shim.sh.in")).read_text()

for name in sys.argv[1:]:
    src, dst = BIN / name, LIB / name
    LIB.mkdir(parents=True, exist_ok=True)
    if not dst.exists():
        shutil.move(src, dst)
    src.write_text(SHIM.replace("@NAME@", name))
    src.chmod(0o755)
    dst.chmod(0o755)
    print("ported", name)
