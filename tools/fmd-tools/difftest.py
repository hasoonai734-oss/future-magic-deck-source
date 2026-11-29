#!/usr/bin/env python3
"""Test 22 differential tester: run a ported guest helper's Python original and its Rust port on the
same generated inputs (files + argv + env) in twin temporary trees and compare exit status, stdout,
stderr and every resulting file (content and mode).

usage: difftest.py FMD_TOOLS_BINARY TOOL [CASES] [SEED]"""
import json
import os
import random
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PYLIB = ROOT / "linuxfs/overlay/usr/local/lib/fmd-py"


def snapshot(base):
    import re
    out = {}
    for path in sorted(base.rglob("*")):
        rel = re.sub(r"url-\d+-\d+", "url-PID-MS", str(path.relative_to(base)))
        if path.name.endswith(".dd-exec"):
            continue
        if path.is_symlink():
            out[rel] = ("link", os.readlink(path))
        elif path.is_dir():
            out[rel] = ("dir", path.stat().st_mode & 0o7777)
        else:
            out[rel] = ("file", path.stat().st_mode & 0o7777, path.read_bytes())
    return out


def json_value(r, depth=0):
    kinds = ["null", "bool", "int", "float", "str"] + (["list", "dict"] if depth < 3 else [])
    k = r.choice(kinds)
    if k == "null":
        return None
    if k == "bool":
        return r.random() < 0.5
    if k == "int":
        return r.choice([0, 1, -1, 42, 10 ** 30, r.randint(-1000, 1000)])
    if k == "float":
        return r.choice([0.5, 1.0, -0.0, 1e-7, 1e16, r.uniform(-1e6, 1e6)])
    if k == "str":
        return r.choice(["", "x", "é", "😀", "a\"b\\c\n", "\x7f"])
    if k == "list":
        return [json_value(r, depth + 1) for _ in range(r.randint(0, 3))]
    return {r.choice(["a", "steamvr", "motionSmoothing", "b"]): json_value(r, depth + 1) for _ in range(r.randint(0, 3))}


def steamvr_case(r):
    """files, argv (relative paths are under the tree), env"""
    keys = ["enableLinuxVulkanAsync", "motionSmoothing", "other", "x"]

    def section():
        return {r.choice(keys): json_value(r) for _ in range(r.randint(0, 4))}

    files = {}
    settings = r.choice(["absent", "valid", "valid", "valid", "junk", "notdict", "badsection"])
    if settings == "valid":
        doc = {k: json_value(r) for k in r.sample(["dashboard", "a", "b"], r.randint(0, 2))}
        if r.random() < 0.7:
            doc["steamvr"] = section()
        files["cfg/steamvr.vrsettings"] = json.dumps(doc, indent=r.choice([None, 2, 3]))
    elif settings == "junk":
        files["cfg/steamvr.vrsettings"] = r.choice(["", "{", "[1,]", "{\"a\": 1,}", "\ufeff{}", "nul", "{} x", "{\"a\"\n:\n\x01}"])
    elif settings == "notdict":
        files["cfg/steamvr.vrsettings"] = r.choice(["[]", "1", "\"s\"", "null"])
    elif settings == "badsection":
        files["cfg/steamvr.vrsettings"] = json.dumps({"steamvr": r.choice([None, [], 1, "x"])})
    backup = r.choice(["absent", "absent", "valid", "junk", "partial"])
    if backup == "valid":
        files["back/b.json"] = json.dumps({"section": r.random() < 0.5, "values": {
            k: [r.random() < 0.5, json_value(r)] for k in keys[:2]}})
    elif backup == "junk":
        files["back/b.json"] = r.choice(["", "{}", "truncated {", "{\"section\": 1, \"values\": {}}", "[]"])
    elif backup == "partial":
        files["back/b.json"] = json.dumps({"section": True, "values": {keys[0]: [True, 1]}})
    op = r.choice(["apply", "apply", "restore", "restore", "bogus"])
    argv = [op, "cfg/steamvr.vrsettings", r.choice(["back/b.json", "newdir/sub/b.json", "back/b.json"])]
    if r.random() < 0.05:
        argv = argv[: r.randint(0, 2)]
    return files, argv, {}


