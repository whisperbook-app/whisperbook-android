"""Usage: python3 scripts/launcher_icon.py OUT_DIR  (then copy the three app_icon_*.xml into app/src/main/res/drawable/)

Whisperbook launcher icon, "the shelf": single source for the preview sheet,
the 512 px store image and the Android adaptive-icon vector drawables.

108-unit adaptive canvas; every corner of the content is checked against the
66-unit safe circle so no launcher mask can cut a book.
"""
import base64, math, pathlib, sys

OUT = pathlib.Path(sys.argv[1]); OUT.mkdir(parents=True, exist_ok=True)

PAPER = "#F4EFE4"
SHELF = "#CDBFA3"
GOLD = "#C99A4E"
LABEL = "#FFFFFF"  # title label on each spine, at low opacity
SHELF_Y = 77.0  # top of the shelf board

# (width, height, colour); standing books left to right, then one leaning on them.
BOOKS = [(10.5, 43, "#2F4F45"), (9.5, 36, "#B5775B"), (10.5, 46, "#5E7381")]
LEAN = (9.0, 36, "#8C8F6E", 12.0)  # width, height, colour, degrees towards the left
GAP = 0.8
X0 = 31.0


def layout():
    rects, x = [], X0
    for w, h, c in BOOKS:
        rects.append((x, SHELF_Y - h, w, h, c))
        x += w + GAP
    right_of_stack = x - GAP
    w, h, c, deg = LEAN
    t = math.radians(deg)
    # It rests on its bottom-left corner and its top-left corner touches the last spine.
    px = right_of_stack + h * math.sin(t)
    return rects, (px, SHELF_Y - h, w, h, c, deg, px, SHELF_Y), right_of_stack


RECTS, LEANING, STACK_RIGHT = layout()
SHELF_X0, SHELF_X1 = X0 - 3.5, LEANING[0] + LEAN[0] * math.cos(math.radians(LEAN[3])) + 2.5


def corners():
    pts = []
    for x, y, w, h, _ in RECTS:
        pts += [(x, y), (x + w, y)]
    x, y, w, h, _, deg, px, py = LEANING
    t = math.radians(-deg)
    for cx, cy in ((x, y), (x + w, y), (x + w, y + h)):
        dx, dy = cx - px, cy - py
        pts.append((px + dx * math.cos(t) - dy * math.sin(t), py + dx * math.sin(t) + dy * math.cos(t)))
    pts += [(SHELF_X0, SHELF_Y + 2.4), (SHELF_X1, SHELF_Y + 2.4)]
    return pts


# Fit: centre the composition's box on the canvas, then scale it so its
# furthest corner sits just inside the safe circle.
_pts = corners()
BX = (min(p[0] for p in _pts) + max(p[0] for p in _pts)) / 2
BY = (min(p[1] for p in _pts) + max(p[1] for p in _pts)) / 2
SCALE = 32.0 / max(math.hypot(px - BX, py - BY) for px, py in _pts)
worst = max(math.hypot(px - BX, py - BY) for px, py in _pts) * SCALE
assert worst <= 33.0, f"content leaves the safe circle: {worst:.2f}"
print(f"scale {SCALE:.3f}, box centre ({BX:.1f},{BY:.1f}), furthest point {worst:.2f} of 33")
FIT_SVG = f'translate(54 54) scale({SCALE:.4f}) translate({-BX:.3f} {-BY:.3f})'

f = lambda v: f"{v:.2f}".rstrip("0").rstrip(".")


def rect_d(x, y, w, h, r=1.2):
    return (f"M{f(x+r)},{f(y)} H{f(x+w-r)} Q{f(x+w)},{f(y)} {f(x+w)},{f(y+r)} V{f(y+h-r)} "
            f"Q{f(x+w)},{f(y+h)} {f(x+w-r)},{f(y+h)} H{f(x+r)} Q{f(x)},{f(y+h)} {f(x)},{f(y+h-r)} "
            f"V{f(y+r)} Q{f(x)},{f(y)} {f(x+r)},{f(y)} Z")


def plain_rect(x, y, w, h):
    return f"M{f(x)},{f(y)} h{f(w)} v{f(h)} h{f(-w)} Z"


def book_parts(x, y, w, h):
    """Cover, two gilt bands, title label."""
    bands = plain_rect(x, y + 5, w, 1.1) + " " + plain_rect(x, y + h - 6.5, w, 1.1)
    label = rect_d(x + w / 2 - 2, y + 12, 4, h * 0.3, 0.6)
    return rect_d(x, y, w, h), bands, label


SHELF_D = rect_d(SHELF_X0, SHELF_Y, SHELF_X1 - SHELF_X0, 2.4, 1.0)

