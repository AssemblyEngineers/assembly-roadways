"""Draw the tested station walks. Run from the repository root after InterchangeGeometryTest."""

from dataclasses import dataclass
from pathlib import Path
import sys
import xml.etree.ElementTree as xml

REPORT = Path("authoring/build/test-results/test/TEST-roadways.authoring.InterchangeGeometryTest.xml")
TARGET = Path("build/interchanges")
PALETTE = ("00657b", "9b382a", "285955", "864b88", "b36510", "1d56b3", "89403f", "486b19")
INK = "172d3c"
GRID = "d4dde1"


@dataclass
class Line:
    name: str
    width: int
    corners: list
    stations: list
    color: str
    main: bool


def read(report):
    """The test writes a walk only after independently checking its fitted deck."""
    figures = {}
    output = xml.parse(report).findtext("system-out", "")
    line = None
    for row in output.splitlines():
        if row.startswith("WALK "):
            _, label, kind, name, width, *corners = row.split()
            lines = figures.setdefault(label, [])
            main = kind == "main"
            color = "657988" if main else PALETTE[len(lines) - 2]
            line = Line(name, int(width), list(map(int, corners)), [], color, main)
            lines.append(line)
        elif row == "END":
            line = None
        elif line is not None and row:
            line.stations.append(tuple(map(int, row.split())))
    if len(figures) != 6:
        raise ValueError("Run the six interchange examples before drawing their walks.")
    return figures


class Page:
    """A single vector page with the built-in Helvetica fonts."""

    def __init__(self):
        self.commands = ["1 1 1 rg 0 0 1260 850 re f", "1 J 1 j"]

    def text(self, x, y, text, size=11, color=INK, bold=False):
        face = "B" if bold else "R"
        self.commands.append(f"BT /{face} {size} Tf {rgb(color)} rg {x:.2f} {y:.2f} Td ({text}) Tj ET")

    def line(self, points, color, width=1):
        commands = [f"{rgb(color)} RG {width:.2f} w"]
        for index, (x, y) in enumerate(points):
            commands.append(f"{x:.2f} {y:.2f} {'l' if index else 'm'}")
        commands.append("S")
        self.commands.extend(commands)

    def save(self, path):
        body = "\n".join(self.commands).encode("ascii")
        objects = [
            b"<< /Type /Catalog /Pages 2 0 R >>",
            b"<< /Type /Pages /Count 1 /Kids [3 0 R] >>",
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 1260 850] /Contents 4 0 R "
            b"/Resources << /Font << /R 5 0 R /B 6 0 R >> >> >>",
            b"<< /Length %d >>\nstream\n" % len(body) + body + b"\nendstream",
            b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
            b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold >>",
        ]
        data = bytearray(b"%PDF-1.4\n")
        offsets = ["0000000000 65535 f "]
        for index, obj in enumerate(objects, 1):
            offsets.append(f"{len(data):010} 00000 n ")
            data.extend(f"{index} 0 obj\n".encode() + obj + b"\nendobj\n")
        start = len(data)
        data.extend(f"xref\n0 {len(offsets)}\n".encode())
        data.extend("\n".join(offsets).encode())
        data.extend(f"\ntrailer\n<< /Size {len(offsets)} /Root 1 0 R >>\nstartxref\n{start}\n%%EOF\n".encode())
        path.write_bytes(data)


def rgb(color):
    return " ".join(f"{int(color[i:i+2], 16) / 255:.4f}" for i in (0, 2, 4))


def arrow(page, a, b, color):
    x, y = b
    dx, dy = x - a[0], y - a[1]
    length = (dx * dx + dy * dy) ** 0.5
    dx, dy = dx / length, dy / length
    head = [(x - 9 * dx - 4 * dy, y - 9 * dy + 4 * dx), b,
            (x - 9 * dx + 4 * dy, y - 9 * dy - 4 * dx)]
    if color != INK:
        page.line(head, "ffffff", 3.6)
    page.line(head, color, 1.8)


