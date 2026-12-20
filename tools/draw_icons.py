#!/usr/bin/env python3
"""Jarvis Launcher icons — Holo HUD style: gold line glyphs on dark glass
plates with cyan holographic HUD rings. Drawn in CI before the Gradle build;
outputs 192x192 PNGs into drawable-xxxhdpi. Requires: Pillow."""
import math, os, sys
from PIL import Image, ImageDraw, ImageFilter, ImageChops

S = 1024
OUT = 192
BG = (15, 54, 88)         # steel blue plate — lifted well off black
EDGE = (7, 28, 48)        # deep steel edge
GOLD = (255, 207, 77)     # bright armor gold
BR = (126, 226, 255)      # arc-reactor cyan (accent color)
RING = (94, 214, 255)     # reactor ring
W = 22                    # thin HUD outline weight (Holo HUD style)

OUTDIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..",
                      "app", "src", "main", "res", "drawable-xxxhdpi")
OUTDIR = os.path.normpath(OUTDIR)
os.makedirs(OUTDIR, exist_ok=True)

_PLATE = None

def base():
    """Build the bright glass HUD plate (the dial is the hero), and return a
    transparent glyph layer to draw on. save() composites them."""
    global _PLATE
    img = Image.new("RGBA", (S, S), (4, 14, 24, 255))
    grad = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    gd = ImageDraw.Draw(grad)
    for y in range(S):
        t = y / S
        gd.line([(0, y), (S, y)],
                fill=(int(44 - 26 * t), int(96 - 50 * t), int(134 - 62 * t), 255))
    m = 26
    mask = Image.new("L", (S, S), 0)
    ImageDraw.Draw(mask).rounded_rectangle([m, m, S - m, S - m], radius=210, fill=255)
    img.paste(grad, (0, 0), mask)
    # strong glass sheen from the top-left, clipped to the plate
    sheen = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    sd = ImageDraw.Draw(sheen)
    sd.polygon([(60, 1024), (1024, 60), (1024, 330), (330, 1024)], fill=(170, 235, 255, 52))
    sd.polygon([(60, 420), (420, 60), (700, 60), (60, 700)], fill=(190, 242, 255, 40))
    sheen.putalpha(ImageChops.multiply(sheen.split()[3], mask))
    img.alpha_composite(sheen.filter(ImageFilter.GaussianBlur(40)))
    d = ImageDraw.Draw(img)
    # ---- the HUD dial: layered rings, drawn on their own layer for glow ----
    dial = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    dd = ImageDraw.Draw(dial)
    cx = cy = 512
    CY = (120, 224, 255)
    # fine tick ring, every 6 degrees
    for a in range(0, 360, 6):
        r1, r2 = 392, 410
        x1, y1 = cx + r1 * math.cos(math.radians(a)), cy + r1 * math.sin(math.radians(a))
        x2, y2 = cx + r2 * math.cos(math.radians(a)), cy + r2 * math.sin(math.radians(a))
        dd.line([(x1, y1), (x2, y2)], fill=CY + (170,), width=3)
    dd.ellipse([cx - 410, cy - 410, cx + 410, cy + 410], outline=CY + (200,), width=4)
    # dashed arc ring
    for a0 in range(0, 360, 30):
        dd.arc([cx - 368, cy - 368, cx + 368, cy + 368], start=a0, end=a0 + 19,
               fill=CY + (235,), width=8)
    # thin inner rings
    dd.ellipse([cx - 330, cy - 330, cx + 330, cy + 330], outline=CY + (190,), width=4)
    dd.ellipse([cx - 300, cy - 300, cx + 300, cy + 300], outline=CY + (110,), width=3)
    # crosshair marks at the four compass points
    for a in (0, 90, 180, 270):
        x1, y1 = cx + 424 * math.cos(math.radians(a)), cy + 424 * math.sin(math.radians(a))
        x2, y2 = cx + 458 * math.cos(math.radians(a)), cy + 458 * math.sin(math.radians(a))
        dd.line([(x1, y1), (x2, y2)], fill=CY + (220,), width=6)
    # node dots on the dashed ring
    for a in (24, 146, 262):
        x, y = cx + 368 * math.cos(math.radians(a)), cy + 368 * math.sin(math.radians(a))
        dd.ellipse([x - 14, y - 14, x + 14, y + 14], fill=(180, 242, 255, 255))
        dd.ellipse([x - 5, y - 5, x + 5, y + 5], fill=(255, 255, 255, 255))
    img.alpha_composite(dial.filter(ImageFilter.GaussianBlur(5)))
    img.alpha_composite(dial)
    # rim light: strong bloom + crisp edge + top highlight
    glow = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    ImageDraw.Draw(glow).rounded_rectangle([m, m, S - m, S - m], radius=210,
                                           outline=(110, 220, 255, 210), width=12)
    img.alpha_composite(glow.filter(ImageFilter.GaussianBlur(22)))
    d = ImageDraw.Draw(img)
    d.rounded_rectangle([m, m, S - m, S - m], radius=210, outline=(175, 240, 255, 255), width=6)
    d.arc([m + 8, m + 8, S - m - 8, S - m - 8], start=180, end=270, fill=(220, 250, 255, 200), width=5)
    # faint corner brackets
    B, L, BW = 70, 84, 7
    for (x, y, sx, sy) in ((B, B, 1, 1), (S - B, B, -1, 1), (B, S - B, 1, -1), (S - B, S - B, -1, -1)):
        d.line([(x, y), (x + sx * L, y)], fill=(140, 230, 255, 150), width=BW)
        d.line([(x, y), (x, y + sy * L)], fill=(140, 230, 255, 150), width=BW)
    _PLATE = img
    layer = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    return layer, ImageDraw.Draw(layer)

