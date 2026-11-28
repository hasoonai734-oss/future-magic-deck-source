"""Test 14 second review: Future Magic Deck guest scripts fed damaged and random files."""
import importlib.machinery
import importlib.util
import json
import os
import random
import sys
import tempfile
import time
import types
import unittest
from pathlib import Path
from unittest import mock

BIN = Path(__file__).resolve().parents[1] / "linuxfs/overlay/usr/local/bin"


def load(name, alias):
    loader = importlib.machinery.SourceFileLoader(alias, str(BIN / name))
    spec = importlib.util.spec_from_loader(loader.name, loader)
    module = importlib.util.module_from_spec(spec)
    loader.exec_module(module)
    return module


def fake_gi():
    """droiddeck-screenreader imports gi (GLib/Gio) at the top; the parsing code does not need it."""
    gi = types.ModuleType("gi")
    gi.require_version = lambda *a: None
    repo = types.ModuleType("gi.repository")
    repo.Gio = types.SimpleNamespace()
    repo.GLib = types.SimpleNamespace(Error=Exception)
    gi.repository = repo
    return {"gi": gi, "gi.repository": repo}


with mock.patch.dict(sys.modules, fake_gi()):
    reader = load("droiddeck-screenreader", "fmd_reader_fuzz")
fex = load("droiddeck-fex", "fmd_fex_fuzz")
RNG = random.Random(0x464D44)
DAMAGED = ["", "{", "[]", "null", "42", '"text"', '{"general": []}', '{"profiles": {"default": "x"}}',
           '{"profiles": {"default": {"voices": {"default": []}}}}',
           '{"profiles": {"default": {"voices": {"default": {"family": "ar"}}}}}',
           '{"profiles": {"default": {"voices": {"default": {"family": {"lang": "ar", "dialect": 5}}}}}}',
           "\x00\xff garbage"]


def random_json(depth=0):
    kind = RNG.randrange(6 if depth < 4 else 4)
    if kind == 0:
        return RNG.choice([None, True, False])
    if kind == 1:
        return RNG.uniform(-1e6, 1e6)
    if kind == 2:
        return "".join(RNG.choice("arbc-_ ") for _ in range(RNG.randrange(8)))
    if kind == 3:
        return RNG.randrange(-5, 300)
    if kind == 4:
        return [random_json(depth + 1) for _ in range(RNG.randrange(4))]
    keys = ["general", "profiles", "default", "voices", "family", "lang", "dialect", "rate", "gain", "name", "x"]
    return {RNG.choice(keys): random_json(depth + 1) for _ in range(RNG.randrange(5))}


class OrcaSettingsFuzzTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.path = Path(tmp.name) / "user-settings.conf"

    def check(self, text):
        self.path.write_text(text)
        self.assertIsInstance(reader.read_orca_values(self.path), dict)
        data = reader.update_orca_settings(self.path, enabled=True, rate=50, pitch=5, volume=10, locale="ar-sa", voice="v")
        voice = data["profiles"]["default"]["voices"]["default"]
        self.assertEqual(voice["family"]["lang"], "ar")
        values = reader.read_orca_values(self.path)
        self.assertEqual(values["locale"], "ar-sa")
        self.assertEqual(values["rate"], 50.0)

    def test_damaged_files(self):
        for text in DAMAGED:
            with self.subTest(text=text):
                self.check(text)

    def test_random_files(self):
        for _ in range(400):
            self.check(json.dumps(random_json()))


class ReaderRequestFuzzTest(unittest.TestCase):
    def test_request_that_is_not_an_object_is_ignored(self):
        with tempfile.TemporaryDirectory() as tmp:
            request = Path(tmp) / "screenreader.json"
            service = types.SimpleNamespace(request_mtime=None, set_value=mock.Mock(), speech=mock.Mock())
            with mock.patch.object(reader, "request_path", return_value=request):
                for i, text in enumerate(["[]", "5", '"x"', "null", "{", '{"enabled": true}']):
                    request.write_text(text)
                    os.utime(request, ns=(i * 10**9, i * 10**9))
                    self.assertTrue(reader.Service.poll_request(service))
            service.set_value.assert_called_once_with("Enabled", True, "app")


class FexStateFuzzTest(unittest.TestCase):
    def test_future_failure_stamp_does_not_lock_the_update_out(self):
        with tempfile.TemporaryDirectory() as tmp:
            failed = Path(tmp) / "update-failed"
            failed.write_text("fex-1\n")
            future = time.time() + 86400
            os.utime(failed, (future, future))
            calls = []
            with mock.patch.object(fex, "STATE", tmp), \
                    mock.patch.object(fex, "OWN_FEX_TAG", str(Path(tmp) / "tag")), \
                    mock.patch.dict(os.environ, {"DD_FEX_TAG": "fex-1"}), \
                    mock.patch.object(fex.subprocess, "call", side_effect=lambda *a, **k: calls.append(a) or 1), \
                    mock.patch.object(fex, "say"):
                try:
                    fex.update_own_fex()
                except Exception:
                    pass
            self.assertEqual(len(calls), 1)

    def test_damaged_emulator_memory(self):
        with tempfile.TemporaryDirectory() as tmp:
            memory = Path(tmp) / "emu-choice.json"
            with mock.patch.object(fex, "EMU_MEMORY", str(memory)):
                for text in DAMAGED + [json.dumps(random_json()) for _ in range(200)]:
                    memory.write_text(text)
                    self.assertIn(fex.remembered_emu("220"), (None, fex.EMU_FEX, fex.EMU_BOX64))


if __name__ == "__main__":
    unittest.main()
