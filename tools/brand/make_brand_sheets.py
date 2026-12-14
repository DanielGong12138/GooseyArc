# SPDX-License-Identifier: GPL-3.0-only
"""
Preview sheets for owner review of the brand assets (run after build_brand.py).

  brand/png/brand-preview-sheet.png                     own renders only (tracked)
  docs/reference/comparisons/brand/B04-splash-original-vs-new.png   includes the owner reference (git-ignored)

Usage: python -I tools/brand/make_brand_sheets.py <repo-root>
"""
import os
import sys

from PIL import Image, ImageDraw, ImageFont

ROOT = sys.argv[1]
P = lambda *a: os.path.join(ROOT, *a)
font = ImageFont.truetype("C:/Windows/Fonts/msyh.ttc", 30) if os.path.exists("C:/Windows/Fonts/msyh.ttc") else ImageFont.load_default()

ref = Image.open(P("docs", "reference", "brand-original", "OWNER-BRAND-REF-01.png")).convert("RGB")
land = Image.open(P("brand", "png", "splash-landscape-2400x1080.png")).convert("RGB")
port = Image.open(P("brand", "png", "splash-portrait-1080x2400.png")).convert("RGB")
H = 720
parts = [
    (ref.resize((int(ref.width * H / ref.height), H)), "本人提供的原版品牌图（内部参考）", (242, 163, 58)),
    (land.resize((int(land.width * H / land.height), H)), "新启动画面 · 横屏 2400×1080（矢量重制）", (120, 220, 140)),
    (port.resize((int(port.width * H / port.height), H)), "竖屏", (120, 220, 140)),
]
im = Image.new("RGB", (sum(p[0].width for p in parts) + 60, H + 60), (40, 40, 40))
x = 0
for img, text, colour in parts:
    im.paste(img, (x, 60))
    ImageDraw.Draw(im).text((x + 10, 12), text, fill=colour, font=font)
    x += img.width + 30
os.makedirs(P("docs", "reference", "comparisons", "brand"), exist_ok=True)
im.save(P("docs", "reference", "comparisons", "brand", "B04-splash-original-vs-new.png"))

icons = Image.open(P("brand", "png", "launcher-icon-masks.png")).convert("RGB")
play = Image.open(P("brand", "png", "play-icon-512.png")).convert("RGB")
boot = Image.open(P("brand", "png", "boot-frame-240x160-x4.png")).convert("RGB")
goose = Image.open(P("brand", "png", "goose-head-512.png")).convert("RGBA")
sheet = Image.new("RGB", (icons.width, icons.height + 560), (236, 238, 241))
sheet.paste(icons, (0, 0))
d = ImageDraw.Draw(sheet)
y = icons.height
sheet.paste(play.resize((400, 400)), (30, y + 100))
d.text((30, y + 50), "Google Play 512×512", fill=(40, 40, 40), font=font)
bg = Image.new("RGB", (300, 400), (14, 20, 28))
g = goose.resize((int(goose.width * 380 / goose.height), 380))
bg.paste(g, ((300 - g.width) // 2, 10), g)
sheet.paste(bg, (470, y + 100))
d.text((470, y + 50), "独立鹅头图标", fill=(40, 40, 40), font=font)
sheet.paste(boot.resize((600, 400)), (810, y + 100))
d.text((810, y + 50), "插卡开机画面（240×160 屏幕）", fill=(40, 40, 40), font=font)
sheet.save(P("brand", "png", "brand-preview-sheet.png"))
print("ok")