def save(img, name):
    """Composite the glyph layer (scaled to 78% so the dial stays the hero,
    with a soft glow pass under the crisp lines) onto the plate."""
    final = _PLATE.copy()
    small = img.resize((int(S * 0.78), int(S * 0.78)), Image.LANCZOS)
    off = (S - small.size[0]) // 2
    glow = small.filter(ImageFilter.GaussianBlur(10))
    final.alpha_composite(glow, (off, off))
    final.alpha_composite(small, (off, off))
    final.convert("RGB").resize((OUT, OUT), Image.LANCZOS).save(os.path.join(OUTDIR, "ic_" + name + ".png"))

def pts(cx, cy, r, a0, a1, n=48):
    return [(cx + r * math.cos(math.radians(a)), cy + r * math.sin(math.radians(a)))
            for a in [a0 + (a1 - a0) * i / n for i in range(n + 1)]]

def line(d, p, fill=GOLD, w=W):
    d.line(p, fill=fill, width=w, joint="curve")
    for (x, y) in (p[0], p[-1]):
        d.ellipse([x - w / 2, y - w / 2, x + w / 2, y + w / 2], fill=fill)

# ---------- base set ----------
img, d = base()  # phone — crescent handset over the top
line(d, pts(512, 512, 215, 150, 390), w=40)
for a in (150, 30):
    x, y = 512 + 215 * math.cos(math.radians(a)), 512 + 215 * math.sin(math.radians(a))
    d.ellipse([x - 60, y - 60, x + 60, y + 60], fill=GOLD)
save(img, "phone")

img, d = base()  # messages
d.rounded_rectangle([212, 262, 812, 652], radius=90, outline=GOLD, width=W)
d.polygon([(330, 640), (330, 792), (520, 640)], fill=GOLD)
for x in (362, 512, 662):
    d.ellipse([x - 34, 418, x + 34, 486], fill=BR)
save(img, "messages")

img, d = base()  # email
d.rounded_rectangle([192, 302, 832, 722], radius=40, outline=GOLD, width=W)
line(d, [(216, 330), (512, 590), (808, 330)])
save(img, "email")

