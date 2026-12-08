#!/usr/bin/env python3
"""
Draws the place icons for the offline map (Google Maps style: a coloured circle, white edge, white sign)
into app/src/main/assets/maptheme/icons/*.png. Run: python3 tools/maptheme/icons.py
"""
from pathlib import Path
from PIL import Image, ImageDraw

S = 384          # drawn big, then shrunk (smooth edges)
OUT = 96

ICONS = {
    "fuel": "#1A73E8", "food": "#F57C00", "cafe": "#E8710A", "shop": "#4285F4", "hospital": "#EA4335",
    "pharmacy": "#D93025", "parking": "#4F7DF3", "hotel": "#E8467C", "mosque": "#6F7F99",
}
W = (255, 255, 255, 255)


def glyph(d: ImageDraw.ImageDraw, name: str):
    c = S / 2
    lw = int(S * 0.055)
    if name == "fuel":
        d.rounded_rectangle([c - 70, c - 85, c + 20, c + 85], 14, fill=W)
        d.rectangle([c - 52, c - 62, c + 2, c - 18], fill=None, outline=(0, 0, 0, 0))
        d.rectangle([c - 50, c - 60, c, c - 20], fill=ICONS_RGBA["fuel"])
        d.line([c + 20, c - 40, c + 60, c - 10, c + 60, c + 50, c + 40, c + 60], fill=W, width=lw, joint="curve")
    elif name == "food":
        d.line([c - 45, c - 85, c - 45, c + 85], fill=W, width=lw)
        for dx in (-70, -45, -20):
            d.line([c + dx, c - 85, c + dx, c - 30], fill=W, width=int(lw * 0.7))
        d.arc([c - 70, c - 70, c - 20, c - 10], 0, 180, fill=W, width=int(lw * 0.7))
        d.pieslice([c + 15, c - 85, c + 75, c + 15], 270, 90, fill=W)
        d.line([c + 45, c - 85, c + 45, c + 85], fill=W, width=lw)
    elif name == "cafe":
        d.rounded_rectangle([c - 75, c - 50, c + 35, c + 55], 26, fill=W)
        d.arc([c + 10, c - 35, c + 80, c + 30], 270, 90, fill=W, width=lw)
        d.line([c - 85, c + 80, c + 45, c + 80], fill=W, width=lw)
    elif name == "shop":
        d.rounded_rectangle([c - 75, c - 40, c + 75, c + 85], 16, fill=W)
        d.arc([c - 40, c - 95, c + 40, c - 5], 180, 360, fill=W, width=lw)
    elif name in ("hospital", "pharmacy"):
        a = 30 if name == "hospital" else 24
        d.rectangle([c - a, c - 85, c + a, c + 85], fill=W)
        d.rectangle([c - 85, c - a, c + 85, c + a], fill=W)
    elif name == "parking":
        d.rectangle([c - 55, c - 85, c - 20, c + 85], fill=W)
        d.ellipse([c - 70, c - 85, c + 65, c + 15], fill=W)
        d.ellipse([c - 20, c - 50, c + 30, c - 20], fill=ICONS_RGBA["parking"])
        d.rectangle([c - 20, c - 50, c + 5, c - 20], fill=ICONS_RGBA["parking"])
    elif name == "hotel":
        d.rectangle([c - 90, c - 70, c - 65, c + 70], fill=W)
        d.rectangle([c - 90, c + 5, c + 90, c + 30], fill=W)
        d.rectangle([c + 65, c + 5, c + 90, c + 70], fill=W)
        d.ellipse([c - 60, c - 45, c - 15, c], fill=W)
        d.rounded_rectangle([c - 5, c - 40, c + 90, c + 5], 16, fill=W)
    elif name == "mosque":
        d.pieslice([c - 60, c - 70, c + 40, c + 30], 180, 360, fill=W)
        d.rectangle([c - 60, c - 20, c + 40, c + 85], fill=W)
        d.rectangle([c + 55, c - 75, c + 80, c + 85], fill=W)
        d.polygon([(c + 55, c - 75), (c + 67, c - 100), (c + 80, c - 75)], fill=W)
        d.line([c - 10, c - 70, c - 10, c - 95], fill=W, width=int(lw * 0.6))


def rgba(h):
    h = h.lstrip("#")
    return tuple(int(h[i:i + 2], 16) for i in (0, 2, 4)) + (255,)


ICONS_RGBA = {k: rgba(v) for k, v in ICONS.items()}

if __name__ == "__main__":
    root = Path(__file__).resolve().parents[2]
    out = root / "app/src/main/assets/maptheme/icons"
    out.mkdir(parents=True, exist_ok=True)
    for name, col in ICONS.items():
        im = Image.new("RGBA", (S, S), (0, 0, 0, 0))
        d = ImageDraw.Draw(im)
        d.ellipse([4, 4, S - 4, S - 4], fill=W)                       # white edge
        d.ellipse([22, 22, S - 22, S - 22], fill=ICONS_RGBA[name])    # colour
        glyph(d, name)
        im.resize((OUT, OUT), Image.LANCZOS).save(out / f"{name}.png", optimize=True)
    print("wrote", len(ICONS), "icons to", out)
