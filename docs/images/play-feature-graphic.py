#!/usr/bin/env python3
"""Render the Google Play feature graphic for Extra Health (1024x500).

Adapted from the social/README banner generator (make_preview.py, commit
6afa421): the same brand style — dark ink-teal gradient, rounded phone
mockups, mint accent — recomposed into a wide banner with a tighter text
column and the two current English screenshots on the right.

Play Console constraints enforced here:
  - exactly 1024x500,
  - 24-bit RGB PNG WITHOUT an alpha channel (alpha = upload rejection),
  - all text inside the ~918x450 safe zone (Play crops edges in some
    placements): x in [53, 971], y in [25, 475]. The script measures every
    drawn text bbox and FAILS if any text leaves the safe zone.

Usage: python3 play-feature-graphic.py <home.png> <settings.png> <out.png>
(font path is macOS-specific, same as the social-preview generator)
"""
import sys
from PIL import Image, ImageDraw, ImageFilter, ImageFont

HOME_PNG, SETTINGS_PNG, OUT_PNG = sys.argv[1], sys.argv[2], sys.argv[3]
W, H = 1024, 500
FONT = "/System/Library/Fonts/SFNS.ttf"

# Safe zone: 918x450 centered (Play crops edges in some placements).
SAFE = (53, 25, 971, 475)

# Palette (identical to the social-preview banner)
BG_TOP = (13, 38, 33)
BG_BOT = (18, 59, 51)
TITLE = (244, 251, 248)
TAGLINE = (191, 232, 216)
BULLET = (169, 207, 194)
ACCENT = (122, 220, 184)
DOT = (88, 201, 160)

canvas = Image.new("RGB", (W, H), BG_TOP)
d = ImageDraw.Draw(canvas)
# Vertical gradient
for y in range(H):
    t = y / H
    c = tuple(int(BG_TOP[i] + (BG_BOT[i] - BG_TOP[i]) * t) for i in range(3))
    d.line([(0, y), (W, y)], fill=c)
# Soft radial glow behind the phones
glow = Image.new("L", (W, H), 0)
gd = ImageDraw.Draw(glow)
gd.ellipse([640, -60, 1180, 560], fill=70)
glow = glow.filter(ImageFilter.GaussianBlur(100))
mint_layer = Image.new("RGB", (W, H), (32, 92, 78))
canvas = Image.composite(mint_layer, canvas, glow)
d = ImageDraw.Draw(canvas)

f_title = ImageFont.truetype(FONT, 64)
f_tag = ImageFont.truetype(FONT, 28)
f_tag2 = ImageFont.truetype(FONT, 23)
f_bullet = ImageFont.truetype(FONT, 20)
f_pill = ImageFont.truetype(FONT, 16)

LX = 64
text_boxes = []

def track(box):
    text_boxes.append(box)
    return box

def text_bold(xy, s, font, fill, stroke=2):
    d.text(xy, s, font=font, fill=fill, stroke_width=stroke, stroke_fill=fill)
    # stroke_width included: without it the tracked bbox is `stroke` px smaller per
    # side than the real ink, and the safe-zone gate under-measures (quality review).
    track(d.textbbox(xy, s, font=font, stroke_width=stroke))

# Version pill
pill_text = "OPEN SOURCE · NO ADS · NO TRACKING"
tw = d.textlength(pill_text, font=f_pill)
d.rounded_rectangle([LX, 44, LX + tw + 32, 44 + 32], radius=16, outline=ACCENT, width=2)
track(d.textbbox((LX + 16, 51), pill_text, font=f_pill))
d.text((LX + 16, 51), pill_text, font=f_pill, fill=ACCENT)

# Title
text_bold((LX, 96), "Extra Health", f_title, TITLE)
# Accent underline
d.rounded_rectangle([LX + 2, 176, LX + 300, 181], radius=2, fill=ACCENT)

# Tagline + value proposition
d.text((LX, 200), "Health Connect → Garmin Connect", font=f_tag, fill=TAGLINE)
track(d.textbbox((LX, 200), "Health Connect → Garmin Connect", font=f_tag))
d.text((LX, 240), "Weigh-ins and blood pressure, synced automatically", font=f_tag2, fill=TAGLINE)
track(d.textbbox((LX, 240), "Weigh-ins and blood pressure, synced automatically", font=f_tag2))

# Feature bullets
bullets = [
    "Body composition: weight, fat, BMI and more",
    "Blood pressure: Omron M7, BLE 0x1810 or Health Connect",
]
by = 300
for b in bullets:
    d.ellipse([LX, by + 6, LX + 9, by + 15], fill=DOT)
    d.text((LX + 22, by), b, font=f_bullet, fill=BULLET)
    track(d.textbbox((LX + 22, by), b, font=f_bullet))
    by += 38

# ---- Phones ----
def phone(png, w):
    img = Image.open(png).convert("RGB")
    h = round(img.height * w / img.width)
    img = img.resize((w, h), Image.LANCZOS)
    r = 30
    mask = Image.new("L", img.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, w, h], radius=r, fill=255)
    out = Image.new("RGBA", img.size, (0, 0, 0, 0))
    out.paste(img, (0, 0), mask)
    return out

def shadowed(base, ph, x, y):
    sh = Image.new("RGBA", (ph.width + 80, ph.height + 80), (0, 0, 0, 0))
    ImageDraw.Draw(sh).rounded_rectangle(
        [40, 40, 40 + ph.width, 40 + ph.height], radius=32, fill=(0, 0, 0, 150))
    sh = sh.filter(ImageFilter.GaussianBlur(16))
    base.alpha_composite(sh, (x - 40, y - 40))
    # thin bezel
    bez = Image.new("RGBA", (ph.width + 8, ph.height + 8), (0, 0, 0, 0))
    ImageDraw.Draw(bez).rounded_rectangle(
        [0, 0, bez.width - 1, bez.height - 1], radius=34, fill=(230, 240, 236, 255))
    base.alpha_composite(bez, (x - 4, y - 4))
    base.alpha_composite(ph, (x, y))

canvas = canvas.convert("RGBA")
settings_ph = phone(SETTINGS_PNG, 158)   # ~352 px tall
home_ph = phone(HOME_PNG, 188)           # ~419 px tall
shadowed(canvas, settings_ph, 800, 70)
shadowed(canvas, home_ph, 622, 36)

# Explicit RGB flatten: Pillow keeps RGBA if any alpha composite happened,
# and an alpha channel is a Play Console rejection for the feature graphic.
canvas = canvas.convert("RGB")
canvas.save(OUT_PNG, optimize=True)

# ---- Gate: every text bbox inside the safe zone ----
bad = [b for b in text_boxes
       if b[0] < SAFE[0] or b[1] < SAFE[1] or b[2] > SAFE[2] or b[3] > SAFE[3]]
for b in text_boxes:
    print(f"text bbox {b}  margins L{b[0]-SAFE[0]} T{b[1]-SAFE[1]} "
          f"R{SAFE[2]-b[2]} B{SAFE[3]-b[3]}")
if bad:
    sys.exit(f"SAFE-ZONE VIOLATION: {bad}")
print("saved", OUT_PNG, canvas.size, canvas.mode)
