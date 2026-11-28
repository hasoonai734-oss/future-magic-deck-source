"""Future Magic Deck Test 12: Proton/runtime installs only when the player queued them (pending-installs.json)."""
import importlib.machinery
import importlib.util
import json
import os
import tempfile
import unittest
from pathlib import Path

BIN = Path(__file__).resolve().parents[1] / "linuxfs/overlay/usr/local/bin"


def load(name, alias):
    loader = importlib.machinery.SourceFileLoader(alias, str(BIN / name))
    spec = importlib.util.spec_from_loader(loader.name, loader)
    module = importlib.util.module_from_spec(spec)
    loader.exec_module(module)
    return module


compat = load("steam-compatibility", "fmd_compat_t12")


class PendingLayersTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.share = tmp.name
        self.steam = os.path.join(tmp.name, "Steam")
        os.makedirs(os.path.join(self.steam, "steamapps"))
        self.path = compat.pending_installs_path(self.steam)

    def manifest(self, app, flags):
        with open(os.path.join(self.steam, "steamapps", "appmanifest_%s.acf" % app), "w") as f:
            f.write('"AppState"\n{\n\t"appid"\t"%s"\n\t"StateFlags"\t"%d"\n}\n' % (app, flags))

    def test_path_sits_next_to_steam(self):
        self.assertEqual(self.path, os.path.join(self.share, "droiddeck-compat", "pending-installs.json"))

    def test_missing_or_bad_file_means_nothing_pending(self):
        self.assertEqual(compat.pending_layer_apps(self.steam), [])
        os.makedirs(os.path.dirname(self.path))
        for junk in ("not json", json.dumps({"version": 2, "apps": [1]}), json.dumps({"version": 1, "apps": "x"}), json.dumps([1])):
            with open(self.path, "w") as f:
                f.write(junk)
            self.assertEqual(compat.pending_layer_apps(self.steam), [])

    def test_round_trip_filters_invalid_ids(self):
        compat.write_pending_layer_apps(self.steam, ["1628350"])
        with open(self.path) as f:
            self.assertEqual(json.load(f), {"version": 1, "apps": ["1628350"]})
        with open(self.path, "w") as f:
            json.dump({"version": 1, "apps": [1628350, "2805730", 0, -3, "abc", None]}, f)
        self.assertEqual(compat.pending_layer_apps(self.steam), ["1628350", "2805730"])
        compat.write_pending_layer_apps(self.steam, [])
        self.assertFalse(os.path.exists(self.path))

    def test_only_fex_and_queued_layers_are_downloaded(self):
        self.manifest(compat.FEX_APPID, compat.FULLY_INSTALLED)
        self.assertEqual(compat.tool_downloads(self.steam), [])
        compat.write_pending_layer_apps(self.steam, [compat.SNIPER_APPID])
        self.assertEqual(compat.tool_downloads(self.steam), [(compat.SNIPER_APPID, "install")])

    def test_installed_layers_leave_the_queue(self):
        self.manifest(compat.FEX_APPID, compat.FULLY_INSTALLED)
        self.manifest(compat.SNIPER_APPID, compat.FULLY_INSTALLED)
        compat.write_pending_layer_apps(self.steam, [compat.SNIPER_APPID, "2805730"])
        self.assertEqual(compat.settle_pending_layer_apps(self.steam), ["2805730"])
        self.assertEqual(compat.pending_layer_apps(self.steam), ["2805730"])
        self.manifest("2805730", compat.FULLY_INSTALLED | compat.UPDATE_REQUIRED)
        self.assertEqual(compat.tool_downloads(self.steam), [("2805730", "update")])


if __name__ == "__main__":
    unittest.main()
