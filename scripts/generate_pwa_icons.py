#!/usr/bin/env python3
"""Generate the PWA / Apple touch icons for Sunset Vlogs.

Matches the favicon: dark background, a gradient sun with eight rays and a
horizon line. Run from the repo root with Pillow installed:

    python scripts/generate_pwa_icons.py

Writes into frontend/public/icons/:
    icon-180.png        apple-touch-icon (opaque, no transparency)
    icon-192.png        manifest
    icon-512.png        manifest
    icon-1024.png       master (store / future use)
    maskable-512.png    Android maskable (content inside the 80% safe zone)
"""

from __future__ import annotations

import math
from pathlib import Path

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "frontend" / "public" / "icons"
OUT.mkdir(parents=True, exist_ok=True)

BG = (11, 11, 15)
SUN_TOP = (255, 193, 94)
SUN_BOTTOM = (255, 95, 31)
RAY = (255, 140, 66)
HORIZON = (255, 122, 41)
MASTER = 1024


def vertical_gradient(size: int, top: tuple[int, int, int], bottom: tuple[int, int, int]) -> Image.Image:
    image = Image.new("RGBA", (size, size))
    pixels = image.load()
    for y in range(size):
        t = y / (size - 1)
        colour = (
            round(top[0] + (bottom[0] - top[0]) * t),
            round(top[1] + (bottom[1] - top[1]) * t),
            round(top[2] + (bottom[2] - top[2]) * t),
            255,
        )
        for x in range(size):
            pixels[x, y] = colour
    return image


def draw_icon(size: int = MASTER) -> Image.Image:
    image = Image.new("RGBA", (size, size), BG + (255,))
    cx = size / 2
    cy = size * 0.46

    # Soft glow behind the sun.
    glow = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    glow_draw = ImageDraw.Draw(glow)
    for radius in range(int(size * 0.52), 0, -2):
        alpha = int(30 * (1 - radius / (size * 0.52)))
        glow_draw.ellipse(
            (cx - radius, cy - radius, cx + radius, cy + radius),
            fill=(255, 122, 41, max(0, alpha)),
        )
    image.alpha_composite(glow)

    # Sun: a circle filled with a vertical orange-to-yellow gradient.
    sun_size = int(size * 0.50)
    sun = vertical_gradient(sun_size, SUN_TOP, SUN_BOTTOM)
    mask = Image.new("L", (sun_size, sun_size), 0)
    ImageDraw.Draw(mask).ellipse((0, 0, sun_size - 1, sun_size - 1), fill=255)
    image.paste(sun, (round(cx - sun_size / 2), round(cy - sun_size / 2)), mask)

    draw = ImageDraw.Draw(image)

    # Eight rays with rounded caps.
    inner = size * 0.315
    outer = size * 0.385
    width = max(2, round(size * 0.035))
    for index in range(8):
        angle = math.radians(index * 45)
        x1 = cx + math.cos(angle) * inner
        y1 = cy + math.sin(angle) * inner
        x2 = cx + math.cos(angle) * outer
        y2 = cy + math.sin(angle) * outer
        draw.line([(x1, y1), (x2, y2)], fill=RAY + (255,), width=width)
        for x, y in ((x1, y1), (x2, y2)):
            draw.ellipse((x - width / 2, y - width / 2, x + width / 2, y + width / 2), fill=RAY + (255,))

    # Horizon line, low opacity, like the favicon.
    line_y = size * 0.735
    draw.line(
        [(size * 0.14, line_y), (size * 0.86, line_y)],
        fill=HORIZON + (95,),
        width=max(2, round(size * 0.018)),
    )

    return image


def main() -> None:
    master = draw_icon()

    master.save(OUT / "icon-1024.png", optimize=True)
    master.convert("RGB").resize((512, 512), Image.LANCZOS).save(OUT / "icon-512.png", optimize=True)
    master.convert("RGB").resize((192, 192), Image.LANCZOS).save(OUT / "icon-192.png", optimize=True)
    # Apple masks the corners itself and prefers an opaque icon.
    master.convert("RGB").resize((180, 180), Image.LANCZOS).save(OUT / "icon-180.png", optimize=True)
    # Maskable: the artwork sits well inside the central 80 % safe zone.
    master.convert("RGB").resize((512, 512), Image.LANCZOS).save(OUT / "maskable-512.png", optimize=True)

    for path in sorted(OUT.glob("*.png")):
        print(f"{path.relative_to(ROOT)}  {path.stat().st_size} bytes")


if __name__ == "__main__":
    main()
