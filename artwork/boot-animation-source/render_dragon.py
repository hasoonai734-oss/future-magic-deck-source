#!/usr/bin/env python3
"""Renders Future Magic Deck's Steam startup movie: the dragon logo rising out of black with a glow
ring and the name underneath, keeping the sound track of [sound] (the previous movie, or droiddeck-boot-sound.wav).

    python3 artwork/boot-animation-source/render_dragon.py 30 out.webm [sound]
    python3 artwork/boot-animation-source/render_dragon.py 60 out-60.webm [sound]
"""
import math
import subprocess
import sys
from pathlib import Path
from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = Path(__file__).resolve().parents[2]
LOGO = ROOT / "app/src/main/res/drawable-nodpi/logo.png"
SOUND = Path(__file__).with_name("droiddeck-boot-sound.wav")
W, H, DURATION = 1280, 720, 6.35
FONT = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"
PURPLE = (150, 100, 255)


def ease_out(t):
    t = min(1.0, max(0.0, t))
    return 1 - (1 - t) ** 3


def ease_in_out(t):
    t = min(1.0, max(0.0, t))
    return 3 * t * t - 2 * t * t * t


def main(fps, out, sound=SOUND):
    logo = Image.open(LOGO).convert("RGBA")
    font = ImageFont.truetype(FONT, 46)
    name = "Future Magic Deck"
    tw = font.getbbox(name)[2]
    glow_base = Image.new("L", (W, H), 0)
    ImageDraw.Draw(glow_base).ellipse((W / 2 - 260, 330 - 260, W / 2 + 260, 330 + 260), fill=255)
    glow_base = glow_base.filter(ImageFilter.GaussianBlur(90))
    frames = int(round(DURATION * fps))
    proc = subprocess.Popen([
        "ffmpeg", "-v", "error", "-y", "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{W}x{H}", "-r", str(fps), "-i", "-",
        "-i", str(sound), "-map", "0:v", "-map", "1:a", "-c:v", "libvpx", "-b:v", "1400k", "-crf", "10",
        "-deadline", "good", "-cpu-used", "2", "-auto-alt-ref", "0", "-pix_fmt", "yuv420p",
        "-c:a", "libopus", "-b:a", "128k", "-shortest", str(out),
    ], stdin=subprocess.PIPE)
    for i in range(frames):
        t = i / fps
        frame = Image.new("RGB", (W, H), (0, 0, 0))
        fade_out = 1 - ease_in_out((t - 5.75) / 0.55)
        appear = ease_out((t - 0.35) / 1.1) * fade_out
        if appear > 0:
            glow = 0.55 + 0.15 * math.sin(t * 2.2)
            frame.paste(Image.new("RGB", (W, H), PURPLE), (0, 0), glow_base.point(lambda v, g=glow * appear: int(v * g)))
            size = int(380 * (0.72 + 0.28 * appear))
            img = logo.resize((size, size), Image.LANCZOS)
            alpha = img.getchannel("A").point(lambda v, a=appear: int(v * a))
            frame.paste(img, (W // 2 - size // 2, 330 - size // 2), alpha)
            ring_t = (t - 1.25) / 1.1
            if 0 < ring_t < 1:
                d = ImageDraw.Draw(frame, "RGBA")
                r = 200 + 260 * ease_out(ring_t)
                a = int(200 * (1 - ring_t))
                d.ellipse((W / 2 - r, 330 - r, W / 2 + r, 330 + r), outline=(190, 150, 255, a), width=5)
        text = ease_out((t - 1.9) / 0.8) * fade_out
        if text > 0:
            layer = Image.new("RGBA", (W, H), (0, 0, 0, 0))
            ImageDraw.Draw(layer).text(((W - tw) / 2, 560 + 14 * (1 - text)), name, font=font, fill=(240, 236, 255, int(255 * text)))
            frame.paste(layer, (0, 0), layer)
        proc.stdin.write(frame.tobytes())
    proc.stdin.close()
    sys.exit(proc.wait())


if __name__ == "__main__":
    main(int(sys.argv[1]), sys.argv[2], *(sys.argv[3:4]))