img, d = base()  # browser — globe
d.ellipse([242, 242, 782, 782], outline=GOLD, width=W)
d.ellipse([392, 242, 632, 782], outline=GOLD, width=W - 8)
line(d, [(242, 512), (782, 512)])
save(img, "browser")

img, d = base()  # camera — filled viewfinder bump merged into body
d.polygon([(360, 340), (412, 258), (612, 258), (664, 340)], fill=GOLD)
d.rounded_rectangle([172, 332, 852, 742], radius=60, outline=GOLD, width=W)
d.ellipse([392, 412, 632, 652], outline=BR, width=W)
d.ellipse([712, 392, 756, 436], fill=GOLD)
save(img, "camera")

img, d = base()  # gallery
d.rounded_rectangle([212, 212, 812, 812], radius=40, outline=GOLD, width=W)
d.ellipse([592, 292, 692, 392], fill=BR)
d.polygon([(252, 772), (472, 472), (592, 632), (672, 522), (772, 772)], outline=GOLD, width=W)
save(img, "gallery")

img, d = base()  # clock
d.ellipse([222, 222, 802, 802], outline=GOLD, width=W)
line(d, [(512, 512), (512, 342)])
line(d, [(512, 512), (662, 572)], fill=BR)
d.ellipse([486, 486, 538, 538], fill=GOLD)
save(img, "clock")

img, d = base()  # calendar
d.rounded_rectangle([222, 262, 802, 822], radius=50, outline=GOLD, width=W)
line(d, [(222, 422), (802, 422)])
for x in (352, 672):
    line(d, [(x, 192), (x, 342)], fill=BR)
for r in range(2):
    for c in range(3):
        x, y = 352 + c * 160, 542 + r * 130
        d.ellipse([x - 26, y - 26, x + 26, y + 26], fill=GOLD)
save(img, "calendar")

img, d = base()  # settings — gear
for i in range(8):
    a = math.radians(i * 45)
    cx, cy = 512 + 218 * math.cos(a), 512 + 218 * math.sin(a)
    d.polygon([(cx - 52, cy - 52), (cx + 52, cy - 52), (cx + 52, cy + 52), (cx - 52, cy + 52)], fill=GOLD)
d.ellipse([282, 282, 742, 742], fill=GOLD)
d.ellipse([392, 392, 632, 632], fill=BG)
d.ellipse([452, 452, 572, 572], outline=BR, width=18)
save(img, "settings")

img, d = base()  # play store
d.polygon([(392, 272), (392, 752), (752, 512)], outline=GOLD, width=W + 6)
save(img, "playstore")

img, d = base()  # video / youtube
d.rounded_rectangle([172, 302, 852, 722], radius=110, outline=GOLD, width=W)
d.polygon([(452, 402), (452, 622), (652, 512)], fill=BR)
save(img, "video")

img, d = base()  # music
line(d, [(402, 592), (402, 302)])
line(d, [(742, 522), (742, 232)])
line(d, [(402, 302), (742, 232)], w=W + 8)
d.ellipse([292, 562, 442, 682], fill=GOLD)
d.ellipse([632, 492, 782, 612], fill=GOLD)
save(img, "music")

img, d = base()  # facebook
line(d, [(560, 822), (560, 330)])
d.arc([400, 168, 700, 468], start=180, end=345, fill=GOLD, width=W)
line(d, [(398, 482), (668, 482)], fill=BR)
save(img, "facebook")

img, d = base()  # maps
d.ellipse([332, 202, 692, 562], outline=GOLD, width=W)
d.polygon([(372, 492), (652, 492), (512, 822)], outline=GOLD, width=W)
d.ellipse([452, 322, 572, 442], fill=BR)
save(img, "maps")

img, d = base()  # files
d.rounded_rectangle([182, 332, 842, 742], radius=40, outline=GOLD, width=W)
d.polygon([(182, 372), (182, 262), (452, 262), (512, 332)], outline=GOLD, width=W)
line(d, [(262, 552), (762, 552)], fill=BR)
save(img, "files")

