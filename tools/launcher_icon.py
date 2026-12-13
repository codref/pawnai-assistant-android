"""Generates the Pawn launcher icon: Android adaptive-icon vectors + an SVG preview.

Usage: python3 tools/launcher_icon.py app/src/main/res /tmp/preview.svg
"""
import math, os, sys

RES = sys.argv[1]
PREVIEW = sys.argv[2]
C = 54.0
CYAN = "3DE7FF"
PINK = "FF3D6E"
VOID = "05080C"
GLYPH = "D8FBFF"


def argb(hex6, a):
    return "#%02X%s" % (round(a * 255), hex6)


def circle(r, cx=C, cy=C):
    return f"M{cx - r:.2f},{cy:.2f}a{r:.2f},{r:.2f} 0 1,0 {2 * r:.2f},0a{r:.2f},{r:.2f} 0 1,0 {-2 * r:.2f},0z"


def pt(r, deg):
    a = math.radians(deg)
    return C + r * math.cos(a), C + r * math.sin(a)


def arc(r, a0, a1):
    x0, y0 = pt(r, a0)
    x1, y1 = pt(r, a1)
    large = 1 if (a1 - a0) % 360 > 180 else 0
    return f"M{x0:.2f},{y0:.2f}A{r:.2f},{r:.2f} 0 {large},1 {x1:.2f},{y1:.2f}"


def tick(r0, r1, deg):
    x0, y0 = pt(r0, deg)
    x1, y1 = pt(r1, deg)
    return f"M{x0:.2f},{y0:.2f}L{x1:.2f},{y1:.2f}"


def pawn(dx=0.0, s=0.64, cy=55.5):
    """The app's faceted pawn (48-unit grid, centre 24,22), scaled into the icon."""
    def P(*v):
        out = []
        for i in range(0, len(v), 2):
            out.append(f"{C + dx + (v[i] - 24) * s:.2f},{cy + (v[i + 1] - 22) * s:.2f}")
        return "M" + "L".join(out) + "z"
    return "".join([
        P(24, 3.5, 29.6, 6.75, 29.6, 13.25, 24, 16.5, 18.4, 13.25, 18.4, 6.75),
        P(16, 18, 32, 18, 30, 20.5, 18, 20.5),
        P(20, 22, 28, 22, 29.5, 28, 33, 34.5, 15, 34.5, 18.5, 28),
        P(12, 36, 36, 36, 38, 40.5, 10, 40.5),
    ])


# Layers: (kind, pathData, color, width)
hud_arcs = "".join(arc(29.5, k * 90 + 14, k * 90 + 76) for k in range(4))
ticks = "".join(tick(26.5, 32.5, k * 90) for k in range(4))
inner_dash = "".join(arc(19.5, k * 30 + 4, k * 30 + 22) for k in range(12))

fg = [
    ("stroke", circle(24), argb(CYAN, 0.10), 6.5),   # glow
    ("stroke", circle(24), argb(CYAN, 0.22), 3.6),
    ("stroke", circle(24), argb(CYAN, 1.0), 1.7),    # main ring
    ("stroke", hud_arcs, argb(CYAN, 0.55), 1.1),     # HUD arcs
    ("stroke", ticks, argb(CYAN, 0.85), 1.4),        # crosshair ticks
    ("stroke", inner_dash, argb(CYAN, 0.35), 0.9),   # inner tick ring
    ("fill", circle(15.5), argb(CYAN, 0.20), 0),     # core disc
    ("fill", pawn(-1.3), argb(PINK, 0.75), 0),       # chromatic split
    ("fill", pawn(1.3), argb(CYAN, 0.75), 0),
    ("fill", pawn(), argb(GLYPH, 1.0), 0),
]
mono = [
    ("stroke", circle(24), "#FFFFFFFF", 2.0),
    ("stroke", hud_arcs, "#FFFFFFFF", 1.3),
    ("stroke", ticks, "#FFFFFFFF", 1.6),
    ("fill", pawn(), "#FFFFFFFF", 0),
]


