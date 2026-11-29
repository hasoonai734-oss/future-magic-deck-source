"""Test 22: the usr/local/bin shims that run the Rust ports (fmd-tools) with a Python fallback."""
import os
import subprocess
import tempfile
import unittest
from pathlib import Path

import fmd_impl

SHIM = Path(__file__).resolve().parents[1] / "fmd-tools/shim.sh.in"


def shims():
    for path in sorted(fmd_impl.BIN.iterdir()):
        if path.is_file() and "fmd-tools" in path.read_text(errors="replace")[:400] and "@NAME@" not in path.read_text():
            yield path


class ShimLayout(unittest.TestCase):
    def test_every_shim_has_its_python_original_and_names_itself(self):
        found = list(shims())
        self.assertGreater(len(found), 0)
        for shim in found:
            with self.subTest(shim=shim.name):
                self.assertEqual(shim.read_text(), SHIM.read_text().replace("@NAME@", shim.name))
                self.assertTrue((fmd_impl.PYLIB / shim.name).is_file())
                self.assertTrue(os.access(shim, os.X_OK))

    def test_every_python_original_has_a_shim(self):
        for original in fmd_impl.PYLIB.iterdir():
            if original.name == "__pycache__":
                continue  # written by tests that import the Python originals; not shipped
            with self.subTest(original=original.name):
                self.assertIn(fmd_impl.BIN / original.name, list(shims()))

    @unittest.skipUnless(fmd_impl.rust(), "FMD_TOOLS not set")
    def test_the_rust_binary_provides_every_shimmed_tool(self):
        listed = subprocess.run([fmd_impl.rust(), "--list"], capture_output=True, text=True, check=True).stdout.split()
        for shim in shims():
            self.assertIn(shim.name, listed)


class ShimBehaviour(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        root = Path(self.tmp.name)
        self.bin = root / "usr/local/bin"
        lib = root / "usr/local/lib/fmd-py"
        self.bin.mkdir(parents=True)
        lib.mkdir(parents=True)
        self.shim = self.bin / "droiddeck-demo"
        self.shim.write_text(SHIM.read_text().replace("@NAME@", "droiddeck-demo"))
        self.shim.chmod(0o755)
        (lib / "droiddeck-demo").write_text("import os, sys\nprint('python', *sys.argv[1:], os.environ.get('FMD_SHIM'))\n")
        self.tools = self.bin / "fmd-tools"
        self.tools.write_text('#!/bin/sh\necho rust "$@" "$FMD_SHIM" "$FMD_ARGV0"\n')
        self.tools.chmod(0o755)
        self.env = {k: v for k, v in os.environ.items() if not k.startswith("FMD_")}

    def tearDown(self):
        self.tmp.cleanup()

    def run_shim(self, *args, path=None, **env):
        return subprocess.run([str(path or self.shim), *args], env=dict(self.env, **env),
                              capture_output=True, text=True, check=True).stdout.split()

    def test_runs_rust_by_default(self):
        self.assertEqual(self.run_shim("a b", "c"), ["rust", "droiddeck-demo", "a", "b", "c", str(self.shim), str(self.shim)])

    def test_fmd_py_selects_python(self):
        for value in ("droiddeck-demo", "x,droiddeck-demo", "all"):
            with self.subTest(value=value):
                self.assertEqual(self.run_shim("a", FMD_PY=value), ["python", "a", str(self.shim)])
        self.assertEqual(self.run_shim("a", FMD_PY="droiddeck-other")[0], "rust")

    def test_missing_binary_falls_back_to_python(self):
        self.tools.unlink()
        self.assertEqual(self.run_shim("a"), ["python", "a", str(self.shim)])

    def test_symlinked_invocation_finds_its_files(self):
        link = Path(self.tmp.name) / "xdg-open"
        link.symlink_to(self.shim)
        self.assertEqual(self.run_shim("u", path=link), ["rust", "droiddeck-demo", "u", str(self.shim), str(link)])
        self.assertEqual(self.run_shim("u", path=link, FMD_PY="all"), ["python", "u", str(self.shim)])

    def test_fmd_tools_override(self):
        other = Path(self.tmp.name) / "other-tools"
        other.write_text('#!/bin/sh\necho other "$@"\n')
        other.chmod(0o755)
        self.assertEqual(self.run_shim("z", FMD_TOOLS=str(other)), ["other", "droiddeck-demo", "z"])


class PythonConsumers(unittest.TestCase):
    """A Python helper that still loads a ported helper as a module must load the Python source in
    lib/fmd-py, not the sh shim left in bin (Test 22 finding R9)."""

    def test_module_loads_point_at_python_source(self):
        import re
        ported = [p.name for p in fmd_impl.PYLIB.iterdir() if p.name != "__pycache__"]
        roots = [fmd_impl.BIN, fmd_impl.TOOLS / "linuxfs/desktop", fmd_impl.TOOLS / "desktop-kde/overlay", fmd_impl.TOOLS / "ubuntu/overlay-desktop"]
        for root in roots:
            for path in (root.rglob("*") if root.is_dir() else ()):
                if not path.is_file() or path.is_symlink():
                    continue
                try:
                    text = path.read_text()
                except (UnicodeDecodeError, OSError):
                    continue
                if not text.startswith("#!") or "python" not in text.splitlines()[0]:
                    continue
                for line in text.splitlines():
                    if not re.search(r"run_path|SourceFileLoader|spec_from_file_location|with_name", line):
                        continue
                    for name in ported:
                        if re.search(r"[\"'/]" + re.escape(name) + r"[\"']", line):
                            with self.subTest(file=str(path), name=name):
                                self.assertIn("lib/fmd-py/" + name, text)


if __name__ == "__main__":
    unittest.main()