def plan(page, lines):
    extent = max(max(abs(x), abs(z)) for line in lines[2:] for x, z, _ in line.stations)
    extent = max(100, (extent // 50 + 1) * 50)
    scale = 330 / extent

    def point(x, z, _):
        return 376 + scale * x, 416 - scale * z

    for coordinate in range(-extent, extent + 1, 50):
        page.line([point(coordinate, -extent, 0), point(coordinate, extent, 0)], GRID, 0.45)
        page.line([point(-extent, coordinate, 0), point(extent, coordinate, 0)], GRID, 0.45)
        if coordinate % 100 == 0:
            page.text(369 + scale * coordinate, 74, str(coordinate), 8)
            page.text(19, 413 - scale * coordinate, str(coordinate), 8)
    markers = []
    for line in lines[:2][::-1] + lines[2:]:
        path = [point(*p) for p in line.stations if max(abs(p[0]), abs(p[1])) <= extent]
        page.line(path, line.color, max(2, scale * line.width))
        if not line.main:
            for index in (len(path) // 3, 2 * len(path) // 3):
                markers.append((path[index - 12], path[index], line.color))
            for end in (path[0], path[-1]):
                page.line([end, end], "ffffff", 10)
                page.line([end, end], line.color, 7.5)
            page.line([path[0], path[0]], "ffffff", 3.5)
    for a, b, color in markers:
        arrow(page, a, b, color)
    page.text(49, 61, "North", 10, INK, True)
    page.text(239, 51, "x east, z south. Grid spacing 50 blocks.", 10)
    arrow(page, (64, 44), (64, 56), INK)
    page.line([(618, 59), (618 + 50 * scale, 59)], INK, 2)
    page.text(618, 42, "50 blocks", 10)


def profiles(page, lines):
    ramps = lines[2:]
    last = max(len(line.stations) - 1 for line in ramps)
    bottom = min(y for line in lines for _, _, y in line.stations)
    top = max(y for line in lines for _, _, y in line.stations)
    height = 654 / len(ramps)
    page.text(770, 759, "Deck height by walked station", 15, INK, True)
    page.text(770, 738, "Same scales on every row. Dots mark corner stations.", 11)
    for row, line in enumerate(ramps):
        y = 717 - height * row
        page.text(770, y, line.name.replace("_", " "), 12, line.color, True)
        page.text(1132, y, f"{len(line.stations) - 1} stations", 10)
        start = y - height + 22
        scale = (height - 40) / (top - bottom)
        heights = sorted({top, *(main.stations[0][2] for main in lines[:2])})
        for value in heights:
            h = start + scale * (value - bottom)
            page.line([(805, h), (1210, h)], GRID, 0.8)
            page.text(771, h - 3, str(value), 9)
        path = [(805 + 405 * i / last, start + scale * station[2] - scale * bottom)
                for i, station in enumerate(line.stations)]
        page.line(path, line.color, 1.7)
        for index in line.corners:
            page.line([path[index], path[index]], line.color, 5)
    page.text(770, 42, "First road at 72. Second road at 64. Required clearance 4 blocks.", 10)
    if top > 72:
        page.text(1104, 42, f"Flyover peak {top}", 10, INK, True)
    page.text(805, 64, "0", 9)
    page.text(1198, 64, str(last), 9)


def draw(target, label, lines):
    name, angle = label.split("-")
    page = Page()
    page.text(47, 797, f"{name.title()} at {angle} degrees", 25, INK, True)
    page.text(47, 769, "Right-hand traffic. Open circles mark departures. Arrows give travel direction.", 12)
    page.text(770, 798, "Ramp width 7   /   Minimum radius 16   /   Maximum grade 2 in 25", 12)
    plan(page, lines)
    profiles(page, lines)
    page.save(target / f"{label}.pdf")


if __name__ == "__main__":
    report = Path(sys.argv[1]) if len(sys.argv) > 1 else REPORT
    TARGET.mkdir(parents=True, exist_ok=True)
    for label, lines in read(report).items():
        draw(TARGET, label, lines)
