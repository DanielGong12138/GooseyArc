# SPDX-License-Identifier: GPL-3.0-only
"""
Build the GooseyArc brand assets from the owner-provided brand reference (2026-11-30).

Inputs (not in Git):
  docs/reference/brand-original/OWNER-BRAND-REF-01.png  owner-provided brand image (read only, never modified)
  a Noto Sans SC variable font file (SIL OFL 1.1)       wordmark outlines, instanced at weight 900

What it does (every step is recorded in docs/brand/BRAND_ASSETS.md):
  1. Goose head + neck, beak + knob: traced from the owner-provided image (the owner confirmed this
     goose head as the brand baseline and allowed re-vectorising it). 4x bicubic upsample, colour
     thresholds at the mid-point between the shape colour and the background, OpenCV contours,
     Douglas-Peucker simplification, Catmull-Rom smoothing that keeps sharp corners sharp.
  2. Eye: two circles (orange ring, navy pupil) fitted from the mask areas and centroids.
  3. Wordmark "GooseyArc": glyph outlines from Noto Sans SC Black (OFL), size and tracking chosen by
     overlap with the reference wordmark box. No pixels of the reference wordmark are reused.
  4. Background: a radial gradient generated from a fitted colour profile (independent re-creation;
     the reference background pixels are not reused).

Outputs (tracked): brand/svg/*.svg, brand/android/*.xml, brand/png/*.png (renders of our own vectors only).
Comparisons that include the reference image go to docs/reference/comparisons/brand/ (git-ignored).

Usage: python -I tools/brand/build_brand.py <repo-root> <path-to-NotoSansSC-VF.ttf>
"""
import json
import math
import os
import sys

import cv2
import numpy as np
from PIL import Image, ImageDraw, ImageFont

ROOT = sys.argv[1]
FONT = sys.argv[2]
REF = os.path.join(ROOT, "docs", "reference", "brand-original", "OWNER-BRAND-REF-01.png")
OUT = os.path.join(ROOT, "brand")
CMP = os.path.join(ROOT, "docs", "reference", "comparisons", "brand")
for d in ("svg", "android", "png"):
    os.makedirs(os.path.join(OUT, d), exist_ok=True)
os.makedirs(CMP, exist_ok=True)

CREAM = (0xF3, 0xEF, 0xE4)   # GaColors.GooseCream / Ink family (sampled median of the reference body)
ORANGE = (0xF2, 0xA3, 0x3A)  # GaColors.Accent (reference beak median #F2A33A)
NAVY = (0x16, 0x26, 0x3C)    # pupil (reference median)
SS = 4                       # supersampling factor for tracing

ref = Image.open(REF).convert("RGB")
W, H = ref.size
a = np.asarray(ref).astype(np.float32)


def median_colour(mask):
    return tuple(int(v) for v in np.median(a[mask], axis=0))


# ---------------------------------------------------------------- 1. masks
up = cv2.resize(a, (W * SS, H * SS), interpolation=cv2.INTER_CUBIC)
lum = 0.299 * up[..., 0] + 0.587 * up[..., 1] + 0.114 * up[..., 2]
rb = up[..., 0] - up[..., 2]
light = lum > 128                    # bg ~25, orange ~170, cream ~240
orange = light & (rb > 95)           # orange R-B ~185, cream ~15
cream = light & ~orange

# eye: the ring and pupil sit inside the head; fill holes for the body silhouette
def fill_holes(m):
    m8 = (m * 255).astype(np.uint8)
    cnts, _ = cv2.findContours(m8, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_NONE)
    out = np.zeros_like(m8)
    cv2.drawContours(out, cnts, -1, 255, thickness=-1)
    return out > 0, cnts

# components of the orange mask: ring (around the eye) vs knob + beak
n, lab, stats, cent = cv2.connectedComponentsWithStats((orange * 255).astype(np.uint8))
comps = sorted(range(1, n), key=lambda i: -stats[i, cv2.CC_STAT_AREA])
comps = [i for i in comps if stats[i, cv2.CC_STAT_AREA] > 40 * SS * SS]
ring_id = min(comps, key=lambda i: cent[i][0])           # left-most orange part = eye ring
beak_ids = [i for i in comps if i != ring_id]
beak_mask = np.isin(lab, beak_ids)
ring_mask = lab == ring_id
# ring outer circle: filled ring area
ring_filled, _ = fill_holes(ring_mask)
ys, xs = np.where(ring_filled)
eye_cx, eye_cy = xs.mean() / SS, ys.mean() / SS
ring_r = math.sqrt(ring_filled.sum() / math.pi) / SS
pupil = ring_filled & ~ring_mask
pupil_r = math.sqrt(pupil.sum() / math.pi) / SS

# The head continues ~1 px under the beak and knob (hidden by the orange drawn on top) so no
# hairline of background shows between the two shapes.
grow = cv2.dilate((cream * 255).astype(np.uint8), np.ones((2 * SS + 1, 2 * SS + 1), np.uint8)) > 0
body_mask, _ = fill_holes(cream | ring_filled | (grow & beak_mask))