img, d = base()  # calculator
d.rounded_rectangle([292, 182, 732, 842], radius=50, outline=GOLD, width=W)
line(d, [(362, 322), (662, 322)], fill=BR)
for r in range(3):
    for c in range(3):
        x, y = 392 + c * 120, 452 + r * 120
        d.ellipse([x - 24, y - 24, x + 24, y + 24], fill=GOLD)
save(img, "calculator")

img, d = base()  # weather — sun behind an outlined cloud
d.ellipse([252, 222, 472, 442], outline=BR, width=W)
for i in range(8):
    a = math.radians(i * 45 + 15)
    line(d, [(362 + 138 * math.cos(a), 332 + 138 * math.sin(a)),
             (362 + 180 * math.cos(a), 332 + 180 * math.sin(a))], fill=BR, w=22)
def cloud(dd, shrink, fill):
    dd.rounded_rectangle([402 + shrink, 566, 822 - shrink, 716], radius=70, fill=fill)
    dd.ellipse([452 + shrink, 452 + shrink, 672 - shrink, 672 - shrink], fill=fill)
    dd.ellipse([612 + shrink, 492 + shrink, 792 - shrink, 672 - shrink], fill=fill)
cloud(d, 0, GOLD)
cloud(d, W - 6, BG)
line(d, [(430, 716), (794, 716)])
save(img, "weather")

img, d = base()  # notes
d.rounded_rectangle([292, 182, 732, 842], radius=36, outline=GOLD, width=W)
for i, y in enumerate((372, 512, 652)):
    line(d, [(382, y), (642, y)], fill=BR if i == 0 else GOLD, w=26)
save(img, "notes")

img, d = base()  # contacts
d.ellipse([382, 222, 642, 482], outline=GOLD, width=W)
d.arc([262, 452, 762, 952], start=180, end=360, fill=GOLD, width=W)
save(img, "contacts")

img, d = base()  # store — bag
d.polygon([(292, 362), (732, 362), (772, 792), (252, 792)], outline=GOLD, width=W)
d.arc([372, 212, 652, 492], start=180, end=360, fill=BR, width=W)
save(img, "store")

# ---------- extra set ----------
img, d = base()  # jarvis / Muse — rings + core
for r, w in [(300, 22), (218, 30), (138, 22)]:
    d.ellipse([512 - r, 512 - r, 512 + r, 512 + r], outline=GOLD, width=w)
line(d, pts(512, 512, 258, -40, 55), fill=BR, w=36)
d.ellipse([452, 452, 572, 572], fill=BR)
save(img, "jarvis")

img, d = base()  # vita — heart + pulse (parametric heart)
hp = []
for i in range(121):
    t = math.pi * 2 * i / 120
    x = 16 * math.sin(t) ** 3
    y = 13 * math.cos(t) - 5 * math.cos(2 * t) - 2 * math.cos(3 * t) - math.cos(4 * t)
    hp.append((512 + x * 21, 500 - y * 21))
d.line(hp, fill=GOLD, width=W, joint="curve")
line(d, [(318, 540), (438, 540), (486, 446), (548, 622), (592, 540), (706, 540)], fill=BR, w=26)
save(img, "vita")

img, d = base()  # issue zero — burst + !
bp = []
for i in range(24):
    r = 310 if i % 2 == 0 else 205
    a = math.radians(i * 15 - 90)
    bp.append((512 + r * math.cos(a), 512 + r * math.sin(a)))
d.polygon(bp, outline=GOLD, width=W)
d.ellipse([482, 352, 542, 602], fill=BR)
d.ellipse([482, 652, 542, 712], fill=BR)
save(img, "issuezero")

