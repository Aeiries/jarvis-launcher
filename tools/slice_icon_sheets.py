#!/usr/bin/env python3
"""Slice generated 3x2 icon sheets into individual 192x192 icon PNGs.
Local build-time helper (not run in CI): detects the glowing plates by
brightness projection, crops each one square, and names it per the map."""
import os
import numpy as np
from PIL import Image

SHEETS = {
    # sheet file -> 6 names in reading order (None = skip this tile)
    "media-generation-six-smartphone-app-icons-in-a-0-1bc89bea-a8a9-4dd6-9cf5-5d7ac4fed40c.webp":
        ["phone", "messages", "browser", "camera", "settings", "music"],
    "media-generation-six-smartphone-app-icons-in-a-0-8026361c-bf26-4f63-a843-50ca175433dc.webp":
        ["email", "gallery", "clock", "calendar", "video", "amazon"],
    "media-generation-six-smartphone-app-icons-in-a-0-78e42e89-4a51-4d70-a422-d0225fdd0ef8.webp":
        ["maps", "files", "calculator", "weather", "notes", "contacts"],
    "media-generation-six-smartphone-app-icons-in-a-0-0d8b641c-68d3-4eed-a772-c38519ce4db0.webp":
        ["store", None, "playstation", "googlehome", "watch", "automate"],
    "media-generation-six-smartphone-app-icons-in-a-0-ca2ad78f-086e-49a7-b9f6-9c7e9faef838.webp":
        ["jarvis", "sensoryshift", "monopolygo", "marvelsnap", "vita", "issuezero"],
    "media-generation-six-smartphone-app-icons-in-a-0-d8c7bea5-93a3-4abe-b78f-e8815ad7cca8.webp":
        ["captainslog", "diablo", "haven", "passwordmanager", "billorganizer", "housedeetails"],
    "media-generation-four-smartphone-app-icons-in-a-0-6f6050a1-b2ed-4f5c-96ed-7bd78ef1e591.webp":
        ["facebook", "playstore", None, "BACK", None, None],
}

SRC_DIR = os.path.expanduser("~/workspace/imagine_media")
OUT_DIR = os.path.expanduser("~/workspace/jarvis-launcher/icon-art-png")
os.makedirs(OUT_DIR, exist_ok=True)
OUT = 192
PAD = 8


def bands(profile, frac):
    on = profile > frac
    out, start = [], None
    for i, v in enumerate(on):
        if v and start is None:
            start = i
        elif not v and start is not None:
            out.append((start, i - 1))
            start = None
    if start is not None:
        out.append((start, len(on) - 1))
    # drop slivers, then merge bands separated by small gaps
    out = [b for b in out if b[1] - b[0] > 60]
    merged = []
    for b in out:
        if merged and b[0] - merged[-1][1] < 50:
            merged[-1] = (merged[-1][0], b[1])
        else:
            merged.append(b)
    return merged


def slice_sheet(path, names):
    img = Image.open(path).convert("RGB")
    a = np.asarray(img).astype(np.int32)
    lum = a.max(axis=2)
    mask = lum > 55
    col_bands = bands(mask.mean(axis=0), 0.15)
    row_bands = bands(mask.mean(axis=1), 0.15)
    # keep the widest 3 column / 2 row bands (stray glows make extras)
    col_bands = sorted(sorted(col_bands, key=lambda b: b[1] - b[0], reverse=True)[:3])
    row_bands = sorted(sorted(row_bands, key=lambda b: b[1] - b[0], reverse=True)[:2])
    assert len(col_bands) == 3, f"{path}: {len(col_bands)} col bands"
    assert len(row_bands) == 2, f"{path}: {len(row_bands)} row bands"
    made = []
    idx = 0
    for (y0, y1) in row_bands:
        for (x0, x1) in col_bands:
            name = names[idx]
            idx += 1
            if name is None:
                continue
            cx, cy = (x0 + x1) // 2, (y0 + y1) // 2
            side = max(x1 - x0, y1 - y0) + PAD * 2
            bx0 = min(max(cx - side // 2, 0), img.width - side)
            by0 = min(max(cy - side // 2, 0), img.height - side)
            tile = img.crop((bx0, by0, bx0 + side, by0 + side)).resize((OUT, OUT), Image.LANCZOS)
            fname = "iconback.png" if name == "BACK" else f"ic_{name}.png"
            tile.save(os.path.join(OUT_DIR, fname))
            made.append(fname)
    return made


all_made = []
for fname, names in SHEETS.items():
    made = slice_sheet(os.path.join(SRC_DIR, fname), names)
    all_made += made
    print(fname[:40], "->", made)
print("total tiles:", len(all_made))
