# Flat SVG layers of the icon for Icon Composer (Xcode 26): background, track, fill, grids, glass triangle.
# Everything is on a 1024 canvas; the system adds the glass, shadow and lighting.
import math, os
S = 1024; C = S / 2; U = S / 2.4          # pixels per unit, as in the Blender scene
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "layers")
os.makedirs(OUT, exist_ok=True)

TL, TH, END = 0.80, 0.20, 0.15            # track half-length, half-height, where the fill ends
x0, x1 = C - TL * U, C + TL * U
y0, y1 = C - TH * U, C + TH * U
r = TH * U
xe = C + END * U

def svg(body, defs=""):
    return f'<svg xmlns="http://www.w3.org/2000/svg" width="{S}" height="{S}" viewBox="0 0 {S} {S}">{defs}{body}</svg>\n'

def pill(xa, xb, fill):
    return f'<rect x="{xa:.1f}" y="{y0:.1f}" width="{xb - xa:.1f}" height="{y1 - y0:.1f}" rx="{r:.1f}" fill="{fill}"/>'

def grid(xa, xb, color, cell=21.3, w=1.8):
    """Lines of a grid clipped to the stadium that runs from xa to xb."""
    out = []
    cy = C
    def half_h(x):                       # half the stadium's height at x
        if x < xa + r: d = (xa + r) - x
        elif x > xb - r: d = x - (xb - r)
        else: return r
        return math.sqrt(max(r * r - d * d, 0))
    k = math.ceil(xa / cell)
    x = k * cell
    while x < xb:
        h = half_h(x)
        if h > 1: out.append(f'<line x1="{x:.1f}" y1="{cy - h:.1f}" x2="{x:.1f}" y2="{cy + h:.1f}"/>')
        x += cell
    y = math.ceil(y0 / cell) * cell
    while y < y1:
        d = abs(y - cy)
        if d < r:
            ext = math.sqrt(r * r - d * d)   # how far into the end caps this row runs
            out.append(f'<line x1="{xa + r - ext:.1f}" y1="{y:.1f}" x2="{xb - r + ext:.1f}" y2="{y:.1f}"/>')
        y += cell
    return f'<g stroke="{color}" stroke-width="{w}" stroke-linecap="butt" stroke-opacity="0.55">' + "".join(out) + "</g>"

def rounded_triangle(tri, R, arc=14):
    n = len(tri); out = []
    cx = sum(p[0] for p in tri) / n; cy = sum(p[1] for p in tri) / n
    def normal(p, q):
        dx, dy = q[0] - p[0], q[1] - p[1]; l = math.hypot(dx, dy); nx, ny = dy / l, -dx / l
        return (nx, ny) if (nx * (p[0] - cx) + ny * (p[1] - cy)) > 0 else (-nx, -ny)
    norms = [normal(tri[i], tri[(i + 1) % n]) for i in range(n)]
    for i in range(n):
        n0, n1 = norms[i - 1], norms[i]
        bx, by = n0[0] + n1[0], n0[1] + n1[1]; bl = math.hypot(bx, by); bx, by = bx / bl, by / bl
        k = R / (bx * n0[0] + by * n0[1])
        c = (tri[i][0] - bx * k, tri[i][1] - by * k)
        a0 = math.atan2(n0[1], n0[0]); a1 = math.atan2(n1[1], n1[0])
        while a1 < a0: a1 += 2 * math.pi
        if a1 - a0 > math.pi: a0, a1 = a1, a0 + 2 * math.pi
        for j in range(arc + 1):
            a = a0 + (a1 - a0) * j / arc
            out.append((c[0] + R * math.cos(a), c[1] + R * math.sin(a)))
    return out

tri = rounded_triangle([(-0.405, -0.594), (0.675, 0.0), (-0.405, 0.594)], 0.19)
tri_path = "M" + " L".join(f"{C + (x + 0.045) * U:.1f},{C + y * U:.1f}" for x, y in tri) + "Z"

BG, TRACK, TRACK_GRID, FILL, FILL_GRID, GLASS = "url(#bg)", "url(#track)", "#EEEAFF", "url(#fill)", "#B3A6F2", "#FFFFFF"
def vgrad(id, top, bottom):
    return f'<linearGradient id="{id}" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="{top}"/><stop offset="1" stop-color="{bottom}"/></linearGradient>'
bgdefs = '<defs>' + vgrad("bg", "#E4E0FA", "#DAD4F5") + '</defs>'
trackdefs = '<defs>' + vgrad("track", "#A99DEB", "#CFC7FB") + '</defs>'
filldefs = '<defs>' + vgrad("fill", "#6552C4", "#8E7CE0") + '</defs>'
layers = {
    "1-background": svg(f'<rect width="{S}" height="{S}" fill="{BG}"/>', bgdefs),
    "2-track": svg(pill(x0, x1, TRACK), trackdefs),
    "3-track-grid": svg(grid(x0, x1, TRACK_GRID)),
    "4-fill": svg(pill(x0, xe, FILL), filldefs),
    "5-fill-grid": svg(grid(x0, xe, FILL_GRID)),
    "6-play-glass": svg(f'<path d="{tri_path}" fill="{GLASS}" fill-opacity="0.35"/>'),
}
for name, content in layers.items():
    open(os.path.join(OUT, name + ".svg"), "w").write(content)
# All layers stacked, to check the composition without glass.
stack = "".join(c[c.index(">") + 1:c.rindex("</svg>")] for c in layers.values())
defs = "".join(c[c.index("<defs>"):c.index("</defs>") + 7] for c in layers.values() if "<defs>" in c)
stack = "".join(c[c.index(">") + 1:c.rindex("</svg>")].replace(c[c.index("<defs>"):c.index("</defs>") + 7] if "<defs>" in c else "\0", "") for c in layers.values())
open(os.path.join(OUT, "preview-flat.svg"), "w").write(svg(stack, defs))
print("wrote", len(layers) + 1, "files to", OUT)
