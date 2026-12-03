import numpy as np, cv2, potrace
from PIL import Image

# Run from the repo root: python3 branding/make_restoration_icon.py (needs numpy, opencv, pillow, potracer).
# Traces the user's monochrome Restoration Engine mark ("RE" + waveform, white on black) into one
# vector path and writes app/src/main/res/drawable/ic_restoration_engine.xml (the Windows app reads the
# same file). restoration-engine-source.png is the copper artwork it was drawn from (reference only).
SRC = 'branding/restoration-engine-monochrome-source.png'
OUT = 'app/src/main/res/drawable/ic_restoration_engine.xml'

L = np.array(Image.open(SRC).convert('L')).astype(np.float32)
ys, xs = np.where(L > 128)                                     # the glyph's box, with a margin
sub = L[ys.min() - 8:ys.max() + 9, xs.min() - 8:xs.max() + 9]
up = cv2.resize(sub, None, fx=4, fy=4, interpolation=cv2.INTER_CUBIC)
up = cv2.GaussianBlur(up, (0, 0), 3)                           # smooth JPEG-ish wobble before tracing
bm = potrace.Bitmap(up <= 128)                                         # potracer fills the False pixels
plist = bm.trace(turdsize=40, alphamax=1.0, opticurve=True, opttolerance=1.0)

ys, xs = np.where(up > 128)
x0, x1, y0, y1 = xs.min(), xs.max(), ys.min(), ys.max()
VW = 48.0
VH = round(VW * (y1 - y0) / (x1 - x0), 2)
s = VW / (x1 - x0)
T = lambda p: ((p.x - x0) * s, (p.y - y0) * s)
f = lambda xy: f'{xy[0]:.2f},{xy[1]:.2f}'
d = []
for c in plist:
    d.append('M' + f(T(c.start_point)))
    for seg in c.segments:
        d.append(('L' + f(T(seg.c)) + 'L' + f(T(seg.end_point))) if seg.is_corner
                 else ('C' + f(T(seg.c1)) + ' ' + f(T(seg.c2)) + ' ' + f(T(seg.end_point))))
    d.append('Z')

open(OUT, 'w').write(f'''<?xml version="1.0" encoding="utf-8"?>
<!-- The Restoration Engine mark ("RE" + waveform), traced from branding/restoration-engine-monochrome-source.png
     by branding/make_restoration_icon.py. Tinted where it's drawn. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="{2 * VW / 3:.0f}dp"
    android:height="{2 * VH / 3:.0f}dp"
    android:viewportWidth="{VW}"
    android:viewportHeight="{VH}">
    <path
        android:fillColor="#FFFFFFFF"
        android:pathData="{''.join(d)}" />
</vector>
''')
print('viewport', VW, VH, 'paths', len(plist))