colours = {
    "cream": median_colour(np.asarray(Image.fromarray((cream[::SS, ::SS] * 255).astype(np.uint8))) > 0),
    "orange": median_colour(np.asarray(Image.fromarray((beak_mask[::SS, ::SS] * 255).astype(np.uint8))) > 0),
}


# ---------------------------------------------------------------- 2. contours -> smooth paths
def trace(mask, eps=1.6, corner_deg=38):
    m8 = (mask * 255).astype(np.uint8)
    m8 = cv2.GaussianBlur(m8, (5, 5), 0)
    cnts, _ = cv2.findContours((m8 > 127).astype(np.uint8), cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_NONE)
    cnt = max(cnts, key=cv2.contourArea)
    poly = cv2.approxPolyDP(cnt, eps, True)[:, 0, :].astype(np.float64) / SS
    # orientation: clockwise in image coords
    pts = [tuple(p) for p in poly]
    k = len(pts)
    corner = []
    for i in range(k):
        p0, p1, p2 = np.array(pts[i - 1]), np.array(pts[i]), np.array(pts[(i + 1) % k])
        v1, v2 = p1 - p0, p2 - p1
        ang = math.degrees(math.acos(max(-1, min(1, v1 @ v2 / (np.linalg.norm(v1) * np.linalg.norm(v2) + 1e-9)))))
        corner.append(ang > corner_deg)
    segs = []  # cubic segments (p0, c1, c2, p3)
    for i in range(k):
        p0, p1 = np.array(pts[i]), np.array(pts[(i + 1) % k])
        pm, p2 = np.array(pts[i - 1]), np.array(pts[(i + 2) % k])
        t0 = (p1 - pm) / 6 if not corner[i] else (p1 - p0) / 3 * 0.0
        t1 = (p2 - p0) / 6 if not corner[(i + 1) % k] else (p1 - p0) / 3 * 0.0
        segs.append((p0, p0 + t0, p1 - t1, p1))
    return segs


def flatten(segs, steps=12):
    out = []
    for p0, c1, c2, p3 in segs:
        for s in range(steps):
            t = s / steps
            u = 1 - t
            out.append(tuple(u ** 3 * p0 + 3 * u * u * t * c1 + 3 * u * t * t * c2 + t ** 3 * p3))
    return out


body = trace(body_mask)
beak = trace(beak_mask, eps=1.2)


# ---------------------------------------------------------------- 3. wordmark from Noto Sans SC Black
from fontTools.ttLib import TTFont
from fontTools.varLib import instancer
from fontTools.pens.recordingPen import RecordingPen
from fontTools.pens.transformPen import TransformPen

vf = TTFont(FONT)
inst = instancer.instantiateVariableFont(vf, {"wght": 900})
gs = inst.getGlyphSet()
cmap = inst.getBestCmap()
upm = inst["head"].unitsPerEm
TEXT = "GooseyArc"

ref_lum = 0.299 * a[..., 0] + 0.587 * a[..., 1] + 0.114 * a[..., 2]
wm = ref_lum[440:560, :] > 128
ys, xs = np.where(wm)
WM_BOX = (xs.min(), ys.min() + 440, xs.max() + 1, ys.max() + 441)   # reference wordmark ink box


def wordmark_contours(size, track, x0=0.0, baseline=0.0):
    """Returns list of contours (each a list of cubic segments) in image coords."""
    scale = size / upm
    contours = []
    x = x0
    for ch in TEXT:
        gname = cmap[ord(ch)]
        rec = RecordingPen()
        tp = TransformPen(rec, (scale, 0, 0, -scale, x, baseline))
        gs[gname].draw(tp)
        cur, start = [], None
        last = None
        for op, args in rec.value:
            if op == "moveTo":
                start = last = np.array(args[0], float)
                cur = []
            elif op == "lineTo":
                p = np.array(args[0], float)
                cur.append((last, last + (p - last) / 3, last + 2 * (p - last) / 3, p))
                last = p
            elif op == "qCurveTo":
                # TrueType quadratic spline with implied on-curve points
                pts = [np.array(q, float) for q in args]
                on = pts[-1]
                offs = pts[:-1]
                p0 = last
                for j, c in enumerate(offs):
                    end = on if j == len(offs) - 1 else (c + offs[j + 1]) / 2
                    cur.append((p0, p0 + 2 / 3 * (c - p0), end + 2 / 3 * (c - end), end))
                    p0 = end
                last = on
            elif op == "curveTo":
                c1, c2, p = (np.array(q, float) for q in args)
                cur.append((last, c1, c2, p))
                last = p
            elif op in ("closePath", "endPath"):
                if start is not None and last is not None and np.linalg.norm(last - start) > 1e-6:
                    cur.append((last, last + (start - last) / 3, last + 2 * (start - last) / 3, start))
                if cur:
                    contours.append(cur)
                cur, start = [], None
        x += gs[gname].width * scale + track
    return contours


