"""Test 22: run a guest helper as Python (default) or as its Rust port.

Set FMD_TOOLS=/path/to/host/fmd-tools to run the same tests against the Rust build (parity runs);
without it the Python original in usr/local/lib/fmd-py runs, exactly as before the port."""
import os
import sys
from pathlib import Path

TOOLS = Path(__file__).resolve().parents[1]
BIN = TOOLS / "linuxfs/overlay/usr/local/bin"
PYLIB = TOOLS / "linuxfs/overlay/usr/local/lib/fmd-py"


def rust():
    return os.environ.get("FMD_TOOLS") or None


def command(name):
    """argv prefix that runs guest helper `name`."""
    tools = rust()
    if tools and (PYLIB / name).exists():
        return [tools, name]
    path = PYLIB / name if (PYLIB / name).exists() else BIN / name
    return [sys.executable, str(path)]


def python_source(name):
    """Path of the Python implementation (for tests that import it)."""
    return PYLIB / name if (PYLIB / name).exists() else BIN / name