img, d = base()  # sensory shift — geometric butterfly
line(d, [(512, 316), (512, 806)], fill=BR, w=36)
line(d, [(512, 326), (416, 226)], fill=BR, w=20)
line(d, [(512, 326), (608, 226)], fill=BR, w=20)
for s in (-1, 1):
    x0 = 512 if s < 0 else 512
    up = [(512, 386), (512 + s * 262, 296), (512 + s * 282, 546), (512, 506)]
    lo = [(512, 546), (512 + s * 252, 566), (512 + s * 202, 796), (512, 686)]
    d.polygon(up, outline=GOLD, width=W)
    d.polygon(lo, outline=GOLD, width=W)
save(img, "sensoryshift")

img, d = base()  # automate — bolt
d.rounded_rectangle([242, 242, 782, 782], radius=90, outline=GOLD, width=W)
d.polygon([(562, 272), (362, 552), (492, 552), (442, 752), (672, 452), (532, 452)], fill=BR)
save(img, "automate")

img, d = base()  # captain's log — delta
d.polygon([(512, 212), (762, 792), (512, 662), (262, 792)], outline=GOLD, width=W)
d.ellipse([482, 442, 542, 502], fill=BR)
save(img, "captainslog")

img, d = base()  # diablo — flame
d.polygon([(512, 192), (642, 442), (732, 562), (662, 752), (512, 822), (362, 752),
           (292, 562), (402, 402), (442, 522), (512, 352)], outline=GOLD, width=W)
d.polygon([(512, 522), (592, 642), (552, 742), (472, 742), (432, 642)], fill=(255, 120, 60))
save(img, "diablo")

img, d = base()  # marvel snap — two cards
d.rounded_rectangle([222, 302, 562, 802], radius=45, outline=GOLD, width=W)
d.rounded_rectangle([462, 222, 802, 722], radius=45, fill=BG, outline=BR, width=W)
line(d, [(542, 372), (722, 372)], w=26)
line(d, [(542, 482), (722, 482)], w=26)
save(img, "marvelsnap")

img, d = base()  # monopoly go — dice five
d.rounded_rectangle([242, 242, 782, 782], radius=110, outline=GOLD, width=W)
for x, y in [(382, 382), (642, 382), (512, 512), (382, 642), (642, 642)]:
    d.ellipse([x - 42, y - 42, x + 42, y + 42], fill=BR)
save(img, "monopolygo")

img, d = base()  # amazon — box + smile arrow
d.rounded_rectangle([212, 302, 812, 742], radius=40, outline=GOLD, width=W)
line(d, [(182, 392), (842, 392)])
line(d, pts(512, 452, 205, 25, 155), fill=BR, w=30)
d.polygon([(676, 592), (756, 616), (694, 690)], fill=BR)
save(img, "amazon")

img, d = base()  # discord — bubble + eyes
d.rounded_rectangle([202, 282, 822, 702], radius=150, outline=GOLD, width=W)
d.polygon([(332, 682), (332, 812), (522, 682)], fill=GOLD)
for x in (392, 632):
    d.ellipse([x - 48, 442, x + 48, 542], fill=BR)
save(img, "discord")

img, d = base()  # playstation — gamepad
d.polygon([(262, 402), (762, 402), (842, 736), (736, 786), (618, 656), (406, 656),
           (288, 786), (182, 736)], outline=GOLD, width=W)
line(d, [(322, 486), (322, 618)], fill=BR, w=26)
line(d, [(256, 552), (388, 552)], fill=BR, w=26)
for x, y in [(636, 496), (716, 576)]:
    d.ellipse([x - 25, y - 25, x + 25, y + 25], fill=GOLD)
save(img, "playstation")

img, d = base()  # google home — house + wifi
d.polygon([(512, 222), (822, 512), (712, 512), (712, 802), (312, 802), (312, 512), (202, 512)],
          outline=GOLD, width=W)
for r in (70, 130):
    line(d, pts(512, 692, r, 210, 330), fill=BR, w=24)
d.ellipse([492, 672, 532, 712], fill=BR)
save(img, "googlehome")