def signed_dir(poly):
    area = 0.0
    for (x0, y0), (x1, y1) in zip(poly, poly[1:] + poly[:1]):
        area += x0 * y1 - x1 * y0
    return 1 if area >= 0 else -1


def reverse(segs):
    return [(p3, c2, c1, p0) for p0, c1, c2, p3 in reversed(segs)]


def raster(shapes, w, h, ss=4, bg=None):
    """shapes: list of (colour, [contours as flattened point lists], even-odd). Returns RGBA image."""
    img = Image.new("RGBA", (w * ss, h * ss), (0, 0, 0, 0) if bg is None else bg)
    for colour, polys, _ in shapes:
        # non-zero winding (same rule as SVG / VectorDrawable default): glyphs of a variable font keep
        # overlapping contours, which an even-odd fill would punch out.
        acc = np.zeros((h * ss, w * ss), dtype=np.int32)
        for poly in polys:
            m = Image.new("L", (w * ss, h * ss), 0)
            ImageDraw.Draw(m).polygon([(x * ss, y * ss) for x, y in poly], fill=1)
            acc += np.asarray(m, dtype=np.int32) * signed_dir(poly)
        mask = Image.fromarray(((acc != 0) * 255).astype(np.uint8))
        layer = Image.new("RGBA", img.size, colour + (255,) if len(colour) == 3 else colour)
        img.paste(layer, (0, 0), mask)
    return img.resize((w, h), Image.LANCZOS)


def wm_bbox(contours):
    pts = np.array([p for c in contours for p in flatten(c, 6)])
    return pts[:, 0].min(), pts[:, 1].min(), pts[:, 0].max(), pts[:, 1].max()


# fit size/tracking: match ink width & height of the reference box, then maximise overlap
ref_box_w, ref_box_h = WM_BOX[2] - WM_BOX[0], WM_BOX[3] - WM_BOX[1]
best = None
for size in np.arange(52, 64, 0.5):
    cs = wordmark_contours(size, 0)
    x0, y0, x1, y1 = wm_bbox(cs)
    if abs((y1 - y0) - ref_box_h) > 1.5:
        continue
    gaps = len(TEXT) - 1
    track = (ref_box_w - (x1 - x0)) / gaps
    cs = wordmark_contours(size, track)
    x0, y0, x1, y1 = wm_bbox(cs)
    cs = wordmark_contours(size, track, x0=WM_BOX[0] - x0, baseline=WM_BOX[1] - y0)
    img = raster([((255, 255, 255), [flatten(c, 6) for c in cs], True)], W, H, ss=2)
    ours = np.asarray(img)[..., 3] > 128
    refm = ref_lum > 128
    region = (slice(WM_BOX[1] - 4, WM_BOX[3] + 4), slice(WM_BOX[0] - 4, WM_BOX[2] + 4))
    iou = (ours[region] & refm[region]).sum() / (ours[region] | refm[region]).sum()
    if best is None or iou > best[0]:
        best = (iou, float(size), float(track), cs)
WM_IOU, WM_SIZE, WM_TRACK, WORDMARK = best


# ---------------------------------------------------------------- 4. background profile
def bg_profile():
    cx, cy = W / 2, H / 2
    goose_box = (395, 120, 565, 395)
    samples = []
    for yy in range(0, H, 4):
        for xx in range(0, W, 4):
            if goose_box[0] <= xx <= goose_box[2] and goose_box[1] <= yy <= goose_box[3]:
                continue
            if WM_BOX[0] - 8 <= xx <= WM_BOX[2] + 8 and WM_BOX[1] - 8 <= yy <= WM_BOX[3] + 8:
                continue
            samples.append((math.hypot((xx - cx) / (W / 2), (yy - cy) / (W / 2)), a[yy, xx]))
    r = np.array([s[0] for s in samples])
    c = np.array([s[1] for s in samples])
    stops = []
    for t in np.linspace(0, 1.25, 11):
        sel = np.abs(r - t) < 0.04
        if sel.any():
            stops.append((float(t), [int(round(v)) for v in np.median(c[sel], axis=0)]))
    return stops


BG_STOPS = bg_profile()


def bg_image(w, h, cx=None, cy=None, radius=None):
    cx = w / 2 if cx is None else cx
    cy = h / 2 if cy is None else cy
    radius = (w / 2) if radius is None else radius
    yy, xx = np.mgrid[0:h, 0:w]
    r = np.hypot(xx - cx, yy - cy) / radius
    ts = np.array([s[0] for s in BG_STOPS])
    out = np.zeros((h, w, 3))
    for ch in range(3):
        out[..., ch] = np.interp(r, ts, [s[1][ch] for s in BG_STOPS])
    return Image.fromarray(out.round().astype(np.uint8), "RGB")


