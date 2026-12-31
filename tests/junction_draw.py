"""Draw vector plans of the verified AERJ 3 revision 4 decks and the actual facing block states."""

from interchanges.draw import INK, Page, rgb


PAPER = "f8f7f3"
ROAD = "455664"
CURB = "95a8ae"
WALK = "ccd9d9"
OPEN = "9ccac2"
WHITE = "ffffff"
TRAFFIC = "64e4df"
AMBER = "f5ae38"
RED = "ef6044"
GRID = "d1dcd9"
FACING = {"east": (1, 0), "south": (0, -1), "west": (-1, 0), "north": (0, 1)}


def square(page, x, y, length, color):
    """Center one block on a grid point."""
    half = length / 2
    page.commands.append(f"{rgb(color)} rg {x-half:.2f} {y-half:.2f} "
                         f"{length:.2f} {length:.2f} re f")


def arrow(page, x, y, dx, dy, length, color, weight=.095):
    """A travel arrow, or a shorter pointer showing the face of a signal."""
    tip = x + dx * length / 2, y + dy * length / 2
    tail = x - dx * length / 2, y - dy * length / 2
    neck = tip[0] - dx * length * .37, tip[1] - dy * length * .37
    head = [(neck[0] + side * dy * length * .23, neck[1] - side * dx * length * .23)
            for side in (-1, 1)]
    page.line([tail, tip], color, length * weight)
    page.line([head[0], tip, head[1]], color, length * weight)


def signal(page, x, y, facing, scale):
    """Locate the post on its red cell and point toward the incoming driver."""
    dx, dy = FACING[facing]
    square(page, x, y, scale, INK)
    square(page, x, y, scale * .8, RED)
    arrow(page, x + dx * scale * .72, y + dy * scale * .72, dx, dy, scale * 1.58, INK, .23)
    arrow(page, x + dx * scale * .72, y + dy * scale * .72, dx, dy, scale * 1.58, WHITE, .09)


def traffic(page, x, y, dx, dy, length):
    arrow(page, x, y, dx, dy, length, INK, .19)
    arrow(page, x, y, dx, dy, length, TRAFFIC)


def panel(page, x0, y0, answer, arrows, scale):
    cx, base, cz = answer.center

    def point(x, z):
        return x0 + (x - cx) * scale, y0 - (z - cz) * scale

    for (x, _, z), column in answer.columns.items():
        role = answer.roles[x, column.top, z]
        color = {"asphalt": ROAD, "line": WHITE, "curb": CURB,
                 "sidewalk": OPEN if column.top == base else WALK}[role]
        square(page, *point(x, z), scale + .05, ROAD if color == WHITE else color)
        if color == WHITE:
            square(page, *point(x, z), scale - .55, color)
        if color != WHITE:
            # Small corner ticks keep the block grid legible without obscuring the paint.
            px, py = point(x, z)
            square(page, px - scale / 2, py - scale / 2, .68, "889aa0" if color == ROAD else GRID)

    for x, z, dx, dz in arrows:
        px, py = point(x, z)
        traffic(page, px, py, dx, -dz, 2.1 * scale)
    for (x, y, z), fitting in answer.fittings.items():
        block, properties = answer.cells[x, y, z][2]
        if block == "minecraft:observer":
            signal(page, *point(x, z), properties["facing"], scale)
        elif fitting.offset[2]:
            square(page, *point(x, z), scale * .88, AMBER)


def legend(page, signals):
    page.line([(42, 72), (1218, 72)], GRID)
    places = [(ROAD, "Lane"), (WHITE, "Paint"), (CURB, "Curb"),
              (WALK, "Raised walk"), (OPEN, "Level walk")]
    for i, (color, label) in enumerate(places):
        x = 51 + 128 * i
        square(page, x, 37, 13, INK)
        square(page, x, 37, 12, color)
        page.text(x + 14, 33, label, 12)
    traffic(page, 704, 38, 1, 0, 25)
    page.text(727, 33, "Arriving traffic", 12)
    if signals:
        signal(page, 866, 37, "east", 13)
        page.text(892, 33, "Signal facing", 12)
        square(page, 1040, 37, 13, AMBER)
        page.text(1054, 33, "Overhanging cap", 12)
    else:
        page.text(1000, 33, "One grid cell = one block", 12)


def draw(target, kind, views, shapes, sides):
    """Pair the two traffic rules at a common scale for each geometry."""
    if set(views) != {(shape, side) for shape in shapes for side in sides}:
        raise AssertionError(f"Incomplete comparison for {kind}")
    page = Page()
    page.commands.append(f"{rgb(PAPER)} rg 0 0 1260 850 re f")
    page.text(42, 799, kind, 29, INK, True)
    page.text(400, 803, "Junction footprint   /   Deck y = 65   /   Center x = 48, z = 48", 14)
    page.text(1034, 803, "North", 14, INK, True)
    arrow(page, 1100, 809, 0, 1, 28, INK)
    page.text(1130, 803, "East +x", 14)
    page.line([(42, 778), (1218, 778)], GRID)
    page.line([(42, 427), (1218, 427)], GRID)
    for i, shape in enumerate(shapes):
        left = 42 + 400 * i
        if i:
            page.line([(left - 12, 91), (left - 12, 759)], GRID)
        answers = [views[shape, side][0] for side in sides]
        extent = max(max(abs(x - a.center[0]), abs(z - a.center[2]))
                     for a in answers for x, _, z in a.columns)
        scale = 295 / (2 * extent + 1)
        for j, side in enumerate(sides):
            y = 746 - j * 350
            page.text(left, y, shape, 16, INK, True)
            page.text(left + 248, y, side.capitalize() + "-hand traffic", 13)
            panel(page, left + 186, y - 162, *views[shape, side], scale)
    legend(page, any(answer.fittings for answer, _ in views.values()))
    target.mkdir(parents=True, exist_ok=True)
    page.save(target / (kind + ".pdf"))