def make_zip(r, entries):
    import io, zipfile
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as z:
        for name, data, kind in entries:
            info = zipfile.ZipInfo(name, date_time=r.choice([(2024, 5, 6, 7, 8, 10), (1980, 1, 1, 0, 0, 0), (2107, 12, 31, 23, 59, 58)]))
            info.compress_type = r.choice([zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED])
            if kind == "link":
                info.external_attr = (0o120777 << 16)
            elif kind == "exec":
                info.external_attr = (0o100755 << 16)
            elif kind == "dir":
                info.external_attr = (0o40755 << 16) | 0x10
            z.writestr(info, data)
    out = bytearray(buf.getvalue())
    corrupt = r.random()
    if corrupt < 0.08 and len(out) > 40:
        i = r.randrange(len(out))
        out[i] ^= 1 << r.randrange(8)
    elif corrupt < 0.12:
        out = out[: r.randrange(len(out) + 1)]
    elif corrupt < 0.14:
        out = b"junk" + out
    return bytes(out)


def vzip(r, data):
    import lzma, struct, zlib
    props = r.choice([93, 93, 93, 0, 225, 5])
    lc, lp, pb = props % 9, (props // 9) % 5, props // 45
    try:
        body = lzma.compress(data, format=lzma.FORMAT_RAW,
                             filters=[{"id": lzma.FILTER_LZMA1, "dict_size": 1 << 16, "lc": lc, "lp": lp, "pb": pb}])
    except lzma.LZMAError:
        body = b"\x00" * 20
    crc, size = zlib.crc32(data), len(data)
    if r.random() < 0.08:
        crc ^= 1
    if r.random() < 0.05:
        body = body[: len(body) // 2]
    return b"VZa" + b"1234" + bytes([props]) + struct.pack("<I", 1 << 16) + body + struct.pack("<II", crc, size) + b"zv"


def preapply_case(r):
    names = ["a.txt", "dir/b.bin", "dir/", "linuxarm64/steam", "UPPER.txt", "lower.txt", "dir\\win.txt",
             "../evil", "/abs", "link", "sub/x/y/z.so", "é.txt", "dir/b.bin", "nul\x00trunc"]
    files, blocks = {}, []
    for b in range(r.randint(0, 3)):
        entries = []
        for _ in range(r.randint(0, 5)):
            n = r.choice(names)
            kind = r.choice(["file", "file", "exec", "link", "dir"]) if not n.endswith("/") else "dir"
            data = b"" if kind == "dir" else (r.choice([b"lower.txt", b"../outside", b"a.txt"]) if kind == "link" else bytes(r.randrange(256) for _ in range(r.randint(0, 300))) * r.randint(1, 3))
            entries.append((n, data, kind))
        z = make_zip(r, entries)
        name = f"pkg{b}.zip"
        attrs = {}
        style = r.choice(["file", "zipvz", "zipvz", "missing", "both"])
        if style == "file":
            files["pk/" + name] = z
            attrs["file"] = name
        elif style == "zipvz":
            files["pk/" + name + ".vz"] = vzip(r, z)
            attrs["zipvz"] = name + ".vz"
        elif style == "both":
            files["pk/" + name] = z
            attrs["zipvz"] = "absent.vz"
            attrs["file"] = name
        else:
            attrs["file"] = "nope.zip"
        attrs["size"] = "123"
        blocks.append((r.choice(["linux", "bins_linuxarm64", "linux"]), attrs))
    text = '"steam_client"\n{\n\t"version"\t\t"1700000000"\n'
    for block, attrs in blocks:
        text += f'\t"{block}"\n\t{{\n'
        for k, v in attrs.items():
            text += f'\t\t"{k}"\t\t"{v}"\n'
        text += "\t}\n"
    text += "}\n"
    if r.random() < 0.1:
        text = text.replace("\n", "\r\n")
    files["manifest"] = text
    if r.random() < 0.2:
        files["root/dir"] = "a file where a directory goes"
    if r.random() < 0.1:
        files["root/link"] = "existing"
    argv = ["pk", "root", "manifest", "steam_client_linuxarm64"]
    if r.random() < 0.03:
        argv = argv[: r.randint(0, 3)]
    return files, argv, {}


def systemd_run_case(r):
    """--user paths only (the others exec the real /usr/bin/systemd-run)."""
    opts = [["--user"], ["--user"], ["--scope"], ["--wait"], ["-W"], ["--pipe"], ["-P"], ["-t"], ["--pty"],
            ["-E", "FOO=bar baz"], ["--setenv=FOO=inline"], ["--setenv", "PATH=/nonexistent"], ["-E", "NOEQUALS"],
            ["--working-directory", "sub"], ["--working-directory=sub"], ["--working-directory="], ["--working-directory", "missing"],
            ["--unit", "x.service"], ["-u", "y"], ["--unit="], ["--collect"], ["-q"], ["--description=a=b"], ["--"]]
    argv = []
    for _ in range(r.randint(0, 5)):
        argv += r.choice(opts)
    if "--user" not in argv:
        argv.insert(r.randint(0, len(argv)), "--user")
    marker = "out.txt"
    cmd = r.choice([
        ["sh", "-c", f'echo "$FOO|$(pwd | sed s,.*/,,)|$0" > {marker}; echo stdout-$FOO; echo stderr >&2', "arg0"],
        ["/bin/sh", "-c", f"cat > {marker}"],
        ["definitely-not-a-command-xyz"],
        ["./sub/script.sh"],
        ["true"],
    ])
    files = {"sub/script.sh": "#!/bin/sh\necho script >> ../out.txt 2>/dev/null || echo script > out.txt\n", "sub/keep": ""}
    return files, argv + cmd, {"FOO": "env"}


def open_url_case(r):
    url = r.choice(["https://www.epicgames.com/activate?code=1", "http://Example.COM:80/x", "steam://openurl/https://store.steampowered.com/app/1",
                    "steam://openurl/file:///x", "file:///etc/passwd", "mailto:a@b.c", "https://[::1]/", "https://[1.2.3.4]/",
                    "https://exa\u2100mple/", "", "  https://lead", "https://é.example/ü", "http://user:pw@Host/"])
    argv = [] if r.random() < 0.1 else [url] + r.choice([[], ["extra"]])
    env = {}
    files = {"bin1/xdg-open": "#!/bin/sh\necho \"next xdg-open: $*\"\n", "bin2/xdg-open": "not executable"}
    choice = r.random()
    if choice < 0.5:
        env["DD_LAUNCH_DIR"] = r.choice(["session", "session/", "./session//x"])
    elif choice < 0.6:
        env["DD_LAUNCH_DIR"] = "blocked/sub"
        files["blocked"] = "a file"
    env["PATH"] = r.choice(["bin2:bin1:/usr/bin:/bin", "/nonexistent:bin1", "bin2", "", "bin1"])
    return files, argv, env


def vdf_text(r, names=("Registry", "HKCU", "Software", "Valve", "Steam", "Steamsteamglobal", "language", "x")):
    """Random, sometimes broken, Valve KeyValues text."""
    def name():
        n = r.choice(names)
        return r.choice([n, n.lower(), n.upper(), n + "\\\"q", "é" + n])

    def block(depth):
        parts = []
        for _ in range(r.randint(0, 4)):
            k = r.random()
            if k < 0.4 and depth < 6:
                parts.append('"%s"\n{\n%s}\n' % (name(), block(depth + 1)))
            elif k < 0.8:
                parts.append('"%s"%s"%s"\n' % (name(), r.choice(["\t\t", " ", "", "\n", "\x1c", "\u3000"]), r.choice(["english", "", "a\\nb", "1"])))
            elif k < 0.9:
                parts.append("// comment " + name() + "\n")
            else:
                parts.append(r.choice(["{", "}", '"open', "bare", "\\", "/", '"x\\\n"']))
        return "".join(parts)

    text = block(0)
    if r.random() < 0.6:
        text = '"Registry"\n{\n' + text + "}\n"
    data = text.encode()
    if r.random() < 0.2:
        data = data.replace(b"\n", b"\r\n")
    if r.random() < 0.1:
        data = data.replace(b"\n", b"\r")
    if r.random() < 0.1 and data:
        i = r.randrange(len(data))
        data = data[:i] + r.choice([b"\xff", b"\xc3", b"\x00"]) + data[i:]
    return data


def steam_language_case(r):
    files = {}
    home = r.choice(["home", "home", "home", "missing/home", "file"])
    if home == "file":
        files["file"] = "x"
    elif home == "home":
        if r.random() < 0.8:
            files["home/.steam/registry.vdf"] = vdf_text(r)
        e = r.random()
        if e < 0.5:
            files["home/.steam/exportedsettings.json"] = json.dumps({r.choice(["language", "a", "Language"]): r.choice(["english", "german", 1, None, ["x"]]) for _ in range(r.randint(0, 3))})
        elif e < 0.7:
            files["home/.steam/exportedsettings.json"] = r.choice([b"", b"[]", b"{", b"\xff{}", b'{"language": "german"}', b'"s"', b'{"a":1e400}'])
        elif e < 0.75:
            files["home/.steam/exportedsettings.json/x"] = "dir"
        if r.random() < 0.05:
            files["home/.steam/registry.vdf.droiddeck/x"] = "blocks tmp"
    lang = r.choice(["english", "german", "arabic", "schinese", "klingon", ""])
    argv = [home, lang]
    if r.random() < 0.05:
        argv = argv[: r.randint(0, 1)] + (["extra", "x"] if r.random() < 0.5 else [])
    return files, argv, {}


def desktop_games_case(r):
    files = {}
    env = {"HOME": "home"}
    argv = r.choice([[], ["steam"], ["steam", "extra"]])
    root = "home/.local/share/Steam" if not argv else "steam"
    if r.random() < 0.15:
        env["DD_STEAM_CLIENT_ARCH"] = "x86_64"
        env["DD_X64_HOME"] = r.choice(["", "x64home"])
        if not argv:
            root = (env["DD_X64_HOME"] or "home/.droiddeck-x64") + "/.local/share/Steam"
    ids = ["10", "228980", "730", "0730", "\u0667\u0663\u0660", "99999999999999999999999", "440", "570", "1"]
    libs = [root]
    if r.random() < 0.4:
        files[root + "/steamapps/libraryfolders.vdf"] = '"libraryfolders"\n{\n"0"\n{\n"path"\t\t"%s"\n}\n"1"\n{\n"path"\t\t"lib2"\n}\n}\n' % r.choice([root, "lib\\\\x", "steam/../steam"])
        libs.append("lib2")
    for lib in libs:
        if r.random() < 0.1:
            continue
        for _ in range(r.randint(0, 5)):
            appid = r.choice(ids)
            name = r.choice(["appmanifest_%s.acf" % appid, "appmanifest_%s.acf" % appid, "appmanifest_x.acf", "appmanifest_%s.acf.bak" % appid])
            if r.random() < 0.05:
                files["%s/steamapps/%s/x" % (lib, name)] = "dir"
                continue
            lines = []
            if r.random() < 0.9:
                lines.append('\t"name"%s"%s"' % (r.choice(["\t\t", " ", "", "\u3000"]), r.choice(["Half-Life", "", " spaced \x1c", "Multi\nLine", "Ünïcode", "a\\b"])))
            if r.random() < 0.9:
                lines.append('\t"StateFlags"\t\t"%s"' % r.choice(["4", "6", "2", "1026", "0", "\u0664", "99999999999999999999996"]))
            if r.random() < 0.5:
                d = r.choice(["Game", "Proton 9.0"])
                lines.append('\t"installdir"\t\t"%s"' % d)
                if d.startswith("Proton"):
                    files["%s/steamapps/common/%s/toolmanifest.vdf" % (lib, d)] = "x"
            text = '"AppState"\n{\n' + "\n".join(lines) + "\n}\n"
            data = text.encode()
            if r.random() < 0.1:
                data = data.replace(b"\n", b"\r\n")
            if r.random() < 0.05:
                data += b"\xff"
            files["%s/steamapps/%s" % (lib, name)] = data
            if r.random() < 0.3:
                files["%s/appcache/librarycache/%s/%s" % (root, appid, r.choice(["logo.png", "header.jpg", "library_600x900.jpg"]))] = "img"
        if r.random() < 0.6:
            files["%s/steamapps/common/keep" % lib] = ""
    apps = "home/.local/share/applications"
    for _ in range(r.randint(0, 4)):
        k = r.random()
        if k < 0.4:
            files[apps + "/steam_app_%d.desktop" % r.randint(0, 9)] = "[Desktop Entry]\nExec=steam steam://rungameid/%s\n" % r.choice(ids)
        elif k < 0.8:
            files[apps + "/droiddeck-game-%s.desktop" % r.choice(ids + ["x", "", "\u00b2"])] = r.choice(["stale", b"\xff"])
        elif k < 0.9:
            files[apps + "/droiddeck-game-%s.desktop/x" % r.choice(ids)] = "dir"
        else:
            files[apps + "/other.txt"] = "steam://rungameid/1"
    for label in ("Steam Games", "SD Games"):
        k = r.random()
        if k < 0.2:
            files["home/" + label] = ("link", r.choice([root + "/steamapps/common", "/nonexistent", "../" + root + "/steamapps/common"]))
        elif k < 0.3:
            files["home/" + label] = "file"
        elif k < 0.35:
            files["home/" + label + "/x"] = "dir"
    if r.random() < 0.03:
        files["home/.local/share"] = "blocks"
    return files, argv, env


def steam_config_text(r):
    """Random config.vdf text for the ui-scale / shaders helpers."""
    def q(s):
        return '"%s"' % s

    def kv(k, v):
        return q(k) + r.choice([" ", "\t\t", "\n", ""]) + q(v)

    def blk(k, body):
        return q(k) + r.choice([" ", "\n", "\t"]) + "{" + r.choice(["\n", " ", ""]) + body + r.choice(["\n", " ", ""]) + "}"

    def case(s):
        return r.choice([s, s, s.lower(), s.upper()])

    parts = []
    if r.random() < 0.5:
        parts.append(blk(case("UI"), r.choice([
            "", kv("other", "unchanged"),
            blk(case("display"), " ".join(r.choice([
                blk("Current", kv("ScaleFactor", "0.95")),
                blk("External: gamescope|||Windowed", kv(case("ScaleFactor"), "1.7")),
                blk("External: other", kv("ScaleFactor", "-1") + (kv("scalefactor", "2") if r.random() < 0.1 else "")),
                kv("x", "y")]) for _ in range(r.randint(0, 3)))),
            kv("display", "bad")])))
        if r.random() < 0.05:
            parts.append(kv("UI", "bad"))
    if r.random() < 0.5:
        parts.append(blk(case("Gamescope"), r.choice(["", kv("EnableSteamNativeExternalResolution", r.choice(["0", "1"])), kv("x", "1")])))
    if r.random() < 0.05:
        parts.append(kv("Gamescope", "flat"))
    if r.random() < 0.5:
        parts.append(blk(case("Customization"), r.choice(["", blk("Screensaver", r.choice(["", kv("WhileInGame", "1"), kv("CurrentScreensaver", "x") + "\n" + kv("whileingame", "0")])), kv("Screensaver", "flat")])))
    if r.random() < 0.6:
        inner = r.choice(["", kv("DisableShaderCache", r.choice(["0", "1", "x"])), blk("DisableShaderCache", ""), kv("DisableShaderCache", "0") + kv("disableshadercache", "1")])
        sw = blk("Software", blk("Valve", blk(case("Steam"), r.choice([blk("ShaderCacheManager", inner), kv("keep", 'quoted \\"text\\" and { braces }'), ""]))))
        parts.append(sw if r.random() < 0.9 else kv("Software", "flat"))
    if r.random() < 0.3:
        parts.append("// comment " + r.choice(["{", "}", '"']))
    body = r.choice(["\n", " ", "\n\t"]).join(parts)
    text = r.choice(["", "// lead\n"]) + blk(case("InstallConfigStore"), body) + r.choice(["", "\n", "\n\n", " // tail"])
    k = r.random()
    if k < 0.04:
        n = r.choice([989, 990, 991, 992, 993, 994, 995, 1200])
        text = '"InstallConfigStore"\n{\n' + '"a" {' * n + "}" * n + "}\n"
    elif k < 0.1:
        text = r.choice(['"InstallConfigStore" {', "garbage", '"InstallConfigStore" { "UI" "bad" }', "", '"a" "b"', "}", '"InstallConfigStore" { "x" }', '"InstallConfigStore" "flat"', '"k" {} "InstallConfigStore" {}', '"unterminated\\'])
    elif k < 0.15:
        i = r.randrange(len(text) + 1)
        text = text[:i] + r.choice(["{", "}", '"', "\\", "x", "\u3000", "\x1c"]) + text[i:]
    data = text.encode()
    if r.random() < 0.1:
        data = data.replace(b"\n", b"\r\n")
    if r.random() < 0.03:
        data += b"\xff"
    return data


def steam_ui_scale_case(r):
    files = {}
    root = r.choice(["steam", "steam", "steam/", "./steam//", "missing", "file"])
    if root == "file":
        files["file"] = "x"
    elif r.random() < 0.85:
        files["steam/config/config.vdf"] = steam_config_text(r)
    for m in ("ui-scale", "native-resolution", "screensaver", "screensaver-choice"):
        if r.random() < 0.15:
            files["steam/config/droiddeck-%s-initialized" % m] = "1\n"
    if r.random() < 0.03:
        files["steam/config/config.vdf/x"] = "dir"
    if r.random() < 0.03:
        files["steam/config"] = "file"
    w = r.choice(["1280", "1280", "1920", "2560", "0", "16385", "320", " 800 ", "1_280", "x", "\u0661\u0662\u0668\u0660", "", "9" * 4301, "-1280"])
    h = r.choice(["720", "720", "1080", "1440", "319", "720x"])
    argv = [root, w, h]
    if r.random() < 0.05:
        argv = argv[: r.randint(0, 2)]
    return files, argv, {}


def steam_shaders_case(r):
    files = {}
    if r.random() < 0.8:
        files["steam/config/config.vdf"] = steam_config_text(r)
    if r.random() < 0.3:
        files["steam2/config/config.vdf"] = steam_config_text(r)
    elif r.random() < 0.3:
        files["steam2/keep"] = ""
    files["afile"] = "x"
    if r.random() < 0.03:
        files["steam/config/config.vdf/x"] = "dir"
    roots = r.sample(["steam", "steam2", "missing", "afile", "steam/"], r.randint(1, 3))
    argv = [r.choice(["0", "1", "1", "0", "2", ""])] + roots
    if r.random() < 0.05:
        argv = argv[:1]
    return files, argv, {}


CASES = {"droiddeck-steam-ui-scale": steam_ui_scale_case, "droiddeck-steam-shaders": steam_shaders_case, "droiddeck-desktop-games": desktop_games_case, "droiddeck-steam-language": steam_language_case, "droiddeck-open-url": open_url_case, "droiddeck-systemd-run": systemd_run_case, "droiddeck-steamvr-settings": steamvr_case, "droiddeck-steam-preapply": preapply_case}


SETTLE = {"droiddeck-systemd-run": 0.25}


def normalise(err):
    """Uncaught exceptions: compare only the final `Class: message` line of the traceback."""
    import re
    text = re.sub(r"(/\.[A-Za-z0-9.-]+?)[a-z0-9_]{8}'", r"\1TMPNAME'", err.decode(errors="replace"))
    marker = "Traceback (most recent call last):"
    if marker in text:
        before, after = text.split(marker, 1)
        return before + "TRACEBACK " + after.strip().splitlines()[-1]
    return text


def run(cmd, tree, files, argv, env):
    for rel, content in files.items():
        p = tree / rel
        try:
            p.parent.mkdir(parents=True, exist_ok=True)
            if isinstance(content, tuple):
                if content[0] == "link":
                    os.symlink(content[1], p)
                else:
                    p.mkdir(exist_ok=True)
                continue
            p.write_bytes(content.encode() if isinstance(content, str) else content)
        except OSError:
            continue  # a generated path that conflicts with another one
        if content.startswith("#!") if isinstance(content, str) else False:
            p.chmod(0o755)
    full_env = dict(os.environ, **env)
    full_env.pop("FMD_TOOLS", None)
    res = subprocess.run(cmd + argv, cwd=tree, env=full_env, capture_output=True, timeout=30, stdin=subprocess.DEVNULL)
    if SETTLE.get(cmd[-1]):
        import time
        time.sleep(SETTLE[cmd[-1]])
    return res.returncode, res.stdout, normalise(res.stderr), snapshot(tree)


def main():
    rust_bin, tool = sys.argv[1], sys.argv[2]
    cases = int(sys.argv[3]) if len(sys.argv) > 3 else 500
    seed = int(sys.argv[4]) if len(sys.argv) > 4 else 22
    r = random.Random(seed)
    bad = 0
    from collections import Counter
    outcomes = Counter()
    for i in range(cases):
        files, argv, env = CASES[tool](r)
        results = []
        for cmd in ([sys.executable, str(PYLIB / tool)], [rust_bin, tool]):
            # one fixed path for both runs, so absolute paths in messages compare equal
            tree = Path(f"/workspace/fmd/scratch/fmd-diff-{os.getpid()}")
            tree.mkdir()
            try:
                results.append(run(cmd, tree, files, argv, env))
            finally:
                shutil.rmtree(tree)
        outcomes[(results[0][0], results[0][2][:60])] += 1
        if results[0] != results[1]:
            bad += 1
            if bad <= 5:
                print(f"MISMATCH case {i}: argv={argv} files={files!r}")
                for label, res in zip(("python", "rust"), results):
                    print(f"  {label}: rc={res[0]} out={res[1]!r} err={res[2]!r}")
                    print(f"     files={res[3]!r}"[:1500])
    if os.environ.get("DIFF_STATS"):
        for k, v in outcomes.most_common():
            print(f"  {v:5d} x rc={k[0]} {k[1]!r}")
    print(f"{tool}: {cases} cases, {bad} mismatches")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