# ---------- SVG ----------
def svg_body(mono=False, ink="#000"):
    back = "" if mono else f'<rect width="108" height="108" fill="{PAPER}"/>'
    out = []
    def book(x, y, w, h, c):
        cover, bands, label = book_parts(x, y, w, h)
        if mono:
            return f'<path fill="{ink}" fill-rule="evenodd" d="{cover} {bands}"/>'
        return (f'<path fill="{c}" d="{cover}"/><path fill="{GOLD}" d="{bands}"/>'
                f'<path fill="{LABEL}" fill-opacity=".16" d="{label}"/>')
    for r in RECTS:
        out.append(book(*r))
    x, y, w, h, c, deg, px, py = LEANING
    out.append(f'<g transform="rotate({-deg} {f(px)} {f(py)})">{book(x, y, w, h, c)}</g>')
    out.append(f'<path fill="{ink if mono else SHELF}" d="{SHELF_D}"/>')
    return back + f'<g transform="{FIT_SVG}">' + "".join(out) + "</g>"


def icon_svg(size, mask=None, mono=False, bg=None):
    body = svg_body(mono, "#E7EEE9" if mono else "#000")
    if bg:
        body = f'<rect width="108" height="108" fill="{bg}"/>' + body
    if not mask:
        return f'<svg xmlns="http://www.w3.org/2000/svg" width="{size}" height="{size}" viewBox="18 18 72 72">{body}</svg>'
    clip = '<circle cx="54" cy="54" r="36"/>' if mask == "circle" else '<rect x="18" y="18" width="72" height="72" rx="20"/>'
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="{size}" height="{size}" viewBox="18 18 72 72">'
            f'<defs><clipPath id="m">{clip}</clipPath></defs><g clip-path="url(#m)">{body}</g></svg>')


img = lambda s, sz: f'<img width="{sz}" src="data:image/svg+xml;base64,{base64.b64encode(s.encode()).decode()}">'
rows = ""
for label, mono, bg in (("The shelf", False, None), ("Themed (Android 13+)", True, "#2E3B35")):
    cells = "".join(img(icon_svg(sz, m, mono, bg), sz) for m, sz in
                    (("squircle", 176), ("circle", 176), ("squircle", 72), ("circle", 72), ("squircle", 44), ("circle", 44)))
    rows += f'<div class=r><div class=l>{label}</div>{cells}</div>'
(OUT / "sheet.html").write_text(f"""<!doctype html><meta charset=utf-8><style>
body{{margin:0;font:16px Georgia,serif}} .r{{display:flex;align-items:center;gap:20px;margin:0 0 22px}} .l{{width:170px}}
</style><div style="padding:26px;background:#E9E6DF;color:#222">{rows}</div>
<div style="padding:26px;background:#111;color:#ddd">{rows}</div>""")
(OUT / "store.html").write_text('<!doctype html><style>body{margin:0}</style>' + icon_svg(512))
(OUT / "icon.svg").write_text(icon_svg(512).replace('width="512" height="512" ', ""))

# ---------- Android vector drawables ----------
HDR = ('<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="108dp" android:height="108dp" '
       'android:viewportWidth="108" android:viewportHeight="108">')
P = lambda fill, d, extra="": f'    <path android:fillColor="{fill}"{extra} android:pathData="{d}"/>'
NOTE = "Generated by scripts/launcher_icon.py; change it there, not here."


def vd_book(x, y, w, h, c, indent=""):
    cover, bands, label = book_parts(x, y, w, h)
    return [indent + P(c, cover), indent + P(GOLD, bands), indent + P(LABEL, label, ' android:fillAlpha="0.16"')]


def vd_mono_book(x, y, w, h, c, indent=""):
    cover, bands, _ = book_parts(x, y, w, h)
    return [indent + P("#FF000000", f"{cover} {bands}", ' android:fillType="evenOdd"')]


def vd(book_fn, shelf_fill):
    lines = [HDR, f'  <group android:pivotX="{BX:.3f}" android:pivotY="{BY:.3f}" android:scaleX="{SCALE:.4f}" android:scaleY="{SCALE:.4f}" android:translateX="{54-BX:.3f}" android:translateY="{54-BY:.3f}">']
    for r in RECTS:
        lines += book_fn(*r)
    x, y, w, h, c, deg, px, py = LEANING
    lines.append(f'    <group android:rotation="{-deg}" android:pivotX="{f(px)}" android:pivotY="{f(py)}">')
    lines += book_fn(x, y, w, h, c, "    ")
    lines.append("    </group>")
    lines.append(P(shelf_fill, SHELF_D))
    lines.append("  </group>")
    lines.append("</vector>")
    return "\n".join(lines) + "\n"


(OUT / "app_icon_background.xml").write_text(
    f"<!-- Launcher icon, background layer: warm paper. {NOTE} -->\n{HDR}\n"
    f'    <path android:fillColor="{PAPER}" android:pathData="M0,0h108v108h-108z"/>\n</vector>\n')
(OUT / "app_icon_foreground.xml").write_text(
    f"<!-- Launcher icon, foreground layer: three books standing on a shelf and a fourth leaning on them, gilt bands on the spines. {NOTE} -->\n"
    + vd(vd_book, SHELF))
(OUT / "app_icon_monochrome.xml").write_text(
    f"<!-- Themed-icon layer (Android 13+), tinted by the system: the same books, the gilt bands cut out. {NOTE} -->\n"
    + vd(vd_mono_book, "#FF000000"))
