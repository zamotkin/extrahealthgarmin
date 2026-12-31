#!/usr/bin/env python3
"""Render the Google Play 512x512 app icon for Extra Health.

The launcher icon in the app is a PAIR OF VECTOR DRAWABLES (no raster
mipmap exists):
  app/src/main/res/drawable/ic_launcher_background.xml  — solid #1B2A4A
  app/src/main/res/drawable/ic_launcher_foreground.xml  — heart outline
      crossed by an ECG pulse line with an arrow head

So the Play 512 icon can be produced losslessly by rasterizing that vector
at the target size — no upscaling of a small raster. This script re-draws
the drawable's exact geometry (pathData, stroke widths, round caps/joins
copied verbatim from the XML) with Pillow:
  - cubic Beziers are flattened by fixed-depth De Casteljau subdivision,
  - strokes with round caps/joins are rendered as dense filled discs along
    the flattened path (a disc of radius w/2 at every sample point gives
    exactly the round-cap/round-join stroke of the vector),
  - drawn at 4x supersampling, then LANCZOS-downsampled to 512 for smooth
    anti-aliased edges.

Output: 512x512 32-bit RGBA PNG (alpha is allowed for the Play app icon).

Usage: python3 play-icon-512.py <out.png>
"""
import sys
from PIL import Image, ImageDraw

OUT_PNG = sys.argv[1]
SIZE = 512          # Play Console app icon
VIEWPORT = 108      # vector drawable viewport (108x108 dp)
SS = 4              # supersampling factor

# ---- Geometry copied verbatim from ic_launcher_foreground.xml ----
BG = (27, 42, 74, 255)                     # #1B2A4A
HEART = (61, 123, 255, 255)                # #3D7BFF
PULSE = (42, 212, 196, 255)                # #2AD4C4
PATHS = [
    # (pathData, stroke color, stroke width in viewport units)
    ("M 54,47 C 51.5,42 45,40.5 41,42.5 C 36,45 34,50.5 36.8,55.5 "
     "C 39.3,59.8 47,64.5 54,70 C 61,64.5 68.7,59.8 71.2,55.5 "
     "C 74,50.5 72,45 67,42.5 C 63,40.5 56.5,42 54,47 Z", HEART, 3.5),
    ("M 28,54 L 38,54 L 42.5,47.5 L 48,60.5 L 52.5,54 L 78,54", PULSE, 3.0),
    ("M 71,47.5 L 79,54 L 71,60.5", PULSE, 3.0),
]

def tokenize(d):
    toks, cur = [], ""
    for ch in d:
        if ch in "MLCZ ,":
            if cur:
                toks.append(float(cur)); cur = ""
            if ch != " " and ch != ",":
                toks.append(ch)
        else:
            cur += ch
    if cur:
        toks.append(float(cur))
    return toks

def parse(d):
    """Yield polylines (lists of (x, y)) from M/L/C pathData.

    Each subpath (M..Z) becomes ONE polyline that accumulates its L points
    and its flattened C curves in order.
    """
    toks = tokenize(d)
    i, cur, poly, polys = 0, None, [], []
    while i < len(toks):
        t = toks[i]
        if t == "M":
            if len(poly) > 1:
                polys.append(poly)
            cur = (toks[i + 1], toks[i + 2])
            poly = [cur]
            i += 3
        elif t == "L":
            cur = (toks[i + 1], toks[i + 2])
            poly.append(cur)
            i += 3
        elif t == "C":
            while i + 1 < len(toks) and isinstance(toks[i + 1], float):
                c1 = (toks[i + 1], toks[i + 2])
                c2 = (toks[i + 3], toks[i + 4])
                p1 = (toks[i + 5], toks[i + 6])
                poly.extend(flatten_cubic(cur, c1, c2, p1))
                cur = p1
                i += 7
        elif t == "Z":  # close back to the subpath start
            if poly:
                poly.append(poly[0])
            i += 1
        else:
            # tokenize() only emits M/L/C/Z letters; anything else here means a
            # parser gap — fail loudly instead of silently mis-rendering geometry
            # (quality review hardening).
            raise ValueError(f"unsupported path command: {t!r}")
    if len(poly) > 1:
        polys.append(poly)
    return polys

def flatten_cubic(p0, c1, c2, p1, depth=7):
    """De Casteljau subdivision -> polyline (2^7 = 128 segments)."""
    pts = []
    n = 1 << depth
    for k in range(n + 1):
        t = k / n
        mt = 1 - t
        x = (mt**3 * p0[0] + 3 * mt**2 * t * c1[0]
             + 3 * mt * t**2 * c2[0] + t**3 * p1[0])
        y = (mt**3 * p0[1] + 3 * mt**2 * t * c1[1]
             + 3 * mt * t**2 * c2[1] + t**3 * p1[1])
        pts.append((x, y))
    return pts

def draw_stroke(img, poly, color, width_units, scale):
    """Round-cap/round-join stroke as dense discs along the polyline."""
    d = ImageDraw.Draw(img)
    r = width_units * scale / 2.0
    step = max(0.5, r / 4.0)  # sample spacing in supersampled pixels
    for (x0, y0), (x1, y1) in zip(poly, poly[1:]):
        seg = ((x1 - x0) ** 2 + (y1 - y0) ** 2) ** 0.5
        n = max(1, int(seg / step + 1))
        for k in range(n + 1):
            t = k / n
            x = x0 + (x1 - x0) * t
            y = y0 + (y1 - y0) * t
            d.ellipse([x - r, y - r, x + r, y + r], fill=color)

ss = SIZE * SS
img = Image.new("RGBA", (ss, ss), BG)
scale = ss / VIEWPORT

for pathdata, color, width in PATHS:
    for poly in parse(pathdata):
        scaled = [((x) * scale, (y) * scale) for x, y in poly]
        draw_stroke(img, scaled, color, width, scale)

img = img.resize((SIZE, SIZE), Image.LANCZOS)
img.save(OUT_PNG, optimize=True)
print("saved", OUT_PNG, img.size, img.mode)