img, d = base()  # watch / health
d.rounded_rectangle([342, 242, 682, 782], radius=110, outline=GOLD, width=W)
line(d, [(432, 242), (432, 162)], fill=BR)
line(d, [(592, 242), (592, 162)], fill=BR)
line(d, [(432, 782), (432, 862)], fill=BR)
line(d, [(592, 782), (592, 862)], fill=BR)
line(d, [(402, 512), (482, 512), (512, 432), (552, 592), (582, 512), (632, 512)], fill=BR, w=26)
save(img, "watch")

img, d = base()  # password manager — key
d.ellipse([222, 332, 562, 672], outline=GOLD, width=W)
d.ellipse([352, 462, 432, 542], fill=BR)
line(d, [(512, 442), (792, 242)], w=42)
line(d, [(662, 332), (742, 422)], w=36)
line(d, [(742, 272), (812, 352)], w=36)
save(img, "passwordmanager")

img, d = base()  # haven — house + heart
d.polygon([(512, 202), (832, 502), (722, 502), (722, 812), (302, 812), (302, 502), (192, 502)],
          outline=GOLD, width=W)
d.polygon([(512, 722), (402, 602), (402, 512), (462, 472), (512, 532), (562, 472),
           (622, 512), (622, 602)], fill=BR)
save(img, "haven")

img, d = base()  # bill organizer — receipt with lines and total
d.rounded_rectangle([332, 212, 692, 812], radius=48, outline=GOLD, width=W)
for yy in (372, 482, 592):
    line(d, [(412, yy), (612, yy)], fill=BR, w=30)
line(d, [(412, 712), (532, 712)], w=34)
d.ellipse([566, 678, 634, 746], fill=GOLD)
save(img, "billorganizer")

img, d = base()  # house details — house with door and windows (no heart)
d.polygon([(512, 192), (842, 492), (732, 492), (732, 822), (292, 822), (292, 492), (182, 492)],
          outline=GOLD, width=W)
line(d, [(512, 262), (512, 262)], w=W)
d.rectangle([452, 622, 572, 822], outline=BR, width=30)
d.ellipse([536, 716, 566, 746], fill=BR)
for (wx, wy) in ((352, 552), (612, 552)):
    d.rectangle([wx, wy, wx + 60, wy + 60], outline=BR, width=22)
save(img, "housedeetails")

# ---------- launcher support art ----------
img, d = base()  # iconback: empty plate stamped behind unthemed apps
_PLATE.convert("RGB").resize((OUT, OUT), Image.LANCZOS).save(os.path.join(OUTDIR, "iconback.png"))

mask = Image.new("RGB", (S, S), (0, 0, 0))  # iconmask: white = keep, black = cut
md = ImageDraw.Draw(mask)
md.rounded_rectangle([60, 60, S - 60, S - 60], radius=200, fill=(255, 255, 255))
mask.resize((OUT, OUT), Image.LANCZOS).save(os.path.join(OUTDIR, "iconmask.png"))

print("drew", len([f for f in os.listdir(OUTDIR) if f.endswith('.png')]), "pngs ->", OUTDIR)


# ---------- generated art (Holo HUD, sliced from concept sheets) ----------
# If tools/icon-art/*.b64 exist, they hold the real generated artwork as
# base64 text (the repo pipeline is text-only). Decode them over the drawn
# PNGs so the shipped icons are the artwork itself. Icons without art
# (discord, iconmask) keep their drawn versions.
import base64 as _b64
_ARTDIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "icon-art")
if os.path.isdir(_ARTDIR):
    _n = 0
    for _f in sorted(os.listdir(_ARTDIR)):
        if _f.endswith(".b64"):
            _png = _b64.b64decode(open(os.path.join(_ARTDIR, _f)).read())
            with open(os.path.join(OUTDIR, _f[:-4] + ".png"), "wb") as _out:
                _out.write(_png)
            _n += 1
    print("applied", _n, "art icons")
