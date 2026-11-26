#!/usr/bin/env python3
"""Builds Future Magic Deck's icons from artwork/future-magic-deck-logo-source.jpg (the dragon logo).

Run from the repository root: python3 tools/branding/make_logo.py
"""
from pathlib import Path
from PIL import Image, ImageDraw, ImageFilter

ROOT = Path(__file__).resolve().parents[2]
SRC = ROOT / "artwork/future-magic-deck-logo-source.jpg"
RES = ROOT / "app/src/main/res"
ART = ROOT / "artwork"
NAVY = (16, 7, 64)
NAVY_EDGE = (11, 5, 48)
NAVY_CENTRE = (38, 20, 102)
LAVENDER = (236, 230, 255)
LAVENDER_EDGE = (214, 202, 250)
CROP = (22, 13, 1002, 1001)  # the rounded square inside the white margin
RADIUS = 0.205               # corner radius as a share of the side
DENSITIES = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}


def rounded_mask(size, radius, inset=0, scale=4):
    big = Image.new("L", (size * scale, size * scale), 0)
    ImageDraw.Draw(big).rounded_rectangle(
        (inset * scale, inset * scale, (size - inset) * scale - 1, (size - inset) * scale - 1),
        radius=radius * size * scale, fill=255)
    return big.resize((size, size), Image.LANCZOS)


def circle_mask(size, scale=4):
    big = Image.new("L", (size * scale, size * scale), 0)
    ImageDraw.Draw(big).ellipse((0, 0, size * scale - 1, size * scale - 1), fill=255)
    return big.resize((size, size), Image.LANCZOS)


def radial(size, centre, edge):
    small = Image.new("RGB", (64, 64))
    px = small.load()
    for y in range(64):
        for x in range(64):
            d = min(1.0, (((x - 31.5) ** 2 + (y - 31.5) ** 2) ** 0.5) / 45.0)
            px[x, y] = tuple(int(c + (e - c) * d) for c, e in zip(centre, edge))
    return small.resize((size, size), Image.BICUBIC)


def load_art(size=1024):
    art = Image.open(SRC).convert("RGB").crop(CROP).resize((size, size), Image.LANCZOS)
    return art


def full_bleed(art):
    """The art with its white rounded corners filled with the background navy."""
    size = art.size[0]
    base = Image.new("RGB", (size, size), NAVY)
    base.paste(art, (0, 0), rounded_mask(size, RADIUS, inset=int(size * 0.006)))
    return base


def badge(art, size, pad=0.0):
    """Rounded-square logo on transparency (legacy icon, in-app logo)."""
    inner = int(round(size * (1 - 2 * pad)))
    a = art.resize((inner, inner), Image.LANCZOS).convert("RGBA")
    a.putalpha(rounded_mask(inner, RADIUS, inset=max(1, inner // 200)))
    out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    out.alpha_composite(a, ((size - inner) // 2, (size - inner) // 2))
    return out


def foreground(bleed, size, share=0.80, feather=0.07, clip_round=False):
    """Adaptive-icon foreground: the art at [share] of the 108dp layer, edges feathered into the background."""
    inner = int(round(size * share))
    a = bleed.resize((inner, inner), Image.LANCZOS).convert("RGBA")
    if clip_round:
        a.putalpha(rounded_mask(inner, RADIUS))
    else:
        f = max(1, int(inner * feather))
        m = Image.new("L", (inner, inner), 0)
        ImageDraw.Draw(m).rounded_rectangle((f, f, inner - f - 1, inner - f - 1), radius=inner * 0.12, fill=255)
        a.putalpha(m.filter(ImageFilter.GaussianBlur(f / 2)))
    out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    out.alpha_composite(a, ((size - inner) // 2, (size - inner) // 2))
    return out


def main():
    art = load_art()
    bleed = full_bleed(art)
    for name, k in DENSITIES.items():
        d = RES / f"mipmap-{name}"
        d.mkdir(exist_ok=True)
        layer = int(108 * k)
        radial(layer, NAVY_CENTRE, NAVY_EDGE).save(d / "ic_launcher_background.png", optimize=True)
        foreground(bleed, layer).save(d / "ic_launcher_foreground.png", optimize=True)
        radial(layer, LAVENDER, LAVENDER_EDGE).save(d / "ic_launcher_background_light.png", optimize=True)
        foreground(bleed, layer, share=0.70, clip_round=True).save(d / "ic_launcher_foreground_light.png", optimize=True)
        legacy = int(48 * k)
        badge(art, legacy, pad=0.04).save(d / "ic_launcher.png", optimize=True)
        r = art.resize((legacy, legacy), Image.LANCZOS).convert("RGBA")
        # the round icon shows the middle of the art, the corners are where the white margin was
        r = bleed.crop((40, 40, 984, 984)).resize((legacy, legacy), Image.LANCZOS).convert("RGBA")
        r.putalpha(circle_mask(legacy))
        r.save(d / "ic_launcher_round.png", optimize=True)
    badge(art, 512).save(RES / "drawable-nodpi/logo.png", optimize=True)
    # store / feature graphics
    badge(art, 512).save(ART / "future-magic-deck-icon-512.png", optimize=True)
    feature = radial(1024, NAVY_CENTRE, NAVY_EDGE).resize((1024, 500))
    feature.paste(badge(art, 420), (60, 40), badge(art, 420))
    feature.save(ART / "future-magic-deck-feature-graphic.png", optimize=True)
    social = radial(1280, NAVY_CENTRE, NAVY_EDGE).resize((1280, 640))
    social.paste(badge(art, 520), (380, 60), badge(art, 520))
    social.save(ART / "future-magic-deck-social-preview.png", optimize=True)


if __name__ == "__main__":
    main()