# ---------------------------------------------------------------- 5. writers
def circle_segs(cx, cy, r):
    k = 0.5522847498 * r
    p = [np.array(v, float) for v in [(cx + r, cy), (cx, cy + r), (cx - r, cy), (cx, cy - r)]]
    c = [((cx + r, cy + k), (cx + k, cy + r)), ((cx - k, cy + r), (cx - r, cy + k)),
         ((cx - r, cy - k), (cx - k, cy - r)), ((cx + k, cy - r), (cx + r, cy - k))]
    return [(p[i], np.array(c[i][0]), np.array(c[i][1]), p[(i + 1) % 4]) for i in range(4)]


def d_of(contours, tx=0.0, ty=0.0, s=1.0, nd=2):
    f = lambda v: f"{round(v, nd):g}"
    out = []
    for segs in contours:
        p0 = segs[0][0]
        out.append(f"M{f((p0[0]+tx)*s)},{f((p0[1]+ty)*s)}")
        for _, c1, c2, p3 in segs:
            out.append("C" + " ".join(f"{f((q[0]+tx)*s)},{f((q[1]+ty)*s)}" for q in (c1, c2, p3)))
        out.append("Z")
    return "".join(out)


hexc = lambda c: "#%02X%02X%02X" % tuple(c)
EYE_RING = circle_segs(eye_cx, eye_cy, ring_r)
EYE_PUPIL = circle_segs(eye_cx, eye_cy, pupil_r)
BODY_DIR = signed_dir(flatten(body))


def hole(segs):
    """Orient a contour against the body so a non-zero fill leaves it empty."""
    return segs if signed_dir(flatten(segs)) != BODY_DIR else reverse(segs)


def same(segs):
    return segs if signed_dir(flatten(segs)) == BODY_DIR else reverse(segs)


# goose extents (body + beak + knob)
gpts = np.array(flatten(body) + flatten(beak))
GX0, GY0, GX1, GY1 = gpts[:, 0].min(), gpts[:, 1].min(), gpts[:, 0].max(), gpts[:, 1].max()


def goose_layers(tx, ty, s, mono=False):
    """(colour, d) layers for the goose, translated by (tx,ty) in source units then scaled by s."""
    if mono:
        # themed icon: one colour; eye knocked out as a hole (evenodd)
        return [("#FFFFFF", d_of([body, beak, hole(EYE_PUPIL)], tx, ty, s), "nonZero")]
    return [
        (hexc(CREAM), d_of([body], tx, ty, s), "nonZero"),
        (hexc(ORANGE), d_of([beak], tx, ty, s), "nonZero"),
        (hexc(ORANGE), d_of([EYE_RING], tx, ty, s), "nonZero"),
        (hexc(NAVY), d_of([EYE_PUPIL], tx, ty, s), "nonZero"),
    ]


def svg(w, h, layers, bg=None, extra_defs=""):
    body_ = []
    if bg == "radial":
        stops = "".join(f'<stop offset="{t/BG_STOPS[-1][0]:.3f}" stop-color="{hexc(c)}"/>' for t, c in BG_STOPS)
        extra_defs += f'<radialGradient id="bg" cx="{w/2}" cy="{h/2}" r="{w/2*BG_STOPS[-1][0]:.2f}" gradientUnits="userSpaceOnUse">{stops}</radialGradient>'
        body_.append(f'<rect width="{w}" height="{h}" fill="url(#bg)"/>')
    for colour, d, rule in layers:
        fr = ' fill-rule="evenodd"' if rule == "evenOdd" else ""
        body_.append(f'<path fill="{colour}"{fr} d="{d}"/>')
    defs = f"<defs>{extra_defs}</defs>" if extra_defs else ""
    return f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {w:g} {h:g}" width="{w:g}" height="{h:g}">{defs}{"".join(body_)}</svg>\n'


def vector_drawable(w_dp, h_dp, vw, vh, layers, name):
    paths = "\n".join(
        f'    <path android:fillColor="{c}" android:fillType="{r}"\n        android:pathData="{d}" />' for c, d, r in layers)
    return (f'<?xml version="1.0" encoding="utf-8"?>\n<!-- SPDX-License-Identifier: GPL-3.0-only -->\n'
            f'<!-- {name}: generated by tools/brand/build_brand.py; see docs/brand/BRAND_ASSETS.md. Do not edit by hand. -->\n'
            f'<vector xmlns:android="http://schemas.android.com/apk/res/android"\n    android:width="{w_dp}dp" android:height="{h_dp}dp"\n'
            f'    android:viewportWidth="{vw:g}" android:viewportHeight="{vh:g}">\n{paths}\n</vector>\n')


def write(path, text):
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


