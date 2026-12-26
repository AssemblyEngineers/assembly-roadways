"""Draw saved AERJ columns and fitting cells, with north at the top."""

from interchanges.draw import INK, Page, rgb
from junction_draw import GRID, PAPER, ROAD, WHITE, arrow, signal, square, traffic


COLORS = {
    "asphalt": (ROAD, "Roadway"),
    "line": (WHITE, "Crosswalk paint"),
    "curb": ("9badb7", "Curb"),
    "ring_splitter": ("e8b555", "Raised splitter"),
    "sidewalk": ("d8dedc", "Sidewalk"),
    "edge": ("b2c1c8", "Lane edge"),
    "planter": ("53915e", "Planting"),
    "surface": ("bf7858", "Brick plaza"),
    "basin": ("58b5d1", "Fountain"),
    "sign_post": ("ef6044", "Sign post"),
}


def plan(page, answer, ring):
    cx, _, cz = answer.center
    span = max(max(abs(x - cx), abs(z - cz)) for x, _, z in answer.columns)
    scale = 680 / (2 * span + 1)

    def point(x, z):
        return 386 + (x - cx) * scale, 402 - (z - cz) * scale

    used = set()
    for (x, _, z), column in answer.columns.items():
        role = answer.roles[x, column.top, z]
        key = "ring_splitter" if column.strip == "ring_splitter" else role
        used.add(key)
        shade = COLORS[key][0]
        px, py = point(x, z)
        square(page, px, py, scale + .03, ROAD if role == "line" else shade)
        if role == "line":
            square(page, px, py, scale - .6, shade)
        else:
            square(page, px - scale / 2, py - scale / 2, .7, "899aa2" if shade == ROAD else GRID)

    # The traffic rule supplies direction. Each arrow lies on an axial stretch of the ring.
    middle = ring.radius + 1 + (ring.width + 1) / 2
    sign = 1 if answer.drive_on == 0 else -1
    for dx, dz in ((1, 0), (0, 1), (-1, 0), (0, -1)):
        px, py = point(cx + dx * middle, cz + dz * middle)
        traffic(page, px, py, sign * dz, sign * dx, min(3.2, ring.width * .8) * scale)

    for (x, y, z), fitting in answer.fittings.items():
        block, properties = answer.cells[x, y, z][2]
        if block == "minecraft:observer":
            signal(page, *point(x, z), properties["facing"], scale)
            used.add("sign_post")
        elif fitting.part == "fountain":
            key = answer.roles[x, y, z]
            square(page, *point(x, z), scale + .03, COLORS[key][0])
            used.add("basin")

    start = 46
    end = start + 5 * scale
    page.line([(start, 38), (end, 38)], INK, 1.6)
    for x in (start, end):
        page.line([(x, 34), (x, 42)], INK, 1.6)
    page.text(end + 10, 34, "5 blocks", 12)
    return used


def draw(target, name, title, answer, ring):
    page = Page()
    page.commands.append(f"{rgb(PAPER)} rg 0 0 1260 850 re f")
    page.text(46, 796, title, 28, INK, True)
    page.text(815, 797, "Solved junction footprint", 16, INK, True)
    page.text(1124, 797, "North", 14, INK, True)
    arrow(page, 1196, 802, 0, 1, 28, INK)
    page.line([(46, 775), (1214, 775)], GRID)
    used = plan(page, answer, ring)

    x, y, z = answer.center
    columns = list(answer.columns.values())
    details = [
        ("Center", f"x {x}   y {y}   z {z}"),
        ("Island radius", f"{ring.radius} blocks"),
        ("Circulating width", f"{ring.width} blocks"),
        ("Sidewalk width", f"{ring.walk} blocks"),
        ("Core radius", f"{answer.radius} blocks"),
        ("Ring lane columns", str(sum(c.strip == "ring_drive" for c in columns))),
        ("Junction columns", str(len(columns))),
        ("Fitting cells", str(len(answer.fittings))),
    ]
    for i, (label, value) in enumerate(details):
        row = 724 - i * 33
        page.text(815, row, label, 14)
        page.text(1056, row, value, 14, INK, True)
    page.line([(815, 460), (1214, 460)], GRID)
    page.text(815, 424, "Materials and fittings", 16, INK, True)
    labels = [entry for key, entry in COLORS.items() if key in used]
    for i, (color, label) in enumerate(labels):
        px, py = 824 + 192 * (i % 2), 385 - 40 * (i // 2)
        square(page, px, py, 19, INK)
        square(page, px, py, 17, color)
        page.text(px + 21, py - 5, label, 13)
    page.line([(815, 170), (1214, 170)], GRID)
    traffic(page, 834, 128, 1, 0, 32)
    side = "Left" if answer.drive_on else "Right"
    page.text(869, 123, f"{side}-hand traffic", 14, INK, True)
    page.text(815, 88, "One grid cell represents one block.", 13)
    page.text(815, 55, "Each lane in the ring sits at the deck height.", 13)
    target.mkdir(parents=True, exist_ok=True)
    page.save(target / f"{name}.pdf")
