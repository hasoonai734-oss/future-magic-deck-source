#!/usr/bin/env python3
"""Test 22: point tests that import a ported helper's Python source (runpy / SourceFileLoader / load
helpers) at usr/local/lib/fmd-py. Usage: retarget_tests.py NAME [...]. Prints lines still naming
the helper by path so subprocess uses can be moved to fmd_impl.command() by hand."""
import re
import sys
from pathlib import Path

TESTS = Path(__file__).resolve().parents[1] / "tests"

for name in sys.argv[1:]:
    pat = re.compile(r"""(?:\w+\s*/\s*)?(?:BIN|SCRIPTS|LOCAL_BIN|OVERLAY_BIN|bin_dir)\s*/\s*(['"])%s\1""" % re.escape(name))
    for test in sorted(TESTS.glob("test_*.py")):
        text = test.read_text()
        if name not in text:
            continue
        lines = text.split("\n")
        changed = False
        for i, line in enumerate(lines):
            if name in line and re.search(r"run_path|SourceFileLoader|load\w*\(|spec_from_file_location", line) and pat.search(line):
                lines[i] = pat.sub("fmd_impl.python_source('%s')" % name, line)
                changed = True
        if changed:
            text = "\n".join(lines)
            if not re.search(r"^import fmd_impl$", text, re.M):
                m = re.search(r"^(import|from) .*$", text, re.M)
                text = text[: m.start()] + "import fmd_impl\n" + text[m.start():]
            test.write_text(text)
            print(f"{test.name}: retargeted {name}")
        for i, line in enumerate(text.split("\n")):
            if name in line and "python_source" not in line and "command(" not in line:
                print(f"  {test.name}:{i + 1}: {line.strip()[:140]}")