# goose-only SVG (tight box, 4 px padding in source units)
PAD = 4
gw, gh = GX1 - GX0 + 2 * PAD, GY1 - GY0 + 2 * PAD
write(os.path.join(OUT, "svg", "goose-head.svg"), svg(round(gw, 2), round(gh, 2), goose_layers(-GX0 + PAD, -GY0 + PAD, 1)))
write(os.path.join(OUT, "svg", "goose-head-mono.svg"), svg(round(gw, 2), round(gh, 2), goose_layers(-GX0 + PAD, -GY0 + PAD, 1, mono=True)))
wx0, wy0, wx1, wy1 = wm_bbox(WORDMARK)
write(os.path.join(OUT, "svg", "wordmark.svg"),
      svg(round(wx1 - wx0 + 8, 2), round(wy1 - wy0 + 8, 2), [(hexc(CREAM), d_of(WORDMARK, -wx0 + 4, -wy0 + 4), "nonZero")]))
logo_layers = goose_layers(0, 0, 1) + [(hexc(CREAM), d_of(WORDMARK), "nonZero")]
write(os.path.join(OUT, "svg", "gooseyarc-logo.svg"), svg(W, H, logo_layers, bg="radial"))
write(os.path.join(OUT, "svg", "gooseyarc-logo-transparent.svg"), svg(W, H, logo_layers))

# ---- Android VectorDrawables
# in-app mark (tight box)
write(os.path.join(OUT, "android", "ga_goose_head.xml"),
      vector_drawable(round(gw / gh * 48, 2), 48, gw, gh, goose_layers(-GX0 + PAD, -GY0 + PAD, 1), "ga_goose_head"))
write(os.path.join(OUT, "android", "ga_wordmark.xml"),
      vector_drawable(round((wx1 - wx0 + 8) / (wy1 - wy0 + 8) * 24, 2), 24, wx1 - wx0 + 8, wy1 - wy0 + 8,
                      [(hexc(CREAM), d_of(WORDMARK, -wx0 + 4, -wy0 + 4), "nonZero")], "ga_wordmark"))

# adaptive launcher foreground: 108 x 108 dp canvas, 66 dp safe circle centred.
# The head (eye, knob, beak) stays inside a 60 dp circle; the neck continues to the bottom edge so
# every mask shows a neck rather than a floating stub (the masks crop it, not the artwork).
ICON = 108.0
GOOSE_DP = 50.0                       # whole traced goose height in the 108 dp layer
head_bottom = max(p[1] for p in flatten(beak))
s_icon = GOOSE_DP / (GY1 - GY0)
cx_src = (GX0 + GX1) / 2
tx = ICON / 2 / s_icon - cx_src
ty = (ICON / 2 - GOOSE_DP / 2 - 3.0) / s_icon - GY0
# Continue the neck to below the canvas edge along the slope of its two sides (measured over the
# lowest 45 source px), overlapping the traced neck by 30 px so there is no seam.
lower = [p for p in flatten(body) if GY1 - 45 < p[1] < GY1 - 2]
mid = (min(p[0] for p in lower) + max(p[0] for p in lower)) / 2
def side(points):
    ys_ = np.array([p[1] for p in points]); xs_ = np.array([p[0] for p in points])
    k, c = np.polyfit(ys_, xs_, 1)
    return lambda y: k * y + c
xl, xr = side([p for p in lower if p[0] < mid]), side([p for p in lower if p[0] >= mid])
y_top, y_bot = GY1 - 30, ICON / s_icon - ty + 4
line = lambda p, q: (np.array(p, float), np.array(p, float) + (np.array(q, float) - np.array(p, float)) / 3,
                     np.array(p, float) + 2 * (np.array(q, float) - np.array(p, float)) / 3, np.array(q, float))
corners = [(xl(y_top) + 1.0, y_top), (xr(y_top) - 1.0, y_top), (xr(y_bot), y_bot), (xl(y_bot), y_bot)]
ext = same([line(corners[i], corners[(i + 1) % 4]) for i in range(4)])
fg_layers = [(hexc(CREAM), d_of([body, ext], tx, ty, s_icon), "nonZero")] + goose_layers(tx, ty, s_icon)[1:]
write(os.path.join(OUT, "android", "ic_launcher_foreground.xml"), vector_drawable(108, 108, 108, 108, fg_layers, "ic_launcher_foreground"))
mono_layers = [("#FFFFFF", d_of([body, ext, same(beak), hole(EYE_PUPIL)], tx, ty, s_icon), "nonZero")]
write(os.path.join(OUT, "android", "ic_launcher_monochrome.xml"), vector_drawable(108, 108, 108, 108, mono_layers, "ic_launcher_monochrome"))

# background: radial gradient (aapt inline gradient, API 24+)
stops = "\n".join(f'                <item android:offset="{t/BG_STOPS[-1][0]:.3f}" android:color="{hexc(c)}" />' for t, c in BG_STOPS)
write(os.path.join(OUT, "android", "ic_launcher_background.xml"),
      f'''<?xml version="1.0" encoding="utf-8"?>
<!-- SPDX-License-Identifier: GPL-3.0-only -->
<!-- ic_launcher_background: generated by tools/brand/build_brand.py (independent radial gradient). -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:width="108dp" android:height="108dp"
    android:viewportWidth="108" android:viewportHeight="108">
    <path android:pathData="M0,0h108v108h-108z">
        <aapt:attr name="android:fillColor">
            <gradient android:type="radial" android:centerX="54" android:centerY="54"
                android:gradientRadius="{54*BG_STOPS[-1][0]*1.0:.2f}">
{stops}
            </gradient>
        </aapt:attr>
    </path>
</vector>
''')