def vector(layers, background=False):
    body = []
    if background:
        body.append(f'    <path android:pathData="M0,0h108v108h-108z" android:fillColor="#FF{VOID}" />')
        body.append(
            '    <path android:pathData="M0,0h108v108h-108z">\n'
            '        <aapt:attr name="android:fillColor">\n'
            f'            <gradient android:type="radial" android:centerX="54" android:centerY="54" android:gradientRadius="44"\n'
            f'                android:startColor="{argb(CYAN, 0.28)}" android:centerColor="{argb(CYAN, 0.07)}" android:endColor="{argb(CYAN, 0.0)}" />\n'
            '        </aapt:attr>\n'
            '    </path>'
        )
        # Faint scanlines, like the HUD panels.
        lines = "".join(f"M0,{y}h108" for y in range(2, 108, 3))
        body.append(f'    <path android:pathData="{lines}" android:strokeColor="{argb(CYAN, 0.05)}" android:strokeWidth="0.5" />')
    for kind, d, col, w in layers:
        if kind == "fill":
            body.append(f'    <path android:pathData="{d}" android:fillColor="{col}" />')
        else:
            body.append(f'    <path android:pathData="{d}" android:strokeColor="{col}" android:strokeWidth="{w}" android:strokeLineCap="round" />')
    ns = ' xmlns:aapt="http://schemas.android.com/aapt"' if background else ""
    return (
        f'<?xml version="1.0" encoding="utf-8"?>\n<!-- Generated: Pawn launcher icon. -->\n'
        f'<vector xmlns:android="http://schemas.android.com/apk/res/android"{ns}\n'
        '    android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">\n'
        + "\n".join(body) + "\n</vector>\n"
    )


def svg(layers, mask=True):
    def hexa(col):
        a = int(col[1:3], 16) / 255
        return "#" + col[3:], a
    out = [f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108" width="432" height="432">',
           '<defs><radialGradient id="g" cx="54" cy="54" r="44" gradientUnits="userSpaceOnUse">'
           f'<stop offset="0" stop-color="#{CYAN}" stop-opacity="0.28"/><stop offset="0.5" stop-color="#{CYAN}" stop-opacity="0.07"/>'
           f'<stop offset="1" stop-color="#{CYAN}" stop-opacity="0"/></radialGradient>'
           '<clipPath id="m"><circle cx="54" cy="54" r="36"/></clipPath></defs>',
           '<rect width="108" height="108" fill="#202020"/>',
           f'<g clip-path="{"url(#m)" if mask else "none"}">',
           f'<rect width="108" height="108" fill="#{VOID}"/><rect width="108" height="108" fill="url(#g)"/>']
    for kind, d, col, w in layers:
        c, a = hexa(col)
        if kind == "fill":
            out.append(f'<path d="{d}" fill="{c}" fill-opacity="{a:.2f}"/>')
        else:
            out.append(f'<path d="{d}" fill="none" stroke="{c}" stroke-opacity="{a:.2f}" stroke-width="{w}" stroke-linecap="round"/>')
    out.append("</g></svg>")
    return "\n".join(out)


os.makedirs(f"{RES}/drawable", exist_ok=True)
os.makedirs(f"{RES}/mipmap-anydpi-v26", exist_ok=True)
open(f"{RES}/drawable/ic_launcher_background.xml", "w").write(vector([], background=True))
open(f"{RES}/drawable/ic_launcher_foreground.xml", "w").write(vector(fg))
open(f"{RES}/drawable/ic_launcher_monochrome.xml", "w").write(vector(mono))
adaptive = ('<?xml version="1.0" encoding="utf-8"?>\n'
            '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
            '    <background android:drawable="@drawable/ic_launcher_background" />\n'
            '    <foreground android:drawable="@drawable/ic_launcher_foreground" />\n'
            '    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />\n'
            '</adaptive-icon>\n')
open(f"{RES}/mipmap-anydpi-v26/ic_launcher.xml", "w").write(adaptive)
open(f"{RES}/mipmap-anydpi-v26/ic_launcher_round.xml", "w").write(adaptive)
open(PREVIEW, "w").write(svg(fg))
