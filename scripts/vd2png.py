#!/usr/bin/env python3
"""Preview helper: renders Android VectorDrawable XML (paths, groups with rotation/scale, linear/radial aapt gradients,
strokes) to PNG via SVG + cairosvg. Usage: vd2png.py out.png scale bg file1.xml [file2.xml ...] (tiles them in a row)."""
import sys, xml.etree.ElementTree as ET, cairosvg, io
from PIL import Image
A = '{http://schemas.android.com/apk/res/android}'
AA = '{http://schemas.android.com/aapt}'
def col(c):
    c = c.lstrip('#')
    if len(c) == 8: a, rgb = int(c[:2], 16) / 255, c[2:]
    elif len(c) == 6: a, rgb = 1.0, c
    else: a, rgb = 1.0, ''.join(ch * 2 for ch in c[-3:])
    return '#' + rgb, a
gid = [0]
def conv(path_xml):
    root = ET.parse(path_xml).getroot()
    if root.tag == 'animated-vector':
        import os
        ref = root.get(A + 'drawable').split('/')[-1]
        root = ET.parse(os.path.join(os.path.dirname(path_xml), ref + '.xml')).getroot()
    vw, vh = float(root.get(A + 'viewportWidth')), float(root.get(A + 'viewportHeight'))
    defs, body = [], []
    def grad(g):
        gid[0] += 1; i = 'g%d' % gid[0]
        stops = ''.join('<stop offset="%s" stop-color="%s" stop-opacity="%s"/>' % ((it.get(A + 'offset'),) + col(it.get(A + 'color'))) for it in g)
        if g.get(A + 'type') == 'radial':
            defs.append('<radialGradient id="%s" gradientUnits="userSpaceOnUse" cx="%s" cy="%s" r="%s">%s</radialGradient>' % (i, g.get(A + 'centerX'), g.get(A + 'centerY'), g.get(A + 'gradientRadius'), stops))
        else:
            defs.append('<linearGradient id="%s" gradientUnits="userSpaceOnUse" x1="%s" y1="%s" x2="%s" y2="%s">%s</linearGradient>' % (i, g.get(A + 'startX'), g.get(A + 'startY'), g.get(A + 'endX'), g.get(A + 'endY'), stops))
        return 'url(#%s)' % i
    def walk(e, out):
        for c in e:
            if c.tag == 'group':
                px, py = float(c.get(A + 'pivotX', 0)), float(c.get(A + 'pivotY', 0))
                tx, ty = float(c.get(A + 'translateX', 0)), float(c.get(A + 'translateY', 0))  # 3.5.1
                t = 'translate(%g %g) rotate(%s) scale(%s %s) translate(%g %g)' % (px + tx, py + ty, c.get(A + 'rotation', 0), c.get(A + 'scaleX', 1), c.get(A + 'scaleY', 1), -px, -py)
                out.append('<g transform="%s">' % t); walk(c, out); out.append('</g>')
            elif c.tag == 'path':
                fill, fo = ('none', 1)
                if c.get(A + 'fillColor'): fill, fo = col(c.get(A + 'fillColor'))
                st, so = ('none', 1)
                if c.get(A + 'strokeColor'): st, so = col(c.get(A + 'strokeColor'))
                for at in c.findall(AA + 'attr'):
                    g = at.find('gradient')
                    if at.get('name') == 'android:fillColor': fill, fo = grad(g), 1
                    if at.get('name') == 'android:strokeColor': st, so = grad(g), 1
                fo *= float(c.get(A + 'fillAlpha', 1))
                out.append('<path d="%s" fill="%s" fill-opacity="%g" stroke="%s" stroke-opacity="%g" stroke-width="%s" stroke-linecap="%s" stroke-linejoin="%s"/>' % (
                    c.get(A + 'pathData'), fill, fo, st, so, c.get(A + 'strokeWidth', 0), c.get(A + 'strokeLineCap', 'butt'), c.get(A + 'strokeLineJoin', 'miter')))
    walk(root, body)
    return '<svg xmlns="http://www.w3.org/2000/svg" width="%g" height="%g" viewBox="0 0 %g %g"><defs>%s</defs>%s</svg>' % (vw, vh, vw, vh, ''.join(defs), ''.join(body)), vw, vh
if __name__ == '__main__':
    out, scale, bg = sys.argv[1], float(sys.argv[2]), sys.argv[3]
    ims = []
    for f in sys.argv[4:]:
        svg, w, h = conv(f)
        png = cairosvg.svg2png(bytestring=svg.encode(), output_width=int(w * scale), output_height=int(h * scale), background_color=bg)
        ims.append(Image.open(io.BytesIO(png)).convert('RGB'))
    W = sum(i.width for i in ims) + 10 * (len(ims) + 1); H = max(i.height for i in ims) + 20
    sheet = Image.new('RGB', (W, H), bg); x = 10
    for i in ims: sheet.paste(i, (x, 10)); x += i.width + 10
    sheet.save(out)