# ---------------------------------------------------------------- 6. our own renders (no reference pixels)
def render_layers(w, h, layers_pts, bg=None):
    img = bg.convert("RGBA") if bg is not None else Image.new("RGBA", (w, h), (0, 0, 0, 0))
    for colour, polys in layers_pts:
        lay = raster([(colour, polys, True)], w, h, ss=4)
        img = Image.alpha_composite(img, lay)
    return img


def goose_pts(tx, ty, s, mono=False, extend_to=None):
    T = lambda segs: [((x + tx) * s, (y + ty) * s) for x, y in flatten(segs)]
    layers = [(CREAM, [T(body)] + ([T(ext)] if extend_to is not None else []))]
    layers += [(ORANGE, [T(beak)]), (ORANGE, [T(EYE_RING)]), (NAVY, [T(EYE_PUPIL)])]
    if mono:
        polys = [T(body)] + ([T(same(ext))] if extend_to is not None else []) + [T(same(beak))]
        return [((255, 255, 255), polys), ((0, 0, 0, 0), [T(EYE_PUPIL)])]
    return layers


def logo_render(w, h):
    """Logo at w x h keeping the reference proportions (scaled from the 960 x 640 layout)."""
    s = min(w / W, h / H)
    ox, oy = (w - W * s) / 2, (h - H * s) / 2
    bg = bg_image(w, h, radius=(W / 2) * s)
    layers = goose_pts(ox / s, oy / s, s)
    layers.append((CREAM, [[((x + ox / s) * s, (y + oy / s) * s) for x, y in flatten(c, 8)] for c in WORDMARK]))
    return render_layers(w, h, layers, bg)


logo = logo_render(W, H).convert("RGB")
logo.save(os.path.join(OUT, "png", "gooseyarc-logo-960x640.png"))
logo_render(1920, 1280).convert("RGB").save(os.path.join(OUT, "png", "gooseyarc-logo-1920x1280.png"))

# goose head alone (transparent) 512 px tall
s512 = 480 / (GY1 - GY0)
gw512 = int(math.ceil((GX1 - GX0) * s512 + 32))
render_layers(gw512, 512, goose_pts(-GX0 + 16 / s512, -GY0 + 16 / s512, s512)).save(os.path.join(OUT, "png", "goose-head-512.png"))


def icon_render(px, mono=False, mono_fg=(255, 255, 255), mono_bg=None):
    s = px / ICON
    if mono:
        bg = Image.new("RGBA", (px, px), mono_bg + (255,))
        lays = goose_pts(tx, ty, s_icon * s, mono=True, extend_to=True)
        lays = [((mono_fg if c == (255, 255, 255) else mono_bg), p) for c, p in lays]
        return render_layers(px, px, lays, bg)
    bg = bg_image(px, px, radius=px / 2)
    return render_layers(px, px, goose_pts(tx, ty, s_icon * s, extend_to=True), bg)


