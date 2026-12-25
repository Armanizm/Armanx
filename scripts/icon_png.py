#!/usr/bin/env python3
"""3.5.1: renders the black and white launcher icon (res/drawable/ic_launcher_bg + ic_launcher_fg) to the legacy mipmap
PNGs (ic_launcher = rounded square, ic_launcher_round = circle, mdpi..xxxhdpi) and a preview sheet with square, circle
and squircle masks, the Android 13+ themed (monochrome) icon and the notification icon.
Usage: icon_png.py <res dir> [preview.png]   (needs cairosvg + Pillow; preview only, the APK uses the vector icon on 8+)"""
import sys, os, io, cairosvg
from PIL import Image, ImageDraw, ImageChops
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from vd2png import conv

res = sys.argv[1]
D = lambda n: os.path.join(res, 'drawable', n + '.xml')

def layer(name, px, bg=None):
    svg, w, h = conv(D(name))
    png = cairosvg.svg2png(bytestring=svg.encode(), output_width=px, output_height=px, background_color=bg)
    return Image.open(io.BytesIO(png)).convert('RGBA')

def full(px):
    """The adaptive icon's visible 72/108 centre at px×px (what a launcher shows)."""
    big = int(round(px * 108 / 72))
    im = layer('ic_launcher_bg', big); im.alpha_composite(layer('ic_launcher_fg', big))
    o = (big - px) // 2
    return im.crop((o, o, o + px, o + px))

def mask(px, kind):
    m = Image.new('L', (px * 4, px * 4), 0); d = ImageDraw.Draw(m); s = px * 4
    if kind == 'circle': d.ellipse((0, 0, s - 1, s - 1), fill=255)
    elif kind == 'square': d.rounded_rectangle((0, 0, s - 1, s - 1), radius=int(s * 0.10), fill=255)
    else:  # squircle (superellipse n=4)
        pts = []
        import math
        for i in range(720):
            t = 2 * math.pi * i / 720; c, si = math.cos(t), math.sin(t)
            x = abs(c) ** 0.5 * (1 if c >= 0 else -1); y = abs(si) ** 0.5 * (1 if si >= 0 else -1)
            pts.append((s / 2 + x * s / 2 * 0.999, s / 2 + y * s / 2 * 0.999))
        d.polygon(pts, fill=255)
    return m.resize((px, px), Image.LANCZOS)

def masked(px, kind):
    im = full(px); im.putalpha(ImageChops.multiply(im.getchannel('A'), mask(px, kind))); return im

for q, px in (('mdpi', 48), ('hdpi', 72), ('xhdpi', 96), ('xxhdpi', 144), ('xxxhdpi', 192)):
    d = os.path.join(res, 'mipmap-' + q); os.makedirs(d, exist_ok=True)
    masked(px, 'square').save(os.path.join(d, 'ic_launcher.png'))
    masked(px, 'circle').save(os.path.join(d, 'ic_launcher_round.png'))

if len(sys.argv) > 2:
    P = 300; pad = 40
    sheet = Image.new('RGBA', (pad + 5 * (P + pad), P + 2 * pad + 40), (246, 245, 251, 255))
    dr = ImageDraw.Draw(sheet)
    tiles = [('square', masked(P, 'square')), ('circle', masked(P, 'circle')), ('squircle', masked(P, 'squircle'))]
    # themed icon (Android 13+): the monochrome layer tinted by the launcher, shown in a typical pale theme
    big = int(round(P * 108 / 72)); o = (big - P) // 2
    mono = layer('ic_launcher_mono', big).crop((o, o, o + P, o + P))
    tint = Image.new('RGBA', (P, P), (40, 52, 90, 255)); tint.putalpha(mono.getchannel('A'))
    themed = Image.new('RGBA', (P, P), (214, 226, 255, 255)); themed.alpha_composite(tint)
    themed.putalpha(mask(P, 'circle')); tiles.append(('themed (13+)', themed))
    stat = layer('ic_stat', P // 2)
    note = Image.new('RGBA', (P, P), (32, 33, 36, 255)); note.alpha_composite(stat, (P // 4, P // 4)); note.putalpha(mask(P, 'square'))
    tiles.append(('notification', note))
    x = pad
    for label, im in tiles:
        sheet.alpha_composite(im, (x, pad)); dr.text((x + 8, pad + P + 10), label, fill=(30, 30, 40, 255)); x += P + pad
    sheet.convert('RGB').save(sys.argv[2])