def mask(px, kind):
    m = Image.new("L", (px * 4, px * 4), 0)
    d = ImageDraw.Draw(m)
    P = px * 4
    if kind == "circle":
        d.ellipse((0, 0, P - 1, P - 1), fill=255)
    elif kind == "rounded":
        d.rounded_rectangle((0, 0, P - 1, P - 1), radius=int(P * 0.18), fill=255)
    elif kind == "squircle":
        n = 4.0
        pts = [(P / 2 + P / 2 * math.copysign(abs(math.cos(t)) ** (2 / n), math.cos(t)),
                P / 2 + P / 2 * math.copysign(abs(math.sin(t)) ** (2 / n), math.sin(t))) for t in np.linspace(0, 2 * math.pi, 400)]
        d.polygon(pts, fill=255)
    elif kind == "teardrop":
        d.rounded_rectangle((0, 0, P - 1, P - 1), radius=P // 2, fill=255)
        d.rectangle((P // 2, P // 2, P - 1, P - 1), fill=255)
    elif kind == "square":
        d.rectangle((0, 0, P - 1, P - 1), fill=255)
    return m.resize((px, px), Image.LANCZOS)


# launcher: full 108 dp layer rendered, then the visible 72 dp viewport cropped (what launchers show)
full = icon_render(432)
vis = full.crop((72, 72, 360, 360))       # 108 dp -> 72 dp viewport (18 dp inset each side)
masks = ["circle", "squircle", "rounded", "teardrop", "square"]
sheet = Image.new("RGB", (len(masks) * 200 + 40 + 200, 520), (236, 238, 241))
sd = ImageDraw.Draw(sheet)
for i, k in enumerate(masks):
    v = vis.resize((160, 160), Image.LANCZOS)
    sheet.paste(v, (30 + i * 200, 30), mask(160, k))
    sd.text((30 + i * 200, 200), k, fill=(40, 40, 40))
# themed (monochrome) on light and dark system palettes
for j, (fg, bgc, lbl) in enumerate([((32, 48, 80), (214, 227, 255), "themed light"), ((214, 227, 255), (32, 48, 80), "themed dark")]):
    t = icon_render(432, mono=True, mono_fg=fg, mono_bg=bgc).crop((72, 72, 360, 360)).resize((160, 160), Image.LANCZOS)
    sheet.paste(t, (30 + j * 200, 260), mask(160, "circle"))
    sd.text((30 + j * 200, 430), lbl, fill=(40, 40, 40))
# safe-zone overlay on the full layer
ov = full.copy().resize((216, 216), Image.LANCZOS)
od = ImageDraw.Draw(ov)
od.rectangle((36, 36, 180, 180), outline=(255, 80, 80), width=1)         # 72 dp viewport
od.ellipse((108 - 66, 108 - 66, 108 + 66, 108 + 66), outline=(80, 220, 120), width=1)   # 66 dp safe circle
sheet.paste(ov.convert("RGB"), (len(masks) * 200 + 20, 30))
sd.text((len(masks) * 200 + 20, 250), "108dp layer\nred = 72dp viewport\ngreen = 66dp safe zone", fill=(40, 40, 40))
sheet.save(os.path.join(OUT, "png", "launcher-icon-masks.png"))
icon_render(432).crop((72, 72, 360, 360)).resize((512, 512), Image.LANCZOS).convert("RGB").save(os.path.join(OUT, "png", "play-icon-512.png"))

# safe-zone check: every head pixel (knob/beak/eye) inside the 66 dp circle
head_pts = [((x + tx) * s_icon, (y + ty) * s_icon) for x, y in flatten(beak) + flatten(EYE_RING) + [p for p in flatten(body) if p[1] < head_bottom]]
max_r = max(math.hypot(x - 54, y - 54) for x, y in head_pts)

# splash renders (landscape / portrait) using the same rule as the app: logo layout scaled to fit
for name, (w, h) in {"splash-landscape-2400x1080": (2400, 1080), "splash-portrait-1080x2400": (1080, 2400)}.items():
    logo_render(w, h).convert("RGB").save(os.path.join(OUT, "png", name + ".png"))
# insert-cartridge boot frame: the 3:2 logo on a 240 x 160 handheld screen, shown at 4x
logo_render(240, 160).convert("RGB").resize((960, 640), Image.NEAREST).save(os.path.join(OUT, "png", "boot-frame-240x160-x4.png"))

# ---------------------------------------------------------------- 7. comparisons with the reference (git-ignored)
side = Image.new("RGB", (W * 2 + 30, H + 60), (30, 30, 30))
side.paste(ref, (0, 60)); side.paste(logo, (W + 30, 60))
ImageDraw.Draw(side).text((10, 20), "owner reference (OWNER-BRAND-REF-01)", fill=(220, 220, 220))
ImageDraw.Draw(side).text((W + 40, 20), "rebuilt vectors (brand/svg/gooseyarc-logo.svg)", fill=(220, 220, 220))
side.save(os.path.join(CMP, "B01-logo-side-by-side.png"))
diff = np.abs(np.asarray(ref).astype(int) - np.asarray(logo).astype(int)).sum(axis=2)
Image.fromarray(np.clip(diff * 2, 0, 255).astype(np.uint8)).save(os.path.join(CMP, "B02-logo-diff.png"))
zoom = Image.new("RGB", (340 * 2 + 20, 550), (30, 30, 30))
zoom.paste(ref.crop((395, 120, 565, 395)).resize((340, 550), Image.LANCZOS), (0, 0))
zoom.paste(logo.crop((395, 120, 565, 395)).resize((340, 550), Image.LANCZOS), (360, 0))
zoom.save(os.path.join(CMP, "B03-goose-zoom.png"))

# overlap metrics
ref_light = (0.299 * a[..., 0] + 0.587 * a[..., 1] + 0.114 * a[..., 2]) > 128
la = np.asarray(logo).astype(float)
our_light = (0.299 * la[..., 0] + 0.587 * la[..., 1] + 0.114 * la[..., 2]) > 128
gb = (slice(110, 400), slice(390, 570))
goose_iou = (ref_light[gb] & our_light[gb]).sum() / (ref_light[gb] | our_light[gb]).sum()
report = {
    "reference_sha256": __import__("hashlib").sha256(open(REF, "rb").read()).hexdigest(),
    "font": os.path.basename(FONT), "font_sha256": __import__("hashlib").sha256(open(FONT, "rb").read()).hexdigest(),
    "wordmark": {"size_px": WM_SIZE, "tracking_px": round(WM_TRACK, 2), "iou": round(float(WM_IOU), 4), "ref_box": [int(v) for v in WM_BOX]},
    "goose": {"iou_light_shapes": round(float(goose_iou), 4), "box": [round(float(v), 2) for v in (GX0, GY0, GX1, GY1)],
              "eye": {"cx": round(eye_cx, 2), "cy": round(eye_cy, 2), "ring_r": round(ring_r, 2), "pupil_r": round(pupil_r, 2)},
              "body_segments": len(body), "beak_segments": len(beak)},
    "colours_measured": {k: hexc(v) for k, v in colours.items()}, "colours_used": {"cream": hexc(CREAM), "orange": hexc(ORANGE), "navy": hexc(NAVY)},
    "background_stops": BG_STOPS,
    "mean_abs_diff_per_channel": round(float(np.abs(np.asarray(ref).astype(int) - np.asarray(logo).astype(int)).mean()), 3),
    "winding": {"body": BODY_DIR, "beak": signed_dir(flatten(beak)), "beak_same": signed_dir(flatten(same(beak))), "ext": signed_dir(flatten(ext)), "pupil_hole": signed_dir(flatten(hole(EYE_PUPIL)))},
    "launcher": {"goose_height_dp": GOOSE_DP, "head_max_radius_dp": round(max_r, 2), "safe_radius_dp": 33.0},
}
write(os.path.join(OUT, "build-report.json"), json.dumps(report, indent=2, ensure_ascii=False) + "\n")
print(json.dumps(report, indent=1, ensure_ascii=False))

# ---------------------------------------------------------------- 8. install into the app (brand enabled, D-036)
# The same vectors are copied into Android resources, and the logo geometry is written as Kotlin
# constants so every in-app logo uses exactly the 960 x 640 reference layout.
import shutil

RES_DS = os.path.join(ROOT, "core", "designsystem", "src", "main", "res", "drawable")
RES_APP = os.path.join(ROOT, "app", "src", "main", "res")
os.makedirs(RES_DS, exist_ok=True)
os.makedirs(os.path.join(RES_APP, "drawable"), exist_ok=True)
os.makedirs(os.path.join(RES_APP, "mipmap-anydpi-v26"), exist_ok=True)
for name in ("ga_goose_head.xml", "ga_wordmark.xml"):
    shutil.copyfile(os.path.join(OUT, "android", name), os.path.join(RES_DS, name))
for name in ("ic_launcher_foreground.xml", "ic_launcher_background.xml", "ic_launcher_monochrome.xml"):
    shutil.copyfile(os.path.join(OUT, "android", name), os.path.join(RES_APP, "drawable", name))
adaptive = '''<?xml version="1.0" encoding="utf-8"?>
<!-- SPDX-License-Identifier: GPL-3.0-only -->
<!-- Adaptive launcher icon from docs/brand/BRAND_ASSETS.md (generated by tools/brand/build_brand.py). -->
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/ic_launcher_background" />
    <foreground android:drawable="@drawable/ic_launcher_foreground" />
    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />
</adaptive-icon>
'''
for name in ("ic_launcher.xml", "ic_launcher_round.xml"):
    write(os.path.join(RES_APP, "mipmap-anydpi-v26", name), adaptive)

kt_stops = ",\n".join("        %.4ff to Color(0xFF%02X%02X%02X)" % ((t / BG_STOPS[-1][0],) + tuple(c)) for t, c in BG_STOPS)
kt = f'''// SPDX-License-Identifier: GPL-3.0-only
// Generated by tools/brand/build_brand.py — do not edit by hand. See docs/brand/BRAND_ASSETS.md.
package xyz.goosegba.arc.core.designsystem

import androidx.compose.ui.graphics.Color

/** Placement of the brand vectors in the 960 x 640 reference layout (owner brand image, D-034). */
object BrandGeometry {{
    const val REF_W = {W}f
    const val REF_H = {H}f
    /** ga_goose_head viewport placed at (x, y) with size (w, h) in reference units. */
    const val GOOSE_X = {GX0 - PAD:.2f}f
    const val GOOSE_Y = {GY0 - PAD:.2f}f
    const val GOOSE_W = {gw:.2f}f
    const val GOOSE_H = {gh:.2f}f
    /** ga_wordmark viewport placed at (x, y) with size (w, h) in reference units. */
    const val WORD_X = {wx0 - 4:.2f}f
    const val WORD_Y = {wy0 - 4:.2f}f
    const val WORD_W = {wx1 - wx0 + 8:.2f}f
    const val WORD_H = {wy1 - wy0 + 8:.2f}f
    /** Radial background: (fraction of the gradient radius, colour); radius = {BG_STOPS[-1][0]:.3f} x half the layout width. */
    const val BG_RADIUS_OF_HALF_WIDTH = {BG_STOPS[-1][0]:.4f}f
    val BG_STOPS: Array<Pair<Float, Color>> = arrayOf(
{kt_stops},
    )
}}
'''
write(os.path.join(ROOT, "core", "designsystem", "src", "main", "kotlin", "xyz", "goosegba", "arc", "core", "designsystem", "BrandGeometry.kt"), kt)
print("installed brand resources")
