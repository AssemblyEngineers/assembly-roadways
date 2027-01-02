"""Use the installed Engine worker, real solves and receipts in private offline road sites."""

from collections import defaultdict
from io import BytesIO
from hashlib import sha256
from itertools import permutations, product
import json
import math
from pathlib import Path
import shutil
import struct
import sys
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from ae import (ROAD_MEMBERS, ROAD_STORE, ReviewRefused, accept, checked_review, local, run, solve_stale,
                solved_payload, validate_offer)
from bridge_underside import check_underside
from capture import planned_cells, repack, save, save_capture
from fixture import add, build_snapshot, copy_headers, reset_uses, write_format
from fixture_java import separate_processes
from gate_cases import CASES
from gate_detail import REVISION, Reader
from gate_diff import Capture, compare, source_capture
from gate_engine import accept_offer, accept_review
from gate_meetings import connected
from gate_roads import LANES, SLAB, check_clearance, check_support
from proof import terrain
from runtime import PIN, ROOT, sha


SIDEWALK = ("minecraft:smooth_stone_slab", {"type": "bottom", "waterlogged": "false"})
SIDEWALK_STATE = {"block": SIDEWALK[0], "properties": SIDEWALK[1]}
LEGACY = ROOT / "docs/fixtures/v4/road"
LEGACY_ENGINE = "f8a2aaee2e65e1613f35838e6cf8bea31e39b045"
LEGACY_PACK = "6e8ff446edd5e4865a86b431d252c118888e618480ece42beeefbd1a28fc579d"
EARTHWORKS_DIGESTS = {
    "0.1.4": "sha256:fb5c3cb89bb63fd2548f80d8d9d837c8d60e269e140729f3aa0d9e3d266b4566",
    "0.1.8": "sha256:955393fe7806720fd8b504efb05ab7cf9fec5f70561c69565d2fbf1a3fae0a70",
    "0.1.9": "sha256:3cdcebe6d1c9761f20464b21b3c9a8631e1f73e4b1531b8f0e6535a94c5b6f3e",
}
LEGACY_FILES = (
    "data/solved/lake_walk.detail", "data/solved/lake_walk.formation", "data/solved/lake_walk.solved",
    "data/stores/roadways/ground.aer", "data/stores/roadways/ground.aeground",
    "index/manifest.json", "index/minecraft/overworld/r.0.0/c.0.0.own",
    "receipts/r-000000000001/request.json", "receipts/r-000000000001/receipt.json",
)


def columns(payload):
    """Read the saved decisions independently of the solver and of the plan's owner labels."""
    return read_columns(BytesIO(payload))


def read_columns(stream, allow_removed=False, revision=REVISION, with_strips=False):

    def word():
        return struct.unpack(">i", stream.read(4))[0]

    def token():
        return stream.read(stream.read(1)[0]).decode("ascii")

    version = 3 if revision >= 11 else 2
    header = stream.read(5)
    if (header != b"AERD" + bytes([version])
            and not (header == b"AERD\x04" and revision >= 13)
            and not (header == b"AERD\x05" and revision >= 14)
            and not (header == b"AERD\x06" and revision >= 15)) or word() != revision or token() != "road":
        raise AssertionError("Expected a meeting detail")
    name = token()
    removed = stream.read(1)
    if removed != b"\x00" and not (allow_removed and removed == b"\x01"):
        raise AssertionError("Expected a standing road")
    stream.read(4 * 32 + 24)
    if stream.read(1) == b"\x01":
        stream.read(32)
    stream.read(2 * 32)
    if header == b"AERD\x05":
        stream.read(1)
    if header == b"AERD\x06":
        stream.read(2)
        stream.read(32 * word())
    for _ in range(word()):
        stream.read(17)
        if stream.read(1) == b"\x01":
            token()
    stream.read(4 * word())
    for _ in range(word()):
        stream.read(8)
        token()
    for _ in range(word()):
        x, z, station, y = struct.unpack(">iiii", stream.read(16))
        use = stream.read(1)[0]
        strip, winner = token(), token()
        if with_strips:
            yield (x, z), (station, y, use, strip)
        else:
            yield (x, z), (name, y, use, winner)


def pins(payload):
    """Read each standing row directly from the published Earthworks formation."""
    if payload[:5] not in (b"AEFM\x03", b"AEFM\x04"):
        raise AssertionError("Expected a formation carrying ground claims")
    count, = struct.unpack_from(">i", payload, 5)
    return [struct.unpack_from(">5i", payload, 9 + 20 * index) for index in range(count)]


def formation_codes(payload):
    """Read the holding code of each AEFM 4 claim, including cleared runs."""
    stream = BytesIO(payload)
    if stream.read(5) != b"AEFM\x04":
        raise AssertionError("Expected a formation with held clears")

    def word():
        return struct.unpack(">i", stream.read(4))[0]

    def token():
        stream.read(stream.read(1)[0])

    stream.read(20 * word())
    if word() != 0:
        raise AssertionError("Unexpected opening")
    for _ in range(word()):
        token()
        for _ in range(2 * word()):
            token()
    codes = {}
    for _ in range(word()):
        x, z, bottom, top, _, code = struct.unpack(">5iB", stream.read(21))
        for y in range(bottom, top + 1):
            codes[x, y, z] = code
    if stream.read():
        raise AssertionError("Trailing formation data")
    return codes


def handover(payload, allow_removed=False, revision=REVISION):
    return read_history(BytesIO(payload), allow_removed, revision)


def read_history(stream, allow_removed, revision=REVISION):
    """Read the proposed cells and claims by elevation, using the wire order x, z, y."""
    list(read_columns(stream, allow_removed, revision))

    def word():
        return struct.unpack(">i", stream.read(4))[0]

    def token():
        return stream.read(stream.read(1)[0]).decode("ascii")

    def state():
        block = token()
        return block, {token(): token() for _ in range(word())}

    def position():
        x, z, y = struct.unpack(">iii", stream.read(12))
        return x, y, z

    cells = {}
    for _ in range(word()):
        at = position()
        action = stream.read(1)[0]
        token()
        cells[at] = action, state(), state()
    claims = {}
    for _ in range(word()):
        at = position()
        claims[at] = stream.read(1)[0], state()
    return cells, claims


def slots(payload):
    """Read the saved strip places and check their bases against the guarded writes."""
    stream = BytesIO(payload)
    cells, _ = read_history(stream, False)
    result = {}
    for _ in range(struct.unpack(">i", stream.read(4))[0]):
        name = stream.read(stream.read(1)[0]).decode("ascii")
        points = {}
        for _ in range(struct.unpack(">i", stream.read(4))[0]):
            station, x, z, y, facing = struct.unpack(">iiiiB", stream.read(17))
            if station in points or cells[x, y - 1, z][0] != 0 or (x, y, z) in cells:
                raise AssertionError(f"Unexpected slot point at {x, y, z}")
            points[station] = (x, y, z), facing
        result[name] = points
    walk_count = struct.unpack(">i", stream.read(4))[0]
    stream.read(walk_count * 4)
    expected = {3: 4, 4: 68, 5: 132 if payload[237] else 68}
    if len(stream.read()) != expected[payload[4]]:
        raise AssertionError("Unexpected slot tail")
    return result


def ground_writes(data, context=None):
    """Read the original columns and guards from the accepted ground store."""
    wire = Reader(data)
    if wire.take(4) != b"AEGS":
        raise AssertionError("Expected a ground store")
    version = wire.choice(6)
    if version < 4:
        raise AssertionError("Expected a ground store with original states")
    wire.take(32)
    low, high = wire.word(), wire.word()
    if wire.word() != 0:
        raise AssertionError("Unexpected grading survey")
    palette = [wire.state() for _ in wire.count(6)]
    writes = {}
    for _ in wire.count(30):
        x, z = wire.word(), wire.word()
        originals = []
        for _ in wire.count(8):
            length = wire.word()
            originals.extend([palette[wire.word()]] * length)
        if len(originals) != high - low + 1:
            raise AssertionError("Incomplete original column")
        if context is not None:
            for a, y, b in context:
                if (a, b) == (x, z):
                    context[a, y, b] = originals[y - low]
        for _ in wire.count({4: 6, 5: 12, 6: 16}[version]):
            y = wire.word()
            if version == 4:
                writes[x, y, z] = (originals[y - low], {"block": wire.token(), "properties": {}},
                                   originals[y - low], None)
                continue
            target, guard = wire.word(), wire.word()
            applied = wire.word() if version == 6 else -1
            writes[x, y, z] = (originals[y - low], palette[target], palette[guard],
                               None if applied == -1 else palette[applied])
    if wire.offset != len(wire.data):
        raise AssertionError("Trailing ground data")
    return writes


def put(snapshot, at, block, **properties):
    """Replace one synthetic block, preserving all the other captured states."""
    x, y, z = at
    chunk = next(c for c in snapshot["chunks"] if c["chunk"] == [x // 16, z // 16])
    runs = chunk["runs"]
    cells = [index for index, count in zip(runs[::2], runs[1::2], strict=True)
             for _ in range(count)]
    state = {"block": "minecraft:" + block, "properties": properties}
    if state not in chunk["palette"]:
        chunk["palette"].append(state)
    cells[(y - snapshot["min_y"]) * 256 + (z % 16) * 16 + (x % 16)] = chunk["palette"].index(state)
    repack(chunk, cells)


def read(snapshot, at):
    x, y, z = at
    chunk = next(c for c in snapshot["chunks"] if c["chunk"] == [x // 16, z // 16])
    offset = (y - snapshot["min_y"]) * 256 + (z % 16) * 16 + (x % 16)
    runs = chunk["runs"]
    for index, count in zip(runs[::2], runs[1::2], strict=True):
        if offset < count:
            return chunk["palette"][index]
        offset -= count
    raise AssertionError(at)


class Roads(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory(prefix="roadways-road-")
        self.addCleanup(folder.cleanup)
        self.site = Path(folder.name).resolve()
        shutil.copytree(self.fixture, self.site, dirs_exist_ok=True)
        reset_uses(self.site)
        for name in ("first.ae", "second.ae"):
            (self.site / "roads" / name).unlink()
        (self.site / "roads/assembly.ae").write_text(
            'assembly roads { dimension = "minecraft:overworld" bounds = { min = [0, -64, 0] max = [95, 120, 95] } }\n')
        self.registry, self.snapshot = save_capture(self.site, terrain.registry(), terrain.capture("level"))
        self.ae = self.runtime / "ae"

    @property
    def inputs(self):
        return ("--registry", self.registry, "--snapshot", self.snapshot)

    def capture(self):
        return json.loads((self.site / ".ae-world/snapshots" / (self.snapshot + ".json")).read_bytes())

    def save(self, capture):
        self.snapshot = save(self.site / ".ae-world/snapshots", capture)

    def road(self, line, width=7, kind="std_lane", radius=None, name="lane", extra=""):
        bends = f"radius = {radius}" if radius else ""
        (self.site / "roads" / (name + ".ae")).write_text(
            f"road {name} {{ line = {line} {bends} width = {width} type = {kind} {extra} }}\n")

    def wider_lane(self, line, stretch, name="lane"):
        (self.site / "roads" / "wider.ae").write_text("""
road_type wider {
  taper = 6
  strips = [
    { name = left use = edge width = 1 paint = edge },
    { name = through use = drive paint = asphalt },
    { name = exit use = drive auxiliary = yes paint = asphalt },
    { name = right use = edge width = 1 paint = edge }
  ]
}
""")
        self.road(line, 7, "wider", name=name, extra="widen_by = 3 widen = [" + stretch + "]")

    def wider_capture(self):
        data = self.capture()
        return Capture.read(self.snapshot, data, data["box"])

    def check_wider_surface(self, cells, rails=(), covered=()):
        """Measure the built tops, including the low side of a grade step."""
        built = self.wider_capture()
        drive = {}
        for (x, z), (_, y, _, strip) in cells.items():
            at = (x, y, z)
            paint = built.at(at)["block"]
            if strip in ("left", "right"):
                self.assertIn(paint, ("minecraft:light_gray_concrete", "minecraft:white_concrete"), at)
                continue
            self.assertIn(strip, ("through", "exit"), at)
            self.assertIn(paint, LANES, at)
            if at not in covered:
                check_support(built, x, y, z)
            step = built.at((x, y + 1, z))
            slab = step["block"] == SLAB
            if slab:
                self.assertEqual(step["properties"]["type"], "bottom", at)
            check_clearance(built, x, y + slab, z)
            drive[x, z] = 2 * y + slab

        connected(drive, 1)
        for (x, z), height in drive.items():
            for neighbor in ((x + 1, z), (x, z + 1)):
                if neighbor in drive:
                    self.assertLessEqual(abs(height - drive[neighbor]), 2, (x, z, neighbor))
        for at in rails:
            self.assertEqual(built.at(at)["block"], "minecraft:stone_brick_wall", at)
        return drive

    def check_wider_rows(self, drive, first, last, start, end, center):
        """Count uninterrupted travel from the fixed edge to the moving edge."""
        taper = min(6, (end - start) // 2)
        for x in range(first, last + 1):
            distance = max(0, min(x - start, end - x, taper))
            added = (3 * distance + taper // 2) // taper
            self.assertEqual({z for a, z in drive if a == x},
                             set(range(center - 2, center + 3 + added)), x)

    def test_wider_lane_short_grade_opens_and_closes_at_the_ends(self):
        ground = self.capture()
        ground["chunks"] = [terrain.chunk(*chunk["chunk"], lambda x, z: (64 + int(x >= 11), None))
                            for chunk in ground["chunks"]]
        self.save(ground)
        line = [[8, 65, 40], [14, 66, 40]]
        self.wider_lane(line, "{ side = right from = 0 to = 6 }")
        self.solve()
        cells = dict(read_columns(BytesIO(self.payloads("lane")[0]), with_strips=True))
        self.build(self.plan())
        drive = self.check_wider_surface(cells)
        self.check_wider_rows(drive, 8, 14, 8, 14, 40)
        self.assertEqual(set(drive.values()), {130, 131, 132})

    def test_wider_leg_keeps_the_original_slot_gap_at_a_sharp_bend(self):
        line = [[8, 65, 20], [88, 65, 20], [88, 65, 60]]
        stretch = "{ side = right from = 20 to = 60 }"
        self.wider_lane(line, stretch)
        kind = self.site / "roads" / "wider.ae"
        kind.write_text(kind.read_text().replace("right use = edge width = 1",
                                                "right use = edge width = 2"))
        self.road(line, 7, "wider")
        self.solve()
        before = slots(solved_payload(self.site, "lane", "detail"))
        self.assertNotIn(78, before["right"])
        self.road(line, 7, "wider", extra="widen_by = 3 widen = [" + stretch + "]")
        self.solve()
        after = slots(solved_payload(self.site, "lane", "detail"))
        self.assertEqual(before["left"], after["left"])
        self.assertEqual({i: point for i, point in before["right"].items() if i >= 60},
                         {i: point for i, point in after["right"].items() if i >= 60})
        self.assertEqual(after["right"][40][0], (48, 66, 26))

    def test_wider_leg_preserves_a_tight_bend_and_moves_the_edge(self):
        line = [[12, 65, 12], [12, 65, 42], [92, 65, 42], [92, 65, 80]]
        self.wider_lane(line, "{ side = right from = 50 to = 88 }")
        self.road(line, 7, "wider", radius=[4, 4])
        self.solve()
        before = dict(read_columns(BytesIO(solved_payload(self.site, "lane", "detail")),
                                   with_strips=True))
        self.road(line, 7, "wider", radius=[4, 4],
                  extra="widen_by = 3 widen = [{ side = right from = 50 to = 88 }]")
        self.solve()
        detail = solved_payload(self.site, "lane", "detail")
        cells = dict(read_columns(BytesIO(detail), with_strips=True))
        for at, column in before.items():
            if column[0] < 50 or column[0] > 88 or column[-1] == "through":
                self.assertEqual(cells[at], column)
        self.assertEqual(cells[50, 48][-1], "right")
        self.assertEqual(cells[50, 46][-1], "exit")
        self.assertEqual(slots(detail)["right"][cells[50, 48][0]][0], (50, 66, 48))
        self.build(self.plan())
        self.check_wider_rows(self.check_wider_surface(cells), 24, 80, 32, 70, 42)

        self.solve()
        self.settled(["lane"])

    def test_wider_lane_moves_paint_with_both_ends(self):
        line = [[8, 65, 40], [88, 65, 40]]
        self.wider_lane(line, "{ side = right from = 16 to = 64 }")
        kind = self.site / "roads" / "wider.ae"
        kind.write_text(kind.read_text().replace("]\n}", """]

  lines = [
    { on_strip = through at = 1/2 paint = line on = 3 off = 3 },
    { on_strip = exit at = 1/2 paint = line on = 3 off = 3 },
    { on_strip = right at = 1 paint = line }
  ]
}"""))
        for start, end in ((16, 64), (32, 72)):
            self.road(line, 7, "wider",
                      extra=f"widen_by = 3 widen = [{{ side = right from = {start} to = {end} }}]")
            self.solve()
            self.build(self.plan())
            capture = self.capture()
            cells = dict(read_columns(BytesIO(self.payloads("lane")[0]), with_strips=True))
            self.check_wider_rows(self.check_wider_surface(cells), 8, 88, 8 + start, 8 + end, 40)
            for station in range(81):
                x = station + 8
                extra = max(0, min(3, (min(station - start, end - station) + 1) // 2))
                expected = {43 + extra}
                if station % 6 < 3:
                    expected.add(40)
                    if extra:
                        expected.add(43 + extra // 2)
                actual = {z for z in range(37, 47)
                          if read(capture, (x, 65, z))["block"] == "minecraft:white_concrete"}
                self.assertEqual(expected, actual, station)
        self.solve()
        self.settled(["lane"])

    def test_wider_lane_preserves_through_cells_and_shifts_the_edge_slots(self):
        line = [[8, 65, 40], [88, 65, 40]]
        for reverse in (False, True):
            with self.subTest(reverse=reverse):
                self.setUp()
                stretch = "{ side = left from = 16 to = 64 }" if reverse else "{ side = right from = 16 to = 64 }"
                self.wider_lane(line[::-1] if reverse else line, stretch)
                self.solve()
                detail = solved_payload(self.site, "lane", "detail")
                cells = dict(read_columns(BytesIO(detail), with_strips=True))
                places = slots(detail)
                self.assertEqual(set(places), {"left", "right"})
                self.assertEqual(len(cells), 81 * 7 + 129)
                self.assertEqual(len(pins(solved_payload(self.site, "lane", "formation"))), len(cells))
                for i in range(81):
                    x = i + 8
                    station = 80 - i if reverse else i
                    change = max(0, min(3, (min(i - 16, 64 - i) + 1) // 2))
                    self.assertEqual({z for a, z in cells if a == x}, set(range(37, 44 + change)))
                    for z in range(38, 43):
                        self.assertEqual(cells[x, z], (station, 65, 0, "through"))
                    for z in range(43, 43 + change):
                        self.assertEqual(cells[x, z], (station, 65, 0, "exit"))
                    side = "left" if reverse else "right"
                    self.assertEqual(places[side][station][0], (x, 66, 43 + change))
                plan = {tuple(c["at"]): c for c in planned_cells(self.plan())}
                self.assertEqual({(x, z) for x, y, z in plan if y == 65}, set(cells))
                self.assertFalse(any(y > 65 for x, y, z in plan))
                self.build(self.plan())
                self.check_wider_rows(self.check_wider_surface(cells), 8, 88, 24, 72, 40)

    def test_wider_slant_preserves_the_drive_and_places_slots_on_the_returned_edge(self):
        for line, side in (([[12, 65, 12], [72, 65, 72]], "right"),
                           ([[72, 65, 52], [12, 65, 12]], "left")):
            with self.subTest(line=line):
                self.setUp()
                self.wider_lane(line, "{ side = " + side + " from = 20 to = 76 }")
                self.road(line, 7, "wider")
                self.solve()
                before = dict(read_columns(BytesIO(solved_payload(self.site, "lane", "detail")),
                                           with_strips=True))
                self.wider_lane(line, "{ side = " + side + " from = 20 to = 76 }")
                self.solve()
                detail = solved_payload(self.site, "lane", "detail")
                cells = dict(read_columns(BytesIO(detail), with_strips=True))
                for at, column in before.items():
                    if column[-1] == "through":
                        self.assertEqual(cells[at], column)
                self.assertTrue(set(before) < set(cells))
                self.assertEqual(len(pins(solved_payload(self.site, "lane", "formation"))), len(cells))
                places = slots(detail)[side]
                self.assertTrue(any(26 <= station <= 70 for station in places))
                for station, ((x, y, z), _) in places.items():
                    self.assertEqual(cells[x, z], (station, y - 1, 1, side))
                for (x, z), column in cells.items():
                    if column[-1] == "exit" and 26 <= column[0] <= 70:
                        self.assertTrue(all(at in cells for at in
                                            ((x - 1, z), (x + 1, z), (x, z - 1), (x, z + 1))))
                plan = self.plan()
                self.assertEqual({tuple(c["at"]) for c in planned_cells(plan)},
                                 {(x, 65, z) for x, z in cells})
                self.build(plan)
                drive = self.check_wider_surface(cells)
                if side == "right":
                    # The two rims bound the drive at z - x = -3 through 8.
                    # Each transverse row takes one parity of that range.
                    for total in range(64, 92):
                        actual = {z - x for x, z in drive if x + z == total}
                        self.assertEqual(actual, set(range(-2 - total % 2, 9, 2)), total)

    def test_wider_slant_checks_clearance_and_returns_the_moved_lane(self):
        line = [[12, 65, 12], [72, 65, 52]]
        self.wider_lane(line, "{ side = right from = 10 to = 50 }")
        self.solve()
        detail = solved_payload(self.site, "lane", "detail")
        cells = dict(read_columns(BytesIO(detail), with_strips=True))
        x, z = next(at for at, c in cells.items() if c[-1] == "exit" and 20 <= c[0] <= 30)
        ground = self.capture()
        blocked = self.capture()
        put(blocked, (x, 67, z), "stone")
        self.save(blocked)
        self.assertIn("minecraft:stone blocks the lane within clear_over_road", self.solve(stop=True))
        self.save(ground)
        self.solve()
        self.build(self.plan())
        self.wider_lane(line, "{ side = right from = 50 to = 90 }")
        self.solve()
        self.build(self.plan())
        self.assertEqual(read(self.capture(), (x, 65, z)), read(ground, (x, 65, z)))
        self.solve()
        self.settled(["lane"])

    def test_wider_slant_preserves_rails_on_an_ordinary_terminal_carrier(self):
        line = [[12, 65, 12], [72, 65, 72]]
        stretch = "{ side = right from = 32 to = 76 }"
        self.wider_lane(line, stretch)
        self.road(line, 7, "wider")
        (self.site / "roads" / "span.ae").write_text(
            "bridge span { carries = lane type = std_piers from = 0 to = 12 }\n")
        self.solve()
        rails = self.rails_on(("lane",))
        self.assertTrue(rails)
        self.assertNotIn((13, 66, 11), rails)
        self.wider_lane(line, stretch)
        self.solve()
        self.assertEqual(self.rails_on(("lane",)), rails)
        self.stale(["span"])
        plan = self.plan()
        cover = {(x, 65, z): cell["to"]["block"] for cell in planned_cells(plan)
                 for x, y, z in [cell["at"]] if y == 64 and local(cell["owner"]["element"]) == "span"}
        self.build(plan)
        cells = dict(read_columns(BytesIO(self.payloads("lane")[0]), with_strips=True))
        self.check_wider_surface(cells, rails, cover)
        check_underside(self.wider_capture(), cover, cover=set(cover.values()),
                        surface=LANES | {"minecraft:light_gray_concrete"})

    def test_wider_lane_stops_on_a_carrier_or_outside_the_site(self):
        stretch = "{ side = right from = 16 to = 64 }"
        self.wider_lane([[8, 80, 40], [88, 80, 40]], stretch)
        self.assertIn("End the wider part before the carrier", self.solve(stop=True))
        self.wider_lane([[8, 65, 90], [88, 65, 90]], stretch)
        self.assertIn("leaves the assembly", self.solve(stop=True))

    def test_wider_lane_rejects_a_written_carrier_on_standing_ground(self):
        self.wider_lane([[8, 65, 40], [88, 65, 40]], "{ side = right from = 16 to = 64 }")
        for kind, carrier in (("bridge", "std_piers"), ("tunnel", "std_bored")):
            with self.subTest(kind=kind):
                (self.site / "roads" / "span.ae").write_text(
                    f"{kind} span {{ carries = lane type = {carrier} from = 10 to = 23 }}\n")
                self.assertIn("End the wider part before the carrier", self.solve(stop=True))

    def test_wider_lane_checks_clearance_on_the_last_drive_column(self):
        self.wider_lane([[8, 65, 40], [88, 65, 40]], "{ side = right from = 16 to = 64 }")
        snapshot = self.capture()
        put(snapshot, (40, 67, 45), "stone")
        self.save(snapshot)
        self.assertIn("minecraft:stone blocks the lane within clear_over_road", self.solve(stop=True))

    def test_wider_lane_returns_the_old_edge_after_moving_both_ends(self):
        line = [[8, 65, 40], [88, 65, 40]]
        original = self.wider_capture()
        self.wider_lane(line, "{ side = right from = 16 to = 64 }")
        self.solve()
        self.build(self.plan())
        self.wider_lane(line, "{ side = right from = 32 to = 72 }")
        self.solve()
        self.build(self.plan())
        self.assertEqual(read(self.capture(), (32, 65, 46))["block"], "minecraft:air")
        self.assertEqual(read(self.capture(), (32, 65, 43))["block"], "minecraft:light_gray_concrete")
        self.assertEqual(read(self.capture(), (76, 65, 45))["block"], "minecraft:light_gray_concrete")
        self.solve()
        self.settled(["lane"])
        self.road(line, 7, "wider", extra="remove = yes")
        self.solve()
        self.build(self.plan())
        self.assertEqual(self.wider_capture().chunks, original.chunks)

    def test_wider_lane_rejects_a_raise_even_when_the_kit_rounds_it_to_zero(self):
        for first in ("lane", "peer"):
            with self.subTest(first=first):
                self.setUp()
                self.wider_lane([[8, 65, 40], [88, 65, 40]], "{ side = right from = 16 to = 64 }")
                path = self.site / "roads" / "wider.ae"
                path.write_text(path.read_text().replace("name = through use = drive",
                                                         "name = through use = drive up = 1/4"))
                self.road([[34, 65, 45], [50, 65, 45]], 1, "std_path", name="peer")
                for name in (first, "peer" if first == "lane" else "lane"):
                    if name == "lane":
                        self.assertIn("Check strip through", self.solve(name, stop=True))
                    else:
                        self.solve(name)
                self.assertEqual(len(dict(columns(solved_payload(self.site, "peer", "detail")))), 17)

    def test_wider_lane_rejects_unequal_continuations_in_either_order(self):
        for width in (5, 9):
            for first in ("lane", "peer"):
                with self.subTest(width=width, first=first):
                    self.setUp()
                    self.wider_lane([[8, 65, 40], [48, 65, 40]], "{ side = right from = 8 to = 32 }")
                    self.road([[48, 65, 40], [88, 65, 40]], width, name="peer")
                    for name in (first, "peer" if first == "lane" else "lane"):
                        self.assertIn("needs a matching width", self.solve(name, stop=True))

    def test_wider_lane_rejects_parallel_merges_in_either_order(self):
        for continuing, taper in ((False, False), (False, True), (True, False)):
            for first in ("lane", "peer"):
                with self.subTest(continuing=continuing, taper=taper, first=first):
                    self.setUp()
                    if continuing:
                        self.wider_lane([[8, 65, 40], [88, 65, 40]], "{ side = right from = 16 to = 64 }")
                        path = self.site / "roads" / "wider.ae"
                        path.write_text(path.read_text().replace("taper = 6", "rank = 4 taper = 6"))
                        self.road([[24, 65, 43], [72, 65, 43]], 5, name="peer")
                    else:
                        self.wider_lane([[24, 65, 45], [72, 65, 45]], "{ side = right from = 0 to = 48 }")
                        self.road([[8, 65, 40], [88, 65, 40]], 13, "std_freeway", name="peer")
                        if taper:
                            self.road([[88, 65, 40], [95, 65, 40]], 11, "std_freeway", name="end")
                    for name in (first, "peer" if first == "lane" else "lane"):
                        self.assertIn("parallel merge", self.solve(name, stop=True))

    def test_wider_lane_checks_a_peer_on_the_added_cells_in_either_order(self):
        for first in ("lane", "peer"):
            with self.subTest(first=first):
                self.setUp()
                self.wider_lane([[8, 65, 40], [88, 65, 40]], "{ side = right from = 16 to = 64 }")
                self.road([[34, 65, 45], [50, 65, 45]], 1, "std_path", name="peer")
                self.solve(first)
                self.solve("peer" if first == "lane" else "lane")
                cells = {tuple(c["at"]): c for c in planned_cells(self.plan(["peer"]))}
                for x in range(34, 51):
                    self.assertEqual(local(cells[x, 65, 45]["owner"]["element"]), "lane")

    def full_height_walk(self, kind="std_street"):
        """Keep the original two-cell walk where the test needs a full rise."""
        library = (ROOT / "library/roads.ae").read_text()
        body = library.split(f"road_type {kind} {{", 1)[1].split("road_type ", 1)[0]
        (self.site / "roads/full.ae").write_text("road_type full {" + body.replace("up = 1/2", "up = 1"))
        return "full"

    def solve(self, name="lane", stop=False, design=None):
        event = run(self.ae, self.site, "solve", name, "--component", "roadways",
                    "--solver", "road", *self.inputs, expect=int(stop))[-1]
        result = event["result"]
        self.assertIsNotNone(result, event)
        if stop:
            self.assertEqual(result["outcome"], "stopped")
            self.assertIsNone(result["edit"])
            self.assertFalse(result["files"])
        else:
            changes = result["edit"]["documentChanges"]
            self.assertEqual([c["kind"] for c in changes],
                             ["solvedFile", "solvedFile", "solvedFile", "solverStore", "solutionBindings", "solveGuard"])
            accept(self.site, result, name, ROAD_MEMBERS, design=design, store=ROAD_STORE, guard=(self.ae, self.inputs))
        return result["report"]["summary"]

    def stale(self, expected, pending=()):
        offers = solve_stale(self.ae, self.site, self.inputs, pending)
        self.assertEqual(list(offers), expected)
        accept_review(self.site, offers)
        return {name: offer["report"]["summary"] for name, offer in offers.items()}

    def blocked_clearance(self, name, *positions, pending=False, file=None, advice=None):
        event = run(self.ae, self.site, "plan", *self.inputs, expect=int(pending))[-1]
        if pending:
            self.assertEqual(event["reason"], "needs_solve")
        else:
            manifest = self.site / event["path"] / "manifest.json"
            self.assertTrue(json.loads(manifest.read_bytes())["blocking"])
        findings = [f for f in event["findings"] if f["code"] == "AE4361"]
        self.assertEqual([f["cells"] for f in findings], [[list(at)] for at in positions], event)
        for finding, at in zip(findings, positions, strict=True):
            self.assertEqual(finding["path"], "roads/" + (file or name + ".ae"))
            self.assertIn(f" {name} is blocked", finding["message"])
            self.assertEqual(finding["cause"], "failed")
            self.assertIn(str(at), finding["message"])
            self.assertIn("adjust the line", finding["message"])
            if advice:
                self.assertIn(advice, finding["message"])
                self.assertNotIn("fits", finding["message"])
            else:
                self.assertIn("fits", finding["message"])
        if not pending:
            return self.site / event["path"]

    def plan(self, warnings=(), skipped_fills=()):
        event = run(self.ae, self.site, "plan", *self.inputs)[-1]
        self.assertEqual(event["event"], "finished")
        findings = sorted((local(f["name"]), f["code"]) for f in event["findings"])
        expected = [(name, "AE5007") for name in warnings]
        expected.extend((name, "AE5008") for name in skipped_fills)
        self.assertEqual(findings, sorted(expected), event)
        path = self.site / event["path"]
        self.assertFalse(json.loads((path / "manifest.json").read_bytes())["blocking"])
        return path

    def build(self, path):
        self.snapshot, receipt = build_snapshot(self.runtime, self.site, self.snapshot, path)
        check = run(self.ae, self.site, "check", receipt, "--snapshot", self.snapshot)[-1]
        self.assertEqual(check["verdict"], "landed")

    def settled(self, names, **kwargs):
        path = self.plan(names, **kwargs)
        self.assertFalse([cell for cell in planned_cells(path) if cell["kind"] != "confirm"])

    def archive(self, name, members=ROAD_MEMBERS):
        """Remove one element and its solved files, leaving both shared ground files in place."""
        (self.site / "roads" / (name + ".ae")).unlink()
        for member in members:
            (self.site / "roads" / "data/solved" / f"{name}.{member}").unlink()

    def check_release(self, remaining, releases=(), **kwargs):
        """The surviving elements can solve and confirm their blocks without the old files."""
        self.stale(remaining)
        path = self.plan(remaining, **kwargs)
        self.assertFalse([cell for cell in planned_cells(path) if cell["kind"] != "confirm"])
        manifest = json.loads((path / "manifest.json").read_bytes())
        self.assertEqual(list(map(local, manifest.get("releases", []))), list(releases))

    def check_still_built(self, name, count, stale=False):
        """A missing owner blocks the plan even when its removal was solved but never applied."""
        event = run(self.ae, self.site, "plan", *self.inputs, expect=int(stale))[-1]
        finding, = [f for f in event["findings"] if f["code"] == "AE5009"]
        self.assertEqual((local(finding["name"]), finding["cause"]), (name, "blocks_stand"))
        self.assertIn("set remove = yes, solve, apply the plan, then delete it", finding["message"])
        self.assertEqual(len(finding["cells"]) + finding.get("cells_omitted", 0), count)
        if not stale:
            manifest = json.loads((self.site / event["path"] / "manifest.json").read_bytes())
            self.assertTrue(manifest["blocking"])
            self.assertIn("roads." + name, manifest["releases"])

    def payloads(self, name):
        road = [solved_payload(self.site, name, member) for member in ROAD_MEMBERS]
        ground = self.site / "roads" / "data/stores/roadways"
        return road + [(ground / file).read_bytes() for file in ROAD_STORE[1]]

    def guide_ground(self):
        """A flat patch at the guide coordinates with room for both shipped kits."""
        (self.site / "roads/assembly.ae").write_text(
            'assembly roads { dimension = "minecraft:overworld" bounds = { min = [32, -64, 96] max = [95, 120, 159] } }\n')
        capture = self.capture()
        capture["box"] = {"cx": 1, "cz": 5, "count_x": 6, "count_z": 6}
        capture["chunks"] = [terrain.chunk(x, z, lambda x, z: (66, None))
                             for z in range(5, 11) for x in range(1, 7)]
        self.save(capture)
        registry = terrain.registry()
        registry["blocks"]["minecraft:grass"] = registry["blocks"]["minecraft:air"]
        for block in ("cobblestone", "dark_oak_fence", "dark_oak_planks", "glowstone",
                      "iron_bars", "lantern", "spruce_planks", "spruce_slab", "stone_brick_slab",
                      "stripped_spruce_log"):
            registry["blocks"]["minecraft:" + block] = registry["blocks"]["minecraft:bricks"]
        facing = ["north", "south", "east", "west"]
        half = ["bottom", "top"]
        registry["blocks"]["minecraft:ladder"] = {
            **registry["blocks"]["minecraft:air"],
            "states": {"default": {"facing": "north"}, "properties": {"facing": facing}}}
        for block in ("birch_trapdoor", "spruce_trapdoor"):
            registry["blocks"]["minecraft:" + block] = {
                **registry["blocks"]["minecraft:bricks"],
                "states": {"default": {"half": "bottom"}, "properties": {"half": half}}}
        stairs = {"facing": facing, "half": half}
        for block in ("polished_andesite_stairs", "spruce_stairs", "stone_brick_stairs"):
            registry["blocks"]["minecraft:" + block] = {
                **registry["blocks"]["minecraft:bricks"],
                "states": {"default": {"facing": "north", "half": "bottom"}, "properties": stairs}}
        self.registry = save(self.site / ".ae-world/registry", registry)

    def build_lamps(self, road, name, offset, faces="road", grass=(), gap=None):
        self.guide_ground()
        if gap is not None:
            capture = self.capture()
            put(capture, gap, "air")
            self.save(capture)
        if grass:
            capture = self.capture()
            for at in grass:
                put(capture, at, "grass")
            self.save(capture)
        (self.site / "roads" / (name + ".ae")).write_text(
            f"fixtures {name} {{ carries = {road} side = both offset = {offset} "
            f"part = lamp_single every = 12 faces = {faces} }}\n")

        summaries = self.stale([road, name])
        self.assertIn("places take a part.", summaries[name])
        plan = self.plan()
        lamps = {tuple(cell["at"]): cell["to"] for cell in planned_cells(plan)
                 if cell["owner"] and local(cell["owner"]["element"]) == name}
        self.build(plan)
        return lamps

    def check_lamps(self, road, name, offset, obstruction):
        lamps = self.build_lamps(road, name, offset)
        self.assertEqual("minecraft:dark_oak_fence", lamps[obstruction]["block"])
        before = self.payloads(road)
        self.stale([road, name])
        after = self.payloads(road)
        self.assertEqual(handover(before[0])[1], handover(after[0])[1])
        self.assertEqual(before[1], after[1])
        self.assertEqual(before[2], after[2])
        cells, _ = handover(after[0])
        self.assertTrue(lamps.keys().isdisjoint(cells))
        self.stale([])
        self.settled([road, name])
        capture = self.capture()
        self.assertEqual(lamps, {at: read(capture, at) for at in lamps})

    def release_lamp_over_plant(self):
        """Let a lamp take an old clear while the road returns the soil beneath it."""
        self.guide_ground()
        registry = json.loads((self.site / ".ae-world/registry" / (self.registry + ".json")).read_bytes())
        for plant in ("grass", "azure_bluet"):
            registry["blocks"]["minecraft:" + plant] = registry["blocks"]["minecraft:air"]
        self.registry = save(self.site / ".ae-world/registry", registry)
        original = self.capture()
        at = (64, 67, 140)
        below = (64, 66, 140)
        put(original, at, "grass")
        put(original, (76, 67, 140), "azure_bluet")
        self.save(original)
        road = "lawn_lane"
        lamps = "lane_lamps"
        design = self.site / "roads" / "lamps.ae"
        fixtures = ("fixtures lane_lamps { carries = lawn_lane side = both offset = 6 "
                    "part = lamp_single every = 12 faces = road ")
        keep = "keep = [{ box = { min = [0, 40, 0] max = [191, 140, 191] } }]"
        self.road([[52, 66, 142], [88, 66, 142], [88, 66, 112]], radius=[8], name=road)
        design.write_text(fixtures + "}\n")
        self.stale([road, lamps])
        self.build(self.plan())
        design.write_text(fixtures + keep + "}\n")
        self.stale([road, lamps])
        self.build(self.plan([road]))
        self.stale([lamps])
        self.settled([road, lamps])

        design.write_text(fixtures + "}\n")
        self.road([[52, 66, 146], [88, 66, 146], [88, 66, 112]], radius=[8], name=road)
        self.stale([road, lamps])
        path = self.plan()
        changes = {tuple(cell["at"]): cell for cell in planned_cells(path)}
        self.assertEqual(local(changes[at]["owner"]["element"]), lamps)
        self.assertEqual(local(changes[below]["owner"]["element"]), road)
        self.assertEqual(changes[below]["to"], read(original, below))
        self.build(path)
        self.stale([road, lamps])
        self.settled([road, lamps])
        detail, *_, ground = self.payloads(road)
        cells, claims = handover(detail)
        self.assertNotIn(at, cells)
        self.assertNotIn(at, claims)
        soil = {below: None}
        writes = ground_writes(ground, soil)
        self.assertNotIn(below, writes)
        self.assertEqual(soil[below], read(original, below))
        air = {"block": "minecraft:air", "properties": {}}
        self.assertEqual(writes[at], (read(original, at), read(original, at), air, None))

        design.write_text(fixtures + keep + "}\n")
        self.stale([lamps])
        self.build(self.plan([road]))
        self.assertEqual(read(self.capture(), at), air)
        return original

    def test_lamp_releases_a_pending_plant_return(self):
        original = self.release_lamp_over_plant()
        self.stale(["lawn_lane", "lane_lamps"])
        self.solve("lawn_lane")
        path = self.plan(["lane_lamps"])
        changes = {tuple(cell["at"]): cell for cell in planned_cells(path) if cell["kind"] != "confirm"}
        plants = {(64, 67, 140), (76, 67, 140)}
        self.assertEqual(changes.keys(), plants)
        for at in plants:
            self.assertEqual(local(changes[at]["owner"]["element"]), "lawn_lane")
            self.assertEqual(changes[at]["to"], read(original, at))
        self.build(path)
        capture = self.capture()
        for at in plants:
            self.assertEqual(read(capture, at), read(original, at))
        self.stale(["lawn_lane", "lane_lamps"])
        self.settled(["lawn_lane", "lane_lamps"])
        self.assertTrue(plants.isdisjoint(ground_writes(self.payloads("lawn_lane")[-1])))

        (self.site / "roads" / "lamps.ae").unlink()
        for suffix in ("formation", "solved"):
            (self.site / "roads" / "data/solved" / ("lane_lamps." + suffix)).unlink()
        self.road([], name="lawn_lane", extra="remove = yes")
        self.solve("lawn_lane")
        self.build(self.plan())
        self.solve("lawn_lane")
        self.settled(["lawn_lane"])
        self.assertEqual(self.capture()["chunks"], original["chunks"])

    def test_lamp_releases_a_pending_plant_without_ownership(self):
        self.release_lamp_over_plant()
        (self.site / ".ae-world/ownership").rename(self.site / "unavailable")
        (self.site / ".ae-world/history/entries").rename(self.site / "old_receipts")
        self.assertIn("builder evidence", self.solve("lawn_lane", stop=True))

    def test_lamp_releases_a_pending_plant_over_changed_soil(self):
        self.release_lamp_over_plant()
        capture = self.capture()
        put(capture, (64, 66, 140), "dirt")
        self.save(capture)
        self.assertIn("builder evidence", self.solve("lawn_lane", stop=True))

    def test_lamp_releases_a_pending_plant_under_a_player_block(self):
        self.release_lamp_over_plant()
        capture = self.capture()
        put(capture, (64, 67, 140), "bricks")
        self.save(capture)
        self.assertIn("minecraft:bricks", self.solve("lawn_lane", stop=True))

    def check_player_replacement_after_plant_return(self, block):
        self.release_lamp_over_plant()
        self.solve("lawn_lane")
        at = (76, 67, 140)
        cells, claims = handover(self.payloads("lawn_lane")[0])
        self.assertEqual(cells[at], (2, ("minecraft:air", {}), ("minecraft:azure_bluet", {})))
        self.assertEqual(claims[at], (1, ("minecraft:azure_bluet", {})))
        capture = self.capture()
        put(capture, at, block)
        self.save(capture)
        self.assertIn("minecraft:" + block, self.solve("lawn_lane", stop=True))

    def test_player_block_after_an_accepted_lamp_plant_return(self):
        self.check_player_replacement_after_plant_return("bricks")

    def test_different_plant_after_an_accepted_lamp_plant_return(self):
        self.check_player_replacement_after_plant_return("grass")

    def test_missing_soil_after_an_accepted_lamp_plant_return(self):
        self.check_changed_soil_after_plant_return("air")

    def test_changed_soil_after_an_accepted_lamp_plant_return(self):
        self.check_changed_soil_after_plant_return("dirt")

    def check_changed_soil_after_plant_return(self, replacement):
        self.release_lamp_over_plant()
        self.solve("lawn_lane")
        plant = (76, 67, 140)
        soil = (76, 66, 140)
        before = self.payloads("lawn_lane")
        self.assertEqual(handover(before[0])[1][plant], (1, ("minecraft:azure_bluet", {})))
        self.assertNotIn(soil, ground_writes(before[-1]))
        capture = self.capture()
        self.assertEqual(read(capture, plant)["block"], "minecraft:air")
        put(capture, soil, replacement)
        self.save(capture)
        self.assertIn("builder evidence", self.solve("lawn_lane", stop=True))
        self.assertEqual(before, self.payloads("lawn_lane"))

        (self.site / "roads" / "grade.ae").write_text(
            "earthwork grade { areas = [{ box = { min = [32,48,96] max = [48,84,112] } }] "
            "cut_slope = 1 fill_slope = 2 replant = none fits = [lawn_lane] }\n")
        self.assertIn("builder evidence", self.solve("lawn_lane", stop=True))
        self.assertEqual(before, self.payloads("lawn_lane"))

    def test_original_plant_already_stands_after_an_accepted_lamp_plant_return(self):
        self.release_lamp_over_plant()
        self.solve("lawn_lane")
        at = (76, 67, 140)
        capture = self.capture()
        put(capture, at, "azure_bluet")
        self.save(capture)
        self.solve("lawn_lane")
        self.assertNotIn(at, ground_writes(self.payloads("lawn_lane")[-1]))

    def test_lamps_inside_a_bend(self):
        self.road([[52, 66, 142], [88, 66, 142], [88, 66, 112]], radius=[8], name="lawn_lane")
        self.check_lamps("lawn_lane", "lane_lamps", 5, (82, 70, 138))

    def guide_street(self, start=44, end=86, z=145):
        self.road([[start, 66, z], [end, 66, z]], 13, "std_street", name="high_street")

    def fixture_street(self, start=44, end=86, z=145):
        self.road([[start, 66, z], [end, 66, z]], 15, "std_fixture_street", name="high_street")

    def test_raised_street_keeps_returned_soil_on_the_way_down(self):
        self.guide_ground()
        original = self.capture()
        put(original, (47, 67, 145), "grass")
        self.save(original)
        self.check_soil_return(original, [(66, 13), (68, 13), (67, 13), (66, 13)])

    def test_fitted_street_returns_soil_under_its_fill(self):
        self.guide_ground()
        self.fit_raised_street()
        self.check_soil_return(self.capture(), [(66, 13), (68, 13), (67, 13), (66, 13),
                                                (68, 13), (68, 11)], fitted=True)

    def fit_raised_street(self):
        (self.site / "roads" / "grade.ae").write_text(
            "earthwork grade { areas = [{ box = { min = [36,48,120] max = [92,84,155] } }] "
            "cut_slope = 1 fill_slope = 2 replant = none fits = [high_street] }")

    def test_cancel_pending_removal_over_fitted_dirt(self):
        self.guide_ground()
        self.fit_raised_street()
        self.check_soil_return(self.capture(), [(66, 13), (68, 13)], fitted=True, cancel=True)

    def test_repeat_pending_removal_over_turned_grass(self):
        self.guide_ground()
        original = self.capture()
        put(original, (47, 67, 145), "grass")
        self.save(original)
        self.check_soil_return(original, [(66, 13), (68, 13), (67, 13)], repeat=True)

    def check_soil_return(self, original, heights, fitted=False, cancel=False, repeat=False):
        """Turn the recorded grass beneath the deck or fill as soon as each build lands."""
        name = "high_street"
        names = [name, "grade"] if fitted else [name]
        for height, width in heights:
            self.road([[44, height, 145], [54, height, 145]], width, "std_street", name=name)
            self.stale(names)
            self.build(self.plan())
            capture = self.capture()
            soil = (47, 66, 145)
            for at in [soil] if cancel or repeat else [(47, 66, 139), soil]:
                above = (at[0], at[1] + 1, at[2])
                if (read(capture, at) == read(original, at)
                        and read(capture, above)["block"] not in ("minecraft:air", "minecraft:grass")):
                    put(capture, at, "dirt")
            self.save(capture)
            self.stale(names)
            self.settled(names)
        self.road([], name=name, extra="remove = yes")
        self.stale(names)
        if cancel:
            self.road([[44, 68, 145], [54, 68, 145]], 13, "std_street", name=name)
            self.stale(names)
            dirt = read(self.capture(), soil)
            self.assertEqual(dirt["block"], "minecraft:dirt")
            self.assertEqual(ground_writes(self.payloads(name)[-1])[soil],
                             (read(original, soil), dirt, dirt, None))
            self.solve(name)
            self.stale(["grade"])
            self.settled(names)
            self.road([], name=name, extra="remove = yes")
            self.stale(names)
        if repeat:
            saved = self.payloads(name)
            self.solve(name)
            self.assertEqual(saved, self.payloads(name))
            snapshot = self.snapshot
            changed = self.capture()
            put(changed, (47, 67, 145), "stone")
            self.save(changed)
            self.assertIn("Cannot verify the returned soil", self.solve(name, stop=True))
            self.assertEqual(saved, self.payloads(name))
            self.snapshot = snapshot
            (self.site / ".ae-world/ownership").rename(self.site / "old_index")
            (self.site / ".ae-world/history/entries").rename(self.site / "old_receipts")
            try:
                self.assertIn("Cannot verify the returned soil", self.solve(name, stop=True))
                self.assertEqual(saved, self.payloads(name))
            finally:
                (self.site / "old_index").rename(self.site / ".ae-world/ownership")
                (self.site / "old_receipts").rename(self.site / ".ae-world/history/entries")
        self.build(self.plan())
        self.stale(names)
        self.settled(names)
        self.assertEqual(self.capture()["chunks"], original["chunks"])

    def test_covered_soil_returns_when_a_raised_street_leaves(self):
        self.guide_ground()
        original = self.capture()
        name = "high_street"
        grass = ("minecraft:grass_block", {"snowy": "false"})
        dirt = ("minecraft:dirt", {})
        soil = {(x, 66, z) for x in range(44, 87) for z in range(139, 152)}
        for y in (66, 67, 66, 67, None):
            if y is None:
                self.road([], name=name, extra="remove = yes")
            else:
                self.road([[44, y, 145], [86, y, 145]], 13, self.full_height_walk(), name=name)
            self.stale([name])
            plan = self.plan()
            changes = {tuple(cell["at"]): cell for cell in planned_cells(plan)
                       if cell["kind"] != "confirm"}
            detail, _, _, _, store = self.payloads(name)
            cells, claims = handover(detail, allow_removed=True)
            saved = ground_writes(store)
            if y == 67:
                self.assertEqual(soil, {at for at, cell in changes.items()
                                        if cell["owner"]["role"] == "roadways:ground"})
                for at in soil:
                    self.assertEqual((1, grass), claims[at])
                    self.assertEqual((2, dirt), (cells[at][0], cells[at][2]))
                    self.assertEqual("minecraft:dirt", changes[at]["to"]["block"])
                    self.assertEqual(read(original, at), saved[at][0])
                    self.assertEqual(changes[at]["to"], saved[at][1])
                    self.assertEqual(changes[at]["from"], saved[at][2])
                self.assertEqual(172, sum((x, y + 1, z) not in changes for x, y, z in soil))
            elif y is None:
                self.assertEqual(soil, {at for at, cell in changes.items()
                                        if cell.get("to", {}).get("block") == grass[0]})
                pending = self.payloads(name)
                self.solve(name)
                self.assertEqual(pending, self.payloads(name))
                self.assertEqual(plan, self.plan())
                (self.site / ".ae-world/ownership").rename(self.site / "old_index")
                (self.site / ".ae-world/history/entries").rename(self.site / "old_receipts")
                try:
                    self.assertIn("Cannot verify the returned soil", self.solve(name, stop=True))
                    self.assertEqual(pending, self.payloads(name))
                finally:
                    (self.site / "old_index").rename(self.site / ".ae-world/ownership")
                    (self.site / "old_receipts").rename(self.site / ".ae-world/history/entries")
                self.road([[44, 67, 145], [86, 67, 145]], 13, "full", name=name)
                self.solve(name)
                self.settled([name])
                self.assertEqual(soil, {at for at, cell in handover(self.payloads(name)[0])[0].items()
                                        if cell[0] == 2 and cell[2] == dirt})
                self.road([], name=name, extra="remove = yes")
                self.solve(name)
                self.assertEqual(plan, self.plan())
            else:
                self.assertTrue(all(claims[at] == (0, grass) for at in soil))
            self.build(plan)
            self.stale([name])
            self.settled([name])
        self.assertEqual(original["chunks"], self.capture()["chunks"])

    def test_a_peer_keeps_the_covered_return_until_it_leaves(self):
        self.guide_ground()
        original = self.capture()
        for y in (66, 67):
            self.road([[44, y, 145], [86, y, 145]], 13, "std_street", name="high_street")
            self.stale(["high_street"])
            self.build(self.plan())
            self.stale(["high_street"])
            self.settled(["high_street"])

        self.road([], name="high_street", extra="remove = yes")
        self.road([[44, 67, 145], [86, 67, 145]], 13, "std_street", name="second")
        self.solve("second")
        self.solve("high_street")
        cells, claims = handover(self.payloads("high_street")[0], allow_removed=True)
        second, held = handover(self.payloads("second")[0])
        self.assertEqual((1, ("minecraft:grass_block", {"snowy": "false"})), claims[44, 66, 145])
        self.assertNotIn((44, 66, 145), cells)
        self.assertEqual(0, held[44, 67, 145][0])
        self.assertEqual(0, second[44, 67, 145][0])
        self.settled(["high_street", "second"])

        self.road([], name="second", extra="remove = yes")
        self.solve("second")
        self.solve("high_street")
        self.build(self.plan())
        self.assertEqual(original["chunks"], self.capture()["chunks"])
        self.solve("high_street")
        self.solve("second")
        self.settled(["high_street", "second"])

    def test_peer_one_block_above_a_withdrawing_lane_requires_a_separate_return(self):
        self.road([[20, 64, 20], [31, 64, 20]])
        self.solve()
        self.build(self.plan())
        self.solve()
        self.settled(["lane"])
        self.road([], extra="remove = yes")
        self.road([[20, 65, 20], [31, 65, 20]], name="second")
        previous = self.payloads("lane")
        self.assertIn("Solve second first", self.solve(stop=True))
        self.assertEqual(previous, self.payloads("lane"))
        self.solve("second")
        previous = self.payloads("lane")
        self.assertIn("needs a return before its placement", self.solve(stop=True))
        self.assertEqual(previous, self.payloads("lane"))

    def test_held_slab_covers_soil_but_untouched_grass_stays(self):
        self.guide_ground()
        original = self.capture()
        natural = {(87, 66, z) for z in range(139, 152)}
        grass = {"block": "minecraft:grass_block", "properties": {"snowy": "false"}}
        self.guide_street()
        name = "high_street"
        self.stale([name])
        self.check_natural_soil(name, natural, self.plan())
        self.assertTrue(all(read(self.capture(), at) == grass for at in natural))
        kit = self.site / "roads" / "data/kits/partial.aekit"
        kit.parent.mkdir(parents=True, exist_ok=True)
        plain = (ROOT / "library/data/kits/plain.aekit").read_text()
        kit.write_text(plain.replace("minecraft:gray_concrete",
                                     "minecraft:polished_andesite_slab[type=bottom]"))
        self.road([[44, 67, 145], [87, 67, 145]], 13, "std_street", name=name,
                  extra='kit = "kits/partial.aekit"')
        self.stale([name])
        cells, claims = handover(self.payloads(name)[0])
        plan = self.plan()
        changes = {tuple(cell["at"]): cell for cell in planned_cells(plan)
                   if cell["kind"] != "confirm"}
        slabs = [at for at, cell in changes.items()
                 if cell.get("to", {}).get("block") == "minecraft:polished_andesite_slab"]
        self.assertTrue(slabs)
        for x, y, z in slabs:
            self.assertEqual(0, claims[x, y, z][0])
            if x == 87:
                self.assertNotIn((x, y - 1, z), cells)
                self.assertNotIn((x, y - 1, z), changes)
            else:
                self.assertEqual("minecraft:dirt", changes[x, y - 1, z]["to"]["block"])
        self.check_natural_soil(name, natural, plan)
        self.stale([name])
        self.settled([name])

        # Only the untouched grass in the new end column turns. No plan or ground record
        # authorizes replacing it, even when the street leaves.
        capture = self.capture()
        for at in sorted(natural):
            self.assertEqual(read(original, at), grass)
            self.assertEqual(read(capture, at), grass)
            put(capture, at, "dirt")
            put(original, at, "dirt")
        self.save(capture)
        self.stale([name])
        self.settled([name])
        self.road([], name=name, extra="remove = yes")
        self.stale([name])
        self.check_natural_soil(name, natural, self.plan())
        self.stale([name])
        self.settled([name])
        self.assertEqual(self.capture()["chunks"], original["chunks"])

    def check_natural_soil(self, name, natural, plan):
        """The new column has a placement above, but no write or original at ground level."""
        detail, *_, store = self.payloads(name)
        cells, claims = handover(detail, allow_removed=True)
        writes = {tuple(cell["at"]) for cell in planned_cells(plan) if cell["kind"] != "confirm"}
        for positions in (writes, cells, claims, ground_writes(store)):
            self.assertFalse(natural.intersection(positions))
        self.build(plan)

    def test_lamps_on_a_street(self):
        self.fixture_street()
        self.check_lamps("high_street", "street_lamps", 5, (44, 67, 140))

    def test_lamps_on_outer_sidewalk(self):
        # A custom full-height walk can still take a fixture directly at its outermost column.
        self.road([[44, 66, 145], [86, 66, 145]], 13, self.full_height_walk(), name="high_street")
        self.check_lamps("high_street", "street_lamps", 6, (44, 68, 139))

    def test_lamps_on_verge(self):
        self.guide_street()
        self.check_lamps("high_street", "street_lamps", 7, (44, 70, 139))

    def build_posts(self, z=141, block=None, ground=None):
        self.guide_ground()
        self.add_posts(z, block, ground)
        self.guide_street()

    def add_posts(self, z=141, block=None, ground=None, warnings=(), height=66):
        at = (44, height + 1, z)
        if ground:
            capture = self.capture()
            put(capture, at, ground)
            self.save(capture)
        kit = ""
        if block:
            source, = (self.site / ".ae-world/libraries").glob("*/data/kits/plain_stone.aekit")
            target = self.site / "roads" / "data/kits/posts.aekit"
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(source.read_text().replace("minecraft:dark_oak_fence", block))
            kit = 'kit = "kits/posts.aekit"'
        (self.site / "roads" / "posts.ae").write_text(
            f"fixtures posts {{ path = [[44, {height}, {z}], [86, {height}, {z}]] part = bollard every = 12 {kit} }}\n")
        self.stale(["posts"])
        self.build(self.plan(warnings))
        self.assertEqual((block or "minecraft:dark_oak_fence").split("[")[0], read(self.capture(), at)["block"])

    def test_street_under_a_built_part(self):
        self.build_posts()
        self.stale(["high_street", "posts"])
        self.build(self.plan(["posts"]))
        self.stale(["high_street", "posts"])
        self.settled(["high_street", "posts"])
        ground = {(44, 67, 141): None}
        writes = ground_writes(self.payloads("high_street")[-1], ground)
        self.assertNotIn((44, 67, 141), writes)
        self.assertEqual({"block": "minecraft:air", "properties": {}}, ground[(44, 67, 141)])

    def test_slots_return_places_when_independent_posts_leave(self):
        self.build_posts()
        self.stale(["high_street", "posts"])
        self.build(self.plan(["posts"]))
        self.stale(["high_street", "posts"])
        offered = slots(self.payloads("high_street")[0])
        self.assertEqual(set(offered["curb_left"]), set(range(43)) - {0, 12, 24, 36})
        for strip in ("walk_left", "walk_right", "curb_right"):
            self.assertEqual(set(offered[strip]), set(range(43)))

        posts = self.site / "roads" / "posts.ae"
        posts.write_text(posts.read_text().replace("66, 141", "66, 132"))
        self.stale(["posts"])
        self.build(self.plan(["high_street"]))
        self.stale(["high_street", "posts"])
        self.settled(["high_street", "posts"])
        restored = slots(self.payloads("high_street")[0])
        self.assertEqual(set(restored["curb_left"]), set(range(43)))
        for strip in ("walk_left", "walk_right", "curb_right"):
            self.assertEqual(restored[strip], offered[strip])

    def test_slots_refuse_an_independent_post_on_a_previous_offer(self):
        self.check_saved_slot_obstruction()

    def test_slots_refuse_an_independent_post_without_headroom(self):
        (self.site / "roads" / "settings.ae").write_text("settings urban_infrastructure { clear_over_road = 0 }\n")
        self.check_saved_slot_obstruction()

    def test_slots_refuse_a_stone_post_on_the_walk(self):
        self.check_saved_slot_obstruction(z=140, height=67, block="minecraft:stone")

    def check_saved_slot_obstruction(self, z=141, height=66, block=None):
        self.guide_ground()
        if z == 140:
            self.road([[44, 66, 145], [86, 66, 145]], 13, self.full_height_walk(), name="high_street")
        else:
            self.guide_street()
        self.solve("high_street")
        self.build(self.plan())
        self.stale(["high_street"])
        self.add_posts(z=z, height=height, block=block, warnings=["high_street"])
        message = self.solve("high_street", stop=True)
        self.assertIn(f"The saved slot at (44, {height + 1}, {z})", message)
        self.assertIn("placed by posts off this place and build that move", message)

    def test_post_hides_stone_above_curb(self):
        self.build_posts(ground="stone")
        self.assertIn("minecraft:stone covers the road at (44, 67, 141)", self.solve("high_street", stop=True))

    def test_stone_post_over_air(self):
        self.build_posts(block="minecraft:stone")
        self.stale(["high_street", "posts"])
        self.build(self.plan(["posts"]))
        self.stale(["high_street", "posts"])
        self.settled(["high_street", "posts"])

    def test_post_hides_stone_with_zero_clearance(self):
        self.build_posts(ground="stone")
        (self.site / "roads" / "settings.ae").write_text("settings urban_infrastructure { clear_over_road = 0 }\n")
        self.assertIn("minecraft:stone covers the road at (44, 67, 141)", self.solve("high_street", stop=True))

    def test_built_leaves_in_drive_clearance(self):
        self.build_posts(145, "minecraft:oak_leaves[distance=7,persistent=true,waterlogged=false]")
        self.assertIn("Move posts or the road", self.solve("high_street", stop=True))

    def test_player_block_on_sidewalk(self):
        self.fixture_street()
        self.build_lamps("high_street", "street_lamps", 5)
        capture = self.capture()
        put(capture, (44, 67, 140), "bricks")
        self.save(capture)
        self.assertIn("Move the minecraft:bricks", self.solve("high_street", stop=True))

    def test_lamp_over_a_new_edge(self):
        self.guide_street()
        old = self.build_lamps("high_street", "street_lamps", 7, faces="line")
        at = (44, 67, 152)
        self.assertIn(at, old)
        self.road([[44, 66, 149], [86, 66, 149]], name="high_street")
        self.stale(["high_street", "street_lamps"])
        ground = {at: None}
        self.assertNotIn(at, ground_writes(self.payloads("high_street")[-1], ground))
        self.assertEqual({"block": "minecraft:air", "properties": {}}, ground[at])
        self.build(self.plan())
        self.assertEqual(ground[at], read(self.capture(), at))
        self.stale(["high_street", "street_lamps"])
        self.settled(["high_street", "street_lamps"])

    def return_lamp_grass(self):
        road, fixtures = "lawn_lane", "lane_lamps"
        plants = ((52, 67, 136), (64, 67, 148))
        self.road([[52, 66, 142], [88, 66, 142], [88, 66, 112]], radius=[8], name=road)
        lamps = self.build_lamps(road, fixtures, 6, grass=plants)
        self.assertTrue(set(plants) <= lamps.keys())
        source = self.site / "roads" / "lane_lamps.ae"
        original = source.read_text()
        keep = "keep = [{ box = { min = [32, 40, 96] max = [95, 120, 159] } }]"
        source.write_text(original.replace("}", keep + " }"))
        self.stale([road, fixtures])
        self.build(self.plan([road]))
        self.stale([fixtures])
        self.settled([road, fixtures])
        for at in plants:
            self.assertEqual("minecraft:grass", read(self.capture(), at)["block"])

        return plants, original

    def settle_lane_and_lamps(self):
        for _ in range(4):
            offers = solve_stale(self.ae, self.site, self.inputs)
            accept_review(self.site, offers)
            event = run(self.ae, self.site, "plan", *self.inputs)[-1]
            self.assertEqual(event["event"], "finished")
            path = self.site / event["path"]
            self.assertFalse(json.loads((path / "manifest.json").read_bytes())["blocking"])
            if all(cell["kind"] == "confirm" for cell in planned_cells(path)):
                return
            self.build(path)
        self.fail("The lane and lamps did not settle")

    def test_lamps_and_lane_return_both_halves_after_two_moves(self):
        self.guide_ground()
        registry = json.loads((self.site / ".ae-world/registry" / (self.registry + ".json")).read_bytes())
        for plant in ("large_fern", "sunflower"):
            registry["blocks"]["minecraft:" + plant] = registry["blocks"]["minecraft:tall_grass"]
        self.registry = save(self.site / ".ae-world/registry", registry)
        original = self.capture()
        plants = {(52, 67, 136): "large_fern", (64, 67, 148): "tall_grass",
                  (64, 67, 140): "sunflower"}
        for (x, y, z), plant in plants.items():
            put(original, (x, y, z), plant, half="lower")
            put(original, (x, y + 1, z), plant, half="upper")
        self.save(original)
        self.road([[52, 66, 142], [88, 66, 142], [88, 66, 112]], radius=[8], name="lawn_lane")
        lane = self.site / "roads" / "lawn_lane.ae"
        lamps = self.site / "roads" / "lane_lamps.ae"
        line = lane.read_text()
        light = ("fixtures lane_lamps { carries = lawn_lane side = both offset = 6 "
                 "part = lamp_single every = 12 faces = road }")
        keep = "keep = [{ box = { min = [32, 40, 96] max = [95, 120, 159] } }]"
        parked = light.replace("}", keep + " }")
        lamps.write_text(light)
        self.settle_lane_and_lamps()
        lamps.write_text(parked)
        self.settle_lane_and_lamps()

        lane.write_text(line.replace(", 142]", ", 146]"))
        lamps.write_text(light)
        self.settle_lane_and_lamps()
        cells, claims = handover(self.payloads("lawn_lane")[0])
        for y, half in ((67, "lower"), (68, "upper")):
            at = (64, y, 148)
            plant = ("minecraft:tall_grass", {"half": half})
            self.assertEqual(cells[at][2], ("minecraft:air", {}))
            self.assertEqual(claims[at], (0, plant))

        lamps.write_text(parked)
        self.stale(["lane_lamps"])
        self.build(self.plan(["lawn_lane"]))
        before = self.payloads("lawn_lane")
        empty = self.capture()
        for y in (67, 68):
            self.assertEqual(read(empty, (64, y, 140))["block"], "minecraft:air")
        for y, block in ((66, "dirt"), (66, "air"), (67, "bricks"), (68, "bricks")):
            changed = self.capture()
            put(changed, (64, y, 140), block)
            self.save(changed)
            self.solve("lawn_lane", stop=True)
            self.assertEqual(before, self.payloads("lawn_lane"))
            self.save(empty)
        (self.site / ".ae-world/ownership").rename(self.site / "unavailable")
        (self.site / ".ae-world/history/entries").rename(self.site / "old_receipts")
        self.assertIn("builder evidence", self.solve("lawn_lane", stop=True))
        (self.site / "unavailable").rename(self.site / ".ae-world/ownership")
        (self.site / "old_receipts").rename(self.site / ".ae-world/history/entries")
        self.solve("lawn_lane")
        before = self.payloads("lawn_lane")
        changed = self.capture()
        put(changed, (64, 68, 140), "large_fern", half="upper")
        self.save(changed)
        self.solve("lawn_lane", stop=True)
        self.assertEqual(before, self.payloads("lawn_lane"))
        self.save(empty)
        self.settle_lane_and_lamps()
        capture = self.capture()
        for y in (67, 68):
            at = (64, y, 140)
            self.assertEqual(read(capture, at), read(original, at))

        lane.write_text(line)
        self.settle_lane_and_lamps()
        lane.write_text(line.replace("}", "remove = yes }"))
        lamps.write_text(light.replace("}", "remove = yes }"))
        self.settle_lane_and_lamps()
        self.assertEqual(self.capture()["chunks"], original["chunks"])

    def test_lamps_give_back_grass_before_a_lane_moves(self):
        road, fixtures = "lawn_lane", "lane_lamps"
        plants, original = self.return_lamp_grass()
        (self.site / "roads" / "lane_lamps.ae").write_text(original)
        self.road([[52, 66, 138], [88, 66, 138], [88, 66, 112]], radius=[8], name=road)
        self.stale([road, fixtures])
        cells, claims = handover(self.payloads(road)[0])
        plant = ("minecraft:grass", {})
        self.assertEqual((1, plant, ("minecraft:air", {})), cells[plants[0]])
        self.assertEqual((0, plant), claims[plants[0]])
        self.build(self.plan())
        self.stale([road, fixtures])
        self.settled([road, fixtures])
        self.assertEqual("minecraft:air", read(self.capture(), plants[0])["block"])

    def test_returned_grass_above_the_edge_matches_a_fresh_lane(self):
        road = "lawn_lane"
        line = [[52, 66, 139], [88, 66, 139], [88, 66, 112]]
        plants, _ = self.return_lamp_grass()
        at = plants[0]
        self.road(line, radius=[8], name=road)
        self.stale([road, "lane_lamps"])
        cells, claims = handover(self.payloads(road)[0])
        self.assertEqual((1, ("minecraft:grass", {}), ("minecraft:air", {})), cells.get(at))
        self.assertEqual((0, ("minecraft:grass", {})), claims.get(at))
        self.build(self.plan(["lane_lamps"]))
        self.stale([road, "lane_lamps"])
        self.settled([road, "lane_lamps"])
        self.assertEqual("minecraft:air", read(self.capture(), at)["block"])

        self.setUp()
        self.guide_ground()
        capture = self.capture()
        for plant in plants:
            put(capture, plant, "grass")
        self.save(capture)
        self.road(line, radius=[8], name=road)
        self.solve(road)
        fresh_cells, fresh_claims = handover(self.payloads(road)[0])
        self.assertEqual(fresh_cells[at], cells[at])
        self.assertEqual(fresh_claims[at], claims[at])

    def test_lamp_in_drive_clearance(self):
        self.fixture_street()
        self.build_lamps("high_street", "street_lamps", 5)
        self.fixture_street(z=140)
        reason = self.solve("high_street", stop=True)
        self.assertIn("Move street_lamps", reason)
        self.assertIn("keep box over the fixtures", reason)
        self.assertIn("remove the box and move the road in the same edit", reason)

    def test_unindexed_lamp_on_sidewalk(self):
        self.fixture_street()
        self.build_lamps("high_street", "street_lamps", 5)
        (self.site / ".ae-world/ownership").rename(self.site / "unavailable")
        (self.site / ".ae-world/history/entries").rename(self.site / "old_receipts")
        self.assertIn("Move the minecraft:dark_oak_fence", self.solve("high_street", stop=True))

    def test_move_lamps_along_a_sidewalk(self):
        self.fixture_street()
        old = self.build_lamps("high_street", "street_lamps", 5)
        self.fixture_street(42, 88)
        self.stale(["high_street", "street_lamps"])
        plan = self.plan()
        new = {tuple(cell["at"]): cell["to"] for cell in planned_cells(plan)
               if cell["owner"] and local(cell["owner"]["element"]) == "street_lamps"}
        self.assertTrue(new)
        self.assertTrue(old.keys().isdisjoint(new))
        self.build(plan)
        capture = self.capture()
        for at in old:
            self.assertEqual({"block": "minecraft:air", "properties": {}}, read(capture, at))
        self.assertEqual(new, {at: read(capture, at) for at in new})
        self.stale(["high_street", "street_lamps"])
        self.settled(["high_street", "street_lamps"])

    def test_lamp_left_without_support(self):
        self.fixture_street()
        self.build_lamps("high_street", "street_lamps", 5, gap=(44, 66, 140))
        self.fixture_street(46, 88)
        self.assertEqual(
            "The road would leave street_lamps unsupported at (44, 67, 140). "
            "Move street_lamps off this support and build before shortening the road. "
            "If street_lamps is a fixtures element, try a keep box over the fixtures. "
            "Solve and build, then remove the box and move the road in the same edit.",
            self.solve("high_street", stop=True))

        self.fixture_street()
        lamps = self.site / "roads" / "street_lamps.ae"
        lamps.write_text(lamps.read_text().replace("offset = 5", "offset = 8"))
        self.stale(["high_street", "street_lamps"])
        self.build(self.plan(["high_street"]))
        self.stale(["high_street", "street_lamps"])
        self.settled(["high_street", "street_lamps"])
        self.fixture_street(46, 88)
        lamps.write_text(lamps.read_text().replace("offset = 8", "offset = 5"))
        self.stale(["high_street", "street_lamps"])
        self.build(self.plan())
        self.stale(["high_street", "street_lamps"])
        self.settled(["high_street", "street_lamps"])

    def lake_walk(self):
        """The original ground and design used by both the archived solve and its upgrade."""
        original = self.capture()
        for y, half in ((65, "lower"), (66, "upper")):
            put(original, (14, y, 12), "tall_grass", half=half)
        self.save(original)
        self.road([[12, 64, 12], [15, 64, 12]], 1, "std_path", name="lake_walk")
        return original

    def restore_built_lake_walk(self):
        """Open the old solve and receipt under the current fixture's component lock."""
        old = json.loads((LEGACY / "provenance.json").read_bytes())
        lock = json.loads((self.site / "world.lock").read_bytes())
        for name, digest in lock["components"].items():
            jar = self.site / ".ae-world/components" / (digest[7:] + ".jar")
            self.assertEqual(digest, "sha256:" + sha(jar), name)
        self.assertEqual(old["engine"], LEGACY_ENGINE)
        self.assertEqual(old["lock"]["components"]["vanilla_1_20_1"], "sha256:" + LEGACY_PACK)
        self.assertEqual(lock["components"]["vanilla_1_20_1"], "sha256:" + PIN["vanillaSha256"])
        self.assertEqual(old["lock"]["components"]["earthworks"], EARTHWORKS_DIGESTS["0.1.4"])
        self.assertEqual(lock["components"]["earthworks"], EARTHWORKS_DIGESTS[PIN["earthworks"]])
        for name in ("roadways", "urban_infrastructure"):
            self.assertNotEqual(lock["components"][name], old["lock"]["components"][name])
        library = self.site / ".ae-world/libraries" / lock["libraries"]["roadways"][7:]
        plain = (library / "data/kits/plain.aekit").read_bytes()
        self.assertEqual(plain, (ROOT / "library/data/kits/plain.aekit").read_bytes())
        # The saved path predates the half-height sidewalk surface in version 2.
        original = plain.replace(b"version = 2", b"version = 1", 1)
        original = original[:original.index(b"  surfaces = {")] + original[original.index(b"  legend = {"):]
        self.assertEqual(sha256(original).hexdigest(), old["kit"])

        # Restore the original layout only in a separate disposable directory. Let the
        # Engine bind the imported owners and solved files to the selected assembly.
        root = tempfile.TemporaryDirectory(prefix="roadways-legacy-")
        self.addCleanup(root.cleanup)
        legacy = Path(root.name).resolve()
        (legacy / "site.ae").write_text(
            'site roads { language = 1 uses = ["earthworks", "urban_infrastructure", "roadways"] '
            'dimension = "minecraft:overworld" bounds = { min = [0, -64, 0] max = [95, 120, 95] } }\n')
        shutil.copyfile(self.site / "roads/lake_walk.ae", legacy / "lake_walk.ae")
        shutil.copyfile(self.site / "world.lock", legacy / "ae.lock")
        for name in ("components", "libraries", "registry", "snapshots"):
            shutil.copytree(self.site / ".ae-world" / name, legacy / ".ae" / name)
        for relative in LEGACY_FILES:
            data = bytes.fromhex((LEGACY / (Path(relative).name + ".hex")).read_text())
            target = legacy / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(data)
        args = ("world", "convert", "--assembly", "roads")
        preview = run(self.ae, legacy, *args, "--preview")[-1]
        self.assertFalse(preview["preview"]["refusals"], preview)
        run(self.ae, legacy, *args, "--confirm", preview["fingerprint"])
        self.site = legacy
        (self.site / ".roadways-fixture").touch()
        built = self.capture()
        for x in range(12, 16):
            put(built, (x, 64, 12), "bricks")
        for y in (65, 66):
            put(built, (14, y, 12), "air")
        built["tick"] = 1
        self.save(built)
        self.assertEqual(self.snapshot, old["built"])
        check = run(self.ae, self.site, "index", "diff", "--snapshot", self.snapshot)[-1]
        self.assertEqual(check["verdict"], "agrees", check)

    def test_upgrade_built_aeui4_path(self):
        original = self.lake_walk()
        self.restore_built_lake_walk()
        old_detail, formation, solved, _, _ = self.payloads("lake_walk")
        self.assertEqual(solved[:5], b"AEUI\x04")
        old_cells, old_claims = handover(old_detail, revision=6)
        event = run(self.ae, self.site, "plan", *self.inputs, expect=1)[-1]
        self.assertEqual(event["reason"], "needs_solve")
        self.assertEqual([(local(f["name"]), f["code"], f["cause"]) for f in event["findings"]],
                         [("lake_walk", "AE3005", "stale")])

        self.stale(["lake_walk"])
        detail, upgraded_formation, solved, _, _ = self.payloads("lake_walk")
        self.assertEqual(solved[:5], b"AEUI\x05")
        self.assertEqual(formation[:5], b"AEFM\x03")
        self.assertEqual(upgraded_formation[:5], b"AEFM\x04")
        self.assertEqual(pins(upgraded_formation), pins(formation))
        cells, claims = handover(detail)
        self.assertEqual(cells, old_cells)
        self.assertEqual(claims, old_claims)
        for y, half in ((65, "lower"), (66, "upper")):
            at = (14, y, 12)
            self.assertEqual(claims[at], (0, ("minecraft:tall_grass", {"half": half})))
            self.assertEqual(cells[at], (1, ("minecraft:air", {}), ("minecraft:air", {})))
        self.settled(["lake_walk"])
        self.solve("lake_walk")
        self.assertEqual(handover(self.payloads("lake_walk")[0]), (old_cells, old_claims))
        self.settled(["lake_walk"])

        self.road([], 1, "std_path", name="lake_walk", extra="remove = yes")
        self.stale(["lake_walk"])
        self.build(self.plan())
        self.assertEqual(self.capture()["chunks"], original["chunks"])
        self.solve("lake_walk")
        self.settled(["lake_walk"])

    def world_reads(self, name):
        """Expand the worker's recorded runs in x, z, y order for all three saved members."""
        reads = None
        for member in ROAD_MEMBERS:
            data = (self.site / "roads" / "data/solved" / f"{name}.{member}").read_bytes()
            self.assertEqual(data[:9], b"AEJOBDAT\1")
            end = 13 + struct.unpack_from(">I", data, 9)[0]
            world = json.loads(data[13:end])["world"]
            cells = {(x, y + step, z): world["cells"][index]
                     for x, z, y, count, index in world["runs"] for step in range(count)}
            if reads is not None:
                self.assertEqual(reads, cells)
            reads = cells
        return reads

    def test_road_junction_summary(self):
        self.road([[16, 65, 40], [78, 65, 40]], 13, "std_street", name="west")
        self.road([[40, 65, 12], [40, 65, 78]], 13, "std_street")
        (self.site / "roads" / "corners.ae").write_text("junction_type rounded { corner = 4 }\n")
        (self.site / "roads" / "meeting.ae").write_text(
            "junction meeting { roads = [west, lane] at = [40, 65, 40] type = rounded }\n")
        summary = self.stale(["lane", "west", "meeting"])["meeting"]
        self.assertTrue(summary.startswith(
            "Junction meeting. Meeting at (40, 65, 40). Core radius 10 blocks. Arms 4."), summary)
        self.assertNotIn("Position[", summary)

    def test_deck_outside_site(self):
        self.road([[12, 65, 2], [25, 65, 2]])
        self.assertEqual("The deck at width 7 leaves the assembly at (12, 65, -1).", self.solve(stop=True))

    def lights(self, slot, name="lamps", part="lamp_single", every=8):
        """Use the installed kit and its real fixture solver with the road as its host."""
        (self.site / "roads" / (name + ".ae")).write_text(
            f"fixtures {name} {{ carries = lane slot = {slot} part = {part} faces = road every = {every} }}\n")

    def assert_lamps(self, plan, name, bases, arms):
        """Match every post, arm and head, including the side of each arm."""
        expected = {}
        for x, y, z in bases:
            for rise in range(4):
                expected[x, y + rise, z] = "minecraft:dark_oak_fence"
            for side in arms:
                expected[x, y + 3, z + side] = "minecraft:dark_oak_fence"
                expected[x, y + 4, z + side] = "minecraft:lantern"
        found = {tuple(cell["at"]): cell["to"]["block"] for cell in planned_cells(plan)
                 if cell["kind"] == "write" and local(cell["owner"]["element"]) == name}
        self.assertEqual(found, expected)
        return expected

    def test_fixture_streets_share_the_interior_and_keep_the_walk_clear(self):
        line = [[16, 65, 40], [64, 65, 40]]
        sections = []
        for plain, width, with_rows in (("std_street", 13, "std_fixture_street"),
                                        ("std_bridge_street", 15, "std_fixture_bridge_street")):
            with self.subTest(plain=plain):
                self.setUp()
                self.road(line, width, plain)
                self.lights("walk_left")
                report = self.stale(["lane", "lamps"])["lane"]
                self.assertIn("type = " + with_rows, report)
                self.assertIn(f"width = {width + 2}", report)
                self.road(line, width + 2, with_rows)
                self.lights("fixtures_left")
                self.stale(["lane", "lamps"])
                plan = self.plan()
                self.assert_lamps(plan, "lamps", [(x, 66, 35) for x in range(16, 65, 8)], [1])
                surface = {tuple(c["at"]): c["to"] for c in planned_cells(plan)}
                sections.append({at: state for at, state in surface.items()
                                 if at[0] == 32 and abs(at[2] - 40) <= 7})
                for dz in (-7, -6, 6, 7):
                    self.assertEqual(surface[32, 66, 40 + dz]["block"], "minecraft:smooth_stone_slab")
                for z in (32, 48):
                    self.assertEqual((32, 65, z) in surface, width == 15)
                self.build(plan)
                self.stale(["lane", "lamps"])
                self.settled(["lane", "lamps"])
        self.assertEqual(*sections)

    def test_slots_mirror_lamps_when_the_street_runs_west(self):
        self.road([[64, 65, 24], [16, 65, 24]], 15, "std_fixture_street")
        self.lights("fixtures_right", "north")
        self.lights("fixtures_left", "south")
        self.stale(["lane", "north", "south"])
        offered = slots(self.payloads("lane")[0])
        plan = self.plan()
        for name, strip, z, arm in (("north", "fixtures_right", 19, 1), ("south", "fixtures_left", 29, -1)):
            self.assertEqual([point for point, _ in offered[strip].values()],
                             [(x, 66, z) for x in range(64, 15, -1)])
            self.assert_lamps(plan, name, [(x, 66, z) for x in range(64, 15, -8)], [arm])

    def test_slots_face_a_shifted_drive_through_a_taper(self):
        (self.site / "roads" / "types.ae").write_text("""
road_type shifted {
  strips = [
    { name = first use = walk width = 2 up = 1 paint = sidewalk },
    { name = near use = edge width = 1 paint = curb },
    { name = lane use = drive paint = asphalt },
    { name = far use = edge width = 1 paint = curb },
    { name = second use = walk width = 2 up = 1 paint = sidewalk },
    { name = verge use = edge width = 8 paint = edge }
  ]
}
road_type narrow {
  strips = [
    { name = left use = walk width = 2 up = 1 paint = sidewalk },
    { name = curb_left use = edge width = 1 paint = curb },
    { name = lane use = drive paint = asphalt },
    { name = curb_right use = edge width = 1 paint = curb },
    { name = right use = walk width = 2 up = 1 paint = sidewalk }
  ]
}
""")
        self.road([[16, 65, 40], [40, 65, 40]], 17, "shifted")
        self.road([[40, 65, 40], [64, 65, 40]], 9, "narrow", name="west")
        self.stale(["lane", "west"])
        detail = self.payloads("lane")[0]
        offered = slots(detail)
        # The drive moves south through the taper. Its right curb closes at x = 38.
        self.assertEqual(offered["first"][0], ((16, 67, 33), 1))
        self.assertEqual(offered["second"][0], ((16, 67, 39), 1))
        self.assertEqual(offered["second"][22], ((38, 67, 41), 1))
        band = dict(columns(detail))
        for x in range(16, 40):
            drive = [z for (column, z), (_, _, use, _) in band.items() if column == x and use == 0]
            walks = [z for (column, z), (_, _, use, _) in band.items() if column == x and use == 2]
            left = max(z for z in walks if z < min(drive))
            right = min(z for z in walks if z > max(drive))
            self.assertEqual(offered["first"][x - 16], ((x, 67, left), 1))
            self.assertEqual(offered["second"][x - 16], ((x, 67, right), 1))
        self.plan()

    def test_slots_use_the_actual_strip_width_and_offset(self):
        (self.site / "roads" / "types.ae").write_text("""
road_type custom {
  strips = [
    { name = narrow use = walk width = 3 up = 1 paint = sidewalk },
    { name = lane use = drive paint = asphalt },
    { name = border use = edge width = 2 paint = curb },
    { name = broad use = walk width = 4 up = 1 paint = sidewalk }
  ]
}
""")
        self.road([[16, 65, 40], [64, 65, 40]], 17, "custom")
        self.solve()
        offered = slots(self.payloads("lane")[0])
        for strip, y, z in (("narrow", 67, 33), ("border", 66, 44), ("broad", 67, 46)):
            self.assertEqual(offered[strip], {i: ((16 + i, y, z), 1) for i in range(49)})
        self.plan()

    def test_slots_move_both_rows_in_one_stale_run(self):
        def street(z):
            self.road([[16, 65, z], [64, 65, z]], 15, "std_fixture_street")

        street(24)
        self.lights("fixtures_left", "north")
        self.lights("fixtures_right", "south")
        names = ["lane", "north", "south"]
        self.stale(names)
        plan = self.plan()
        old = {}
        for name, z, arm in (("north", 19, 1), ("south", 29, -1)):
            old.update(self.assert_lamps(plan, name, [(x, 66, z) for x in range(16, 65, 8)], [arm]))
        self.build(plan)
        self.stale(names)
        self.settled(names)
        offered = slots(self.payloads("lane")[0])
        for strip, z in (("fixtures_left", 19), ("fixtures_right", 29)):
            self.assertEqual(offered[strip], {i: ((16 + i, 66, z), 1) for i in range(49)})
        cells, claims = handover(self.payloads("lane")[0])
        self.assertFalse(old.keys() & (cells.keys() | claims.keys()))
        street(27)
        message = self.solve(stop=True)
        self.assertIn("Road lane needs clear space at (16, 69, 28). Move south or the road.", message)
        self.assertIn("try a keep box over the fixtures", message)

        street(56)
        self.stale(names)
        cells, claims = handover(self.payloads("lane")[0])
        self.assertFalse(old.keys() & (cells.keys() | claims.keys()))
        plan = self.plan()
        cleared = {tuple(cell["at"]) for cell in planned_cells(plan) if cell["kind"] == "clear"}
        self.assertLessEqual(old.keys(), cleared)
        for name, z, arm in (("north", 51, 1), ("south", 61, -1)):
            self.assert_lamps(plan, name, [(x, 66, z) for x in range(16, 65, 8)], [arm])
        self.build(plan)
        capture = self.capture()
        for at in old:
            self.assertEqual(read(capture, at)["block"], "minecraft:air", at)
        self.stale(names)
        self.settled(names)

        street(27)
        self.stale(names)
        plan = self.plan()
        for name, z, arm in (("north", 22, 1), ("south", 32, -1)):
            self.assert_lamps(plan, name, [(x, 66, z) for x in range(16, 65, 8)], [arm])
        self.build(plan)
        self.assertEqual(read(self.capture(), (16, 66, 29))["block"], "minecraft:air")
        self.stale(names)
        self.settled(names)

    def test_slots_reject_an_altered_indexed_lamp(self):
        self.road([[16, 65, 24], [64, 65, 24]], 15, "std_fixture_street")
        self.lights("fixtures_right")
        self.stale(["lane", "lamps"])
        self.build(self.plan())
        capture = self.capture()
        put(capture, (16, 69, 28), "bricks")
        self.save(capture)
        self.road([[16, 65, 27], [64, 65, 27]], 15, "std_fixture_street")
        self.assertIn("Move the minecraft:bricks", self.solve(stop=True))

    def test_slots_reject_an_unindexed_post(self):
        self.road([[16, 65, 24], [64, 65, 24]], 15, "std_fixture_street")
        self.lights("fixtures_left")
        capture = self.capture()
        put(capture, (16, 66, 19), "dark_oak_fence", north="false", east="false", south="false",
            west="false", waterlogged="false")
        self.save(capture)
        self.assertIn("needs clear space at (16, 66, 19). Move the minecraft:dark_oak_fence or the road.", self.solve(stop=True))

    def test_slots_path_keeps_walk_clear_for_every_setting(self):
        for width, clear in ((1, 4), (3, 0), (5, 64)):
            with self.subTest(width=width, clear=clear):
                self.setUp()
                (self.site / "roads" / "settings.ae").write_text(
                    f"settings urban_infrastructure {{ clear_over_road = {clear} }}\n")
                self.road([[16, 65, 40], [64, 65, 40]], width, "std_path")
                self.assertIn("Empty fixture slots on lane include path", self.solve())
                self.assertEqual(slots(self.payloads("lane")[0]), {"path": {}})
                self.build(self.plan())
                self.stale(["lane"])
                self.settled(["lane"])
                site = self.site / "world.ae"
                site.write_text(site.read_text().replace('"roadways"]', '"roadways", "roadways_fixture"]'))
                (self.site / "roads" / "flags.ae").write_text("pennant flags { on = lane slot = path }\n")
                event = run(self.ae, self.site, "plan", *self.inputs)[-1]
                self.assertTrue(json.loads((self.site / event["path"] / "manifest.json").read_bytes())
                                ["blocking"])
                self.assertIn(("flags", "unknown_slot"), [(local(f["name"]), f["cause"]) for f in event["findings"]])

    def test_slots_walks_without_drives_keep_their_edges(self):
        (self.site / "roads" / "types.ae").write_text("""
road_type canal {
  strips = [
    { name = bank use = edge width = 1 paint = edge },
    { name = tow use = walk width = 1 paint = sidewalk },
    { name = track use = walk paint = surface }
  ]
}
""")
        self.road([[16, 65, 40], [40, 65, 40]], 7, "canal")
        self.road([[40, 65, 40], [64, 65, 40]], 3, "canal", name="west")
        self.stale(["lane", "west"])
        for name in ("lane", "west"):
            detail = self.payloads(name)[0]
            places = slots(detail)
            self.assertEqual(set(places), {"bank", "tow", "track"})
            self.assertEqual(places["tow"], {})
            self.assertEqual(places["track"], {})
            self.assertTrue(places["bank"])
            self.assertFalse(any(row[2] == 0 for _, row in columns(detail)))
        self.plan()

    def test_slots_when_every_drive_column_is_lost(self):
        (self.site / "roads" / "types.ae").write_text("""
road_type overlay {
  rank = 10
  strips = [{ name = roadbed use = drive paint = asphalt }]
}
""")
        line = [[16, 65, 40], [64, 65, 40]]
        self.road(line, 13, "std_street")
        self.road(line, 7, "overlay", name="west")
        self.stale(["lane", "west"])
        detail = self.payloads("lane")[0]
        self.assertTrue(all(row[3] == "west" for _, row in columns(detail) if row[2] == 0))
        places = slots(detail)
        self.assertEqual(places["walk_left"], {})
        self.assertEqual(places["walk_right"], {})
        self.assertTrue(places["curb_left"])
        self.assertTrue(places["curb_right"])
        self.plan()

    def test_slots_median_faces_both_lanes(self):
        self.road([[16, 65, 40], [64, 65, 40]], 21, "std_avenue")
        self.lights("median", part="lamp_double")
        self.stale(["lane", "lamps"])
        self.assert_lamps(self.plan(), "lamps", [(x, 67, 40) for x in range(16, 65, 8)], [-1, 1])

    def test_slots_crossing_and_peer_move(self):
        self.road([[16, 65, 40], [64, 65, 40]], 15, "std_fixture_street")
        self.road([[40, 65, 16], [40, 65, 64]], name="west")
        self.lights("fixtures_left", every=4)
        self.stale(["lane", "lamps", "west"])
        for name, points in slots(self.payloads("lane")[0]).items():
            mouth = range(21, 28) if name.startswith("walk_") else range(22, 27)
            self.assertEqual(set(points), set(range(49)) - set(mouth), name)
        self.assert_lamps(self.plan(), "lamps", [(x, 66, 35) for x in range(16, 65, 4) if x != 40], [1])
        self.road([[52, 65, 16], [52, 65, 64]], name="west")
        self.stale(["lane", "lamps", "west"])
        self.assert_lamps(self.plan(), "lamps", [(x, 66, 35) for x in range(16, 65, 4) if x != 52], [1])

    def test_slots_taper_and_junction(self):
        self.road([[16, 65, 40], [40, 65, 40]], 13, "std_street")
        self.road([[40, 65, 40], [64, 65, 40]], name="west")
        self.stale(["lane", "west"])
        points = slots(self.payloads("lane")[0])
        self.assertEqual(set(points["walk_left"]), set(range(18)) | {20})
        self.assertEqual(set(points["walk_right"]), set(range(18)) | {20})
        self.assertEqual(points["walk_left"][17], ((33, 67, 35), 1))
        self.assertEqual(points["walk_right"][17], ((33, 67, 45), 1))
        self.road([[16, 65, 40], [78, 65, 40]], 13, "std_street")
        self.road([[40, 65, 12], [40, 65, 78]], name="west")
        (self.site / "roads" / "corners.ae").write_text("junction_type rounded { corner = 4 }\n")
        (self.site / "roads" / "meeting.ae").write_text(
            "junction meeting { roads = [lane, west] at = [40, 65, 40] type = rounded }\n")
        self.stale(["lane", "west", "meeting"])
        for name in ("lane", "west"):
            body = self.payloads(name)[0]
            winners = {(x, z) for (x, z), (_, _, use, winner) in columns(body)
                       if winner == name and use != 0}
            for places in slots(body).values():
                self.assertTrue(places)
                self.assertTrue(all((x, z) in winners for (x, _, z), _ in places.values()))
                self.assertNotIn(24 if name == "lane" else 28, places)
        self.plan()

    def test_railing_warnings_follow_the_built_walk_strips(self):
        line = [[12, 65, 40], [89, 65, 40]]
        self.road(line, 13, "std_street")
        self.assertNotIn("The railing leaves", self.solve())
        self.save(terrain.capture("river"))
        self.bents_kit()
        (self.site / "roads" / "settings.ae").write_text("settings urban_infrastructure { clear_over_water = 0 }\n")
        (self.site / "roads" / "arch.ae").write_text(
            'bridge arch { carries = lane type = std_bents in_water = yes kit = "kits/bents.aekit" }\n')
        summary = self.solve()
        for side in ("walk_left", "walk_right"):
            self.assertEqual(summary.count(
                f"Warning. Road lane requests 2 blocks on walk strip {side}. The railing leaves 1 block clear."), 1)
        self.assertEqual(summary.count("The railing leaves"), 2)
        self.assertEqual(self.solve(), summary)

    def test_a_custom_walk_counts_both_rails_on_one_strip(self):
        (self.site / "roads" / "type.ae").write_text(
            "road_type promenade { strips = [{ name = promenade_walk use = walk paint = surface }] }\n")
        self.road([[12, 75, 40], [72, 75, 40]], 5, "promenade", name="path")
        summary = self.solve("path")
        self.assertEqual(summary.count(
            "Warning. Road path requests 5 blocks on walk strip promenade_walk. The railing leaves 3 blocks clear."), 1)

    def test_slots_continue_over_a_handwritten_bridge(self):
        self.save(terrain.capture("river"))
        self.bents_kit()
        (self.site / "roads" / "settings.ae").write_text("settings urban_infrastructure { clear_over_water = 0 }\n")
        self.road([[12, 65, 40], [89, 65, 40]], 15, "std_fixture_street")
        (self.site / "roads" / "arch.ae").write_text(
            'bridge arch { carries = lane type = std_bents in_water = yes kit = "kits/bents.aekit" }\n')
        self.lights("fixtures_right")
        self.stale(["lane", "arch", "lamps"])
        points = slots(self.payloads("lane")[0])["fixtures_right"]
        # The written bridge covers both banks as well as the 32 hanging stations.
        self.assertEqual(points, {i: ((12 + i, 66, 45), 1) for i in range(78)})
        cells, _ = handover(self.payloads("lane")[0])
        self.assertTrue(all(cells[12 + i, 67, 47][2][0] == "minecraft:stone_brick_wall"
                            for i in range(78)))
        plan = self.plan()
        self.assert_lamps(plan, "lamps", [points[i][0] for i in range(0, 78, 8)], [-1])
        self.build(plan)
        self.stale(["lane", "arch", "lamps"])
        self.settled(["lane", "arch", "lamps"])

    def pennants(self):
        site = self.site / "world.ae"
        site.write_text(site.read_text().replace('"roadways"]', '"roadways", "roadways_fixture"]'))
        self.road([[16, 65, 40], [64, 65, 40]], 13, "std_street")
        (self.site / "roads" / "flags.ae").write_text("pennant flags { on = lane slot = walk_left }\n")
        self.solve()
        plan = self.plan()
        self.assertEqual({tuple(c["at"]) for c in planned_cells(plan) if local(c["owner"]["element"]) == "flags"},
                         {(x, 67, 35) for x in range(16, 65)})
        return plan

    def test_slots_generic_part_repeats_only_with_its_direct_binding(self):
        self.build(self.pennants())
        self.stale(["lane"])
        self.assertEqual(set(slots(self.payloads("lane")[0])["walk_left"]), set(range(49)))
        self.settled(["lane", "flags"])

        capture = self.capture()
        put(capture, (16, 67, 35), "bricks")
        self.save(capture)
        self.assertIn("Move the minecraft:bricks", self.solve(stop=True))

    def test_slots_wrong_pennant_host_is_an_obstruction(self):
        self.check_wrong_pennant_host()

    def check_wrong_pennant_host(self):
        self.build(self.pennants())
        self.road([[16, 65, 70], [64, 65, 70]], 13, "std_street", name="other")
        (self.site / "roads" / "flags.ae").write_text("pennant flags { on = other slot = walk_left }\n")
        self.assertIn("Move the minecraft:polished_andesite", self.solve(stop=True))

    def test_slots_wrong_host_through_a_carrier(self):
        self.build(self.pennants())
        self.add_slot_carrier("lane")
        self.solve()
        (self.site / "roads" / "flags.ae").write_text("pennant flags { on = arch slot = parapet }\n")
        self.check_stale_slot_binding()
        self.assertIn("Move the minecraft:polished_andesite", self.solve(stop=True))

    def test_slots_wrong_host_without_headroom(self):
        (self.site / "roads" / "settings.ae").write_text("settings urban_infrastructure { clear_over_road = 0 }\n")
        self.check_wrong_pennant_host()

    def test_slots_wrong_fixture_host_through_a_carrier(self):
        self.road([[16, 65, 40], [64, 65, 40]], 15, "std_fixture_street")
        self.lights("fixtures_left")
        self.stale(["lane", "lamps"])
        self.build(self.plan())
        self.add_slot_carrier("lane")
        self.solve()
        self.bind_to_carrier("lamps")
        self.check_stale_slot_binding()
        self.assertIn("placed by lamps", self.solve(stop=True))

    def test_slots_withhold_new_points_from_an_indirect_carrier(self):
        self.build_posts()
        self.add_slot_carrier("high_street")
        self.bind_to_carrier("posts")
        self.solve("high_street")
        places = slots(self.payloads("high_street")[0])
        self.assertEqual(set(places["curb_left"]), set(range(43)) - {0, 12, 24, 36})

    def check_stale_slot_binding(self):
        event = run(self.ae, self.site, "plan", *self.inputs, expect=1)[-1]
        self.assertIn(("lane", "stale"), [(local(f["name"]), f["cause"]) for f in event["findings"]])

    def add_slot_carrier(self, road):
        self.bents_kit()
        (self.site / "roads" / "arch.ae").write_text(
            f'bridge arch {{ carries = {road} type = std_bents kit = "kits/bents.aekit" }}\n')

    def bind_to_carrier(self, fixture):
        (self.site / "roads" / (fixture + ".ae")).write_text(
            f"fixtures {fixture} {{ carries = arch slot = parapet part = lamp_single every = 8 }}\n")

    def test_slots_wrong_host_over_original_ground(self):
        site = self.site / "world.ae"
        site.write_text(site.read_text().replace('"roadways"]', '"roadways", "roadways_fixture"]'))
        self.road([[16, 64, 40], [64, 64, 40]], 13, "std_street")
        flags = self.site / "roads" / "flags.ae"
        flags.write_text("pennant flags { on = lane slot = curb_left }\n")
        self.solve()
        self.build(self.plan())
        self.assertEqual((16, 65, 36), slots(self.payloads("lane")[0])["curb_left"][0][0])
        footing = ground_writes(self.payloads("lane")[-1])[16, 64, 36][0]
        self.assertEqual("minecraft:grass_block", footing["block"])
        self.road([[16, 64, 70], [64, 64, 70]], 13, "std_street", name="other")
        flags.write_text("pennant flags { on = other slot = curb_left }\n")
        self.assertIn("Move the minecraft:polished_andesite", self.solve(stop=True))

    def test_slots_generic_part_and_opening(self):
        self.pennants()
        self.road([[40, 65, 16], [40, 65, 64]], name="west")
        solved = self.site / "roads" / "data/solved"
        ground = self.site / "roads" / "data/stores" / ROAD_STORE[0]
        files = [solved / f"lane.{member}" for member in ROAD_MEMBERS]
        files.extend(ground / name for name in ROAD_STORE[1])
        before = {path: path.read_bytes() for path in files}
        events = run(self.ae, self.site, "solve", "--stale", *self.inputs, expect=1)
        event = events[-1]
        self.assertEqual(event["event"], "refused")
        self.assertEqual([(f["code"], local(f["name"]), f["cause"]) for f in event["findings"]],
                         [("AE8026", "west", "solver_failed")], event)
        result = event["result"]
        self.assertEqual(result["outcome"], "failed")
        self.assertEqual(result["report"], {"stops": [], "summary": "roads.flags cannot be lowered: unknown_slot."})
        self.assertIsNone(result["edit"])
        self.assertEqual(result["files"], [])
        self.assertFalse(any(e.get("review") for e in events))
        for path, contents in before.items():
            self.assertEqual(path.read_bytes(), contents, path.name)
        self.assertEqual(list(solved.glob("west.*")), [])

        (self.site / "roads" / "flags.ae").unlink()
        self.stale(["lane", "west"])
        points = slots(self.payloads("lane")[0])["walk_left"]
        self.assertEqual(set(points), set(range(49)) - set(range(21, 28)))
        self.plan()

    def test_partial_capture(self):
        capture = self.capture()
        capture["box"].update(cx=0, count_x=1)
        capture["chunks"] = [c for c in capture["chunks"] if c["chunk"][0] == 0]
        self.save(capture)
        for x, missing_y in ((15, 65), (16, 120)):
            with self.subTest(x=x):
                self.road([[x, 65, 16], [x, 65, 39]])
                self.assertEqual(f"The capture misses (16, {missing_y}, 16) for road lane.",
                                 self.solve(stop=True))

    def test_partial_capture_may_miss_a_disjoint_road_but_not_a_withdrawal(self):
        self.road([[12, 65, 12], [25, 65, 12]])
        self.road([[12, 65, 40], [25, 65, 40]], name="west")
        self.stale(["lane", "west"])
        before = self.payloads("west")
        capture = self.capture()
        capture["box"].update(cz=2, count_z=1)
        capture["chunks"] = [c for c in capture["chunks"] if c["chunk"][1] == 2]
        self.save(capture)
        self.solve("west")
        self.assertEqual(self.payloads("west"), before)
        self.road([], extra="remove = yes")
        self.assertEqual("The capture misses (12, 65, 9) for road lane.", self.solve(stop=True))
        self.assertEqual(self.payloads("west"), before)

    def partial_sidewalk_successor(self, center, kind):
        self.road([[12, 65, 40], [25, 65, 40]], 13, "std_street")
        self.solve()
        self.road([[12, 65, 12], [25, 65, 12]], 13, "std_street")
        self.road([[12, 65, center], [48, 65, center]], kind=kind, name="west")
        capture = self.capture()
        capture["box"].update(cx=0, count_x=2)
        capture["chunks"] = [c for c in capture["chunks"] if 0 <= c["chunk"][0] < 2]
        self.save(capture)

    def test_partial_capture_of_a_successor_under_a_former_sidewalk(self):
        self.partial_sidewalk_successor(35, "std_lane")
        self.solve()
        cells, _ = handover(self.payloads("lane")[0])
        self.assertNotIn((20, 66, 35), cells)

    def test_partial_capture_of_a_reversed_successor_with_an_open_end(self):
        self.partial_sidewalk_successor(37, "std_ramp")
        self.road([[48, 65, 37], [12, 65, 37]], kind="std_ramp", name="west")
        self.solve()
        cells, _ = handover(self.payloads("lane")[0])
        self.assertNotIn((20, 66, 34), cells)

    def test_partial_capture_of_a_successor_rim_only_needs_relevant_stations(self):
        self.standing_rail_terrain(lambda x, z: x == 22 and z == 37)
        self.partial_sidewalk_successor(37, "std_ramp")
        self.assertEqual("The capture misses (32, 120, 37) for road lane.", self.solve(stop=True))
        self.road([[12, 65, 37], [48, 65, 37]], name="west")
        self.solve()
        cells, _ = handover(self.payloads("lane")[0])
        self.assertNotIn((20, 66, 34), cells)

    def check_street_settles(self, names, designs):
        originals = {name: (self.site / name).read_bytes() for name in designs}
        self.stale(names)
        self.stale([])
        plan = self.plan()
        cells = planned_cells(plan)
        self.assertEqual({local(cell["owner"]["element"]) for cell in cells if cell["owner"]}, set(names))
        self.build(plan)
        self.stale(names)
        self.stale([])
        self.settled(names)
        for name, original in originals.items():
            self.assertEqual((self.site / name).read_bytes(), original)

    def test_plain_street_settles_with_each_site_declaration(self):
        for uses in ('"roadways"', '"earthworks", "roadways"',
                     '"earthworks", "urban_infrastructure", "roadways"'):
            with self.subTest(uses=uses):
                self.setUp()
                site = self.site / "world.ae"
                site.write_text(site.read_text().replace(
                    '"earthworks", "urban_infrastructure", "roadways"', uses))
                self.road([[16, 65, 40], [78, 65, 40]], 13, "std_street")
                self.check_street_settles(["lane"], ["world.ae", "roads/assembly.ae", "roads/lane.ae"])

    def test_guide_hill_settles_with_and_without_infrastructure_in_uses(self):
        case = CASES["roads"]
        data = terrain.capture("level")
        data["box"] = case.box
        data["chunks"] = [c for c in data["chunks"] if 0 <= c["chunk"][0] < 9 and 0 <= c["chunk"][1] < 4]
        world = json.loads(case.world.read_bytes())
        before = Capture.read("before", data, case.box)
        self.assertFalse(compare(source_capture(world, case.box), before, {})["differences"])
        full = case.site.with_name("world.ae").read_text()
        for declaration in (full.replace('"urban_infrastructure", ', ''), full):
            with self.subTest(uses=declaration):
                self.setUp()
                shutil.copyfile(case.site, self.site / "roads/assembly.ae")
                (self.site / "world.ae").write_text(declaration)
                write_format(self.site)
                for name in ("street.ae", "grade.ae"):
                    shutil.copyfile(case.steps[0].designs[name], self.site / "roads" / name)
                self.save(data)
                self.check_street_settles(["hill", "grade"], ["world.ae", "roads/assembly.ae", "roads/street.ae", "roads/grade.ae"])

    def test_enabling_infrastructure_and_adding_a_bridge_invalidate_the_street(self):
        site = self.site / "world.ae"
        full = site.read_text()
        site.write_text(full.replace('"urban_infrastructure", ', ''))
        self.bents_kit()
        self.road([[12, 80, 40], [78, 80, 40]], 13, "std_street")
        self.solve()
        self.stale([])
        before = self.payloads("lane")
        offer = self.street_offer()
        site.write_text(full)
        with self.assertRaises(ReviewRefused):
            self.accept_street(offer)
        self.assertEqual(self.payloads("lane"), before)
        self.stale(["lane"])
        self.stale([])

        self.road([[12, 65, 60], [78, 65, 60]], 13, "std_street", name="other")
        self.stale(["lane", "other"])
        empty = self.street_offer()
        carrier = self.site / "roads" / "arch.ae"
        original = 'bridge arch { carries = lane type = std_bents kit = "kits/bents.aekit" }\n'
        carrier.write_text(original)
        with self.assertRaises(ReviewRefused):
            self.accept_street(empty)
        offer = self.street_offer()
        checked_review(self.ae, self.site, self.inputs, [offer])
        review = solve_stale(self.ae, self.site, self.inputs)
        self.assertEqual(list(review), ["lane", "arch"])
        review.check()
        before = self.payloads("lane")
        carrier.write_text(original.replace("type = std_bents", "type = std_piers"))
        checked_review(self.ae, self.site, self.inputs, [offer])
        with self.assertRaises(ReviewRefused):
            accept_review(self.site, review)
        for change in ("carries = other", "carries = lane from = 12 to = 56"):
            carrier.write_text(original.replace("carries = lane", change))
            with self.assertRaises(ReviewRefused):
                self.accept_street(offer)
            with self.assertRaises(ReviewRefused):
                accept_review(self.site, review)
            self.assertEqual(self.payloads("lane"), before)
            self.assertFalse((self.site / "roads" / "data/solved/arch.solved").exists())

        carrier.write_text(original)
        self.stale(["lane", "arch"])
        self.stale([])
        self.assertTrue(any(local(cell["owner"]["element"]) == "arch" for cell in planned_cells(self.plan())))
        covered = self.payloads("lane")
        carrier.write_text(original.replace("type = std_bents", "type = std_piers"))
        self.solve()
        self.assertEqual(self.payloads("lane"), covered)

    def street_offer(self):
        offer = run(self.ae, self.site, "solve", "lane", "--component", "roadways",
                    "--solver", "road", *self.inputs)[-1]["result"]
        self.assertEqual(offer["outcome"], "done", offer)
        return offer

    def accept_street(self, offer):
        accept(self.site, offer, "lane", ROAD_MEMBERS, store=ROAD_STORE, guard=(self.ae, self.inputs))

    def bridge_offer(self, name="lane"):
        offer = run(self.ae, self.site, "solve", name, "--component", "roadways",
                    "--solver", "road", *self.inputs)[-1]["result"]
        self.assertEqual(offer["outcome"], "done", offer)
        return offer

    def accept_bridge(self, offer, name="lane"):
        changes = offer["edit"]["documentChanges"]
        self.assertEqual([change["kind"] for change in changes],
                         ["solvedFile", "solvedFile", "solvedFile", "solverStore", "designFile",
                          "solutionBindings", "solveGuard"],
                         offer["report"]["summary"])
        accept(self.site, offer, name, ROAD_MEMBERS, store=ROAD_STORE, guard=(self.ae, self.inputs))
        return (self.site / "roads" / (name + ".ae")).read_text()

    def test_bridge_over_water_is_solved_after_one_acceptance(self):
        self.save(terrain.capture("river"))
        (self.site / "roads" / "settings.ae").write_text("settings urban_infrastructure { clear_over_water = 0 }\n")
        self.road([[12, 65, 40], [89, 65, 40]], extra="bridge_type = std_bents")
        offer = self.bridge_offer()
        self.assertIn("Proposes bridge lane_bridge_23 at stations 23 to 56", offer["report"]["summary"])
        design = self.accept_bridge(offer)
        for member in ("carries = lane", "from_at = [35, 65, 40]", "to_at = [68, 65, 40]",
                       "type = std_bents", "in_water = yes"):
            self.assertIn(member, design)
        self.assertNotIn("max_grade", design)
        self.assertNotIn("kit =", design)
        self.assertEqual(self.rails_on(("lane",)),
                         {(x, 66, z) for x in range(35, 69) for z in (37, 43)})
        rows = pins(solved_payload(self.site, "lane", "formation"))
        self.assertEqual({x for x, z, top, _, _ in rows if z == 37 and top == 64},
                         set(range(12, 36)) | set(range(68, 90)))
        self.stale(["lane_bridge_23"])
        self.plan()
        self.stale([])
        self.assertEqual((self.site / "roads" / "lane.ae").read_text(), design)

        # The upper road's east edge reaches the accepted wall on the standing bank.
        self.road([[32, 70, 12], [32, 70, 64]], name="upper")
        stop = self.solve("upper", stop=True)
        self.assertIn("Raise upper by 1 block to clear the railing of lane", stop)
        self.assertIn("(35, 66, ", stop)
        self.road([[32, 71, 12], [32, 71, 64]], name="upper")
        safe = self.bridge_offer("upper")
        lower = self.site / "roads" / "lane.ae"
        lower.write_text(design.replace("from_at = [35, 65, 40]", "from_at = [36, 65, 40]"))
        with self.assertRaises(ReviewRefused):
            checked_review(self.ae, self.site, self.inputs, [safe])
        lower.write_text(design)
        self.solve("upper")

    def test_bridge_bank_counts_the_ground_replaced_by_its_railing(self):
        for height in (66, 67):
            with self.subTest(height=height):
                self.setUp()
                capture = terrain.capture("river")
                for y in range(65, height + 1):
                    put(capture, (35, y, 37), "dirt")
                self.save(capture)
                (self.site / "roads" / "settings.ae").write_text("settings urban_infrastructure { clear_over_water = 0 }\n")
                self.road([[12, 65, 40], [89, 65, 40]], extra="bridge_type = std_bents")
                (self.site / "roads" / "arch.ae").write_text(
                    "bridge arch { carries = lane from = 23 to = 56 type = std_bents in_water = yes }\n")
                if height == 67:
                    (self.site / "roads" / "grade.ae").write_text(
                        "earthwork grade { areas = [{ box = { min = [20,48,24] max = [42,84,52] } }] "
                        "cut_slope = 1 fill_slope = 2 replant = none fits = [lane] }\n")
                report = self.solve()
                if height == 66:
                    self.assertIn("Cut 2 blocks, all replaced by the deck. No earthwork needed.", report)
                else:
                    self.assertIn("Cut 3 blocks, including 2 replaced by the deck. Needs an earthwork.", report)
                    self.assertIn("The original survey found ground above the deck at (35, 67, 37).", report)
                self.assertIn((35, 66, 37), self.rails_on(("lane",)))

    def test_bridge_bank_rail_passes_to_a_new_keeper(self):
        self.save(terrain.capture("river"))
        (self.site / "roads" / "settings.ae").write_text("settings urban_infrastructure { clear_over_water = 0 }\n")
        line = [[12, 65, 40], [89, 65, 40]]
        self.road(line, name="west")
        bridge = self.site / "roads" / "arch.ae"
        written = "bridge arch { carries = west from = 23 to = 56 type = std_bents in_water = yes }\n"
        bridge.write_text(written)
        self.stale(["west", "arch"])
        self.build(self.plan())
        self.stale(["west", "arch"])
        bridge.write_text(written.replace("carries = west", "carries = east"))
        self.road(line, name="west", extra="remove = yes")
        self.road(line, name="east")
        self.assertIn("Solve east first", self.solve("west", stop=True))
        self.solve("east")
        self.solve("west")
        east, claims = handover(self.payloads("east")[0])
        west, old = handover(self.payloads("west")[0], allow_removed=True)
        self.assertFalse(west or old)
        for x in (35, 68):
            for z in (37, 43):
                at = (x, 66, z)
                self.assertEqual(east[at][0], 0)
                self.assertEqual(east[at][1][0], "minecraft:stone_brick_wall")
                self.assertEqual(claims[at], (0, ("minecraft:air", {})))

    def test_bridge_over_a_lower_road_moves_its_piers(self):
        for line in ([[40, 65, 12], [40, 65, 78]], [[15, 65, 12], [78, 65, 74]]):
            for solved in (False, True):
                with self.subTest(line=line, solved=solved):
                    self.setUp()
                    self.road(line, name="below")
                    self.road([[12, 80, 40], [78, 80, 40]], extra="bridge_type = std_piers")
                    if solved:
                        self.solve("below")
                    offer = self.bridge_offer()
                    summary = offer["report"]["summary"]
                    self.assertIn("is provisional. It uses only the design of below", summary)
                    self.assertIn("The bridge's own solve may move the supports", summary)
                    design = self.accept_bridge(offer)
                    self.assertIn("crosses = [below]", design)
                    # The new bridge also changes the lower road's crossing review.
                    self.stale(["below", "lane_bridge_0"])
                    cells = planned_cells(self.plan())
                    lower = {(c["at"][0], c["at"][2]) for c in cells if local(c["owner"]["element"]) == "below"}
                    piers = {(c["at"][0], c["at"][2]) for c in cells
                             if local(c["owner"]["element"]) == "lane_bridge_0" and c["at"][1] == 70}
                    self.assertTrue(lower and piers)
                    self.assertFalse(lower & piers)
                    self.assertNotIn((36, 40), piers)

    def test_a_refused_bridge_over_a_peer_reports_the_provisional_check(self):
        self.road([[45, 65, 12], [45, 65, 78]], name="below")
        self.road([[12, 80, 40], [78, 80, 40]], extra="bridge_type = fixed")
        (self.site / "roads" / "fixed.ae").write_text(
            "bridge_type fixed { abutments = none supports = [{ part = leg at = 1/2 within = 0 }] }\n")
        summary = self.solve()
        self.assertIn("is provisional. It uses only the design of below", summary)
        self.assertIn("The bridge's own solve may move the supports", summary)
        self.assertIn("cannot stand at stations 0 to 66", summary)
        self.assertNotIn("Proposes bridge", summary)

    def test_a_built_lamp_can_follow_a_street_extended_over_water(self):
        self.save(terrain.capture("river"))
        (self.site / "roads" / "settings.ae").write_text("settings urban_infrastructure { clear_over_water = 0 }\n")
        self.road([[12, 65, 40], [32, 65, 40]], 13, self.full_height_walk())
        self.lights("walk_right")
        self.stale(["lane", "lamps"])
        self.build(self.plan())
        self.road([[12, 65, 40], [89, 65, 40]], 13, "full", extra="bridge_type = std_bents")
        design = self.accept_bridge(self.bridge_offer())
        self.assertIn("bridge lane_bridge_23", design)
        self.stale(["lamps", "lane_bridge_23"])
        self.build(self.plan())
        names = ["lane", "lamps", "lane_bridge_23"]
        self.stale(names)
        self.settled(names)
        self.assertEqual((self.site / "roads" / "lane.ae").read_text(), design)
        self.assertEqual(read(self.capture(), (12, 67, 45))["block"], "minecraft:dark_oak_fence")

    def test_bridge_on_a_path_writes_the_actual_grade(self):
        self.road([[12, 75, 40], [42, 85, 40]], 3, "std_path", extra="bridge_type = std_piers")
        design = self.accept_bridge(self.bridge_offer())
        self.assertIn("max_grade = 1/3", design)
        self.stale(["lane_bridge_0"])
        self.plan()

    def test_bridge_names_are_free_and_repeatable_before_acceptance(self):
        library = "urban_infrastructure:kits/plain_stone.aekit"
        self.road([[12, 80, 40], [78, 80, 40]], extra=f'bridge_type = std_piers bridge_kit = "{library}"')
        (self.site / "roads" / "other.ae").write_text("road_type lane_bridge_0 { strips = "
                                          "[{ name = run use = drive paint = asphalt }] }\n")
        original = (self.site / "roads" / "lane.ae").read_text()
        first = self.bridge_offer()
        second = self.bridge_offer()
        self.assertEqual(first["report"]["summary"], second["report"]["summary"])
        self.assertIn("Proposes bridge lane_bridge_0_2", first["report"]["summary"])
        self.assertEqual((self.site / "roads" / "lane.ae").read_text(), original)
        design = self.accept_bridge(second)
        self.assertIn("bridge lane_bridge_0_2 {", design)
        self.assertIn(f'kit = "{library}"', design.split("bridge lane_bridge_0_2")[1])
        self.stale(["lane_bridge_0_2"])
        self.plan()
        self.stale([])

    def test_bridge_proposal_uses_the_site_kit_through_the_plan(self):
        self.bents_kit()
        self.road([[12, 80, 40], [78, 80, 40]],
                  extra='bridge_type = std_bents bridge_kit = "kits/bents.aekit"')
        design = self.accept_bridge(self.bridge_offer())
        self.assertIn('kit = "kits/bents.aekit"', design.split("bridge lane_bridge_0")[1])
        self.stale(["lane_bridge_0"])
        cells = planned_cells(self.plan())
        self.assertIn("minecraft:bricks", {cell["to"]["block"] for cell in cells
                                          if local(cell["owner"]["element"]) == "lane_bridge_0"})
        self.stale([])

    def test_bridge_kit_reference_changes_even_with_identical_bytes(self):
        library = "urban_infrastructure:kits/plain_stone.aekit"
        line = [[12, 80, 40], [78, 80, 40]]
        self.road(line, extra=f'bridge_type = std_bents bridge_kit = "{library}"')
        first = self.bridge_offer()
        self.assertIn("Proposes bridge lane_bridge_0", first["report"]["summary"])
        copy = self.site / "roads" / "data/kits/copy.aekit"
        copy.parent.mkdir(parents=True, exist_ok=True)
        copy.write_bytes(next(self.site.glob(".ae-world/libraries/*/data/kits/plain_stone.aekit")).read_bytes())
        self.road(line, extra='bridge_type = std_bents bridge_kit = "kits/copy.aekit"')
        with self.assertRaises(ReviewRefused):
            checked_review(self.ae, self.site, self.inputs, [first])
        design = self.accept_bridge(self.bridge_offer())
        self.assertIn('kit = "kits/copy.aekit"', design.split("bridge lane_bridge_0")[1])
        self.stale(["lane_bridge_0"])
        self.plan()
        self.stale([])
        changed = design.replace('bridge_kit = "kits/copy.aekit"', f'bridge_kit = "{library}"')
        (self.site / "roads" / "lane.ae").write_text(changed)
        self.stale(["lane", "lane_bridge_0"])
        self.assertEqual((self.site / "roads" / "lane.ae").read_text(), changed)
        self.plan()
        self.stale([])

    def test_bridge_kit_missing_a_role_refuses_the_trial_and_a_repair_is_guarded(self):
        self.road([[12, 80, 40], [78, 80, 40]],
                  extra='bridge_type = std_bents bridge_kit = "kits/bents.aekit"')
        self.bents_kit()
        kit = self.site / "roads" / "data/kits/bents.aekit"
        kit.write_text(kit.read_text().replace("leg =", "post =").replace("l = leg", "l = post"))
        self.assertIn("the kit bents has no role leg", self.solve())
        self.stale([])
        default = next(self.site.glob(".ae-world/libraries/*/data/kits/plain_stone.aekit"))
        kit.write_bytes(default.read_bytes())
        review = solve_stale(self.ae, self.site, self.inputs, ("lane_bridge_0",))
        self.assertEqual(list(review), ["lane"])
        self.assertIn("Proposes bridge lane_bridge_0", review["lane"]["report"]["summary"])
        kit.write_bytes(default.read_bytes() + b"\n")
        with self.assertRaises(ReviewRefused):
            review.check()
        kit.write_bytes(default.read_bytes())
        self.stale(["lane"], ("lane_bridge_0",))
        detail = self.payloads("lane")[0]
        self.assertEqual(detail[:9], b"AERD\x04\x00\x00\x00\x10")
        self.assertEqual(detail[-36:-4].hex(), sha(default))
        self.stale(["lane_bridge_0"])
        self.plan()
        kit.write_bytes(default.read_bytes() + b"\n")
        self.stale(["lane", "lane_bridge_0"])
        self.stale([])

    def install_changed_bridge_kit(self, change):
        """Install fresh component copies with only the Infrastructure kit changed."""
        folder = self.site
        lock = json.loads((self.site / "world.lock").read_bytes())
        jars = {name: self.site / ".ae-world/components" / (digest[7:] + ".jar")
                for name, digest in lock["components"].items()}
        changed = folder / "urban-infrastructure.jar"
        member = "META-INF/assembly/library/data/kits/plain_stone.aekit"
        with ZipFile(jars["urban_infrastructure"]) as original, ZipFile(changed, "w") as copy:
            kit = original.read(member)
            replacement = change(kit)
            self.assertNotEqual(kit, replacement)
            for entry in original.infolist():
                copy.writestr(entry, replacement if entry.filename == member else original.read(entry))
        jars["urban_infrastructure"] = changed
        root = tempfile.TemporaryDirectory(prefix="roadways-changed-kit-")
        self.addCleanup(root.cleanup)
        site = Path(root.name).resolve()
        copy_headers(self.site, site)
        self.assertEqual(add(self.ae, site, jars.values())["event"], "finished")
        self.site = site
        self.registry, self.snapshot = save_capture(site, terrain.registry(), terrain.capture("level"))
        return kit

    def copy_saved_roads(self, original, names):
        """Keep the original solutions bound to the same paths and elements under the new lock."""
        for name in names:
            design = "roads/" + name + ".ae"
            shutil.copyfile(original / design, self.site / design)
        shutil.copytree(original / "roads/data", self.site / "roads/data")
        table = ".ae-world/bindings/roads.json"
        (self.site / table).parent.mkdir(exist_ok=True)
        shutil.copyfile(original / table, self.site / table)
        self.assertEqual((self.site / table).read_bytes(), (original / table).read_bytes())

    def test_bridge_uses_the_installed_default_even_after_a_library_change(self):
        self.install_changed_bridge_kit(lambda kit: kit + b"\n")
        self.road([[12, 80, 40], [78, 80, 40]], extra="bridge_type = std_bents")
        design = self.accept_bridge(self.bridge_offer())
        self.assertIn("bridge lane_bridge_0", design)
        self.assertNotIn("kit =", design)
        self.stale(["lane_bridge_0"])
        self.plan()

    def test_explicit_bridge_kit_cannot_be_substituted_by_a_changed_default(self):
        kit = self.install_changed_bridge_kit(
            lambda data: data.replace(b"leg =", b"removed_leg =").replace(b"l = leg", b"l = removed_leg"))
        trial = self.site / "roads" / "data/kits/trial.aekit"
        trial.parent.mkdir(parents=True, exist_ok=True)
        trial.write_bytes(kit)
        self.road([[12, 80, 40], [78, 80, 40]], extra="bridge_type = std_bents")
        self.assertIn("has no role leg", self.solve())
        self.road([[12, 80, 40], [78, 80, 40]],
                  extra='bridge_type = std_bents bridge_kit = "kits/trial.aekit"')
        design = self.accept_bridge(self.bridge_offer())
        self.assertIn('kit = "kits/trial.aekit"', design.split("bridge lane_bridge_0")[1])
        self.stale(["lane_bridge_0"])
        self.plan()
        self.stale([])

    def test_default_bridge_kit_change_preserves_an_ordinary_road(self):
        self.road([[20, 65, 20], [35, 65, 20]])
        self.road([[20, 80, 40], [35, 80, 40]], name="second", extra="bridge_type = std_bents")
        self.stale(["lane", "second"], ("second_bridge_0",))
        self.stale(["second_bridge_0"])
        self.stale([])
        original = self.site
        self.install_changed_bridge_kit(lambda kit: kit + b"\n")
        self.copy_saved_roads(original, ("lane", "second"))
        self.stale(["second", "second_bridge_0"])
        self.stale([])

    def test_bridge_end_places_must_resolve_to_the_trial_stations(self):
        (self.site / "roads" / "fixed.ae").write_text(
            "bridge_type fixed { abutments = none supports = [{ part = leg every = 8 }] }\n")
        self.road([[32, 80, 12], [52, 80, 12], [52, 80, 52], [12, 80, 52],
                   [12, 80, 12], [32, 80, 12]], radius=[7, 7, 7, 7], extra="bridge_type = fixed")
        summary = self.solve()
        self.assertIn("stations 0 to 160", summary)
        self.assertIn("end places resolve to stations 0 and 0", summary)
        self.assertNotIn("Proposes bridge", summary)
        self.stale([])

    def test_only_the_unambiguous_bridge_joins_the_guarded_review(self):
        self.save(terrain.capture("river"))
        (self.site / "roads" / "settings.ae").write_text("settings urban_infrastructure { clear_over_water = 0 }\n")
        self.road([[35, 65, 12], [35, 65, 52], [80, 65, 52], [80, 65, 32], [35, 65, 32]],
                  radius=[6, 6, 6], extra="bridge_type = std_bents")
        offer = self.bridge_offer()
        summary = offer["report"]["summary"]
        self.assertIn("Proposes bridge lane_bridge_36 at stations 36 to 73", summary)
        self.assertIn("end places resolve to stations 117 and 20", summary)
        design = self.accept_bridge(offer)
        self.assertIn("bridge lane_bridge_36", design)
        self.assertNotIn("bridge lane_bridge_117", design)
        self.stale(["lane_bridge_36"])
        self.stale([])

    def test_bridge_type_changes_make_a_refusal_and_a_placement_stale(self):
        self.road([[12, 80, 40], [78, 80, 40]], extra="bridge_type = fixed")
        type_file = self.site / "roads" / "fixed.ae"
        type_file.write_text("bridge_type fixed { supports = [{ part = leg at = 1/2 within = 0 }] }\n")
        guard = self.site / "roads" / "pier.ae"
        guard.write_text("protection pier { box = { min = [45,65,40] max = [45,80,40] } allows = [lane] }\n")
        self.assertIn("protected box", self.solve())
        self.stale([])
        type_file.write_text(type_file.read_text().replace("1/2", "1/3"))
        self.assertIn("Proposes bridge", self.stale(["lane"], ("lane_bridge_0",))["lane"])
        self.stale(["lane_bridge_0"])
        self.plan()
        design = (self.site / "roads" / "lane.ae").read_text()
        type_file.write_text(type_file.read_text().replace("1/3", "2/3"))
        self.assertIn("Covered by an existing bridge", self.stale(["lane", "lane_bridge_0"])["lane"])
        self.assertEqual((self.site / "roads" / "lane.ae").read_text(), design)
        self.plan()

    def test_bridge_cover_guards_the_deck_offer_across_design_files(self):
        self.road([[12, 80, 40], [78, 80, 40]], extra="bridge_type = std_piers")
        self.bents_kit()
        design = self.site / "roads" / "engines.ae"
        offer = self.bridge_offer()
        self.assertIn("Proposes bridge lane_bridge_0", offer["report"]["summary"])
        checked_review(self.ae, self.site, self.inputs, [offer])
        design.write_text('bridge custom { carries = lane from_at = [12,80,40] to_at = [78,80,40] '
                          'type = std_bents kit = "kits/bents.aekit" }\n')
        with self.assertRaises(ReviewRefused):
            checked_review(self.ae, self.site, self.inputs, [offer])
        covered = self.solve()
        self.assertNotIn("Proposes bridge", covered)
        self.assertNotIn("Needs a bridge", covered)
        self.assertIn("Covered by an existing bridge", covered)
        self.assertNotIn("bridge custom", (self.site / "roads" / "lane.ae").read_text())
        design.unlink()
        deleted = self.stale(["lane"], ("lane_bridge_0",))["lane"]
        self.assertIn("Proposes bridge lane_bridge_0", deleted)
        self.assertIn("Covered by an existing bridge", self.solve())
        self.stale(["lane_bridge_0"])
        self.plan()
        for file in (self.site / "roads" / "data/solved").glob("lane_bridge_0.*"):
            file.unlink()
        self.road([[12, 80, 40], [78, 80, 40]], extra="structures = none bridge_type = std_piers")
        self.assertNotIn("Proposes bridge", self.solve())
        self.assertIn("Needs a bridge", self.solve())

    def test_invalid_carried_members_cannot_hide_the_need_for_a_bridge(self):
        self.road([[12, 80, 40], [78, 80, 40]], extra="bridge_type = std_piers")
        self.bents_kit()
        design = self.site / "roads" / "arch.ae"
        text = 'bridge arch { carries = lane type = std_bents kit = "kits/bents.aekit" }\n'
        design.write_text(text)
        offer = self.bridge_offer()
        self.assertIn("Covered by an existing bridge", offer["report"]["summary"])
        for member in ("path = [[12,80,40],[78,80,40]]", "radius = []"):
            with self.subTest(member=member):
                design.write_text(text.replace("carries", member + " carries"))
                with self.assertRaises(ReviewRefused):
                    checked_review(self.ae, self.site, self.inputs, [offer])
                summary = self.bridge_offer()["report"]["summary"]
                self.assertIn("Check bridge arch", summary)
                self.assertIn("Needs a bridge", summary)
                self.assertIn("Proposes bridge lane_bridge_0", summary)

    def test_new_bridge_sees_a_protection_that_allows_the_road(self):
        (self.site / "roads" / "fixed.ae").write_text(
            "bridge_type fixed { supports = [{ part = leg at = 1/2 within = 0 long = 1 wide = 1 "
            "footing = footing }] }\n")
        self.road([[12, 80, 40], [78, 80, 40]], extra="bridge_type = fixed")
        guard = self.site / "roads" / "pier.ae"
        guard.write_text("protection pier { box = { min = [45,65,40] max = [45,80,40] } allows = [lane] }\n")
        summary = self.solve()
        self.assertIn("At station 33, a support would enter a protected box", summary)
        self.assertNotIn("bridge lane_bridge", (self.site / "roads" / "lane.ae").read_text())
        guard.write_text(guard.read_text().replace("45,", "47,"))
        offer = solve_stale(self.ae, self.site, self.inputs, ("lane_bridge_0",))
        self.assertEqual(list(offer), ["lane"])
        self.assertIn("Proposes bridge lane_bridge_0", offer["lane"]["report"]["summary"])
        guard.write_text(guard.read_text().replace("47,", "45,"))
        with self.assertRaises(ReviewRefused):
            offer.check()
        guard.unlink()
        self.stale(["lane"], ("lane_bridge_0",))
        self.stale(["lane_bridge_0"])
        cells = planned_cells(self.plan())
        self.assertTrue(any(c["at"] == [45, 70, 40] and local(c["owner"]["element"]) == "lane_bridge_0"
                            for c in cells))

        # Check the accepted bridge independently against the same road-only allowance.
        guard.write_text("protection pier { box = { min = [45,65,40] max = [45,79,40] } allows = [lane] }\n")
        result = run(self.ae, self.site, "solve", "lane_bridge_0", "--component", "urban_infrastructure",
                     "--solver", "bridge", *self.inputs, expect=1)[-1]["result"]
        self.assertEqual(result["outcome"], "stopped")
        self.assertIn("station 33", result["report"]["summary"])
        self.assertIn("protect", result["report"]["summary"])

    def test_a_surrendered_hanging_run_needs_no_bridge_of_its_own(self):
        line = [[12, 72, 20], [30, 72, 20]]
        self.road(line, name="west", extra="bridge_type = std_piers")
        self.road(line, name="east", extra="bridge_type = std_piers")
        summary = self.solve("west")
        self.assertIn("This road holds no columns here", summary)
        self.assertNotIn("Needs a bridge", summary)
        self.assertNotIn("Proposes bridge", summary)
        self.assertTrue(all(row[3] == "east" for _, row in columns(self.payloads("west")[0])))
        offer = self.bridge_offer("east")
        self.assertIn("Proposes bridge east_bridge_0", offer["report"]["summary"])
        design = self.accept_bridge(offer, "east")
        self.assertIn("carries = east", design)
        self.assertNotIn("beside", design)
        self.assertNotIn("bridge west_bridge", (self.site / "roads" / "west.ae").read_text())

    def test_bridge_crossing_advice_in_both_directions(self):
        self.road([[12, 80, 40], [78, 80, 40]], name="upper")
        bridge = self.site / "roads" / "arch.ae"
        self.bents_kit()
        text = 'bridge arch { carries = upper from = 12 to = 56 type = std_bents kit = "kits/bents.aekit" }\n'
        bridge.write_text(text)
        for line in ([[40, 65, 12], [40, 65, 78]], [[15, 65, 12], [78, 65, 74]]):
            with self.subTest(line=line):
                self.road(line, name="lower")
                for road in ("upper", "lower"):
                    self.assertIn("Add lower to crosses of bridge arch.", self.solve(road))
                self.assertEqual(bridge.read_text(), text)
                bridge.write_text(text.replace("to = 56", "to = 56 crosses = [lower]"))
                for road in ("upper", "lower"):
                    self.assertNotIn("Add lower", self.solve(road))
                bridge.write_text(text)

    def freeway_ramp_viaduct(self, extra="", below_end=52):
        """A ramp takes the freeway shoulder, then bends away. Only the street passes below."""
        self.road([[12, 80, 40], [84, 80, 40]], 13, "std_freeway", name="freeway",
                  extra=extra)
        self.road([[12, 80, 46], [32, 80, 46], [76, 80, 70]], 7, "std_ramp",
                  radius=[16], name="ramp", extra=extra)
        self.road([[62, 65, 12], [62, 65, below_end]], name="below")

    def test_paired_ramps_taper_at_the_shared_lead(self):
        for mirror in (False, True):
            with self.subTest(mirror=mirror):
                self.setUp()
                self.road([[8, 80, 48], [88, 80, 48]], 13, "std_freeway", name="main")
                for name, side in (("left", -1), ("right", 1)):
                    points = [[24, 80, 48 + side * 5], [48, 80, 48 + side * 5],
                              [80, 80, 48 + side * 32]]
                    if mirror:
                        points = [[96 - x, y, z] for x, y, z in points[::-1]]
                    self.road(points, 7, "std_ramp", radius=[16], name=name)
                names = ("main", "left", "right")
                self.stale(sorted(names))
                rails = self.rails_on(names)
                for station in range(9):
                    x = 72 - station if mirror else 24 + station
                    edge = 6 + station // 4
                    self.assertEqual({z for a, y, z in rails if a == x and y == 81},
                                     {48 - edge, 48 + edge}, (x, station))

    def test_merge_at_a_straight_waypoint(self):
        ramp = [[24, 80, 53], [25, 80, 53], [48, 80, 53], [80, 80, 80]]
        for reverse in (False, True):
            with self.subTest(reverse=reverse):
                self.setUp()
                self.road([[8, 80, 48], [24, 80, 48], [88, 80, 48]], 13, "std_freeway", name="main")
                self.road(ramp[::-1] if reverse else ramp, 7, "std_ramp",
                          radius=[16, 0] if reverse else [0, 16], name="ramp")
                self.stale(["main", "ramp"])
                rails = self.rails_on(("main", "ramp"))
                for x in range(24, 33):
                    self.assertEqual({z for a, y, z in rails if a == x and y == 81},
                                     {42, 54 + (x - 24) // 4})

    def build_parallel_ramp(self, direction, grade_end, tip):
        self.road([[32, 85, 4], [32, 84, grade_end], [32, 84, 91]], 19, "std_freeway", name="main")
        line = [[32 + x, 84, tip + z] for x, z in ((8, 0), (8, 32), (28, 64))][::direction]
        self.road(line, 7, "std_ramp", radius=[16], name="ramp")
        names = ["main", "main_bridge_0", "ramp", "ramp_bridge_0"]
        for name, beside in (("main", ""), ("ramp", "beside = [main_bridge_0]")):
            (self.site / "roads" / (name + "_bridge_0.ae")).write_text(
                f"bridge {name}_bridge_0 {{ carries = {name} type = std_piers {beside} }}\n")
        self.stale(names)
        self.stale([])
        plan = self.plan()
        self.build(plan)
        self.check_parallel_edges([plan], ("main", "ramp"), tip)
        return line, names, plan

    def test_wide_parallel_ramp(self):
        for direction in (1, -1):
            with self.subTest(direction=direction):
                self.setUp()
                # The ramp starts at the freeway grade waypoint.
                line, names, plan = self.build_parallel_ramp(direction, 22, 22)
                self.stale(names)
                self.stale([])
                self.settled(names)
                self.road(line, 7, "std_ramp", radius=[16], name="ramp", extra="remove = yes")
                bridge = self.site / "roads" / "ramp_bridge_0.ae"
                bridge.write_text(bridge.read_text().replace("type = std_piers", "type = std_piers remove = yes"))
                self.stale(names)
                self.stale([])
                withdrawal = self.plan(["main_bridge_0"])
                self.build(withdrawal)
                self.check_parallel_edges([plan, withdrawal], ("main",), 22)

    def test_grade_steps_inside_a_parallel_ramp(self):
        for direction in (1, -1):
            with self.subTest(direction=direction):
                self.setUp()
                self.build_parallel_ramp(direction, 50, 15)

    def check_parallel_edges(self, plans, roads, tip):
        """Compare the applied paving and walls to all solved road writes, including the last split."""
        from gate_edges import open_edges, paving

        data = self.capture()
        capture = Capture.read(self.snapshot, data, data["box"])
        cells = [cell for plan in plans for cell in planned_cells(plan)]
        deck = paving(capture, cells)
        # The Engine connects adjacent wall blocks when lowering. Compare their final states
        # against the plan and their positions against the solved railings.
        latest = {tuple(cell["at"]): cell for cell in cells}
        walls = {at for at, cell in latest.items()
                 if cell["kind"] != "clear" and (cell.get("owner") or {}).get("role") == "roadways:body"}
        self.assertEqual(walls, self.rails_on(roads))
        for at in walls:
            cell = latest[at]
            self.assertEqual(capture.at(at), cell["from"] if cell["kind"] == "confirm" else cell["to"])
        expected = {}
        for name in roads:
            writes, _ = handover(self.payloads(name)[0])
            for at, (action, _, (block, _)) in writes.items():
                if action == 0:
                    self.assertNotIn(at, expected)
                    expected[at] = block
        self.assertEqual({at: capture.at(at)["block"] for at in expected}, expected)
        gaps = list(open_edges(capture, deck, terrain.registry()["blocks"]))
        # Only the unconnected sample ends remain open. The ramp ends on a slant.
        self.assertFalse([gap for gap in gaps if not (
            gap["road"] == "main" and gap["at"][2] in (4, 91)
            or gap["road"] == "ramp" and gap["at"][2] >= tip + 61)], gaps)
        tops = {(x, z): y for x, y, z in sorted(deck)}
        if "ramp" in roads:
            for station in range(8):
                edge = 41 + station // 4
                z = tip + station
                self.assertIn((edge, tops[edge, z] + 1, z), walls)
                self.assertEqual(capture.at((edge + 1, 84, tip + station))["block"], "minecraft:air")
            self.assertEqual(capture.at((42, 85, tip + 42))["block"], "minecraft:stone_brick_wall")
            for z in range(tip + 8, tip + 42):
                for x in range(38, 43):
                    self.assertIn((x, z), tops)
                    self.assertNotIn((x, tops[x, z] + 1, z), walls)
        else:
            for z in range(tip, tip + 43):
                self.assertIn((41, tops[41, z] + 1, z), walls)
                self.assertEqual(capture.at((42, 84, z))["block"], "minecraft:air")

    def test_split_tip_closes_in_both_directions(self):
        for side, direction in product((-1, 1), repeat=2):
            with self.subTest(side=side, direction=direction):
                self.setUp()
                main = [[48, 80, 2], [48, 80, 93]]
                ramp = [[48 + side * x, 80, 48 + direction * (z - 43)]
                        for x, z in ((5, 0), (5, 32), (22, 64))]
                self.road(main, 13, "std_freeway", name="main")
                self.road(ramp[::direction], 7, "std_ramp", radius=[16], name="ramp")
                names = ["main", "main_bridge_0", "ramp", "ramp_bridge_0"]
                for name, beside in (("main", ""), ("ramp", "beside = [main_bridge_0]")):
                    (self.site / "roads" / (name + "_bridge_0.ae")).write_text(
                        f"bridge {name}_bridge_0 {{ carries = {name} type = std_piers {beside} }}\n")
                self.stale(names)
                self.stale([])
                plan = self.plan()
                actual = {tuple(cell["at"]): cell for cell in planned_cells(plan)}
                tip = (48 + side * 7, 81, 48)
                self.assertEqual(actual[tip]["to"]["block"], "minecraft:stone_brick_wall")
                self.assertEqual(local(actual[tip]["owner"]["element"]), "ramp")
                gap = (tip[0], 80, 48 + direction)
                joined = (tip[0], 81, 48 - direction)
                self.assertNotIn(gap, actual)
                self.assertNotIn(joined, actual)
                walls = [tip]
                for x in (6, 8):
                    wall = (48 + x * side, 81, 48 + direction)
                    walls.append(wall)
                    self.assertEqual(actual[wall]["to"]["block"], "minecraft:stone_brick_wall")
                self.build(plan)
                self.stale(names)
                self.stale([])
                self.settled(names)
                capture = self.capture()
                for wall in walls:
                    self.assertEqual(read(capture, wall)["block"], "minecraft:stone_brick_wall")
                for opening in (gap, joined):
                    self.assertEqual(read(capture, opening)["block"], "minecraft:air")
                self.road(ramp[::direction], 7, "std_ramp", radius=[16], name="ramp", extra="remove = yes")
                bridge = self.site / "roads" / "ramp_bridge_0.ae"
                bridge.write_text(bridge.read_text().replace("type = std_piers", "type = std_piers remove = yes"))
                self.stale(names)
                self.stale([])
                self.build(self.plan(["main_bridge_0"]))
                capture = self.capture()
                for x in (7, 8):
                    for z in (48, 48 + direction):
                        for y in (80, 81):
                            self.assertEqual(read(capture, (48 + x * side, y, z))["block"], "minecraft:air")
                self.assertEqual(read(capture, (48 + 6 * side, 81, 48))["block"],
                                 "minecraft:stone_brick_wall")

    def test_merged_lead_plan_and_withdrawal(self):
        main = [[8, 80, 48], [88, 80, 48]]
        ramp = [[24, 80, 53], [48, 80, 53], [80, 80, 80]]
        self.road(main, 13, "std_freeway", name="main")
        self.road(ramp, 7, "std_ramp", radius=[16], name="ramp")
        for name, beside in (("main", ""), ("ramp", "beside = [main_bridge_0]")):
            (self.site / "roads" / (name + "_bridge_0.ae")).write_text(
                f"bridge {name}_bridge_0 {{ carries = {name} type = std_piers {beside} }}\n")
        names = ["main", "main_bridge_0", "ramp", "ramp_bridge_0"]
        self.stale(names)
        self.stale([])
        plan = self.plan()
        actual = {tuple(cell["at"]): cell for cell in planned_cells(plan)}
        for x in range(24, 33):
            edge = 54 + (x - 24) // 4
            self.assertEqual(actual[x, 81, edge]["to"]["block"], "minecraft:stone_brick_wall")
            self.assertNotIn((x, 80, edge + 1), actual)
            self.assertEqual(local(actual[x, 80, edge]["owner"]["element"]),
                             local(actual[x, 81, edge]["owner"]["element"]))
        self.assertEqual(len(actual), len(planned_cells(plan)))
        self.build(plan)
        self.stale(names)
        self.stale([])
        self.settled(names)
        moved = [[x + 4, y, z] for x, y, z in ramp]
        self.road(moved, 7, "std_ramp", radius=[16], name="ramp")
        self.stale(names)
        self.stale([])
        self.build(self.plan(["main_bridge_0"]))
        self.stale(names)
        self.stale([])
        self.settled(names)
        capture = self.capture()
        for x in range(28, 37):
            edge = 54 + (x - 28) // 4
            self.assertEqual(read(capture, (x, 81, edge))["block"], "minecraft:stone_brick_wall")
            self.assertEqual(read(capture, (x, 80, edge + 1))["block"], "minecraft:air")
        self.road(moved, 7, "std_ramp", radius=[16], name="ramp", extra="remove = yes")
        bridge = self.site / "roads" / "ramp_bridge_0.ae"
        bridge.write_text(bridge.read_text().replace("type = std_piers", "type = std_piers remove = yes"))
        self.stale(names)
        self.stale([])
        self.build(self.plan(["main_bridge_0"]))
        self.stale(names)
        self.stale([])
        self.settled(names)
        capture = self.capture()
        for x in range(24, 37):
            self.assertEqual(read(capture, (x, 81, 54))["block"], "minecraft:stone_brick_wall")
            for z in (55, 56):
                self.assertEqual(read(capture, (x, 80, z))["block"], "minecraft:air")
                self.assertEqual(read(capture, (x, 81, z))["block"], "minecraft:air")

    def test_short_merge_closes_the_exposed_end(self):
        (self.site / "roads" / "types.ae").write_text('''road_type short {
  taper = 1
  rank = 1
  strips = [
    { name = left use = edge width = 1 paint = edge },
    { name = traffic use = drive paint = asphalt },
    { name = right use = edge width = 1 paint = edge }
  ]
}
''')
        self.road([[8, 80, 48], [24, 80, 48], [88, 80, 48]], 13, "std_freeway", name="main")
        self.road([[24, 80, 53], [48, 80, 53], [80, 80, 80]], 7, "short",
                  radius=[16], name="ramp")
        self.stale(["main", "ramp"])
        rails = self.rails_on(("main", "ramp"))
        self.assertTrue({(24, 81, 55), (24, 81, 56)} <= rails)
        self.assertFalse({(24, 81, z) for z in range(49, 54)} & rails)

    def slanted_merge(self, taper, main, ramp, radius=None):
        (self.site / "roads" / "types.ae").write_text(f"""road_type slant {{
  taper = {taper}
  rank = 1
  strips = [
    {{ name = left use = edge width = 1 paint = edge }},
    {{ name = traffic use = drive paint = asphalt }},
    {{ name = right use = edge width = 1 paint = edge }}
  ]
}}
""")
        self.road(main, 13, "std_freeway", name="main")
        self.road(ramp, 7, "slant", name="ramp", radius=radius)
        self.stale(["main", "ramp"])
        rails = self.rails_on(("main", "ramp"))
        paving = set()
        for name in ("main", "ramp"):
            cells, _ = handover(self.payloads(name)[0])
            for at, (action, _, _) in cells.items():
                if not action and at[1] == 80:
                    self.assertNotIn(at, paving)
                    paving.add(at)
        return paving, rails

    def check_merge_faces(self, paving, rails, near_end):
        for x, y, z in paving:
            if near_end(x, z) and any((x + dx, y, z + dz) not in paving
                                      for dx, dz in ((1, 0), (0, 1), (-1, 0), (0, -1))):
                self.assertIn((x, 81, z), rails)

    def test_diagonal_merge_guards_the_exposed_end(self):
        for taper in (1, 8):
            with self.subTest(taper=taper):
                self.setUp()
                paving, rails = self.slanted_merge(
                    taper, [[8, 80, 8], [56, 80, 56]], [[24, 80, 31], [64, 80, 71]])
                self.check_merge_faces(paving, rails, lambda x, z: 54 <= x + z <= 67 and z - x >= 9)
                self.assertNotIn((24, 81, 31), rails)
                self.assertEqual((22, 80, 33) in paving, taper == 1)

    def test_short_cap_leaves_the_returning_ramp_open(self):
        ramp = [[24, 80, 53], [60, 80, 53], [60, 80, 90], [8, 80, 90]]
        for reverse in (False, True):
            with self.subTest(reverse=reverse):
                self.setUp()
                paving, rails = self.slanted_merge(
                    1, [[8, 80, 48], [88, 80, 48]], ramp[::-1] if reverse else ramp, radius=[16, 16])
                self.assertTrue({(24, 81, 55), (24, 81, 56)} <= rails)
                for x, center in ((24, 53), (8, 90)):
                    for z in range(center - 2, center + 1):
                        self.assertIn((x, 80, z), paving)
                        self.assertNotIn((x, 81, z), rails)
                self.assertEqual({z for x, y, z in rails if x == 8 and y == 81 and z > 80}, {87, 93})

    def test_rounded_slanted_lead_guards_both_written_directions(self):
        ramp = [[31, 80, 25], [60, 80, 39], [81, 80, 69]]
        for far in ([88, 80, 48], [168, 80, 88]):
            main = [[8, 80, 8], far]
            for reverse_main, reverse_ramp in product((False, True), repeat=2):
                for taper in (1, 8):
                    with self.subTest(far=far, reverse_main=reverse_main, reverse_ramp=reverse_ramp, taper=taper):
                        self.setUp()
                        if far[0] > 95:
                            capture = self.capture()
                            capture["box"].update(count_x=14, count_z=8)
                            capture["chunks"] = [terrain.chunk(x, z, lambda *_: (64, None))
                                                 for z in range(-1, 7) for x in range(-1, 13)]
                            self.save(capture)
                            site = self.site / "roads/assembly.ae"
                            site.write_text(site.read_text().replace("95, 120, 95", "191, 120, 95"))
                        paving, rails = self.slanted_merge(
                            taper, main[::-1] if reverse_main else main,
                            ramp[::-1] if reverse_ramp else ramp, radius=[16])
                        self.check_merge_faces(paving, rails, lambda x, z: 28 <= x <= 40 and z >= 25)
                        self.assertNotIn((31, 81, 25), rails)
                        self.assertEqual((30, 80, 27) in paving, taper == 1)
                        self.assertIn((81, 80, 69), paving)
                        self.assertNotIn((81, 81, 69), rails)

    def test_merge_stops_where_the_freeway_bends_away(self):
        self.road([[8, 80, 20], [80, 80, 20], [80, 80, 88]], 13, "std_freeway",
                  radius=[48], name="freeway")
        self.road([[8, 80, 15], [72, 80, 15]], 7, "std_ramp", name="ramp")
        self.stale(["freeway", "ramp"])
        rails = self.rails_on(("freeway", "ramp"))
        cells, _ = handover(self.payloads("ramp")[0])
        for x in range(64, 73):
            self.assertEqual({z for a, y, z in cells if a == x and y == 80}, set(range(12, 19)))
            self.assertTrue({(x, 81, 12), (x, 81, 18)} <= rails)

    def test_freeway_ramp_viaduct(self):
        self.freeway_ramp_viaduct()
        self.stale(["below", "freeway", "ramp"])
        names = ("freeway", "ramp")
        saved = defaultdict(list)
        bases = {}
        for name in names:
            detail, formation, *_ = self.payloads(name)
            self.assertFalse(pins(formation))
            for place, row in columns(detail):
                saved[place].append(row)
            cells, claims = handover(detail)
            bases[name] = {at for at, (action, _, _) in cells.items() if action == 0 and at[1] == 80}
            self.assertTrue(bases[name] <= claims.keys())

        # Drive wins over shoulder. The freeway wins ties on both strips.
        rank = {"freeway": 4, "ramp": 3}
        expected = {name: set() for name in names}
        for (x, z), rows in saved.items():
            owner = min(rows, key=lambda row: (row[2], -rank[row[0]]))[0]
            self.assertEqual({row[3] for row in rows}, {owner}, (x, z))
            expected[owner].add((x, 80, z))
        self.assertEqual(bases, expected)
        self.assertEqual({z for x, _, z in bases["freeway"] if x == 20}, set(range(34, 46)))
        self.assertEqual({z for x, _, z in bases["ramp"] if x == 20}, set(range(46, 50)))

        # The installed worker checks the actual lowered spans before accepting a road.
        # Without carriers the plan reports each entire hanging stretch separately.
        event = run(self.ae, self.site, "plan", *self.inputs)[-1]
        spans = [f for f in event["findings"] if f["code"] == "AE4173"]
        self.assertEqual([local(f["name"]) for f in spans], list(names))
        for finding, last in zip(spans, (72, 88)):
            name = local(finding["name"])
            self.assertTrue(finding["message"].endswith(f"stations 0 to {last}"))
            self.assertEqual(len(finding["cells"]) + finding.get("cells_omitted", 0), len(bases[name]))
            self.assertTrue({tuple(at) for at in finding["cells"]} <= bases[name])

        rails = self.rails_on(names)
        self.assertTrue({(x, 81, 34) for x in range(12, 85)} <= rails)
        self.assertTrue({(x, 81, 49) for x in range(12, 32)} <= rails)
        self.assertTrue({(x, 81, 46) for x in range(42, 85)} <= rails)
        self.assertIn((42, 81, 48), rails)
        # Every shoulder on the separated ramp, including the far side of the bend, is guarded.
        for (x, z), rows in saved.items():
            if (x >= 42 or z >= 49) and rows[0][2] == 1:
                self.assertIn((x, 81, z), rails)
        # A diagonal rail can sit one cell behind an exposed face to join its neighbors.
        for x, _, z in rails:
            self.assertEqual(len(saved[x, z]), 1, (x, z))
            self.assertEqual(saved[x, z][0][2], 1, (x, z))
            self.assertTrue(any((x + dx, z + dz) not in saved
                                for dx in (-1, 0, 1) for dz in (-1, 0, 1)), (x, z))
        for x in range(12, 42):
            self.assertFalse({(x, 81, z) for z in range(43, 48)} & rails)

    def test_freeway_ramp_bridge_crossings(self):
        self.freeway_ramp_viaduct("bridge_type = std_piers")
        self.solve("below")
        message = self.solve("ramp")
        self.assertIn("Write the adjoining bridge on freeway first", message)
        self.assertNotIn("Proposes bridge", message)
        main = self.accept_bridge(self.bridge_offer("freeway"), "freeway")
        self.assertNotIn("beside", main)
        self.assertIn("crosses = [below]", main)
        self.accept_bridge(self.bridge_offer("ramp"), "ramp")
        pending = ("freeway", "freeway_bridge_0", "ramp", "ramp_bridge_0")
        reports = self.stale(["below", *pending[:-1]], pending)
        self.assertIn("Proposes bridge ramp_bridge_0 at stations 0 to 88", reports["ramp"])
        ramp = (self.site / "roads" / "ramp.ae").read_text()
        self.assertIn("beside = [freeway_bridge_0]", ramp)
        self.assertNotIn("crosses", ramp)
        self.assertEqual((self.site / "roads" / "freeway.ae").read_text(), main)
        self.stale(list(pending))
        self.stale([])
        self.check_built_viaduct(["freeway", "ramp"], below=["below"])

    def test_ramp_crosses_the_freeway_only_when_above_it(self):
        self.road([[12, 70, 40], [84, 70, 40]], 13, "std_freeway", name="freeway")
        self.road([[40, 82, 12], [40, 82, 78]], 7, "std_ramp", name="ramp",
                  extra="bridge_type = std_piers")
        ramp = self.accept_bridge(self.bridge_offer("ramp"), "ramp")
        self.assertIn("crosses = [freeway]", ramp)
        self.assertNotIn("beside", ramp)

    def test_unreadable_neighbor_leaves_the_road_and_allows_a_handwritten_bridge(self):
        self.check_handwritten_ramp(52, "beside = [freeway_bridge_0]")

    def test_unreadable_neighbor_also_names_the_road_under_the_ramp(self):
        self.check_handwritten_ramp(78, "crosses = [below] beside = [freeway_bridge_0]")

    def check_handwritten_ramp(self, below_end, members):
        self.freeway_ramp_viaduct("bridge_type = std_piers", below_end=below_end)
        first = self.accept_bridge(self.bridge_offer("freeway"), "freeway")
        self.assertIn("crosses = [below]", first)
        offer = self.bridge_offer("ramp")
        summary = offer["report"]["summary"]
        self.assertIn("Proposes road member bridges = [freeway_bridge_0] on ramp", summary)
        self.assertIn("Cannot check supports for bridge std_piers at stations 0 to 88", summary)
        self.assertIn("freeway_bridge_0 is not named by this road", summary)
        self.assertIn(f"bridge by hand with {members} and solve the bridge", summary)
        self.assertNotIn("Proposes bridge", summary)

        # Decline the reference edit and take the handwritten path instead.
        self.assertNotIn("bridges =", (self.site / "roads" / "ramp.ae").read_text())
        bridge = self.site / "roads" / "span.ae"
        written = ("bridge ramp_arch { carries = ramp type = std_piers "
                   f"from = 0 to = 88 {members} }}\n")
        bridge.write_text(written)
        review = solve_stale(self.ae, self.site, self.inputs)
        self.assertIn("ramp_arch", review)
        accept_review(self.site, review)
        self.stale([])
        cells = planned_cells(self.plan())
        for name in ("freeway_bridge_0", "ramp_arch"):
            self.assertTrue(any(local(cell["owner"]["element"]) == name for cell in cells))
        self.assertEqual(bridge.read_text(), written)
        self.assertEqual((self.site / "roads" / "freeway.ae").read_text(), first)

    def test_ramp_reads_the_solved_freeway_bridge_before_offering_its_span(self):
        for order in permutations(("freeway", "ramp")):
            with self.subTest(order=order):
                self.setUp()
                self.freeway_ramp_viaduct("bridge_type = std_piers", below_end=78)
                self.solve("below")
                if order[0] == "ramp":
                    self.assertIn("Write the adjoining bridge on freeway first", self.solve("ramp"))
                main = self.accept_bridge(self.bridge_offer("freeway"), "freeway")
                ramp = self.site / "roads" / "ramp.ae"
                before = ramp.read_text()
                offer = self.bridge_offer("ramp")
                message = offer["report"]["summary"]
                self.assertIn("Proposes road member bridges = [freeway_bridge_0] on ramp", message)
                self.assertNotIn("Proposes bridge ramp_bridge", message)
                self.assertEqual(ramp.read_text(), before)
                first = self.accept_bridge(offer, "ramp")
                self.assertIn("bridges = [freeway_bridge_0]", first)
                self.assertIn("radius = [16]", first)
                self.assertNotIn("bridge ramp_bridge", first)
                self.assertEqual((self.site / "roads" / "freeway.ae").read_text(), main)
                self.assertEqual(run(self.ae, self.site, "plan", *self.inputs, expect=1)[-1]["reason"],
                                 "needs_solve")
                pending = ("below", "freeway", "freeway_bridge_0", "ramp", "ramp_bridge_0")
                second = self.stale(list(pending[:-1]), pending)
                self.assertIn("Proposes bridge ramp_bridge_0", second["ramp"])
                self.assertIn("crosses = [below]", ramp.read_text())
                self.assertIn("beside = [freeway_bridge_0]", ramp.read_text())
                self.stale(list(pending))
                self.stale([])
                self.assertEqual((self.site / "roads" / "freeway.ae").read_text(), main)
                cells = planned_cells(self.plan())
                for name in ("freeway_bridge_0", "ramp_bridge_0"):
                    self.assertTrue(any(local(cell["owner"]["element"]) == name for cell in cells))

    def test_ramp_rejects_a_changed_reference_offer_and_rechecks_the_neighbor(self):
        self.freeway_ramp_viaduct("bridge_type = std_piers")
        main = self.site / "roads" / "main.ae"
        original = "bridge arch { carries = freeway type = std_piers crosses = [below] }\n"
        main.write_text(original)
        offer = self.bridge_offer("ramp")
        self.assertIn("Proposes road member bridges = [arch]", offer["report"]["summary"])
        for changed in (original.replace("arch", "other"), original.replace("type =", "from = 50 type ="),
                        original.replace("crosses = [below]", "crosses = [ramp]")):
            main.write_text(changed)
            with self.assertRaises(ReviewRefused):
                checked_review(self.ae, self.site, self.inputs, [offer])
        main.write_text(original.replace("arch", "other"))
        first = self.accept_bridge(self.bridge_offer("ramp"), "ramp")
        self.assertIn("bridges = [other]", first)
        self.assertNotIn("bridges = [arch]", first)
        ramp = self.site / "roads" / "ramp.ae"
        ramp.write_text(first.replace("bridges = [other]", ""))
        self.assertIn("Proposes road member bridges = [other]", self.bridge_offer("ramp")["report"]["summary"])
        self.assertNotIn("bridges =", ramp.read_text())

    def test_ramp_withholds_the_span_until_a_handwritten_neighbor_is_current(self):
        self.freeway_ramp_viaduct("bridge_type = std_piers")
        main = self.site / "roads" / "main.ae"
        original = "bridge arch { carries = freeway type = std_piers crosses = [below] }\n"
        main.write_text(original)
        self.accept_bridge(self.bridge_offer("ramp"), "ramp")
        message = self.solve("ramp")
        self.assertIn("Cannot read solved supports of arch", message)
        self.assertIn("bridge by hand with beside = [arch]", message)
        self.assertNotIn("Proposes bridge", message)
        self.assertEqual(main.read_text(), original)
        self.assertNotIn("bridge ramp_bridge", (self.site / "roads" / "ramp.ae").read_text())

    def test_ramp_does_not_add_its_own_written_carrier_to_bridges(self):
        self.freeway_ramp_viaduct("bridge_type = std_piers")
        spans = self.site / "roads" / "spans.ae"
        spans.write_text("bridge arch { carries = freeway type = std_piers }\n"
                         "bridge existing { carries = ramp type = std_piers from = 70 to = 88 }\n")
        offer = self.bridge_offer("ramp")
        self.assertIn("Proposes road member bridges = [arch]", offer["report"]["summary"])
        self.assertIn("bridges = [arch]", self.accept_bridge(offer, "ramp"))
        self.assertNotIn("existing", (self.site / "roads" / "ramp.ae").read_text())

    def test_ramp_does_not_reference_a_bridge_that_depends_on_it(self):
        self.freeway_ramp_viaduct("bridge_type = std_piers")
        spans = self.site / "roads" / "spans.ae"
        for member in ("crosses = [ramp]", "beside = [other]"):
            with self.subTest(member=member):
                written = (f"bridge arch {{ carries = freeway type = std_piers {member} }}\n"
                           "bridge other { carries = below type = std_piers crosses = [ramp] }\n")
                spans.write_text(written)
                message = self.solve("ramp")
                self.assertIn("Cannot safely add arch to bridges", message)
                self.assertIn("bridge by hand with beside = [arch]", message)
                self.assertNotIn("Proposes bridge", message)
                self.assertEqual(spans.read_text(), written)
                self.assertNotIn("bridges =", (self.site / "roads" / "ramp.ae").read_text())

    def test_ramp_preserves_explicit_bridge_choices_and_ignores_its_own_carrier(self):
        self.freeway_ramp_viaduct("bridge_type = std_piers")
        spans = self.site / "roads" / "spans.ae"
        self.road([[12, 80, 84], [84, 80, 84]], name="remote")
        spans.write_text("bridge arch { carries = freeway type = std_piers crosses = [below] }\n"
                         "bridge extra { carries = remote type = std_piers }\n")
        ramp = self.site / "roads" / "ramp.ae"
        before = ramp.read_text()
        ramp.write_text(before.replace("bridge_type =", "structures = none bridge_type ="))
        self.assertNotIn("Proposes road member bridges", self.solve("ramp"))
        ramp.write_text(before.replace("bridge_type =", "bridges = [extra] bridge_type ="))
        pending = ("arch", "below", "extra", "freeway", "ramp", "remote")
        self.stale(["below", "freeway", "arch", "remote", "extra", "ramp"], pending)
        self.assertIn("bridges = [extra, arch]", ramp.read_text())
        self.assertNotIn("bridge ramp_bridge", ramp.read_text())
        self.assertNotIn("bridges =", (self.site / "roads" / "freeway.ae").read_text())

    def test_ramp_inside_a_freeway_bend(self):
        self.road([[8, 80, 20], [80, 80, 20], [80, 80, 88]], 13, "std_freeway",
                  radius=[48], name="freeway", extra="bridge_type = std_piers")
        self.road([[10, 80, 26], [33, 80, 26], [57, 80, 52]], 7, "std_ramp",
                  radius=[16], name="ramp", extra="bridge_type = std_piers")
        self.stale(["freeway", "ramp"], ("freeway", "freeway_bridge_0", "ramp"))
        pending = ("freeway", "freeway_bridge_0", "ramp", "ramp_bridge_0")
        self.stale(list(pending[:-1]), pending)
        self.stale(list(pending))
        self.stale([])
        self.assertIn("beside = [freeway_bridge_0]", (self.site / "roads" / "ramp.ae").read_text())
        rails = self.check_built_viaduct(["freeway", "ramp"])
        for name in ("freeway", "ramp"):
            self.assertNotIn("crosses", (self.site / "roads" / (name + ".ae")).read_text())
        # The common shoulder opens along the lead. Both inner rails resume at the split.
        for x in range(10, 30):
            edge = 26 + min(3, 3 * (x - 10) // 8)
            self.assertEqual({z for a, _, z in rails if a == x}, {14, edge})
        self.assertTrue({(40, 81, 27), (40, 81, 29), (48, 81, 29), (48, 81, 37)} <= rails)

    @separate_processes
    def test_two_close_ramps_on_a_viaduct(self):
        lines = {
            "freeway": [[12, 80, 40], [84, 80, 40]],
            "ramp": [[12, 80, 46], [32, 80, 46], [76, 80, 70]],
            "outer": [[12, 80, 51], [32, 80, 51], [70, 80, 82]],
        }
        self.road(lines["freeway"], 13, "std_freeway",
                  name="freeway", extra="bridge_type = std_piers")
        self.road(lines["ramp"], 7, "std_ramp",
                  radius=[16], name="ramp", extra="bridge_type = std_piers")
        self.road(lines["outer"], 7, "std_ramp",
                  radius=[16], name="outer", extra="bridge_type = std_piers")
        reports = self.stale(["freeway", "outer", "ramp"], ("freeway", "freeway_bridge_0", "outer", "ramp"))
        self.assertIn("Write the adjoining bridge on ramp first", reports["outer"])
        pending = ("freeway", "freeway_bridge_0", "outer", "ramp", "ramp_bridge_0")
        self.stale(list(pending[:-1]), pending)
        self.stale(list(pending), pending)
        ramp = (self.site / "roads" / "ramp.ae").read_text()
        self.assertIn("beside = [freeway_bridge_0]", ramp)
        outer = (self.site / "roads" / "outer.ae").read_text()
        self.assertIn("bridges = [ramp_bridge_0]", outer)
        pending = ("outer", "outer_bridge_0", "ramp", "ramp_bridge_0")
        self.stale(["freeway", "freeway_bridge_0", "ramp", "ramp_bridge_0", "outer"], pending)
        self.stale(["ramp", "ramp_bridge_0", "outer", "outer_bridge_0"])
        self.stale([])
        self.assertIn("beside = [ramp_bridge_0]", (self.site / "roads" / "outer.ae").read_text())
        repeat = ["freeway", "freeway_bridge_0", "outer", "ramp", "ramp_bridge_0", "outer_bridge_0"]
        rails = self.check_built_viaduct(list(lines))
        self.assertNotIn("beside", (self.site / "roads" / "freeway.ae").read_text())
        self.assertIn("beside = [freeway_bridge_0]", (self.site / "roads" / "ramp.ae").read_text())
        self.assertIn("beside = [ramp_bridge_0]", (self.site / "roads" / "outer.ae").read_text())
        for name in lines:
            self.assertNotIn("crosses", (self.site / "roads" / (name + ".ae")).read_text())
        # All three decks share an open lead. The freeway parts first, then the two ramps.
        for x in range(12, 30):
            self.assertEqual({z for a, _, z in rails if a == x}, {34, 54})
        self.assertEqual({z for x, _, z in rails if x == 42}, {34, 46, 48, 63})
        self.assertEqual({z for x, _, z in rails if x == 60}, {34, 46, 58, 65, 70, 78})

        self.move_three_roads(lines, repeat)

    def move_three_roads(self, lines, repeat):
        # The shifted freeway takes a connected wall and its paving from the middle ramp.
        wall, base = (45, 81, 50), (45, 80, 50)
        old, claims = handover(self.payloads("ramp")[0])
        self.assertEqual(old[base][2], ("minecraft:light_gray_concrete", {}))
        self.assertEqual(old[wall][2][0], "minecraft:stone_brick_wall")
        for at in (wall, base):
            self.assertEqual(claims[at], (0, ("minecraft:air", {})))
        capture = self.capture()
        connected = read(capture, wall)
        self.assertEqual([connected["properties"][side] for side in ("east", "north")],
                         ["low", "low"])
        first = {name: handover(self.payloads(name)[0]) for name in lines}
        designs = {}
        for name, line in lines.items():
            path = self.site / "roads" / (name + ".ae")
            moved = [[x, y, z + 4] for x, y, z in line]
            design = path.read_text().replace(str(line), str(moved))
            # These are independent drawn lines. Their written bridge ends move by hand.
            for member, index in (("from_at", 0), ("to_at", -1)):
                end = f"{member} = {line[index]}"
                self.assertIn(end, design)
                design = design.replace(end, f"{member} = {moved[index]}")
            designs[path] = design
            path.write_text(design)
        # A different connection or bearing block cannot stand for the indexed pair.
        before = self.payloads("freeway")
        painted, paint = old[wall][2]
        for at, block, properties in (
            (wall, "stone_brick_wall", dict(connected["properties"], east="tall")),
            (wall, painted.removeprefix("minecraft:"), paint),
            (base, "stone", {}),
        ):
            changed = self.capture()
            put(changed, at, block, **properties)
            self.save(changed)
            self.solve("freeway", stop=True)
            self.assertEqual(self.payloads("freeway"), before)
            self.save(capture)

        self.check_missing_rim_builders("freeway", (wall, base))

        # Check the road's own guarded offer before the carriers move their supports.
        with tempfile.TemporaryDirectory() as folder:
            trial = Path(folder) / "site"
            shutil.copytree(self.site, trial)
            offer = run(self.ae, trial, "solve", "freeway", "--component", "roadways",
                        "--solver", "road", *self.inputs)[-1]["result"]
            self.assertEqual([change["kind"] for change in offer["edit"]["documentChanges"]],
                             ["solvedFile", "solvedFile", "solvedFile", "solverStore",
                              "solutionBindings", "solveGuard"])
            accept_offer(trial, "freeway", offer, guard=(self.ae, self.inputs))
            new, claims = handover(solved_payload(trial, "freeway", "detail"))
            remaining, kept = handover(solved_payload(trial, "ramp", "detail"))
        for at in (wall, base):
            self.assertNotIn(at, claims)
            state = read(capture, at)
            self.assertEqual(new[at][:2], (0, (state["block"], state["properties"])))
        self.assertEqual(new[wall][2], old[wall][2])
        for at in (wall, base):
            self.assertEqual(kept[at], (0, ("minecraft:air", {})))
            self.assertEqual(remaining[at], old[at])

        review = solve_stale(self.ae, self.site, self.inputs)
        self.assertCountEqual(review, repeat)
        for offer in review.values():
            self.assertEqual(offer["edit"]["documentChanges"][-1]["kind"], "solveGuard")
        accept_review(self.site, review)
        self.stale([])
        transfers = self.transferred_rails(first, capture)
        self.assertEqual(transfers[wall], "freeway")
        self.assertEqual(transfers[58, 81, 68], "ramp")
        rails = self.check_built_viaduct(list(lines), transfers=transfers)
        self.assertEqual({path: path.read_text() for path in designs}, designs)
        final = self.capture()
        for at in rails:
            self.assertEqual(read(final, at)["block"], "minecraft:stone_brick_wall", at)

    def transferred_rails(self, first, capture):
        """Even a wall that needs no write must have a previous owner and a matching guard."""
        transfers = {}
        moved = {name: handover(self.payloads(name)[0]) for name in first}
        for name, (cells, claims) in moved.items():
            for at, (action, prior, target) in cells.items():
                if action or target[0] != "minecraft:stone_brick_wall" or at in claims:
                    continue
                past = read(capture, at)
                self.assertEqual(prior, (past["block"], past["properties"]))
                self.assertEqual(prior[0], "minecraft:stone_brick_wall")
                previous = [other for other, (old, saved) in first.items()
                            if other != name and at in saved and old[at][2][0] == prior[0]]
                self.assertEqual(len(previous), 1, (name, at))
                former = previous[0]
                old, original = first[former]
                outgoing, retained = moved[former]
                x, y, z = at
                for place in (at, (x, y - 1, z)):
                    self.assertNotIn(place, outgoing)
                    self.assertEqual(original[place], (0, ("minecraft:air", {})))
                    self.assertEqual(retained[place], original[place])
                    self.assertNotIn(place, claims)
                    state = read(capture, place)
                    self.assertEqual(cells[place][:2], (0, (state["block"], state["properties"])))
                    self.assertEqual(cells[place][2], old[place][2])
                self.assertNotIn(at, transfers)
                transfers[at] = name
        return transfers

    def check_built_viaduct(self, roads, below=(), plans=(), transfers=None):
        """Check each saved winner against the actual deck, then build and repeat the solve."""
        bridges = [name + "_bridge_0" for name in roads]
        names = [name for road in roads for name in (road, road + "_bridge_0")] + list(below)
        files = {name.split("_")[0] for name in roads}
        designs = {name: (self.site / "roads" / (name + ".ae")).read_text() for name in files}
        plan = self.plan()
        cells = planned_cells(plan)
        owners = {tuple(cell["at"]): local(cell["owner"]["element"]) if cell["owner"] else None for cell in cells}
        self.assertEqual(len(cells), len(owners))
        self.assertEqual(set(owners.values()) - {None}, set(names))
        capture = self.capture()
        details = {name: self.payloads(name)[0] for name in (*roads, *below)}
        paving = {}
        for name, detail in details.items():
            for at, (action, prior, target) in handover(detail)[0].items():
                if action == 0:
                    self.assertNotIn(at, paving)
                    paving[at] = (name, prior, target)
        for road in roads:
            for (x, z), (_, y, _, winner) in columns(details[road]):
                at = (x, y, z)
                writer, prior, target = paving[at]
                self.assertEqual(writer, winner, at)
                if at in owners:
                    self.assertEqual(owners[at], winner, at)
                else:
                    # The plan can omit a standing block whose guard already matches the target.
                    state = read(capture, at)
                    self.assertEqual(prior, target, at)
                    self.assertEqual(target, (state["block"], state["properties"]), at)
        for bridge in bridges:
            self.assertTrue(any(owner == bridge and y == 68 for (_, y, _), owner in owners.items()), bridge)
        self.build(plan)
        review = solve_stale(self.ae, self.site, self.inputs)
        self.assertCountEqual(review, names + list(plans))
        accept_review(self.site, review)
        self.stale([])
        self.settled(names)
        for name, design in designs.items():
            self.assertEqual((self.site / "roads" / (name + ".ae")).read_text(), design)
        # A moved rim can replace a built wall without taking the keeper's ground claim.
        transfers = dict(transfers or {})
        for cell in cells:
            if (cell["kind"] == "write" and cell["from"]["block"] != "minecraft:air"
                    and cell["to"]["block"] == "minecraft:stone_brick_wall"):
                at = tuple(cell["at"])
                writer, prior, target = paving[at]
                state = read(capture, at)
                self.assertEqual(prior, (state["block"], state["properties"]), at)
                self.assertEqual(target[0], "minecraft:stone_brick_wall", at)
                self.assertEqual(owners[at], writer, at)
                self.assertEqual(transfers.setdefault(at, writer), writer, at)
        rails = self.rails_on(roads, transfers)
        for at in transfers:
            self.assertIn(at, rails)
        return rails

    def test_move_a_ramp_clear_of_its_former_paving_keeper(self):
        """The old road keeps the paving's original. The ramp keeps and writes the wall."""
        names = ["freeway", "freeway_bridge_0", "outer", "outer_bridge_0", "ramp", "ramp_bridge_0"]
        for along, reverse in ((False, False), (False, True), (True, False)):
            with self.subTest(along_lead=along, ramp_first=reverse):
                self.setUp()
                for name, line, width, kind, beside in (
                    ("freeway", [[12, 80, 40], [84, 80, 40]], 13, "std_freeway", ""),
                    ("outer", [[12, 80, 51], [32, 80, 51], [70, 80, 82]], 7, "std_ramp", ""),
                    ("ramp", [[12, 80, 46], [32, 80, 46], [76, 80, 70]], 7, "std_ramp",
                     "beside = [freeway_bridge_0, outer_bridge_0]"),
                ):
                    self.road(line, width, kind, radius=[16] if len(line) == 3 else None, name=name)
                    path = self.site / "roads" / (name + ".ae")
                    with path.open("a") as stream:
                        stream.write(f"bridge {name}_bridge_0 {{ carries = {name} from_at = {line[0]} "
                                     f"to_at = {line[-1]} type = std_piers {beside} }}\n")
                self.stale(names)
                self.stale([])
                self.build(self.plan())
                self.stale(names)
                self.stale([])
                self.settled(names)

                # The outer road moves away first. Where it kept the original, the middle ramp
                # now supplies the paving. It can also inherit an unchanged block.
                outer = self.site / "roads" / "outer.ae"
                outer.write_text(outer.read_text().replace("80, 51]", "80, 55]").replace("80, 82]", "80, 86]"))
                self.stale(names)
                self.stale([])
                self.build(self.plan(["freeway", "freeway_bridge_0", "ramp_bridge_0"]))
                self.stale(names[2:])
                self.stale([])
                self.settled(names)

                cells, walls = handover(self.payloads("ramp")[0])
                _, paving = handover(self.payloads("outer")[0])
                pairs = []
                for (x, y, z), (action, _, target) in cells.items():
                    base, wall = (x, y - 1, z), (x, y, z)
                    if not action and target[0] == "minecraft:stone_brick_wall" and base in paving:
                        self.assertEqual(paving[base], (0, ("minecraft:air", {})))
                        self.assertEqual(walls[wall], paving[base])
                        pairs.append((base, wall))
                self.assertEqual(len(pairs), 36)
                ramp = self.site / "roads" / "ramp.ae"
                moved = ramp.read_text()
                if along:
                    # At x=34 the shifted lead ends at z=49. The old wall at z=51 must go.
                    for x in (12, 32, 76):
                        moved = moved.replace(f"[{x}, 80,", f"[{x + 8}, 80,")
                    pair = ((34, 80, 51), (34, 81, 51))
                    new_wall = (34, 81, 49)
                else:
                    moved = moved.replace("80, 46]", "80, 10]").replace("80, 70]", "80, 28]")
                    pair = ((12, 80, 49), (12, 81, 49))
                    new_wall = (12, 81, 13)
                self.assertIn(pair, pairs)
                ramp.write_text(moved)
                if reverse:
                    self.solve("ramp")
                else:
                    self.check_missing_rim_builders("outer", pair)
                    if not along:
                        self.check_stranded_block_above_rim(pair[1])
                        # Revisit the pending paving with the wall still in the writer's footprint.
                        self.solve("outer")
                        self.solve("outer")
                        self.solve("ramp")
                if along:
                    self.stale(names)
                else:
                    # Both keepers now owe a guarded return, before anything has been built.
                    self.solve("outer")
                    review = solve_stale(self.ae, self.site, self.inputs)
                    accept_review(self.site, review)
                self.stale([])
                self.assertEqual(ramp.read_text(), moved)
                plan = self.plan(["freeway_bridge_0"])
                clears = {tuple(cell["at"]) for cell in planned_cells(plan) if cell["kind"] == "clear"}
                released = [pair] if along else pairs
                self.assertTrue({at for old_pair in released for at in old_pair} <= clears)
                self.build(plan)
                self.stale(names)
                self.stale([])
                self.settled(names)
                capture = self.capture()
                self.assertEqual(read(capture, new_wall)["block"], "minecraft:stone_brick_wall")
                for old_pair in released:
                    for at in old_pair:
                        self.assertEqual(read(capture, at), {"block": "minecraft:air", "properties": {}}, at)

    def check_stranded_block_above_rim(self, wall):
        original = self.capture()
        changed = self.capture()
        at = (wall[0], wall[1] + 1, wall[2])
        put(changed, at, "stone")
        self.save(changed)
        self.assertIn(f"leave minecraft:stone unsupported at {at}.", self.solve("outer", stop=True))
        self.save(original)

    def test_moving_parallel_ramps_exchanges_a_suspended_rim(self):
        """The old edge loses support before the incoming ramp supplies its own deck."""
        for built, first, second in ((True, "outer", "ramp"), (False, "outer", "ramp"),
                                     (False, "ramp", "outer")):
            with self.subTest(built=built, first=first):
                self.setUp()
                names = ["outer", "outer_bridge_0", "ramp", "ramp_bridge_0"]
                for name, z in (("outer", 50), ("ramp", 40)):
                    self.road([[12, 80, z], [72, 80, z]], name=name, kind="std_ramp")
                    path = self.site / "roads" / (name + ".ae")
                    beside = "beside = [outer_bridge_0]" if name == "ramp" else ""
                    with path.open("a") as stream:
                        stream.write(f"bridge {name}_bridge_0 {{ carries = {name} from_at = [12, 80, {z}] "
                                     f"to_at = [72, 80, {z}] type = std_piers {beside} }}\n")
                self.stale(names)
                self.stale([])
                if built:
                    self.build(self.plan())
                    self.stale(names)
                    self.stale([])
                    self.settled(names)

                base, wall = (32, 80, 47), (32, 81, 47)
                pair = (base, wall)
                old, claims = handover(self.payloads("outer")[0])
                for at in pair:
                    self.assertEqual(claims[at], (0, ("minecraft:air", {})))
                self.assertEqual(old[base][2][0], "minecraft:light_gray_concrete")
                self.assertEqual(old[wall][2][0], "minecraft:stone_brick_wall")
                for name, z in (("outer", 50), ("ramp", 40)):
                    path = self.site / "roads" / (name + ".ae")
                    path.write_text(path.read_text().replace(f"80, {z}]", f"80, {z + 4}]"))
                if built:
                    self.check_missing_rim_builders("outer", pair)
                else:
                    # Neither layer may have an unindexed block in place of the original air.
                    original = self.capture()
                    for at in pair:
                        self.assertEqual(read(original, at)["block"], "minecraft:air")
                        changed = self.capture()
                        put(changed, at, old[at][2][0].removeprefix("minecraft:"))
                        self.save(changed)
                        self.solve("ramp", stop=True)
                        self.save(original)
                self.solve(first)
                if first == "outer":
                    self.solve("outer")
                self.solve(second)
                review = solve_stale(self.ae, self.site, self.inputs)
                accept_review(self.site, review)
                self.stale([])
                kept, claims = handover(self.payloads("outer")[0])
                adopted, incoming = handover(self.payloads("ramp")[0])
                for at in pair:
                    self.assertNotIn(at, kept)
                    self.assertEqual(claims[at], (0, ("minecraft:air", {})))
                    self.assertNotIn(at, incoming)
                    self.assertEqual(adopted[at][:2], (0, old[at][1]))
                    self.assertEqual(adopted[at][2], old[at][2])
                self.build(self.plan())
                if built:
                    self.check_missing_rim_builders("ramp", pair)
                self.stale(names)
                self.stale([])
                self.settled(names)

    def check_missing_rim_builders(self, road, pair):
        """Remove one index answer at a time on a private copy, keeping the original capture."""
        for at in pair:
            with tempfile.TemporaryDirectory() as folder:
                trial = Path(folder) / "site"
                shutil.copytree(self.site, trial)
                changed = self.capture()
                put(changed, at, "air")
                drift = save(trial / ".ae-world/snapshots", changed)
                accepted = run(self.ae, trial, "index", "accept-drift", "--snapshot", drift)[-1]
                self.assertEqual(accepted["accepted"], 1)
                event = run(self.ae, trial, "solve", road, "--component", "roadways",
                            "--solver", "road", *self.inputs, expect=1)[-1]
                self.assertEqual(event["result"]["outcome"], "stopped")
                self.assertIsNone(event["result"]["edit"])

    def test_viaduct_waits_for_an_adjoining_bank_in_either_direction(self):
        for reverse in (False, True):
            with self.subTest(reverse=reverse):
                self.setUp()
                capture = self.capture()
                capture["chunks"] = [
                    terrain.chunk(*chunk["chunk"], lambda x, z: (64 if x == 40 and z >= 24 else 55, None))
                    for chunk in capture["chunks"]]
                self.save(capture)
                self.road([[12, 65, 20], [40, 65, 20]], name="lane", extra="bridge_type = std_piers")
                line = [[40, 65, 27], [72, 65, 27]]
                self.road(line[::-1] if reverse else line, name="main", kind="std_ramp",
                          extra="bridge_type = std_piers")
                self.assertIn("Write the adjoining bridge on main first", self.solve("lane"))
                main = self.accept_bridge(self.bridge_offer("main"), "main")
                self.assertNotIn("beside", main)
                offer = self.bridge_offer("lane")
                message = offer["report"]["summary"]
                self.assertIn("Proposes road member bridges = [main_bridge_0]", message)
                self.assertIn("Cannot check supports for bridge std_piers", message)
                self.assertIn("bridge by hand with beside = [main_bridge_0]", message)
                self.assertNotIn("Proposes bridge", message)
                self.assertNotIn("bridge lane_bridge", (self.site / "roads" / "lane.ae").read_text())

    def test_viaduct_equal_rank_needs_a_design_order(self):
        self.road([[12, 80, 40], [60, 80, 40]], name="west", extra="bridge_type = std_piers")
        self.road([[20, 80, 47], [76, 80, 47]], name="east", extra="bridge_type = std_piers")
        for name in ("east", "west"):
            message = self.solve(name)
            self.assertIn("Set the road ranks or write the bridges and beside by hand", message)
            self.assertNotIn("Proposes bridge", message)
        spans = self.site / "roads" / "spans.ae"
        written = "bridge manual { carries = west type = std_piers }\n"
        spans.write_text(written)
        message = self.solve("east")
        self.assertIn("The bridge order with west is unclear", message)
        self.assertEqual(spans.read_text(), written)

    def test_viaduct_named_bridges_follow_only_the_shared_stretch(self):
        self.road([[12, 80, 40], [84, 80, 40]], name="west", kind="std_ramp")
        self.road([[40, 80, 45], [76, 80, 45]], name="east", extra="bridge_type = std_piers")
        self.road([[12, 80, 70], [84, 80, 70]], name="remote")
        spans = self.site / "roads" / "spans.ae"
        earlier = (
            "bridge zeta { carries = west type = std_piers from = 27 to = 44 }\n"
            "bridge other { carries = remote type = std_piers }\n"
            "bridge outside { carries = west type = std_piers from = 0 to = 20 }\n"
            "bridge alpha { carries = west type = std_piers from = 45 to = 70 }\n")
        spans.write_text(earlier)
        offer = self.bridge_offer("east")
        spans.write_text(earlier.replace("zeta", "renamed"))
        with self.assertRaises(ReviewRefused):
            checked_review(self.ae, self.site, self.inputs, [offer])
        spans.write_text(earlier.replace("other", "distant"))
        message = offer["report"]["summary"]
        self.assertIn("Cannot check supports for bridge std_piers", message)
        self.assertIn("bridge by hand with beside = [alpha, zeta]", message)
        self.assertNotIn("crosses", message)
        self.assertNotIn("Proposes bridge", message)
        accept(self.site, offer, "east", ROAD_MEMBERS, store=ROAD_STORE, guard=(self.ae, self.inputs))
        east = (self.site / "roads" / "east.ae").read_text()
        self.assertNotIn("bridge east_bridge", east)
        self.assertIn("bridges = [alpha, zeta]", east)
        self.assertEqual(spans.read_text(), earlier.replace("other", "distant"))

    def split_viaduct(self, bank=64):
        capture = self.capture()
        for index, chunk in enumerate(capture["chunks"]):
            cx, cz = chunk["chunk"]
            if cz == 1:
                capture["chunks"][index] = terrain.chunk(
                    cx, cz, lambda x, z: (64 if x == 25 else bank if 25 < x < 40 else 55, None))
        self.save(capture)
        (self.site / "roads" / "fixed.ae").write_text(
            "bridge_type fixed { abutments = none supports = [{ part = leg every = 8 }] }\n")

    def test_viaduct_unknown_builder_blocks_only_the_touching_span(self):
        self.split_viaduct(bank=69)
        self.road([[12, 65, 20], [25, 65, 20]], name="west")
        (self.site / "roads" / "arch.ae").write_text("bridge arch { carries = west type = fixed }\n")
        self.stale(["west", "arch"])
        self.build(self.plan())
        # The written road has moved. Its previous supports are still in the built index.
        self.road([[12, 65, 40], [25, 65, 40]], name="west")
        self.road([[12, 70, 20], [52, 70, 20]], extra="bridge_type = fixed")
        offer = self.bridge_offer()
        summary = offer["report"]["summary"]
        self.assertIn("Cannot check supports for bridge fixed at stations 0 to 13", summary)
        self.assertIn("west built a block at (12, 65, 17)", summary)
        self.assertIn("Proposes bridge lane_bridge_27 at stations 27 to 40", summary)
        self.assertEqual(summary.count("Proposes bridge"), 1)
        design = self.accept_bridge(offer)
        self.assertIn("bridge lane_bridge_27", design)
        self.assertNotIn("bridge lane_bridge_0", design)

    def test_viaduct_invalid_neighbor_blocks_only_the_touching_span(self):
        self.split_viaduct()
        self.road([[12, 65, 20], [52, 65, 20]], extra="bridge_type = fixed")
        self.road([[12, 65, 27], [22, 65, 27]], name="west")
        arch = self.site / "roads" / "arch.ae"
        text = "bridge arch { carries = west type = fixed radius = [] }\n"
        arch.write_text(text)
        offer = self.bridge_offer()
        summary = offer["report"]["summary"]
        self.assertIn("Cannot propose a bridge at stations 0 to 13. Check neighboring bridge arch", summary)
        self.assertIn("Proposes bridge lane_bridge_27 at stations 27 to 40", summary)
        self.assertEqual(summary.count("Proposes bridge"), 1)
        arch.write_text(text.replace("radius = []", ""))
        with self.assertRaises(ReviewRefused):
            checked_review(self.ae, self.site, self.inputs, [offer])
        arch.write_text(text)
        design = self.accept_bridge(offer)
        self.assertIn("bridge lane_bridge_27", design)
        self.assertNotIn("bridge lane_bridge_0", design)
        self.assertNotIn("beside", design)
        self.assertEqual(arch.read_text(), text)

    def test_viaduct_crossing_a_carried_road_names_only_the_road(self):
        self.road([[40, 71, 12], [40, 71, 78]], name="lower")
        self.road([[12, 82, 40], [78, 82, 40]], name="upper", extra="bridge_type = std_piers")
        (self.site / "roads" / "arch.ae").write_text("bridge arch { carries = lower type = std_piers }\n")
        design = self.accept_bridge(self.bridge_offer("upper"), "upper")
        self.assertIn("crosses = [lower]", design)
        self.assertNotIn("beside", design)

    def test_plain_road_uses_the_site_registry_without_structure_choices(self):
        registry = terrain.registry()
        del registry["blocks"]["minecraft:glowstone"]
        self.registry = save(self.site / ".ae-world/registry", registry)
        self.road([[12, 65, 40], [78, 65, 40]])
        event = run(self.ae, self.site, "solve", "lane", "--component", "roadways",
                    "--solver", "road", *self.inputs, expect=1)[-1]
        self.assertIsNone(event["result"])
        self.assertEqual(event["event"], "refused")
        self.assertEqual({(f["code"], f["cause"], f["name"]) for f in event["findings"]},
                         {("AE2601", "unlisted_block", "minecraft:glowstone"),
                          ("AE2344", "unreadable_kit", "urban_infrastructure:kits/plain_stone.aekit")})

    def test_bridge_review_tracks_each_site_declaration(self):
        site = self.site / "world.ae"
        full = site.read_text()
        reduced = full.replace('"urban_infrastructure", ', '')
        for declaration, other in ((reduced, full), (full, reduced)):
            with self.subTest(uses=declaration):
                self.setUp()
                site = self.site / "world.ae"
                site.write_text(declaration)
                self.road([[12, 80, 40], [78, 80, 40]], extra="bridge_type = std_piers")
                before = (self.site / "roads" / "lane.ae").read_bytes()
                if declaration == reduced:
                    event = run(self.ae, self.site, "solve", "lane", "--component", "roadways",
                                "--solver", "road", *self.inputs, expect=1)[-1]
                    self.assertEqual(event["result"]["outcome"], "failed")
                    self.assertIn("The uses list in world.ae omits urban_infrastructure",
                                  event["result"]["report"]["summary"])
                    self.assertEqual((self.site / "roads" / "lane.ae").read_bytes(), before)
                    self.assertFalse((self.site / "roads" / "data/solved/lane.detail").exists())
                    site.write_text(full)
                else:
                    offer = self.bridge_offer()
                    self.assertIn("Proposes bridge lane_bridge_0", offer["report"]["summary"])
                    site.write_text(other)
                    with self.assertRaises(ReviewRefused):
                        self.accept_bridge(offer)
                    self.assertEqual((self.site / "roads" / "lane.ae").read_bytes(), before)
                    self.assertFalse((self.site / "roads" / "data/solved/lane.detail").exists())
                    site.write_text(full)
                design = self.accept_bridge(self.bridge_offer())
                self.assertIn("bridge lane_bridge_0", design)
                self.stale(["lane_bridge_0"])
                self.plan()
                self.stale([])

    def test_handwritten_bridge(self):
        self.cross_river(7, "std_lane", 66)

    def test_handwritten_street_bridge(self):
        self.cross_river(15, "std_bridge_street", 67)

    def test_bridge_street_opens_both_rails_at_a_crossing(self):
        self.road([[12, 75, 40], [80, 75, 40]], 15, "std_bridge_street", name="street")
        self.road([[46, 75, 12], [46, 75, 76]], 15, "std_bridge_street", name="cross")
        for name in ("street", "cross"):
            self.assertNotIn("The railing leaves", self.solve(name))
        walls = self.rails_on(("street", "cross"))
        for z in (33, 47):
            self.assertTrue({(x, 77, z) for x in (30, 62)} <= walls)
            self.assertFalse(any((x, 77, z) in walls for x in range(39, 54)))
        for x in (39, 53):
            self.assertTrue({(x, 77, z) for z in (24, 56)} <= walls)
            self.assertFalse(any((x, 77, z) in walls for z in range(33, 48)))

    def test_climbing_carried_street(self):
        """The street owns its raised curbs and steps. The bridge carries the entire deck."""
        self.bents_kit()
        self.road([[12, 72, 40], [44, 76, 40]], 15, "std_bridge_street", name="street")
        (self.site / "roads" / "arch.ae").write_text(
            'bridge arch { carries = street type = std_bents kit = "kits/bents.aekit" }\n')
        names = ["street", "arch"]
        self.stale(names)
        initial = self.plan()
        writes = {tuple(cell["at"]): cell for cell in planned_cells(initial)}
        self.assertTrue(any(local(cell["owner"]["element"]) == "arch" for cell in writes.values()))
        full = ("minecraft:polished_andesite", {})
        step = ("minecraft:polished_andesite_slab", {"type": "bottom", "waterlogged": "false"})
        curbs = {}
        for x, y in ((16, 73), (24, 74), (32, 75), (40, 76)):
            for z in (36, 44):
                curbs[x - 1, y, z] = step
                curbs[x, y, z] = full
        for at, (block, properties) in curbs.items():
            self.assertEqual(local(writes[at]["owner"]["element"]), "street")
            self.assertEqual(writes[at]["to"], {"block": block, "properties": properties})

        detail, formation, host, _, _ = self.payloads("street")
        _, originals = handover(detail)
        self.build(initial)
        self.stale(names)
        detail, built_formation, built_host, _, _ = self.payloads("street")
        cells, claims = handover(detail)
        self.assertEqual(claims, originals)
        self.assertEqual(built_formation, formation)
        self.assertEqual(built_host, host)
        for at, state in curbs.items():
            self.assertEqual(claims[at], (0, ("minecraft:air", {})))
            self.assertEqual(cells[at], (0, state, state))
        self.settled(names)

    def test_climbing_bridge_own_deck(self):
        """An existing bridge can take a step role without replacing its level curbs."""
        kit = self.site / "roads" / "data/kits/stone.aekit"
        kit.parent.mkdir(parents=True, exist_ok=True)
        plain = """kit stone {
  version = 1
  roles = {
    deck = "minecraft:stone_bricks"
    curb = "minecraft:polished_andesite_slab[type=top]"
    parapet = "minecraft:stone_brick_wall"
    pier = "minecraft:stone_bricks"
    footing = "minecraft:bricks"
  }
  legend = { d = deck c = curb p = parapet }
}
section deck_5 {
  bay = 1
  at = [2, 1]
  rows = ["p...p", "cdddc"]
}
"""
        kit.write_text(plain)
        design = self.site / "roads" / "span.ae"
        design.write_text('bridge span { path = [[12, 72, 60], [44, 76, 60]] width = 5 kit = "kits/stone.aekit" }\n')
        original = self.capture()
        self.stale(["span"])
        self.build(self.plan())
        self.stale(["span"])
        self.settled(["span"])

        kit.write_text(plain.replace("    parapet =", '    curb_step = "minecraft:polished_andesite"\n    parapet ='))
        self.stale(["span"])
        changed = self.plan()
        edges = {(x, y, z) for x, y in ((16, 73), (24, 74), (32, 75), (40, 76)) for z in (58, 62)}
        writes = {tuple(cell["at"]): cell for cell in planned_cells(changed) if cell["kind"] == "write"}
        full = {"block": "minecraft:polished_andesite", "properties": {}}
        slab = {"block": "minecraft:polished_andesite_slab", "properties": {"type": "top", "waterlogged": "false"}}
        self.assertEqual({at for at, cell in writes.items() if cell["to"] == full}, edges)
        for at in edges:
            self.assertEqual(writes[at]["from"], slab)
        self.build(changed)
        self.stale(["span"])
        self.settled(["span"])
        capture = self.capture()
        for x, y, z in edges:
            self.assertEqual(read(capture, (x, y, z)), full)
            self.assertEqual(read(capture, (x + 1, y, z)), slab)

        # Moving the bridge must give back the original air, guarded by the full blocks.
        design.write_text(design.read_text().replace(", 60]", ", 70]"))
        self.stale(["span"])
        moved = self.plan()
        clears = {tuple(cell["at"]): cell["from"] for cell in planned_cells(moved) if cell["kind"] == "clear"}
        for at in edges:
            self.assertEqual(clears[at], full)
        self.build(moved)
        capture = self.capture()
        for at in edges:
            self.assertEqual(read(capture, at), read(original, at))

    def test_street_and_bore_keep_their_cells_after_a_build(self):
        self.road([[20, 52, 40], [35, 52, 40]], 13, "std_street", extra="tunnel_type = std_bored")
        design = self.accept_bridge(self.bridge_offer())
        self.assertIn("max_grade = 0", design)
        self.assertNotIn("kit =", design.split("tunnel lane_tunnel_0")[1])
        default = next(self.site.glob(".ae-world/libraries/*/data/kits/plain_stone.aekit"))
        self.assertEqual(self.payloads("lane")[0][-36:-4].hex(), sha(default))
        self.assertNotIn("guard =", design)
        self.stale(["lane_tunnel_0"])
        plan = self.plan()
        cells = {tuple(cell["at"]): local(cell["owner"]["element"]) for cell in planned_cells(plan)
                 if cell["owner"]}
        self.assertEqual(cells[25, 53, 34], "lane")
        self.assertEqual(cells[25, 52, 40], "lane")
        self.assertEqual(cells[25, 60, 40], "lane_tunnel_0")
        self.build(plan)
        self.assertIn("Covered by an existing tunnel", self.solve())
        self.stale(["lane_tunnel_0"])
        self.stale([])
        self.settled(["lane", "lane_tunnel_0"])

    def test_accepted_tunnel_guard_allows_the_road_deck(self):
        self.road([[20, 52, 40], [35, 52, 40]], 13, "std_street", extra="tunnel_type = std_bored")
        design = self.accept_bridge(self.bridge_offer())
        self.stale(["lane_tunnel_0"])
        path = self.site / "roads" / "lane.ae"
        path.write_text(design.replace("tunnel lane_tunnel_0 {", "tunnel lane_tunnel_0 {\n  guard = bore"))
        review = solve_stale(self.ae, self.site, self.inputs, ("lane", "lane_tunnel_0"))
        changes = review["lane_tunnel_0"]["edit"]["documentChanges"]
        change, = [item for item in changes if item["kind"] == "designFile"]
        edit, = change["edits"]
        protected = edit["newText"]
        self.assertIn("protection lane_tunnel_0_guard", protected)
        self.assertIn("allows = [lane_tunnel_0, lane]", protected)
        # The tunnel offers an ordinary design edit. Write the proposed protection by hand,
        # then solve the new design with the road's guarded review.
        path.write_text(path.read_text() + "\n" + protected)
        self.stale(["lane", "lane_tunnel_0"])
        self.plan()

    def test_tunnel_proposal_keeps_the_written_grade(self):
        self.road([[20, 46, 40], [50, 52, 40]], 3, "std_path", extra="tunnel_type = std_bored")
        design = self.accept_bridge(self.bridge_offer())
        self.assertIn("max_grade = 1/5", design)
        self.stale(["lane_tunnel_0"])
        self.plan()
        self.stale([])

    def test_overhead_crossing_requires_the_upper_formation(self):
        self.road([[20, 46, 40], [50, 52, 40]], 3, "std_path", extra="tunnel_type = std_bored")
        self.road([[35, 65, 20], [35, 65, 60]], name="upper")
        self.solve("upper")
        reason = self.solve(stop=True)
        self.assertIn("needs the formation of upper", reason)
        self.assertIn("Add the tunnel by hand with crosses", reason)
        (self.site / "roads" / "tube.ae").write_text(
            "tunnel tube { carries = lane type = std_bored from_at = [20,46,40] to_at = [50,52,40] "
            "max_grade = 1/5 crosses = [upper] }\n")
        self.assertIn("Covered by an existing tunnel", self.solve())
        self.stale(["upper", "tube"])
        self.plan()
        self.stale([])

    def test_fitted_portals_meet_the_bore_without_a_gap(self):
        capture = terrain.capture("level")

        def surface(x, z):
            return 64 + min(20, max(0, x - 20), max(0, 76 - x)), None

        capture["chunks"] = [terrain.chunk(*chunk["chunk"], surface) for chunk in capture["chunks"]]
        self.save(capture)
        self.road([[12, 65, 40], [84, 65, 40]], extra="tunnel_type = std_bored")
        (self.site / "roads" / "portals.ae").write_text(
            "earthwork portals { areas = [{ box = { min = [6,48,14] max = [89,96,66] } }] "
            "cut_slope = 1 fill_slope = 1 replant = none fits = [lane] }\n")
        design = self.accept_bridge(self.bridge_offer())
        self.assertIn("tunnel lane_tunnel_18", design)
        (self.site / "roads" / "portals.ae").write_text(
            "earthwork portals { areas = [{ box = { min = [6,48,14] max = [89,96,66] } }] "
            "cut_slope = 1 fill_slope = 1 replant = none fits = [lane, lane_tunnel_18] }\n")
        self.stale(["lane_tunnel_18", "portals"])
        plan = self.plan()
        cells = {tuple(cell["at"]): cell for cell in planned_cells(plan)}
        # The fitted cuts reach the last block before each effective mouth.
        for x in (31, 65):
            for y in range(66, 70):
                self.assertEqual(cells[x, y, 40]["kind"], "clear", (x, y))
        # The invert and roof run from mouth to mouth, including both transitions.
        for x in range(32, 65):
            for y in (63, 64, 73, 74):
                cell = cells[x, y, 40]
                self.assertEqual(cell["kind"], "write", (x, y))
                self.assertEqual(local(cell["owner"]["element"]), "lane_tunnel_18", (x, y))
        for x in (32, 64):
            for y in (75, 76):
                self.assertEqual(local(cells[x, y, 40]["owner"]["element"]), "lane_tunnel_18", (x, y))
        self.build(plan)
        capture = self.capture()
        for x in range(12, 85):
            for y in range(66, 70):
                self.assertEqual(read(capture, (x, y, 40))["block"], "minecraft:air", (x, y))
        self.stale(["lane", "lane_tunnel_18", "portals"])
        self.stale([])
        self.settled(["lane", "lane_tunnel_18", "portals"])

    def test_both_carriers_follow_one_review(self):
        capture = terrain.capture("level")

        def surface(x, z):
            if 20 <= x <= 40:
                return 54, 62
            return (84 if 56 <= x <= 77 else 64), None

        capture["chunks"] = [terrain.chunk(*chunk["chunk"], surface) for chunk in capture["chunks"]]
        self.save(capture)
        (self.site / "roads" / "settings.ae").write_text("settings urban_infrastructure { clear_over_water = 0 }\n")
        self.road([[10, 65, 40], [88, 65, 40]], extra="bridge_type = std_bents tunnel_type = std_bored")
        design = self.accept_bridge(self.bridge_offer())
        self.assertIn("bridge lane_bridge_9", design)
        self.assertIn("tunnel lane_tunnel_46", design)
        self.assertEqual(self.payloads("lane")[0][:9], b"AERD\x05\x00\x00\x00\x10")
        self.stale(["lane_bridge_9", "lane_tunnel_46"])
        self.build(self.plan())
        self.stale(["lane", "lane_bridge_9", "lane_tunnel_46"])
        self.stale([])
        self.settled(["lane", "lane_bridge_9", "lane_tunnel_46"])

    def test_default_kit_changes_only_the_named_carrier_inputs(self):
        plain = [[20, 65, 20], [35, 65, 20]]
        self.road(plain)
        self.road([[20, 65, 40], [35, 65, 40]], name="second", extra="bridge_type = std_bents")
        self.road([[20, 65, 60], [35, 65, 60]], name="third", extra="tunnel_type = std_bored")
        self.stale(["lane", "second", "third"])
        self.stale([])
        original = self.site
        self.install_changed_bridge_kit(lambda kit: kit + b"\n")
        self.copy_saved_roads(original, ("lane", "second", "third"))
        self.stale(["second", "third"])
        self.stale([])

    def test_bad_tunnel_kit_names_the_missing_role(self):
        self.bents_kit()
        self.road([[20, 52, 40], [35, 52, 40]], extra='tunnel_type = std_bored tunnel_kit = "kits/bents.aekit"')
        reason = self.solve(stop=True)
        self.assertIn("tunnel_kit", reason)
        self.assertIn("lining", reason)

    def test_tunnel_kit_is_independent_of_the_bridge_kit(self):
        self.bents_kit()
        self.bore_kit()
        kits = 'bridge_kit = "kits/bents.aekit" tunnel_kit = "kits/bore.aekit"'
        self.road([[20, 52, 40], [35, 52, 40]], extra="tunnel_type = std_bored " + kits)
        design = self.accept_bridge(self.bridge_offer())
        self.assertIn('kit = "kits/bore.aekit"', design.split("tunnel lane_tunnel_0")[1])
        detail = self.payloads("lane")[0]
        self.assertEqual(detail[:9], b"AERD\x05\x00\x00\x00\x10")
        self.assertEqual(detail[-36:-4].hex(), sha(self.site / "roads" / "data/kits/bore.aekit"))
        self.stale(["lane_tunnel_0"])
        bridge = self.site / "roads" / "data/kits/bents.aekit"
        bridge.write_text(bridge.read_text() + "\n")
        self.stale(["lane_tunnel_0"])
        self.road([[20, 65, 20], [35, 65, 20]], name="other", extra="bridge_type = std_bents " + kits)
        self.solve("other")
        tunnel = self.site / "roads" / "data/kits/bore.aekit"
        tunnel.write_text(tunnel.read_text() + "\n")
        self.stale(["lane", "lane_tunnel_0"])

    def test_tunnel_proposal_checks_protections_and_respects_disabled_structures(self):
        line = [[20, 52, 40], [35, 52, 40]]
        self.road(line, extra="tunnel_type = std_bored")
        offer = self.bridge_offer()
        self.assertIn("Proposes tunnel lane_tunnel_0", offer["report"]["summary"])
        guard = self.site / "roads" / "roof.ae"
        guard.write_text("protection roof { box = { min = [25,53,43] max = [25,54,43] } allows = [lane] }\n")
        with self.assertRaises(ReviewRefused):
            checked_review(self.ae, self.site, self.inputs, [offer])
        self.assertIn("protect", self.solve(stop=True).lower())
        guard.unlink()
        for extra in ("structures = none tunnel_type = std_bored", ""):
            self.road(line, extra=extra)
            summary = self.solve()
            self.assertIn("Needs a tunnel", summary)
            self.assertNotIn("Proposes tunnel", summary)
            advice = "Set tunnel_type or write the tunnel by hand"
            if extra:
                self.assertNotIn(advice, summary)
            else:
                self.assertIn(advice, summary)

    def test_thin_tunnel_uses_the_selected_method_and_least_cover(self):
        self.road([[20, 55, 40], [35, 55, 40]], extra="tunnel_type = mine")
        kind = self.site / "roads" / "mine.ae"
        for method in ("bored", "covered", "either"):
            with self.subTest(method=method):
                kind.write_text(f"tunnel_type mine {{ method = {method} min_cover = 3 clear_height = 6 "
                                "lining = [{ part = lining }] }\n")
                summary = self.solve(stop=True) if method == "bored" else self.bridge_offer()["report"]["summary"]
                if method == "bored":
                    self.assertIn("2 blocks of ground over its lining", summary)
                    self.assertIn("Allow a deeper cut or choose another line", summary)
                else:
                    self.assertIn("Proposes tunnel", summary)

    def test_a_single_high_station_still_needs_cover_for_a_bored_tunnel(self):
        capture = self.capture()
        for index, chunk in enumerate(capture["chunks"]):
            if chunk["chunk"] == [1, 2]:
                capture["chunks"][index] = terrain.chunk(
                    1, 2, lambda x, z: (64 if x == 25 else 55, None))
        self.save(capture)
        self.road([[20, 55, 40], [30, 55, 40]], extra="tunnel_type = std_bored")
        summary = self.solve(stop=True)
        self.assertIn("needs min_cover 2 but at most 1", summary)
        self.assertIn("Allow a deeper cut or choose another line", summary)
        self.road([[20, 55, 40], [30, 55, 40]], extra="tunnel_type = std_covered")
        self.assertIn("A tunnel at station 5 needs at least two stations", self.solve())

    def test_an_existing_tunnel_uses_the_named_type_and_its_width_override(self):
        self.road([[20, 52, 40], [35, 52, 40]], 13, extra="structures = none tunnel_type = mine")
        kind = self.site / "roads" / "mine.ae"
        kind.write_text("tunnel_type mine { clear_width = 11 clear_height = 3 lining = [{ part = lining }] }\n")
        self.bore_kit()
        tube = self.site / "roads" / "tube.ae"
        text = 'tunnel tube { carries = lane type = mine kit = "kits/bore.aekit" }\n'
        tube.write_text(text)
        self.assertIn("clear_width 11 but the road is 13 blocks wide", self.solve(stop=True))
        tube.write_text(text.replace("type = mine", "type = mine clear_width = 13"))
        self.assertIn("clear_height 3 but the road needs 4 blocks", self.solve(stop=True))
        kind.write_text(kind.read_text().replace("height = 3", "height = 4"))
        self.assertIn("Covered by an existing tunnel", self.solve())
        tube.write_text(text.replace("type = mine", "type = std_bored"))
        self.assertIn("Covered by an existing tunnel", self.solve())

    def test_tunnel_room_includes_the_full_street_and_its_raised_walks(self):
        self.road([[20, 52, 40], [35, 52, 40]], 13, "std_street", extra="tunnel_type = mine")
        kind = self.site / "roads" / "mine.ae"
        kind.write_text("tunnel_type mine { clear_width = 11 clear_height = 4 lining = [{ part = lining }] }\n")
        self.assertIn("clear_width 11 but the road is 13 blocks wide", self.solve(stop=True))
        kind.write_text(kind.read_text().replace("11", "13"))
        self.assertIn("clear_height 4 but the road needs 5 blocks", self.solve(stop=True))
        kind.write_text(kind.read_text().replace("height = 4", "height = 7"))
        self.assertIn("Proposes tunnel", self.bridge_offer()["report"]["summary"])
        self.bore_kit()
        (self.site / "roads" / "tube.ae").write_text('tunnel tube { carries = lane type = mine kit = "kits/bore.aekit" }\n')
        self.assertIn("Covered by an existing tunnel", self.solve())

    def test_tunnel_cover_is_guarded_across_files_and_splits_the_request(self):
        self.road([[20, 52, 40], [40, 52, 40]], extra="tunnel_type = std_bored")
        offer = run(self.ae, self.site, "solve", "lane", "--component", "roadways",
                    "--solver", "road", *self.inputs)[-1]["result"]
        tube = self.site / "roads" / "tube.ae"
        self.bore_kit()
        tube.write_text('tunnel tube { carries = lane from_at = [25,52,40] to_at = [35,52,40] '
                        'kit = "kits/bore.aekit" }\n')
        with self.assertRaises(ReviewRefused):
            checked_review(self.ae, self.site, self.inputs, [offer])
        offer = self.bridge_offer()
        summary = offer["report"]["summary"]
        self.assertEqual(summary.count("Proposes tunnel"), 2)
        design = self.accept_bridge(offer)
        self.assertIn("to_at = [24, 52, 40]", design)
        self.assertIn("from_at = [36, 52, 40]", design)
        self.assertIn("Covered by an existing tunnel", self.solve())
        self.road([[20, 52, 40], [40, 52, 40]], extra="tunnel_type = std_bored")
        tube.write_text('tunnel tube { carries = lane kit = "kits/bore.aekit" }\n')
        summary = self.stale(["lane", "tube"])["lane"]
        self.assertIn("Covered by an existing tunnel", summary)
        self.assertNotIn("Proposes tunnel", summary)
        tube.unlink()
        for file in ("tube.formation", "tube.solved"):
            (self.site / "roads" / "data/solved" / file).unlink()
        self.assertIn("Proposes tunnel", self.stale(["lane"], ("lane_tunnel_0",))["lane"])

    def test_tunnel_crossing_advice_in_both_directions(self):
        self.road([[20, 52, 40], [58, 52, 40]], name="lower")
        self.road([[40, 65, 20], [40, 65, 60]], name="upper")
        tube = self.site / "roads" / "tube.ae"
        self.bore_kit()
        text = 'tunnel tube { carries = lower from = 5 to = 30 kit = "kits/bore.aekit" }\n'
        tube.write_text(text)
        for name in ("upper", "lower"):
            self.assertIn("Add upper to crosses of tunnel tube.", self.solve(name))
        self.assertEqual(tube.read_text(), text)
        tube.write_text(text.replace("to = 30", "to = 30 crosses = [upper]"))
        for name in ("upper", "lower"):
            self.assertNotIn("Add upper", self.solve(name))

    def test_a_join_one_block_higher_is_not_a_tunnel_crossing(self):
        self.road([[20, 52, 40], [58, 52, 40]], name="lower")
        self.road([[40, 53, 20], [40, 53, 60]], name="upper")
        self.bore_kit()
        (self.site / "roads" / "tube.ae").write_text('tunnel tube { carries = lower kit = "kits/bore.aekit" }\n')
        for name in ("upper", "lower"):
            self.assertNotIn("Add upper", self.solve(name))

    def test_tunnel_review_requires_infrastructure_in_uses(self):
        site = self.site / "world.ae"
        full = site.read_text()
        reduced = full.replace('"urban_infrastructure", ', '')
        self.road([[20, 52, 40], [35, 52, 40]], extra="tunnel_type = std_bored")
        path = self.site / "roads" / "lane.ae"
        before = path.read_bytes()
        site.write_text(reduced)
        event = run(self.ae, self.site, "solve", "lane", "--component", "roadways",
                    "--solver", "road", *self.inputs, expect=1)[-1]
        self.assertIn("AE8026", [finding["code"] for finding in event["findings"]])
        self.assertIn("The uses list in world.ae omits urban_infrastructure", event["result"]["report"]["summary"])
        self.assertEqual(path.read_bytes(), before)
        self.assertFalse((self.site / "roads" / "data/solved/lane.detail").exists())
        site.write_text(full)
        offer = self.bridge_offer()
        self.assertIn("Proposes tunnel lane_tunnel_0", offer["report"]["summary"])
        site.write_text(reduced)
        with self.assertRaises(ReviewRefused):
            self.accept_bridge(offer)
        self.assertEqual(path.read_bytes(), before)
        self.assertFalse((self.site / "roads" / "data/solved/lane.detail").exists())
        site.write_text(full)
        self.accept_bridge(self.bridge_offer())
        self.stale(["lane_tunnel_0"])
        self.plan()
        self.stale([])

    def test_tunnel_kit_reference_and_type_are_guarded(self):
        self.bore_kit()
        line = [[20, 52, 40], [35, 52, 40]]
        self.road(line, extra='tunnel_type = std_bored tunnel_kit = "kits/bore.aekit"')
        offer = self.bridge_offer()
        kit = self.site / "roads" / "data/kits/bore.aekit"
        copy = kit.with_name("copy.aekit")
        shutil.copyfile(kit, copy)
        self.road(line, extra='tunnel_type = std_bored tunnel_kit = "kits/copy.aekit"')
        with self.assertRaises(ReviewRefused):
            self.accept_bridge(offer)
        offer = self.bridge_offer()
        copy.write_text(copy.read_text() + "\n")
        with self.assertRaises(ReviewRefused):
            self.accept_bridge(offer)
        self.accept_bridge(self.bridge_offer())
        self.stale(["lane_tunnel_0"])
        path = self.site / "roads" / "lane.ae"
        path.write_text(path.read_text().replace("tunnel_type = std_bored", "tunnel_type = std_covered"))
        summaries = self.stale(["lane", "lane_tunnel_0"])
        self.assertIn("Covered by an existing tunnel", summaries["lane"])
        self.assertIn("type = std_bored", path.read_text().split("tunnel lane_tunnel_0")[1])
        self.stale([])

    def cliff(self, wet):
        def surface(x, z):
            if 24 <= z < 66:
                return 39, 44 if wet else None
            return 64, None

        capture = self.capture()
        capture["chunks"] = [terrain.chunk(*chunk["chunk"], surface) for chunk in capture["chunks"]]
        self.save(capture)

    def test_slanted_cliff_stops_at_the_same_rock_in_both_directions(self):
        line = [[26, 52, 18], [42, 52, 90]]
        for wet in (False, True):
            self.cliff(wet)
            for direction in (line, line[::-1]):
                with self.subTest(wet=wet, direction=direction):
                    self.road(direction)
                    result = run(self.ae, self.site, "solve", "lane", "--component", "roadways",
                                 "--solver", "road", *self.inputs, expect=1)[-1]["result"]
                    self.assertEqual(result["outcome"], "stopped")
                    self.assertIsNone(result["edit"])
                    self.assertFalse(result["files"])
                    self.assertEqual(result["report"]["stops"], [{
                        "box": {"min": [35, 53, 66], "max": [35, 53, 66]},
                        "subject": {"element": "roads.lane", "member": "type"},
                        "reason": "minecraft:stone blocks the lane within clear_over_road. "
                                  "The slanted road meets high ground at the edge of the bridge. "
                                  "Cross the cliff on a straight section along x or z."}])

    def test_slanted_cliff_keeps_a_stone_post_at_the_opening(self):
        self.cliff(False)
        capture = self.capture()
        for x in (44, 56, 68, 80):
            put(capture, (x, 53, 66), "air")
        self.save(capture)
        self.add_posts(z=66, height=52, block="minecraft:stone")
        original = self.capture()
        self.road([[35, 52, 18], [51, 52, 90]])
        reason = self.solve(stop=True)
        self.assertIn("posts blocks the lane at (44, 53, 66)", reason)
        self.assertNotIn("cliff", reason)
        self.assertEqual(self.capture(), original)
        self.assertEqual(read(self.capture(), (44, 53, 66))["block"], "minecraft:stone")

    def test_square_cliff_clears_with_two_tunnels_and_a_bridge(self):
        self.cliff(False)
        original = self.capture()
        line = [[34, 52, 18], [34, 52, 90]]
        self.road(line)
        self.trench_bridge("from = 6 to = 47")
        self.bore_kit()
        for name, start, end in (("north", 0, 5), ("south", 48, 72)):
            (self.site / "roads" / (name + ".ae")).write_text(
                f'tunnel {name} {{ carries = lane from = {start} to = {end} kit = "kits/bore.aekit" }}\n')
        names = ["lane", "north", "south", "span"]
        self.stale(names)
        self.build(self.plan())
        capture = self.capture()
        for z in (23, 66):
            for x in range(31, 38):
                for y in range(53, 57):
                    self.assertEqual(read(capture, (x, y, z))["block"], "minecraft:air", (x, y, z))
        self.stale(names)
        self.settled(names)

        self.road(line, extra="remove = yes")
        for name in names[1:]:
            design = self.site / "roads" / (name + ".ae")
            design.write_text(design.read_text().replace("}", "remove = yes }"))
        self.stale(names)
        self.build(self.plan())
        self.stale(names)
        self.settled(names)
        self.assertEqual(self.capture()["chunks"], original["chunks"])

    def dry_trench(self, floor=40):
        capture = terrain.capture("level")
        for index, chunk in enumerate(capture["chunks"]):
            cx, cz = chunk["chunk"]
            if 2 <= cx <= 4 and cz == 2:
                capture["chunks"][index] = terrain.chunk(
                    cx, cz, lambda x, z: (floor if 36 <= x < 68 else 64, None))
        return capture

    def trench_bridge(self, bridge_range=""):
        self.bents_kit()
        (self.site / "roads" / "span.ae").write_text(
            f'bridge span {{ carries = lane {bridge_range} type = std_bents kit = "kits/bents.aekit" }}\n')

    def test_a_bridge_alone_leaves_both_trench_ends_blocked(self):
        self.save(self.dry_trench())
        self.road([[20, 52, 40], [80, 52, 40]])
        self.trench_bridge()
        reports = self.stale(["lane", "span"])
        self.assertIn("over low ground at stations 16 to 47. Covered by an existing bridge.", reports["lane"])
        self.assertEqual(read(self.capture(), (25, 53, 40))["block"], "minecraft:stone")
        # The five travel columns run between the two rails. Only the first block
        # above each column in high ground should be reported, including the corners.
        blocked = [(x, 53, z) for x in (*range(20, 36), *range(68, 81)) for z in range(38, 43)]
        self.blocked_clearance("lane", *blocked, advice="Check the tunnel")

    def test_a_slanted_bridge_needs_clear_travel_at_both_ends(self):
        self.save(self.dry_trench())
        self.road([[20, 52, 36], [80, 52, 44]])
        self.trench_bridge()
        self.stale(["lane", "span"])
        band = columns(self.payloads("lane")[0])
        blocked = [(x, y + 1, z) for (x, z), (_, y, use, _) in band
                   if use == 0 and not 36 <= x < 68]
        self.assertTrue(any(x == 20 for x, _, _ in blocked))
        self.assertTrue(any(x == 80 for x, _, _ in blocked))
        self.blocked_clearance("lane", *blocked, advice="Check the tunnel")

    def test_tunnels_and_a_bridge_clear_the_dry_trench(self):
        self.save(self.dry_trench())
        self.road([[20, 52, 40], [80, 52, 40]])
        self.trench_bridge("from = 16 to = 47")
        self.bore_kit()
        for name, start, end in (("west", 0, 15), ("east", 48, 60)):
            (self.site / "roads" / (name + ".ae")).write_text(
                f'tunnel {name} {{ carries = lane from = {start} to = {end} kit = "kits/bore.aekit" }}\n')
        names = ["lane", "east", "span", "west"]
        self.stale(names)
        self.build(self.plan())
        capture = self.capture()
        for at in ((20, 53, 38), (25, 53, 40), (80, 53, 42)):
            self.assertEqual(read(capture, at)["block"], "minecraft:air", at)
        self.stale(names)
        self.settled(names)

    def freeway_bank(self, floor, *, stepped=False, fitted=True, high=81):
        """Put one rock column at the last drive strip, five blocks from the center."""
        def surface(x, z):
            if (x, z) == (32, 45):
                return high, None
            if stepped and x == 32 and 40 < z < 45:
                return min(80, floor + (z - 40) * 2), None
            return floor, None

        capture = self.capture()
        capture["chunks"] = [terrain.chunk(*chunk["chunk"], surface) for chunk in capture["chunks"]]
        for y in range(high - 2, high + 1):
            put(capture, (32, y, 45), "stone")
        self.save(capture)
        self.road([[16, 80, 40], [64, 80, 40]], 13, "std_freeway")
        (self.site / "roads" / "settings.ae").write_text("settings roadways { max_cut = 16 }\n")
        if fitted:
            (self.site / "roads" / "grade.ae").write_text(
                "earthwork grade { areas = [{ box = { min = [5,48,5] max = [90,110,85] } }] "
                "cut_slope = 1 fill_slope = 2 replant = none fits = [lane] }\n")

    def test_fitted_bank_explains_the_hanging_center(self):
        self.freeway_bank(60, high=96)
        self.assertEqual(
            self.solve(stop=True),
            "minecraft:stone blocks the lane within clear_over_road. "
            "At (32, 81, 45) the bank reaches Y 96, 16 blocks above the deck. "
            "The center at (32, 80, 40) is 20 blocks above the original survey at Y 60, exceeding max_fill 6. "
            "This station hangs, so the fitted earthwork has no pin here. "
            "Move the line clear of the bank or regrade the assembly to bring the center within "
            "the standing limits and solve again.")

    def check_fitted_bank_at_fill_limit(self, stepped):
        self.freeway_bank(73, stepped=stepped)
        message = self.solve(stop=True)
        self.assertIn("At (32, 81, 45) the bank reaches Y 81", message)
        self.assertIn("7 blocks above the original survey at Y 73, exceeding max_fill 6", message)
        self.freeway_bank(74, stepped=stepped)
        self.assertIn("ground above the deck at (32, 81, 45)", self.solve())
        self.stale(["grade"])
        self.build(self.plan())
        self.assertEqual(read(self.capture(), (32, 81, 45))["block"], "minecraft:air")

    def test_fitted_bank_at_the_fill_limit(self):
        self.check_fitted_bank_at_fill_limit(False)

    def test_fitted_stepped_bank_at_the_fill_limit(self):
        self.check_fitted_bank_at_fill_limit(True)

    def test_widening_into_a_bank_keeps_the_original_center_survey(self):
        self.freeway_bank(73)
        self.road([[16, 80, 40], [64, 80, 40]], 7)
        self.assertIn("over low ground", self.solve())
        self.freeway_bank(74)
        message = self.solve(stop=True)
        self.assertIn("7 blocks above the original survey at Y 73, exceeding max_fill 6", message)
        self.assertIn("The road retains this survey even after recapture.", message)
        self.assertNotIn("regrade", message)
        self.road([[16, 80, 38], [64, 80, 38]], 13, "std_freeway")
        self.assertIn("Length 48 blocks", self.solve())

    def test_bank_without_a_fit_keeps_the_ordinary_stop(self):
        self.freeway_bank(73, fitted=False)
        self.assertEqual(
            self.solve(stop=True),
            "minecraft:stone blocks the lane within clear_over_road. "
            "Move the obstruction or adjust the line and strips to leave room.")

    def test_fitted_floating_stone_is_not_a_bank(self):
        self.freeway_bank(73)
        capture = self.capture()
        put(capture, (32, 80, 45), "air")
        self.save(capture)
        self.assertEqual(
            self.solve(stop=True),
            "minecraft:stone blocks the lane within clear_over_road. "
            "Move the obstruction or adjust the line and strips to leave room.")

    def test_a_fitted_grade_clears_the_approach_to_a_bridge(self):
        capture = self.dry_trench(floor=58)
        stone = (25, 66, 40)
        put(capture, stone, "stone")
        self.save(capture)
        self.road([[20, 65, 40], [80, 65, 40]])
        self.trench_bridge("from = 16 to = 47")
        (self.site / "roads" / "grade.ae").write_text(
            "earthwork grade { areas = [{ box = { min = [5,48,23] max = [31,84,56] } }] "
            "cut_slope = 1 fill_slope = 2 replant = none fits = [lane] }\n")
        names = ["lane", "grade", "span"]
        self.stale(names)
        self.build(self.plan())
        self.assertEqual(read(self.capture(), stone)["block"], "minecraft:air")
        self.stale(names)
        self.settled(names)

    def bents_kit(self):
        kit = self.site / "roads" / "data/kits/bents.aekit"
        kit.parent.mkdir(parents=True, exist_ok=True)
        kit.write_text("""kit bents {
  version = 1
  roles = {
    leg = "minecraft:stone_bricks"
    cap = "minecraft:polished_andesite"
    footing = "minecraft:bricks"
  }
  legend = { l = leg c = cap f = footing }
}
""")
    def cross_river(self, width, kind, rail_y):
        self.save(terrain.capture("river"))
        self.bents_kit()
        (self.site / "roads" / "settings.ae").write_text("settings urban_infrastructure { clear_over_water = 0 }\n")
        self.road([[12, 65, 40], [89, 65, 40]], width, kind, name="road")
        summary = self.solve("road")
        self.assertIn("over water at stations 24 to 55", summary)
        self.assertIn("Needs a bridge", summary)
        self.assertIn("No earthwork needed", summary)
        self.assertNotIn("The railing leaves", summary)
        self.check_unclaimed("stations 24 to 55", 32 * width, "road")

        body = self.payloads("road")[0]
        rows = pins(solved_payload(self.site, "road", "formation"))
        self.assertEqual([(x, z, top) for x, z, top, _, _ in rows],
                         [(x, z, 64) for x in range(12, 90) if not 36 <= x <= 67
                          for z in range(40 - width // 2, 41 + width // 2)])
        cells, claims = handover(body)
        edges = (40 - width // 2, 40 + width // 2)
        expected = {(x, rail_y, z) for x in range(36, 68) for z in edges}
        self.assertEqual({at for at, (_, _, target) in cells.items()
                          if target[0] == "minecraft:stone_brick_wall"}, expected)
        self.assertTrue(expected <= claims.keys())
        bridge = self.site / "roads" / "arch.ae"
        bridge.write_text('bridge arch { carries = road type = std_bents in_water = yes kit = "kits/bents.aekit" }\n')
        self.stale(["road", "arch"])
        path = self.plan()
        self.build(path)
        summary = self.stale(["road", "arch"])["road"]
        self.assertIn("over water at stations 24 to 55", summary)
        self.settled(["road", "arch"])
        bridge.unlink()
        for file in (self.site / "roads" / "data/solved").glob("arch.*"):
            file.unlink()
        self.stale(["road"])
        self.check_unclaimed("stations 24 to 55", 32 * width, "road")

    def check_unclaimed(self, label, count, name="lane"):
        event = run(self.ae, self.site, "plan", *self.inputs)[-1]
        finding, = [f for f in event["findings"] if f["code"] == "AE4173"]
        self.assertEqual((finding["code"], local(finding["name"]), finding["message"]),
                         ("AE4173", name, f"No element carries this span of roads.{name}: " + label))
        self.assertEqual(len(finding["cells"]) + finding.get("cells_omitted", 0), count)
        self.assertTrue(json.loads((self.site / event["path"] / "manifest.json").read_bytes())["blocking"])

    def test_hanging_width_and_travel(self):
        self.road([[20, 72, 40], [65, 72, 40]], 35)
        self.assertIn("bridge can carry at most 33 blocks", self.solve(stop=True))
        self.road([[20, 72, 40], [65, 72, 40]], 33)
        self.assertIn("Needs a bridge", self.solve())
        self.road([[20, 72, 40], [65, 72, 40]], 1, "std_path")
        self.assertIn("no room for both railings and travel", self.solve(stop=True))
        (self.site / "roads" / "single.ae").write_text(
            "road_type single { strips = [{ name = run use = drive paint = asphalt }] }\n")
        self.road([[20, 72, 40], [65, 72, 40]], 1, "single")
        self.assertIn("no room for both railings and travel", self.solve(stop=True))

    def test_a_lateral_join_cannot_hide_the_opposite_exposed_face(self):
        for width, z, kind in ((1, 41, "std_path"), (7, 44, "std_lane")):
            for order in permutations(("path", "lane")):
                with self.subTest(width=width, order=order):
                    self.setUp()
                    self.road([[12, 72, 40], [48, 72, 40]], 1, "std_path", name="path")
                    self.road([[12, 72, z], [48, 72, z]], width, kind, name="lane")
                    if width == 7 and order[0] == "lane":
                        self.solve("lane")
                        self.assertEqual(self.rails_on(("lane",)), {(x, 73, 47) for x in range(12, 49)})
                    blocked = order[0] if width == 1 else "path"
                    self.assertIn("no room for both railings and travel", self.solve(blocked, stop=True))

    def test_tunnel_railings(self):
        for option in ("no", "yes"):
            with self.subTest(railings=option):
                self.setUp()
                self.tunnel_type(option)
                self.road([[20, 54, 40], [35, 54, 40]], 7, "bore")
                self.assertIn("through high ground at stations 0 to 15", self.solve())
                self.check_unclaimed("stations 0 to 15", 16 * 7)
                cells, _ = handover(self.payloads("lane")[0])
                rails = {at for at, (_, _, target) in cells.items()
                         if target[0] == "minecraft:stone_brick_wall"}
                expected = {(x, 55, z) for x in range(20, 36) for z in (37, 43)}
                self.assertEqual(rails, expected if option == "yes" else set())

    def tunnel_type(self, option):
        (self.site / "roads" / "type.ae").write_text(f"""road_type bore {{
  tunnel_railings = {option}
  strips = [
    {{ name = one use = edge width = 1 paint = edge }},
    {{ name = run use = drive paint = asphalt }},
    {{ name = two use = edge width = 1 paint = edge }}
  ]
}}
""")

    def test_tunnel_rails_may_use_stone_or_dirt(self):
        plain = (Path(__file__).resolve().parents[1] / "library/data/kits/plain.aekit").read_text()
        for material in ("stone", "dirt"):
            with self.subTest(material=material):
                self.setUp()
                self.tunnel_type("yes")
                kit = self.site / "roads" / "data/kits/rails.aekit"
                kit.parent.mkdir(parents=True)
                kit.write_text(plain.replace("kit plain", "kit rails")
                               .replace("minecraft:stone_brick_wall", "minecraft:" + material))
                self.road([[20, 54, 40], [35, 54, 40]], 7, "bore", extra='kit = "kits/rails.aekit"')
                self.assertIn("through high ground at stations 0 to 15", self.solve())
                self.check_unclaimed("stations 0 to 15", 16 * 7)
                cells, _ = handover(self.payloads("lane")[0])
                for x in range(20, 36):
                    for z in (37, 43):
                        self.assertEqual(cells[x, 55, z][2][0], "minecraft:" + material)

    def test_bored_tunnel_claims_a_road_through_rock(self):
        self.build_bored_lane()

    def build_bored_lane(self):
        self.road([[20, 52, 40], [35, 52, 40]], 7, "std_lane")
        self.assertIn("through high ground at stations 0 to 15", self.solve())
        self.bore_kit()
        (self.site / "roads" / "tube.ae").write_text('tunnel tube { carries = lane kit = "kits/bore.aekit" }\n')
        self.stale(["lane", "tube"])
        self.build(self.plan())
        self.assertIn("through high ground at stations 0 to 15", self.stale(["lane", "tube"])["lane"])
        self.settled(["lane", "tube"])

    def bore_kit(self):
        kit = self.site / "roads" / "data/kits/bore.aekit"
        kit.parent.mkdir(parents=True, exist_ok=True)
        kit.write_text("""kit bore {
  version = 1
  roles = {
    lining = "minecraft:stone_bricks"
    invert = "minecraft:bricks"
    tunnel_rib = "minecraft:polished_andesite"
    portal = "minecraft:smooth_stone"
    lamp_light = "minecraft:white_concrete"
  }
  legend = { l = lining i = invert r = tunnel_rib p = portal b = lamp_light }
}
""")

    def blocked_contact(self, at, member):
        """Check the addressed stop and that the refused solve offered no changes."""
        event = run(self.ae, self.site, "solve", "lane", "--component", "roadways",
                    "--solver", "road", *self.inputs, expect=1)[-1]
        result = event["result"]
        self.assertEqual(result["outcome"], "stopped")
        self.assertIsNone(result["edit"])
        self.assertFalse(result["files"])
        stop, = result["report"]["stops"]
        self.assertEqual(stop["subject"], {"element": "roads.lane", "member": member})
        self.assertEqual(stop["box"], {"min": list(at), "max": list(at)})
        return stop["reason"]

    def test_built_tunnel_blocks_a_move_and_a_wider_edge(self):
        self.build_bored_lane()
        self.road([[20, 52, 44], [35, 52, 44]])
        reason = self.blocked_contact((20, 53, 44), "line")
        self.assertIn("Road lane needs clear space at (20, 53, 44).", reason)
        self.assertIn("The indexed builder tube carries lane.", reason)
        self.assertIn("For a tunnel, restore the last built road design", reason)
        self.assertIn("If tube is a fixtures element", reason)
        self.assertIn("If tube is a bridge", reason)

        self.road([[20, 52, 40], [35, 52, 40]], 9)
        at = (20, 52, 36)
        reason = self.blocked_contact(at, "detail")
        self.assertIn("cannot replace minecraft:polished_andesite with minecraft:light_gray_concrete", reason)
        self.assertIn("The indexed builder tube carries lane.", reason)
        self.assertNotIn("keep box", reason)

        guard = self.site / "roads" / "protection.ae"
        guard.write_text(f"protection obstruction {{ box = {{ min = {list(at)} max = {list(at)} }} "
                         "allows = [tube] }\n")
        self.assertEqual(self.blocked_contact(at, "detail"), "Site protection prevents the change here.")
        guard.unlink()
        capture = self.capture()
        put(capture, at, "bricks")
        self.save(capture)
        self.assertEqual(self.blocked_contact(at, "detail"),
                         "The planned change cannot replace minecraft:bricks with minecraft:light_gray_concrete.")

    def test_built_bridge_blocks_a_lower_edge_but_allows_a_clear_move(self):
        self.save(terrain.capture("river"))
        self.bents_kit()
        (self.site / "roads" / "settings.ae").write_text("settings urban_infrastructure { clear_over_water = 0 }\n")
        (self.site / "roads" / "arch.ae").write_text(
            'bridge arch { carries = lane type = std_bents in_water = yes kit = "kits/bents.aekit" }\n')
        self.road([[12, 65, 40], [89, 65, 40]])
        self.stale(["lane", "arch"])
        self.build(self.plan())
        self.stale(["lane", "arch"])
        self.settled(["lane", "arch"])

        self.road([[12, 64, 40], [89, 64, 40]])
        reason = self.blocked_contact((12, 64, 37), "detail")
        self.assertIn("cannot replace minecraft:stone_bricks with minecraft:light_gray_concrete", reason)
        self.assertIn("The indexed builder arch carries lane.", reason)
        self.assertIn("If arch is a bridge, restore the last built road design. "
                      "Before removing the bridge, verify on a separate copy that its supports "
                      "fit the proposed road. If they do, set remove = yes on arch alone.", reason)
        self.assertIn("Solve and check the plan. Only if the bridge removal accounts for every "
                      "uncovered span, temporarily downgrade AE4173 on lane. "
                      "Solve and recheck every uncovered span before each downgraded build, including the "
                      "removal and each road edit.", reason)
        self.assertIn("remove = no on arch", reason)
        self.assertIn("Remove the downgrade after AE5470", reason)
        self.assertNotIn("keep box", reason)

        self.road([[12, 65, 44], [89, 65, 44]], 9)
        self.stale(["lane", "arch"])
        self.build(self.plan())
        self.stale(["lane", "arch"])
        self.settled(["lane", "arch"])

    def test_railings_on_a_rising_slant(self):
        line = [[12, 72, 12], [48, 75, 36]]
        self.road(line)
        self.solve()
        self.check_lane_rails(98)
        self.road(line, 13, "std_street")
        self.assertIn("Needs a bridge", self.solve())
        cells, _ = handover(self.payloads("lane")[0])
        rails = {at for at, (_, _, target) in cells.items()
                 if target[0] == "minecraft:stone_brick_wall"}
        self.assertTrue({(15, 74, 7), (9, 74, 17), (51, 77, 31), (45, 77, 41)} <= rails)
        self.assertEqual(len(rails), 122)
        self.assertGreater(len({y for _, y, _ in rails}), 2)
        band = dict(columns(self.payloads("lane")[0]))
        treads = {(x, z) for x, _, z in rails if any(
            (x + dx, z + dz) in band and band[x + dx, z + dz][1] == band[x, z][1] + 1
            for dx, dz in ((0, 1), (0, -1), (1, 0), (-1, 0)))}
        self.assertTrue(treads)
        for x, y, z in rails:
            expected = ("minecraft:smooth_stone", {}) if (x, z) in treads else SIDEWALK
            self.assertEqual(cells[x, y - 1, z][2], expected, (x, y, z))
        for x, y, z in rails:
            self.assertIn((x, y - 1, z), cells)
            self.assertNotIn((x, y + 1, z), cells)

    def check_lane_rails(self, count):
        rails = self.rails_on(("lane",))
        band = dict(columns(self.payloads("lane")[0]))
        self.assertEqual(len(rails), count)
        self.assertEqual({(x, z) for x, _, z in rails},
                         {at for at, (_, _, use, _) in band.items() if use == 1})

    def test_departing_hanging_road_passes_rails_to_new_keeper(self):
        for built in (False, True):
            with self.subTest(built=built):
                self.setUp()
                line = [[12, 72, 40], [48, 72, 40]]
                self.road(line, name="west")
                self.solve("west")
                if built:
                    self.bents_kit()
                    (self.site / "roads" / "arch.ae").write_text(
                        'bridge arch { carries = west type = std_bents kit = "kits/bents.aekit" }\n')
                    self.stale(["west", "arch"])
                    self.build(self.plan())
                    self.stale(["west", "arch"])
                    (self.site / "roads" / "arch.ae").write_text(
                        'bridge arch { carries = east type = std_bents kit = "kits/bents.aekit" }\n')
                self.road(line, name="west", extra="remove = yes")
                self.road(line, name="east")
                self.assertIn("Solve east first", self.solve("west", stop=True))
                self.solve("east")
                self.solve("west")
                east, claims = handover(self.payloads("east")[0])
                west = solved_payload(self.site, "west", "detail")
                old_writes, old_claims = handover(west, allow_removed=True)
                self.assertFalse(old_writes)
                self.assertFalse(old_claims)
                for x in range(12, 49):
                    for z in (37, 43):
                        at = (x, 73, z)
                        self.assertEqual(east[at][0], 0)
                        self.assertEqual(east[at][1][0], "minecraft:stone_brick_wall" if built else "minecraft:air")
                        self.assertEqual(claims[at], (0, ("minecraft:air", {})))
                if built:
                    accept_review(self.site, solve_stale(self.ae, self.site, self.inputs))
                    self.settled(["west", "east", "arch"])
                    # The replacement only confirms the deck and rails. Its new name owns no cell.
                    self.archive("west")
                    self.check_still_built("west", 37 * (7 + 2), stale=True)
                    self.assertIn("Restore the element and complete the handover first.",
                                  self.solve("east", stop=True))

    def test_removing_a_fitted_bridge_and_its_last_road_restores_the_site(self):
        """Keep the fit through both solves so the grade can return the original ground."""
        original = self.capture()["chunks"]
        self.bents_kit()
        line = [[12, 72, 40], [48, 72, 40]]
        bridge = self.site / "roads" / "arch.ae"
        grade = self.site / "roads" / "grade.ae"
        fit = ("earthwork grade { areas = [{ box = { min = [5,48,23] max = [58,84,56] } }] "
               "cut_slope = 1 fill_slope = 1 replant = none fits = [%s] }\n")
        carries = 'bridge arch { carries = %s type = std_bents kit = "kits/bents.aekit" }\n'
        names = ["west", "arch", "grade"]
        self.road(line, name="west")
        bridge.write_text(carries % "west")
        grade.write_text(fit % "west, arch")
        self.stale(names)
        path = self.plan()
        writes = [cell for cell in planned_cells(path) if cell["kind"] == "write"]
        self.assertEqual({local(cell["owner"]["element"]) for cell in writes}, set(names))
        self.build(path)
        self.stale(names)
        self.settled(names, skipped_fills=["grade"])

        self.road(line, name="west", extra="remove = yes")
        bridge.write_text((carries % "west").replace("{", "{ remove = yes", 1))
        self.stale(names)
        path = self.plan()
        changes = [cell for cell in planned_cells(path) if cell["kind"] != "confirm"]
        self.assertEqual(len(changes), len({tuple(cell["at"]) for cell in changes}))
        self.build(path)
        self.stale(names)
        self.settled(names)
        self.assertEqual(self.capture()["chunks"], original)

    def test_a_fitted_bridge_keeps_its_supports_when_a_new_road_takes_the_deck(self):
        """Rebind the carrier before taking out its road. Keep the fit through the exchange."""
        self.bents_kit()
        line = [[12, 72, 40], [48, 72, 40]]
        bridge = self.site / "roads" / "arch.ae"
        grade = self.site / "roads" / "grade.ae"
        fit = ("earthwork grade { areas = [{ box = { min = [5,48,23] max = [58,84,56] } }] "
               "cut_slope = 1 fill_slope = 1 replant = none fits = [%s] }\n")
        carries = 'bridge arch { carries = %s type = std_bents kit = "kits/bents.aekit" }\n'
        self.road(line, name="west")
        bridge.write_text(carries % "west")
        grade.write_text(fit % "west, arch")
        names = ["west", "arch", "grade"]
        self.stale(names)
        path = self.plan()
        built = planned_cells(path)
        self.assertIn("roadways:body", {c["owner"]["role"] for c in built})
        self.assertTrue(any(local(c["owner"]["element"]) == "arch" for c in built))
        self.build(path)
        self.stale(names)
        # Earthworks skips its guarded fill where the bridge already stands.
        self.settled(names, skipped_fills=["grade"])
        original = self.capture()
        _, claims = handover(self.payloads("west")[0])

        # A new name needs an actual write before its confirmations can release the old owner.
        kit = self.site / "roads" / "data/kits/other.aekit"
        plain = ROOT / "library/data/kits/plain.aekit"
        kit.write_text(plain.read_text().replace("minecraft:gray_concrete", "minecraft:bricks")
                       .replace("minecraft:stone_brick_wall", "minecraft:bricks"))
        self.road(line, name="east", extra='kit = "kits/other.aekit"')
        self.road(line, name="west", extra="remove = yes")
        bridge.write_text(carries % "east")
        grade.write_text(fit % "west, east, arch")
        self.solve("east")
        self.solve("west")
        self.assertEqual(handover(self.payloads("east")[0])[1], claims)
        self.stale(["arch", "grade"])
        path = self.plan(["west", "arch", "grade"], skipped_fills=["grade"])
        # Each station has five asphalt blocks, two unchanged edges and two railings.
        asphalt = {(x, 72, z) for x in range(12, 49) for z in range(38, 43)}
        rails = {(x, 73, z) for x in range(12, 49) for z in (37, 43)}
        changes = [c for c in planned_cells(path) if c["kind"] != "confirm"]
        self.assertCountEqual([tuple(c["at"]) for c in changes], asphalt | rails)
        for change in changes:
            self.assertEqual(local(change["owner"]["element"]), "east")
            self.assertEqual(change["to"], {"block": "minecraft:bricks", "properties": {}})
        for at in asphalt | rails:
            put(original, at, "bricks")
        self.build(path)
        self.stale(["east", "arch", "west", "grade"])
        self.settled(["east", "west", "arch", "grade"], skipped_fills=["grade"])
        self.assertEqual(self.capture()["chunks"], original["chunks"])

        self.archive("west")
        grade.write_text(fit % "east, arch")
        self.check_release(["east", "arch", "grade"], ["west"], skipped_fills=["grade"])

    def test_hanging_walk_opens_its_own_crossing(self):
        for width in (3, 5, 7):
            with self.subTest(width=width):
                self.setUp()
                self.road([[12, 72, 40], [60, 72, 40], [60, 72, 70],
                           [30, 72, 70], [30, 72, 12]], width, "std_path", radius=[8, 8, 8])
                if width == 3:
                    self.assertIn("Widen the path", self.solve(stop=True))
                    continue
                self.solve()
                self.solve()
                rails = self.rails_on(("lane",))
                half = width // 2
                interior = {(x, y, z) for x, y, z in rails if abs(x - 30) <= half and abs(z - 40) <= half}
                self.assertFalse(interior, interior)
                for sign in (-1, 1):
                    self.assertIn((20, 73, 40 + sign * half), rails)
                    self.assertIn((30 + sign * half, 73, 20), rails)

    def test_joined_hanging_walk_and_lane_preserve_the_exterior_rails(self):
        for kind in ("std_lane", "foot"):
            for order in permutations(("lane", "path")):
                with self.subTest(kind=kind, order=order):
                    self.setUp()
                    (self.site / "roads" / "type.ae").write_text("""road_type foot {
  strips = [
    { name = left use = edge width = 1 paint = edge },
    { name = strip use = walk paint = sidewalk },
    { name = right use = edge width = 1 paint = edge }
  ]
}
""")
                    self.road([[12, 72, 40], [48, 72, 40]], 3, "std_path", name="path")
                    self.road([[48, 72, 40], [74, 72, 40]], 3, kind, name="lane")
                    for name in order + order:
                        self.solve(name)
                    self.assertEqual(self.rails_on(order), {(x, 73, z) for x in range(12, 75)
                                                            for z in (39, 41)})

    def test_a_remote_dip_keeps_the_whole_lane_crossing_under_check(self):
        for paint in ("railing", "edge"):
            for order in permutations(("path", "lane")):
                with self.subTest(paint=paint, order=order):
                    self.setUp()
                    capture = self.capture()
                    for i, chunk in enumerate(capture["chunks"]):
                        if chunk["chunk"] == [2, 1]:
                            capture["chunks"][i] = terrain.chunk(
                                2, 1, lambda x, z: (57 if (x, z) == (40, 20) else 64, None))
                    self.save(capture)
                    self.road([[12, 65, 40], [64, 65, 40]], 3, "std_path", name="path")
                    self.road([[40, 65, 12], [40, 65, 64]], 7, "border", name="lane")
                    self.crossing_border(paint)
                    self.solve(order[0])
                    if paint == "railing":
                        self.assertIn("the walk", self.solve(order[1], stop=True))
                    else:
                        self.solve(order[1])
                        for name in order:
                            self.solve(name)
                        self.assertEqual(self.rails_on(("lane",)), {(37, 66, 20), (43, 66, 20)})

    def crossing_border(self, paint):
        (self.site / "roads" / "type.ae").write_text(f"""road_type border {{
  strips = [
    {{ name = left use = edge width = 1 paint = {paint} }},
    {{ name = street use = drive paint = asphalt }},
    {{ name = right use = edge width = 1 paint = edge }}
  ]
}}
""")

    def test_walk_checks_the_face_between_two_other_winners(self):
        for paint in ("step", "edge"):
            for order in permutations(("path", "low", "high")):
                with self.subTest(paint=paint, order=order):
                    self.setUp()
                    self.crossing_border(paint)
                    self.road([[12, 72, 40], [64, 72, 40]], 3, "std_path", name="path")
                    self.road([[32, 72, 12], [32, 72, 64]], 7, "border", name="low")
                    self.road([[39, 73, 12], [39, 73, 64]], 7, "std_lane", name="high")
                    for name in order[:2]:
                        self.solve(name)
                    if paint == "step":
                        self.assertIn("the walk", self.solve(order[2], stop=True))
                    else:
                        self.solve(order[2])
                        for name in order:
                            self.solve(name)
                        low, _ = handover(self.payloads("low")[0])
                        high, _ = handover(self.payloads("high")[0])
                        self.assertEqual(low[35, 72, 40][2][0], "minecraft:light_gray_concrete")
                        self.assertEqual(high[36, 73, 40][2][0], "minecraft:light_gray_concrete")

    def test_standing_walk_checks_each_face_of_a_hanging_lane(self):
        for case in ("wall", "raised", "stripe", "flat", "line", "single"):
            for order in permutations(("lane", "path")):
                with self.subTest(case=case, order=order):
                    self.setUp()
                    (self.site / "roads" / "settings.ae").write_text("settings roadways { max_fill = 1 }\n")
                    paint = "railing" if case == "wall" else "edge"
                    rise = int(case == "raised")
                    mark = "line" if case == "line" else "railing"
                    lines = (f"lines = [{{ on_strip = left at = 0 paint = {mark} on = 1 off = 3 }}]"
                             if case in ("stripe", "line", "single") else "")
                    (self.site / "roads" / "type.ae").write_text(f"""road_type border {{
  strips = [
    {{ name = left use = edge width = 1 paint = {paint} up = {rise} }},
    {{ name = street use = drive paint = asphalt }},
    {{ name = right use = edge width = 1 paint = edge }}
  ]
  {lines}
}}
""")
                    y = 72 if case == "single" else 65
                    h = 72 if case == "single" else 66
                    self.road([[12, y, 40], [64, y, 40]], 3, "std_path", name="path")
                    self.road([[40, h, 12], [40, h, 64]], 7, "border", name="lane")
                    self.solve(order[0])
                    if case in ("flat", "line"):
                        self.solve(order[1])
                        for name in order:
                            self.solve(name)
                    else:
                        self.assertIn("the walk", self.solve(order[1], stop=True))

    def test_joined_hanging_walks_keep_an_open_passage_between_shared_rails(self):
        for shape, width in (("split", 3), ("wide", 5), ("overlap", 3),
                             ("reverse", 3), ("identical", 3), ("ell", 3), ("tee", 3)):
            for order in permutations(("west", "east")):
                with self.subTest(shape=shape, order=order):
                    self.setUp()
                    west = [[12, 72, 40], [48, 72, 40]]
                    east = [[48, 72, 40], [74, 72, 40]]
                    if shape == "overlap":
                        east[0][0] = 42
                    elif shape == "reverse":
                        west.reverse()
                        east.reverse()
                    elif shape == "identical":
                        west[1][0] = 74
                        east = west
                    elif shape in ("ell", "tee"):
                        east[1] = [48, 72, 70]
                        if shape == "tee":
                            west[1][0] = 74
                    self.road(west, width, "std_path", name="west")
                    self.road(east, width, "std_path", name="east")
                    for name in order + order:
                        self.solve(name)
                    rails = self.rails_on(order)
                    self.assertNotIn((48, 73, 40), rails)
                    if shape in ("ell", "tee"):
                        self.assertNotIn((48, 73, 41), rails)
                    else:
                        self.assertEqual(rails, {(x, 73, z) for x in range(12, 75)
                                                 for z in (40 - width // 2, 40 + width // 2)})

    def test_lost_hanging_stations_still_require_a_walk_across_the_lane(self):
        for shape in ("dip", "hump"):
            for paint in ("edge", "railing"):
                for order in permutations(("lane", "path")):
                    with self.subTest(shape=shape, paint=paint, order=order):
                        self.setUp()
                        y = 65 if shape == "dip" else 70
                        line = [[12, y, 40], [64, y, 40]]
                        if shape == "dip":
                            capture = self.capture()
                            for index, chunk in enumerate(capture["chunks"]):
                                if chunk["chunk"] == [2, 2]:
                                    capture["chunks"][index] = terrain.chunk(
                                        2, 2, lambda x, z: (57 if (x, z) == (40, 40) else 64, None))
                            self.save(capture)
                        else:
                            line[1:1] = [[36, y, 40], [40, y + 1, 40], [44, y, 40]]
                        (self.site / "roads" / "type.ae").write_text(f"""road_type border {{
  strips = [
    {{ name = left use = edge width = 1 paint = {paint} }},
    {{ name = street use = drive paint = asphalt }},
    {{ name = right use = edge width = 1 paint = edge }}
  ]
}}
""")
                        self.road(line, 3, "std_path", name="path")
                        self.road([[40, y, 12], [40, y, 64]], 7, "border", name="lane")
                        self.solve(order[0])
                        if paint == "railing":
                            if order[0] == "lane":
                                cells, _ = handover(self.payloads("lane")[0])
                                for z in (39, 40, 41):
                                    self.assertEqual(cells[43, y, z][2][0], "minecraft:stone_brick_wall")
                            self.assertIn("the walk", self.solve(order[1], stop=True))
                        else:
                            self.solve(order[1])
                            for name in order:
                                self.solve(name)

    def test_hanging_walk_crosses_an_actual_climbing_step(self):
        for order in permutations(("a_path", "z_path")):
            with self.subTest(order=order):
                self.setUp()
                self.road([[12, 72, 40], [64, 72, 40]], 3, "std_path", name="z_path")
                self.road([[40, 72, 12], [40, 73, 70]], 3, "std_path", name="a_path")
                for name in order + order:
                    self.solve(name)
                cells, _ = handover(self.payloads("a_path")[0])
                self.assertIn("slab", cells[40, 73, 40][2][0])

    def test_hanging_walk_cannot_detour_around_a_steep_crossing_face(self):
        for y in (72, 73):
            for order in permutations(("a_path", "z_path")):
                with self.subTest(y=y, order=order):
                    self.setUp()
                    self.road([[12, y, 40], [64, y, 40]], 5, "std_path", name="z_path")
                    self.road([[40, 72, 12], [40, 72, 64]], 7, "border", name="a_path")
                    (self.site / "roads" / "type.ae").write_text("""road_type border {
  min_radius = 4
  strips = [
    { name = left use = edge width = 1 paint = edge },
    { name = lanes use = drive paint = asphalt },
    { name = right use = edge width = 1 paint = edge }
  ]
  lines = [{ on_strip = left at = 0 paint = step on = 1 off = 3 }]
}
""")
                    self.solve(order[0])
                    if y == 73:
                        self.assertIn("the walk", self.solve(order[1], stop=True))
                    else:
                        self.solve(order[1])
                        for name in order:
                            self.solve(name)
                        cells, _ = handover(self.payloads("a_path")[0])
                        self.assertEqual(["slab" in cells[43, 72, z][2][0] for z in (39, 40, 41)],
                                         [False, True, False])

    def test_hanging_walk_checks_the_whole_crossing_in_both_orders(self):
        for case in ("standing", "fixed", "inner", "flat"):
            for first, second in (("path", "winner"), ("winner", "path")):
                with self.subTest(case=case, first=first):
                    self.setUp()
                    y = 66 if case in ("standing", "fixed") else 72
                    self.road([[12, y, 40], [64, y, 40]], 3, "std_path", name="path")
                    if case in ("standing", "fixed"):
                        (self.site / "roads" / "settings.ae").write_text("settings roadways { max_fill = 1 }\n")
                        kind = "road_type crossing { rank = 1 strips = [{ name = run use = walk paint = step }] }"
                        if case == "fixed":
                            kind = kind.replace("use = walk", "use = walk up = 0")
                        self.road([[40, 65, 12], [40, 65, 64]], 3, "crossing", name="winner")
                    else:
                        rise = int(case == "inner")
                        kind = f"""road_type crossing {{
  strips = [
    {{ name = left width = 1 use = edge paint = step }},
    {{ name = run use = drive up = {rise} paint = asphalt }},
    {{ name = right width = 1 use = edge paint = edge }}
  ]
}}"""
                        self.road([[40, 72, 12], [40, 72, 64]], 7, "crossing", name="winner")
                    (self.site / "roads" / "type.ae").write_text(kind + "\n")
                    self.solve(first)
                    if first == "winner" and case in ("standing", "fixed"):
                        cells, _ = handover(self.payloads("winner")[0])
                        self.assertNotIn((40, 66, 40), cells)
                    if case == "flat":
                        self.solve(second)
                    else:
                        self.assertIn("the walk", self.solve(second, stop=True))

    def test_hanging_walk_groups_adjacent_narrow_strips(self):
        for middle in ("walk", "edge"):
            with self.subTest(middle=middle):
                self.setUp()
                (self.site / "roads" / "type.ae").write_text(f"""road_type triple {{
  strips = [
    {{ name = left width = 1 use = walk paint = surface }},
    {{ name = middle width = 1 use = {middle} paint = surface }},
    {{ name = right use = walk paint = surface }}
  ]
}}
""")
                self.road([[12, 72, 40], [64, 72, 40]], 3, "triple")
                if middle == "edge":
                    self.assertIn("no continuous walking route", self.solve(stop=True))
                else:
                    summary = self.solve()
                    for side in ("left", "right"):
                        self.assertIn(f"requests 1 block on walk strip {side}. The railing leaves 0 blocks clear.",
                                      summary)
                    self.assertEqual(self.rails_on(("lane",)), {(x, 73, z) for x in range(12, 65) for z in (39, 41)})

    def test_hanging_walk_uses_flat_lane_edges_in_both_orders(self):
        for order in (("path", "lane"), ("lane", "path")):
            with self.subTest(order=order):
                self.setUp()
                self.road([[12, 72, 40], [64, 72, 40]], 3, "std_path", name="path")
                self.road([[40, 72, 12], [40, 72, 64]], name="lane")
                for name in order:
                    self.solve(name)
                self.solve("path")
                cells, _ = handover(self.payloads("lane")[0])
                for x in (37, 43):
                    self.assertEqual(cells[x, 72, 40][2][0], "minecraft:light_gray_concrete")
                    self.assertNotIn((x, 73, 40), cells)

    def test_hanging_walk_measures_the_accepted_slab(self):
        for rise, order in ((0, ("slab", "path")), (1, ("slab", "path")), (1, ("path", "slab"))):
            with self.subTest(rise=rise, order=order):
                self.setUp()
                (self.site / "roads" / "slab_type.ae").write_text(
                    "road_type slab_walk { rank = 1 strips = [{ name = run use = walk paint = step }] }\n")
                self.road([[12, 72 + rise, 40], [64, 72 + rise, 40]], 3, "std_path", name="path")
                self.road([[40, 72, 12], [40, 72, 64]], 3, "slab_walk", name="slab")
                first, second = order
                self.solve(first)
                if rise:
                    if first == "slab":
                        cells, _ = handover(self.payloads("slab")[0])
                        self.assertNotIn((40, 73, 40), cells)
                    self.assertIn("the walk", self.solve(second, stop=True))
                else:
                    self.solve(second)

    def test_hanging_walk_rejects_blocked_crossing_edges(self):
        for paint, raise_by in (("railing", 0), ("edge", 1)):
            with self.subTest(paint=paint, raise_by=raise_by):
                self.setUp()
                (self.site / "roads" / "type.ae").write_text(f"""road_type border {{
  strips = [
    {{ name = left use = edge width = 1 paint = {paint} up = {raise_by} }},
    {{ name = street use = drive paint = asphalt }},
    {{ name = right use = edge width = 1 paint = edge }}
  ]
}}
""")
                self.road([[12, 72, 40], [64, 72, 40]], 3, "std_path", name="path")
                self.road([[40, 72, 12], [40, 72, 64]], 7, "border", name="lane")
                self.solve("lane")
                self.assertIn("the walk", self.solve("path", stop=True))

    def test_late_crossing_writer_checks_the_accepted_walk(self):
        self.road([[12, 72, 40], [64, 72, 40]], 3, "std_path", name="path")
        self.road([[40, 72, 12], [40, 72, 64]], name="lane", extra='kit = "kits/closed.aekit"')
        kit = self.site / "roads" / "data/kits/closed.aekit"
        plain = (Path(__file__).resolve().parents[1] / "library/data/kits/plain.aekit").read_text()
        kit.parent.mkdir(parents=True, exist_ok=True)
        kit.write_text(plain.replace("kit plain", "kit closed").replace(
            "minecraft:light_gray_concrete", "minecraft:stone_brick_wall"))
        self.solve("path")
        self.assertIn("crossing blocks the walk", self.solve("lane", stop=True))

    def parade_type(self):
        text = (Path(__file__).resolve().parents[1] / "docs/types.md").read_text()
        start = text.index("road_type parade {")
        (self.site / "roads" / "parade.ae").write_text(text[start:text.index("\n}", start) + 2] + "\n")

    def test_hanging_parade_uses_actual_diagonal_ends(self):
        for ends in permutations(([12, 72, 12], [48, 72, 48])):
            with self.subTest(ends=ends):
                self.setUp()
                self.parade_type()
                self.road(list(ends), 15, "parade")
                self.solve()
                self.assertTrue(self.rails_on(("lane",)))

    def test_hanging_parade_keeps_two_separate_walks(self):
        self.parade_type()
        self.road([[12, 72, 40], [64, 72, 40]], 15, "parade")
        self.solve()
        cells, _ = handover(self.payloads("lane")[0])
        self.assertEqual(self.rails_on(("lane",)), {(x, 73, z) for x in range(12, 65) for z in (33, 47)})
        for x in range(12, 65):
            self.assertEqual(cells[x, 73, 40][2][0], "minecraft:green_concrete")
            self.assertNotIn((x, 73, 36), cells)
            self.assertNotIn((x, 73, 44), cells)

    def test_off_center_hanging_walk_reaches_both_ends(self):
        (self.site / "roads" / "type.ae").write_text("""road_type path {
  strips = [
    { name = left use = edge width = 3 paint = edge },
    { name = run use = walk width = 1 paint = surface },
    { name = right use = edge width = 1 paint = edge }
  ]
}
""")
        self.road([[12, 72, 40], [48, 72, 40]], 5, "path")
        self.assertIn("Needs a bridge", self.solve())
        cells, _ = handover(self.payloads("lane")[0])
        self.assertEqual({at for at, (_, _, state) in cells.items()
                          if state[0] == "minecraft:stone_brick_wall"},
                         {(x, 73, z) for x in range(12, 49) for z in (38, 42)})
        self.assertTrue(all(cells[x, 72, 41][2][0] == "minecraft:bricks" for x in range(12, 49)))

    def test_rail_takeover_at_the_end_of_a_bridge(self):
        """Transfer a built railing while the original bridge keeps every one of its supports."""
        for built, order in ((True, ("west", "east")), (True, ("east", "west")),
                             (False, ("west", "east")), (False, ("east", "west"))):
            with self.subTest(built=built, order=order):
                self.setUp()
                self.bents_kit()
                # The second bridge needs the shared end for its own abutment. Leave that end
                # open from the start and keep the first bridge's bents at fixed stations.
                (self.site / "roads" / "open.ae").write_text(
                    'bridge_type open_bents {\n'
                    '  abutments = start\n'
                    '  guides = [{ name = edge side = both }]\n'
                    '  supports = [{ part = leg every = 12 spacing = fixed start = 6 side = both '
                    'cap = cap cap_deep = 2 footing = footing }]\n'
                    '  slots = [{ name = parapet follows = edge up = 1 }]\n'
                    '}\n')
                self.road([[12, 72, 40], [48, 72, 40]], name="west")
                (self.site / "roads" / "firstspan.ae").write_text(
                    'bridge firstspan { carries = west type = open_bents kit = "kits/bents.aekit" }\n')
                self.stale(["west", "firstspan"])
                if built:
                    self.build(self.plan())
                    self.stale(["west", "firstspan"])
                (self.site / "roads" / "firstspan.ae").write_text(
                    'bridge firstspan { carries = west type = open_bents to = 35 kit = "kits/bents.aekit" }\n')
                extra = ""
                if order[0] == "east":
                    kit = self.site / "roads" / "data/kits/other.aekit"
                    source = Path(__file__).resolve().parents[1] / "library/data/kits/plain.aekit"
                    kit.write_text(source.read_text().replace("minecraft:stone_brick_wall", "minecraft:bricks"))
                    extra = 'kit = "kits/other.aekit"'
                self.road([[48, 72, 40], [74, 72, 40]], name="east", extra=extra)
                (self.site / "roads" / "secondspan.ae").write_text(
                    'bridge secondspan { carries = east type = std_bents kit = "kits/bents.aekit" }\n')
                for name in order:
                    self.solve(name)
                target = "minecraft:bricks" if extra else "minecraft:stone_brick_wall"
                before = "minecraft:stone_brick_wall" if built else "minecraft:air"
                self.check_rail_takeover(before, target)
                offers = solve_stale(self.ae, self.site, self.inputs)
                accept_review(self.site, offers)
                path = self.plan(["firstspan", "west"] if built else [])
                self.build(path)
                offers = solve_stale(self.ae, self.site, self.inputs)
                accept_review(self.site, offers)
                self.check_rail_takeover(target, target)
                self.settled(["west", "east", "firstspan", "secondspan"])
                if built and not extra:
                    self.repaint_adopted_rails()

    def repaint_adopted_rails(self):
        kit = self.site / "roads" / "data/kits/repaint.aekit"
        source = Path(__file__).resolve().parents[1] / "library/data/kits/plain.aekit"
        kit.write_text(source.read_text().replace("minecraft:stone_brick_wall", "minecraft:bricks"))
        self.road([[48, 72, 40], [74, 72, 40]], name="east", extra='kit = "kits/repaint.aekit"')
        self.solve("east")
        self.check_rail_takeover("minecraft:stone_brick_wall", "minecraft:bricks")
        accept_review(self.site, solve_stale(self.ae, self.site, self.inputs))
        self.build(self.plan(["west", "firstspan", "secondspan"]))
        accept_review(self.site, solve_stale(self.ae, self.site, self.inputs))
        self.check_rail_takeover("minecraft:bricks", "minecraft:bricks")
        self.settled(["west", "east", "firstspan", "secondspan"])

    def check_rail_takeover(self, before, target):
        west, original = handover(self.payloads("west")[0])
        east, new = handover(self.payloads("east")[0])
        for z in (37, 43):
            at = (48, 73, z)
            self.assertNotIn(at, west)
            self.assertEqual(east[at][0], 0)
            self.assertEqual(east[at][1][0], before)
            self.assertEqual(east[at][2][0], target)
            self.assertEqual(original[at], (0, ("minecraft:air", {})))
            self.assertNotIn(at, new)

    def test_slanted_seams_follow_the_actual_outer_faces(self):
        for offset in (11, 10, 12, 0):
            with self.subTest(offset=offset):
                self.setUp()
                for name, z in (("east", 12), ("west", 12 + offset)):
                    self.road([[12, 72, z], [48, 72, z + 36]], name=name)
                self.stale(["east", "west"])
                rails = self.rails_on(("east", "west"))
                rows = {-5, -4, offset + 4, offset + 5}
                if offset == 12:
                    rows.update((4, 5, 7, 8))
                self.assertEqual({(x, z - x) for x, y, z in rails if 18 <= x <= 41},
                                 {(x, row) for x in range(18, 42) for row in rows})

    def test_hanging_paths_require_a_walk_between_the_walls(self):
        for width, rise in ((3, 36), (3, 18), (3, 30), (3, 0), (5, 36)):
            with self.subTest(width=width, rise=rise):
                self.setUp()
                self.road([[12, 72, 12], [48, 72, 12 + rise]], width, "std_path")
                if width == 3 and rise:
                    self.assertIn("Widen the path", self.solve(stop=True))
                    continue
                self.solve()
                cells, _ = handover(self.payloads("lane")[0])
                free = {(x, z) for x, y, z in cells if y == 72 and (x, 73, z) not in cells}
                pending = [(12, 12)]
                while pending:
                    x, z = pending.pop()
                    if (x, z) in free:
                        free.remove((x, z))
                        pending.extend(((x - 1, z), (x + 1, z), (x, z - 1), (x, z + 1)))
                self.assertNotIn((48, 12 + rise), free)
                self.assertFalse(free)

    def test_winning_height_decides_the_opening(self):
        for order in (("lane", "east", "west"), ("west", "east", "lane")):
            with self.subTest(order=order):
                self.setUp()
                for name, y, z in (("lane", 74, 40), ("east", 72, 47), ("west", 73, 47)):
                    self.road([[12, y, z], [48, y, z]], name=name)
                for name in order:
                    self.solve(name)
                rails = self.rails_on(order)
                self.assertEqual(rails, {(x, y, z) for x in range(12, 49)
                                         for y, z in ((75, 37), (75, 43), (73, 44), (73, 50))})

    def test_overlapping_hanging_lanes_keep_both_exterior_rails(self):
        for offset in (0, 1):
            with self.subTest(offset=offset):
                self.setUp()
                self.road([[12, 72, 40], [48, 72, 40]], name="east")
                self.road([[12, 72, 40 + offset], [48, 72, 40 + offset]], name="west")
                self.stale(["east", "west"])
                rails = self.rails_on(("east", "west"))
                self.assertEqual(rails, {(x, 73, z) for x in range(12, 49)
                                         for z in (37, 43 + offset)})

    def rails_on(self, names, transfers=None):
        rails = set()
        for name in names:
            cells, claims = handover(self.payloads(name)[0])
            for at, (action, _, target) in cells.items():
                if action != 0 or target[0] != "minecraft:stone_brick_wall":
                    continue
                x, y, z = at
                self.assertNotIn(at, rails)
                self.assertEqual(cells[x, y - 1, z][0], 0)
                if transfers is not None and at not in claims:
                    self.assertEqual(transfers[at], name)
                else:
                    self.assertEqual(claims[at][0], 0)
                rails.add(at)
        return rails

    def test_diverging_lanes_keep_the_outer_rails(self):
        self.road([[12, 72, 40], [74, 72, 40]], 13, "std_street", name="east")
        self.road([[12, 72, 40], [32, 72, 40], [74, 72, 64]], 13, "std_street", radius=[12], name="west")
        self.stale(["east", "west"])
        rails = self.rails_on(("east", "west"))
        self.assertTrue({(x, 74, 34) for x in range(12, 75)} <= rails)
        self.assertTrue({(x, 74, 46) for x in range(12, 24)} <= rails)
        self.assertTrue({(x, 74, 46) for x in range(60, 75)} <= rails)
        self.assertNotIn((35, 74, 46), rails)

    def bend_type(self):
        """Install the published example in this site's local designs."""
        page = (ROOT / "docs/types.md").read_text()
        start = page.index("road_type broad_bend {")
        (self.site / "roads/broad.ae").write_text(page[start:page.index("\n}", start) + 2] + "\n")

    def bend_reachable(self, heights, starts, blocked=None):
        """Walk across shared faces only, measuring the finished height in half blocks."""
        reached = starts - {blocked}
        pending = list(reached)
        while pending:
            x, z = pending.pop()
            for at in ((x - 1, z), (x + 1, z), (x, z - 1), (x, z + 1)):
                if at in heights and at != blocked and at not in reached:
                    if abs(heights[at] - heights[x, z]) <= 1:
                        reached.add(at)
                        pending.append(at)
        return reached

    def bend_walks(self, band, cells, rails, width):
        """A pair of disjoint paths exists exactly when no one cell can cut all paths."""
        walks = {}
        for (x, z), (_, y, use, _) in band.items():
            if use != 2 or (x, z) in rails:
                continue
            state = cells[x, y + 1, z][2]
            self.assertIn(state, (SIDEWALK, ("minecraft:smooth_stone", {})))
            walks[x, z] = 2 * y + (3 if state == SIDEWALK else 4)

        cuts = []
        for side in (-1, 1):
            starts = {(x, z) for x, z in walks if x == 12 and side * (z - 24) > 0}
            ends = {(x, z) for x, z in walks if z == 76 and side * (56 - x) > 0}
            self.assertEqual((len(starts), len(ends)), (width, width))
            path = self.bend_reachable(walks, starts)
            self.assertTrue(ends <= path)
            cuts.append(sum(self.bend_reachable(walks, starts, at).isdisjoint(ends) for at in path))
            for at in path:
                del walks[at]
        self.assertFalse(walks)
        return cuts

    def guarded_bend(self, line, wide):
        """Check the saved deck and the carrier plan, then build and confirm the repeat."""
        kind, width = ("broad_bend", 19) if wide else ("std_bridge_street", 15)
        if wide:
            self.bend_type()
        self.road(line, width, kind, radius=[16])
        city = ROOT / "tests/city/roads"
        shutil.copy(city / "bridges.ae", self.site / "roads")
        kits = self.site / "roads/data/kits"
        kits.mkdir(parents=True, exist_ok=True)
        shutil.copy(city / "data/kits/bents.aekit", kits)
        (self.site / "roads/arch.ae").write_text(
            'bridge arch { carries = lane type = lined_bents kit = "kits/bents.aekit" }\n')
        names = ["lane", "arch"]
        summary = self.stale(names)["lane"]
        requested, clear = (3, "2 blocks") if wide else (2, "1 block")
        for side in ("walk_left", "walk_right"):
            self.assertIn(f"requests {requested} blocks on walk strip {side}. "
                          f"The railing leaves {clear} clear.", summary)
        detail = self.payloads("lane")[0]
        band = dict(columns(detail))
        cells, _ = handover(detail)
        rails = {(x, z): y for x, y, z in self.rails_on(["lane"])}
        self.assertEqual(len(rails), 194)
        self.assertEqual(sum(band[at][2] == 2 for at in rails), 0 if wide else 15)
        self.assertEqual(self.bend_walks(band, cells, rails, requested), [0, 0] if wide else [29, 15])
        self.assertEqual(len(band), 1722 if wide else 1359)
        for (x, z) in band:
            if x == 12 or z == 76 or (x, z) in rails:
                continue
            for at in ((x - 1, z), (x + 1, z), (x, z - 1), (x, z + 1)):
                self.assertIn(at, band)
        reached = set()
        for side in (-1, 1):
            start = (12, 24 + side * (width // 2))
            end = (56 - side * (width // 2), 76)
            rim = self.bend_reachable(rails, {start})
            self.assertIn(end, rim)
            self.assertTrue(reached.isdisjoint(rim))
            reached.update(rim)
        self.assertEqual(reached, rails.keys())
        plan = self.plan()
        supports = {tuple(c["at"]) for c in planned_cells(plan)
                    if local(c["owner"]["element"]) == "arch" and c["kind"] == "write"}
        self.assertLessEqual({(x, y - 1, z) for (x, z), (_, y, _, _) in band.items()}, supports)
        self.build(plan)
        self.stale(names)
        self.settled(names)
        core = {(x, z) for (x, z), (_, y, use, _) in band.items()
                if use == 0 or cells[x, y, z][2][0] == "minecraft:polished_andesite"}
        return band.keys(), {at: value[2] for at, value in cells.items() if (at[0], at[2]) in core}

    def test_guarded_bend_room(self):
        line = [[12, 75, 24], [56, 75, 24], [56, 75, 76]]
        narrow, core = self.guarded_bend(line, False)
        self.setUp()
        wide, wider_core = self.guarded_bend(line, True)
        self.assertLess(narrow, wide)
        self.assertEqual(core, wider_core)

    def test_guarded_bend_climb(self):
        self.guarded_bend([[12, 75, 24], [56, 78, 24], [56, 81, 76]], True)

    def test_guarded_bend_reverse(self):
        self.guarded_bend([[56, 81, 76], [56, 78, 24], [12, 75, 24]], True)

    def test_guarded_bend_ground(self):
        before = self.capture()
        self.bend_type()
        self.road([[12, 64, 24], [56, 64, 24], [56, 64, 76]], 19, "broad_bend", radius=[16])
        for remove in (False, True):
            if remove:
                self.road([], 19, "broad_bend", extra="remove = yes")
            self.stale(["lane"])
            self.build(self.plan())
            self.stale(["lane"])
            self.settled(["lane"])
        self.assertEqual(self.capture()["chunks"], before["chunks"])

    def test_hanging_bend_has_two_continuous_rims(self):
        line = [[12, 72, 24], [52, 72, 24], [52, 72, 64]]
        self.road(line, radius=[12])
        self.solve()
        self.check_lane_rails(154)
        self.road(line, 13, "std_street", radius=[12])
        self.solve()
        rails = self.rails_on(("lane",))
        for start, end in (((12, 74, 18), (58, 74, 64)), ((12, 74, 30), (46, 74, 64))):
            walked = {start}
            pending = [start]
            while pending:
                x, y, z = pending.pop()
                for next_at in ((x + 1, y, z), (x - 1, y, z), (x, y, z + 1), (x, y, z - 1)):
                    if next_at in rails and next_at not in walked:
                        pending.append(next_at)
                        walked.add(next_at)
            self.assertIn(end, walked)
            rails -= walked
        self.assertFalse(rails)

    def test_hanging_walk_checks_the_space_above_its_rail(self):
        self.road([[12, 72, 40], [48, 72, 40]], 3, "std_path")
        self.solve()
        self.assertEqual(len(self.rails_on(("lane",))), 74)
        capture = self.capture()
        for y in (74, 75, 76):
            put(capture, (24, y, 39), "stone")
        self.save(capture)
        self.assertIn("unsupported at (24, 74, 39).", self.solve(stop=True))

    def test_lateral_tee_opens_only_the_touching_edge(self):
        self.road([[12, 72, 40], [48, 72, 40]])
        self.road([[30, 72, 44], [30, 72, 72]], name="south")
        self.stale(["lane", "south"])
        rails = self.rails_on(("lane", "south"))
        self.assertEqual(rails,
                         {(x, 73, 37) for x in range(12, 49)}
                         | {(x, 73, 43) for x in range(12, 49) if not 27 <= x <= 33}
                         | {(x, 73, z) for x in (27, 33) for z in range(44, 73)})

    def test_lateral_walk_meets_the_finished_sidewalk_height(self):
        for y in (72, 73, 74):
            for order in permutations(("path", "street")):
                with self.subTest(y=y, order=order):
                    self.setUp()
                    self.road([[12, 73, 40], [64, 73, 40]], 13, self.full_height_walk(), name="street")
                    self.road([[40, y, 12], [40, y, 33]], 3, "std_path", name="path")
                    if y == 72:
                        self.solve(order[0])
                        message = self.solve(order[1])
                        self.assertIn("Warning.", message)
                        self.assertIn("y = 73", message)
                        self.assertIn("y = 75", message)
                        continue
                    for name in order + order:
                        self.solve(name)
                    rails = self.rails_on(order)
                    self.assertEqual({(x, 75, 34) for x in range(12, 65) if not 39 <= x <= 41},
                                     {at for at in rails if at[2] == 34})
                    self.assertNotIn((40, y + 1, 33), rails)
                    self.assertTrue({(x, 75, 33) for x in (39, 41)} <= rails)
                    if y == 73:
                        path, _ = handover(self.payloads("path")[0])
                        self.assertEqual(path[40, 74, 33][2][0], "minecraft:polished_andesite_slab")
                    cells, _ = handover(self.payloads("street")[0])
                    self.assertEqual(cells[40, 74, 34][2][0], "minecraft:smooth_stone")

    def test_a_new_walk_opens_a_built_bridge_rail(self):
        for order in permutations(("path", "street")):
            with self.subTest(order=order):
                self.setUp()
                capture = terrain.capture("river")
                for i, chunk in enumerate(capture["chunks"]):
                    cx, cz = chunk["chunk"]
                    if 2 <= cx <= 4 and 0 <= cz <= 2:
                        capture["chunks"][i] = terrain.chunk(
                            cx, cz, lambda x, z: (64, None) if z < 34 else terrain.profile("river", x, z))
                self.save(capture)
                self.bents_kit()
                (self.site / "roads" / "settings.ae").write_text(
                    "settings urban_infrastructure { clear_over_water = 0 }\n")
                self.road([[12, 65, 40], [89, 65, 40]], 13, "std_street", name="street")
                (self.site / "roads" / "arch.ae").write_text(
                    'bridge arch { carries = street type = std_bents in_water = yes kit = "kits/bents.aekit" }\n')
                self.stale(["street", "arch"])
                self.build(self.plan())
                self.stale(["street", "arch"])
                self.settled(["street", "arch"])
                self.road([[40, 65, 12], [40, 65, 33]], 3, "std_path", name="path")
                if order[0] == "path":
                    original = self.snapshot
                    changed = self.capture()
                    put(changed, (40, 67, 34), "glass")
                    self.save(changed)
                    self.assertIn("The walk cannot meet", self.solve("path", stop=True))
                    self.snapshot = original
                for name in order:
                    self.solve(name)
                    if name == "path" and order[0] == "path":
                        plan = run(self.ae, self.site, "plan", *self.inputs, expect=1)[-1]
                        self.assertTrue(any(f["code"] == "AE3005" and local(f["name"]) == "street"
                                            for f in plan["findings"]), plan)
                street, _ = handover(self.payloads("street")[0])
                path, claims = handover(self.payloads("path")[0])
                for x in (39, 40, 41):
                    at = (x, 67, 34)
                    self.assertNotIn(at, path)
                    self.assertNotIn(at, claims)
                    self.assertEqual(street[at][0], 2)
                    self.assertEqual(street[at][1][0], "minecraft:stone_brick_wall")
                    self.assertEqual(street[at][2][0], "minecraft:air")
                for name in order:
                    self.solve(name)
                accept_review(self.site, solve_stale(self.ae, self.site, self.inputs))
                self.build(self.plan(["arch"]))
                accept_review(self.site, solve_stale(self.ae, self.site, self.inputs))
                self.settled(["street", "arch", "path"])

    def test_hanging_sidewalks_check_the_walking_height_on_both_sides(self):
        for rank, center in ((0, 50), (4, 50), (0, 49), (4, 49)):
            for paint, height in (("step", 72), ("sidewalk", 72), ("step", 71)):
                for order in permutations(("one", "two")):
                    with self.subTest(rank=rank, center=center, paint=paint, height=height, order=order):
                        self.check_sidewalk_seam(rank, center, paint, height, order)

        for order in permutations(("one", "two")):
            self.check_sidewalk_seam(0, 50, "sidewalk", 73, order)

    def test_hanging_sidewalk_original_slab_warns_without_an_unsupported_step(self):
        for order in permutations(("one", "two")):
            self.check_sidewalk_seam(0, 50, "step", 72, order, fixed=False)

    def check_sidewalk_seam(self, rank, center, paint, height, order, fixed=True):
        self.setUp()
        (self.site / "roads" / "type.ae").write_text(f"""road_type side {{
  rank = {rank}
  strips = [
    {{ name = bank use = edge width = 1 paint = edge }},
    {{ name = lane use = drive paint = asphalt }},
    {{ name = right use = walk width = 2 {"up = 0" if fixed else ""} paint = {paint} }}
  ]
}}
""")
        self.road([[12, 72, 40], [64, 72, 40]], 7, "side", name="one")
        self.road([[12, height, center], [64, height, center]], 13, self.full_height_walk(), name="two")
        self.solve(order[0])
        message = self.solve(order[1])
        if height != 71 and fixed:
            self.assertIn("Warning.", message)
        for name in order:
            report = self.solve(name)
            if not fixed and name == "one":
                self.assertIn("Warning.", report)
                self.assertIn("y = 72.5", report)
                self.assertIn("y = 74", report)
                cells, _ = handover(self.payloads("one")[0])
                self.assertNotIn((30, 73, 43), cells)
        if not fixed:
            return
        expected = {(x, 73, 37) for x in range(12, 65)}
        expected.update((x, height + 2, center + 6) for x in range(12, 65))
        if height == 73:
            expected.update((x, y, z) for x in range(12, 65) for y, z in ((73, 43), (75, 44)))
        self.assertEqual(self.rails_on(order), expected)
        one, _ = handover(self.payloads("one")[0])
        two, _ = handover(self.payloads("two")[0])
        seam = 42 if center == 49 and rank == 0 else 43
        self.assertEqual("slab" in one[30, 72, seam][2][0], paint == "step")
        self.assertEqual(two[30, height + 1, seam + 1][2][0], "minecraft:smooth_stone")
        if center == 49:
            self.assertEqual((30, 72, 43) in one, rank == 4)
            self.assertEqual((30, height, 43) in two, rank == 0)

    def test_hanging_roads_open_the_seam(self):
        self.road([[12, 72, 40], [48, 72, 40]])
        self.road([[12, 72, 47], [48, 72, 47]], name="east")
        for name, z in (("lane", 37), ("east", 50)):
            self.solve(name)
            cells, _ = handover(self.payloads(name)[0])
            rails = {at for at, (_, _, target) in cells.items()
                     if target[0] == "minecraft:stone_brick_wall"}
            self.assertEqual(rails, {(x, 73, z) for x in range(12, 49)})

    def test_hanging_crossing_offers_the_lane_bridge_before_either_road_is_solved(self):
        self.road([[12, 72, 40], [64, 72, 40]], extra="bridge_type = std_piers")
        self.road([[40, 72, 12], [40, 72, 64]], 13, "std_street", name="east")
        offer = self.bridge_offer()
        self.assertIn("Proposes bridge lane_bridge_0 at stations 0 to 52", offer["report"]["summary"])
        self.accept_bridge(offer)
        self.solve("east")
        self.stale(["lane_bridge_0"])
        self.check_unclaimed("stations 0 to 52", 53 * 13 - 38, "east")

    def test_hanging_crossing_accepts_a_straight_waypoint_on_either_road(self):
        crossing = [40, 72, 40]
        for name in ("lane", "east"):
            with self.subTest(waypoint=name):
                lane = [[12, 72, 40], [64, 72, 40]]
                east = [[40, 72, 12], [40, 72, 64]]
                (lane if name == "lane" else east).insert(1, crossing)
                self.road(lane, extra="bridge_type = std_piers")
                self.road(east, 13, "std_street", name="east")
                summary = self.bridge_offer()["report"]["summary"]
                self.assertIn("Proposes bridge lane_bridge_0 at stations 0 to 52", summary)

    def test_hanging_bend_at_the_crossing_waits_for_the_through_street(self):
        self.road([[12, 72, 40], [40, 72, 40], [40, 72, 64]], radius=[4],
                  extra="bridge_type = std_piers")
        self.road([[40, 72, 12], [40, 72, 64]], 13, "std_street", name="east")
        summary = self.solve()
        self.assertIn("Write the adjoining bridge on east first", summary)
        self.assertNotIn("Proposes bridge", summary)

    def test_hanging_tee_waits_for_the_through_street(self):
        self.road([[12, 72, 40], [40, 72, 40]], extra="bridge_type = std_piers")
        self.road([[40, 72, 12], [40, 72, 64]], 13, "std_street", name="east")
        summary = self.solve()
        self.assertIn("Write the adjoining bridge on east first", summary)
        self.assertNotIn("Proposes bridge", summary)

    def test_hanging_crossing_skips_lost_columns_and_opens_both_rims(self):
        line = [[12, 72, 40], [64, 72, 40]]
        self.road(line)
        self.road([[40, 72, 12], [40, 72, 64]], 13, "std_street", name="east")
        self.stale(["east", "lane"])

        # The lane's drive beats the street's curbs, and both lane strips beat walks.
        # The street wins ties.
        shared = {(x, z) for x in range(34, 47) for z in range(37, 44)}
        lane_wins = {(x, z) for x, z in shared
                     if abs(x - 40) >= 5 or (abs(x - 40) == 4 and abs(z - 40) <= 2)}
        bases = {}
        for name, expected in (("lane", {(x, 73, z) for x in range(12, 65)
                                          if not 34 <= x <= 46 for z in (37, 43)}),
                               ("east", {(x, 74, z) for z in range(12, 65)
                                          if not 37 <= z <= 43 for x in (34, 46)})):
            detail = self.payloads(name)[0]
            winners = {at: row[3] for at, row in columns(detail) if at in shared}
            self.assertEqual(winners, {at: "lane" if at in lane_wins else "east" for at in shared})
            cells, _ = handover(detail)
            bases[name] = {at for at, (action, _, _) in cells.items() if action == 0 and at[1] == 72}
            self.assertEqual({(x, z) for x, _, z in bases[name]} & shared,
                             lane_wins if name == "lane" else shared - lane_wins)
            self.assertEqual({at for at, (_, _, target) in cells.items()
                              if target[0] == "minecraft:stone_brick_wall"}, expected)
        event = run(self.ae, self.site, "plan", *self.inputs)[-1]
        spans = [f for f in event["findings"] if f["code"] == "AE4173"]
        self.assertEqual({local(f["name"]) for f in spans}, {"lane", "east"})
        for finding in spans:
            owned = bases[local(finding["name"])]
            self.assertEqual(len(finding["cells"]) + finding.get("cells_omitted", 0), len(owned))
            self.assertTrue({tuple(at) for at in finding["cells"]} <= owned)
        self.assertEqual(len(bases["lane"]) + len(bases["east"]), 53 * (7 + 13) - 7 * 13)

        detail_before_offer = self.payloads("lane")[0]
        self.road(line, extra="bridge_type = std_piers")
        offer = self.bridge_offer()
        self.assertIn("Proposes bridge lane_bridge_0 at stations 0 to 52", offer["report"]["summary"])
        self.assertTrue(checked_review(self.ae, self.site, self.inputs, [offer]))
        arch = self.site / "roads" / "arch.ae"
        arch.write_text("bridge arch { carries = east type = std_piers }\n")
        with self.assertRaises(ReviewRefused):
            checked_review(self.ae, self.site, self.inputs, [offer])
        blocked = self.bridge_offer()["report"]["summary"]
        self.assertIn("Cannot check supports for bridge std_piers", blocked)
        self.assertIn("beside = [arch]", blocked)
        self.assertNotIn("Proposes bridge", blocked)
        arch.unlink()

        design = self.accept_bridge(offer)
        self.assertIn("bridge lane_bridge_0", design)
        self.assertNotIn("beside", design)
        self.assertNotIn("crosses", design)
        self.assertEqual(handover(self.payloads("lane")[0])[0], handover(detail_before_offer)[0])
        self.stale(["east", "lane_bridge_0"])
        self.check_unclaimed("stations 0 to 52", len(bases["east"]), "east")

    def standing_rail_terrain(self, low):
        capture = self.capture()
        for i, chunk in enumerate(capture["chunks"]):
            cx, cz = chunk["chunk"]
            if 0 <= cx <= 3 and 1 <= cz <= 4:
                capture["chunks"][i] = terrain.chunk(
                    cx, cz, lambda x, z: (58 if low(x, z) else 64, None))
        self.save(capture)

    def test_standing_rail_limit_on_both_edges_keeps_the_ground_pins(self):
        (self.site / "roads" / "settings.ae").write_text("settings urban_infrastructure { clear_over_road = 4 }\n")
        low = {16, 20, 25, 31}
        self.standing_rail_terrain(lambda x, z: x in low)
        self.tunnel_type("no")
        path = self.site / "roads" / "type.ae"
        path.write_text(path.read_text().replace("tunnel_railings = no", "standing_rail_limit = 4"))
        self.road([[12, 65, 40], [48, 65, 40]], kind="bore")
        self.solve()
        self.assertEqual(self.rails_on(("lane",)),
                         {(x, 66, z) for x in range(12, 49)
                          if 16 <= x <= 25 or x == 31 for z in (37, 43)})
        rows = pins(solved_payload(self.site, "lane", "formation"))
        self.assertEqual({(x, z) for x, z, _, _, _ in rows},
                         {(x, z) for x in range(12, 49) if x not in low for z in range(37, 44)})
        for x, z, top, clear, _ in rows:
            self.assertEqual(top, 64)
            self.assertEqual(clear, 6 if 16 < x < 25 and z in (37, 43) else 5)

    def test_standing_rails_follow_the_changed_span_on_repeat(self):
        self.standing_rail_terrain(lambda x, z: x == 20 or x == (35 if z == 40 else 36))
        for center, end in ((40, 35), (41, 36)):
            self.road([[12, 65, center], [48, 65, center]], kind="std_ramp")
            expected = {(x, 66, z) for x in (range(20, 36) if end == 35 else (20, 36))
                        for z in (center - 3, center + 3)}
            for _ in range(2):
                self.solve()
                self.assertEqual(self.rails_on(("lane",)), expected)

    def test_written_bridge_rails_a_long_standing_run_on_both_edges(self):
        self.standing_rail_terrain(lambda x, z: x < 24 or x > 52)
        self.road([[12, 65, 40], [60, 65, 40]], kind="std_ramp")
        self.solve()
        self.assertEqual(self.rails_on(("lane",)),
                         {(x, 66, z) for x in range(12, 61) if x < 24 or x > 52 for z in (37, 43)})
        before = pins(solved_payload(self.site, "lane", "formation"))
        bridge = self.site / "roads" / "arch.ae"
        design = "bridge arch { carries = lane from = 0 to = 48 type = std_piers }\n"
        bridge.write_text(design)
        self.stale(["lane", "arch"])
        self.stale([])
        after = pins(solved_payload(self.site, "lane", "formation"))
        self.assertEqual([row[:3] for row in after], [row[:3] for row in before])
        walls = {(x, 66, z) for x in range(12, 61) for z in (37, 43)}
        self.assertEqual(self.rails_on(("lane",)), walls)
        plan = self.plan()
        self.assertEqual({tuple(cell["at"]) for cell in planned_cells(plan)
                          if cell["to"]["block"] == "minecraft:stone_brick_wall"}, walls)
        self.build(plan)
        self.stale(["lane", "arch"])
        self.settled(["lane", "arch"])
        self.road([[12, 65, 40], [60, 65, 40]], kind="std_ramp", extra="remove = yes")
        bridge.write_text(design.replace("carries", "remove = yes carries"))
        self.stale(["lane", "arch"])
        self.build(self.plan())
        capture = self.capture()
        for at in walls:
            self.assertEqual(read(capture, at)["block"], "minecraft:air", at)

    def test_four_carried_ramps_keep_both_rails_over_long_standing_ground(self):
        self.standing_rail_terrain(lambda x, z: x < 24 or x > 52)
        names = []
        order = []
        walls = set()
        for index, center in enumerate((20, 32, 44, 56)):
            name = f"ramp_{index}"
            names.append(name)
            line = [[12, 65, center], [60, 65, center]]
            self.road(line if index < 2 else line[::-1], kind="std_ramp", name=name)
            bridge = f"arch_{index}"
            order.extend((name, bridge))
            (self.site / "roads" / f"{bridge}.ae").write_text(
                f"bridge {bridge} {{ carries = {name} from = 0 to = 48 type = std_piers }}\n")
            walls.update((x, 66, z) for x in range(12, 61) for z in (center - 3, center + 3))
        self.stale(order)
        self.stale([])
        self.assertEqual(self.rails_on(names), walls)
        self.assertEqual({tuple(cell["at"]) for cell in planned_cells(self.plan())
                          if cell["to"]["block"] == "minecraft:stone_brick_wall"}, walls)

    def test_only_the_written_bridge_stretch_rails_standing_ground(self):
        self.road([[12, 65, 40], [64, 65, 40]], kind="std_ramp")
        self.road([[12, 65, 60], [64, 65, 60]], name="other")
        bridge = self.site / "roads" / "arch.ae"
        design = "bridge arch { carries = lane from = 7 to = 39 type = std_piers }\n"
        bridge.write_text(design)
        self.solve()
        self.assertEqual(self.rails_on(("lane",)),
                         {(x, 66, z) for x in range(19, 52) for z in (37, 43)})
        offer = self.bridge_offer()
        for changed in (design.replace("from = 7 to = 39", "from = 14 to = 28"),
                        design.replace("to = 39", "to = 90"),
                        design.replace("carries = lane", "carries = other"),
                        design.replace("carries", "remove = yes carries")):
            bridge.write_text(changed)
            with self.assertRaises(ReviewRefused):
                checked_review(self.ae, self.site, self.inputs, [offer])
            self.solve()
            expected = ({(x, 66, z) for x in range(26, 41) for z in (37, 43)}
                        if "from = 14" in changed else set())
            self.assertEqual(self.rails_on(("lane",)), expected)

    def standing_rail_in_soil(self, height):
        self.standing_rail_terrain(lambda x, z: x in (24, 36))
        capture = self.capture()
        for y in range(65, height + 1):
            put(capture, (30, y, 37), "dirt")
        self.save(capture)
        self.road([[12, 65, 40], [48, 65, 40]], kind="std_ramp")

    def test_standing_rail_replaces_soil_through_its_top(self):
        self.standing_rail_in_soil(66)
        summary = self.solve()
        self.assertIn("Cut 2 blocks, all replaced by the deck. No earthwork needed.", summary)
        self.assertIn((30, 66, 37), self.rails_on(("lane",)))

    def test_soil_above_a_standing_rail_needs_a_fitted_cut(self):
        self.standing_rail_in_soil(67)
        self.assertIn("covers the road at (30, 67, 37)", self.solve(stop=True))
        (self.site / "roads" / "grade.ae").write_text(
            "earthwork grade { areas = [{ box = { min = [20,48,32] max = [40,84,48] } }] "
            "cut_slope = 1 fill_slope = 2 replant = none fits = [lane] }\n")
        summary = self.solve()
        self.assertIn("Cut 3 blocks, including 2 replaced by the deck. Needs an earthwork.", summary)
        self.assertIn("ground above the deck at (30, 67, 37)", summary)

    def test_standing_rails_follow_both_offsets_around_a_bend(self):
        self.standing_rail_terrain(lambda x, z: x < 24 or z >= 51)
        self.tunnel_type("no")
        path = self.site / "roads" / "type.ae"
        path.write_text(path.read_text().replace("tunnel_railings = no", "standing_rail_limit = 80"))
        self.road([[12, 65, 24], [52, 65, 24], [52, 65, 64]], kind="bore", radius=[12])
        self.solve()
        self.check_lane_rails(154)

    def test_a_joining_road_opens_the_standing_rail(self):
        self.standing_rail_terrain(lambda x, z: x in (24, 36))
        self.road([[12, 65, 40], [48, 65, 40]], kind="std_ramp")
        self.road([[30, 65, 12], [30, 65, 36]], name="turn")
        self.solve("turn")
        self.solve()
        self.assertEqual(self.rails_on(("lane",)),
                         {(x, 66, z) for x in range(24, 37) for z in (37, 43)
                          if z == 43 or not 27 <= x <= 33})

    def test_hanging_runs_keep_the_standing_dip_and_original_bearings(self):
        capture = self.capture()
        for index, chunk in enumerate(capture["chunks"]):
            cx, cz = chunk["chunk"]
            if cx == 1 and cz == 1:
                capture["chunks"][index] = terrain.chunk(
                    cx, cz, lambda x, z: (58 if x in (16, 18) else 59 if x == 17 else 64, None))
        self.save(capture)
        line = [[12, 65, 20], [25, 65, 20]]
        self.road(line, extra="bridge_type = std_piers structures = none")
        self.solve()
        hanging_walls = {(x, 66, z) for x in (16, 18) for z in (17, 23)}
        self.assertEqual(self.rails_on(("lane",)), hanging_walls)
        event = run(self.ae, self.site, "plan", *self.inputs)[-1]
        spans = [f for f in event["findings"] if f["code"] == "AE4173"]
        self.assertEqual({f["message"] for f in spans},
                         {"No element carries this span of roads.lane: station " + n for n in ("4", "6")})
        (self.site / "roads" / "fixed.ae").write_text(
            "bridge_type fixed { supports = [{ part = leg at = 1/4 within = 0 }] }\n")
        guard = self.site / "roads" / "pier.ae"
        guard.write_text("protection pier { box = { min = [16,59,20] max = [16,63,20] } allows = [lane] }\n")
        self.road(line, extra="bridge_type = fixed")
        refused = self.solve()
        self.assertIn("protected box", refused)
        self.assertNotIn("Proposes bridge", refused)
        self.assertEqual(self.rails_on(("lane",)), hanging_walls)

        guard.unlink()
        self.road(line, extra="bridge_type = std_piers")
        offer = self.bridge_offer()
        summary = offer["report"]["summary"]
        self.assertIn("Proposes bridge lane_bridge_3 at stations 3 to 7", summary)
        self.assertEqual(summary.count("Proposes bridge"), 1)
        self.accept_bridge(offer)
        self.assertIn("over low ground at station 4", summary)
        self.assertIn("over low ground at station 6", summary)
        self.assertIn("Fill 35 blocks", summary)
        rows = pins(solved_payload(self.site, "lane", "formation"))
        self.assertEqual([(x, z) for x, z, _, _, _ in rows],
                         [(x, z) for x in range(12, 26) if x not in (16, 18) for z in range(17, 24)])
        self.assertIn("Maximum fill 6 blocks. Maximum cut 8 blocks.", summary)
        walls = {(x, 66, z) for x in range(15, 20) for z in (17, 23)}
        self.assertEqual(self.rails_on(("lane",)), walls)
        self.stale(["lane_bridge_3"])
        self.stale([])
        self.assertEqual({tuple(cell["at"]) for cell in planned_cells(self.plan())
                          if cell["to"]["block"] == "minecraft:stone_brick_wall"}, walls)
        summary = self.solve()
        self.assertIn("Covered by an existing bridge", summary)
        self.assertEqual(self.rails_on(("lane",)), walls)
        self.stale(["lane_bridge_3"])
        self.stale([])
        self.assertEqual({tuple(cell["at"]) for cell in planned_cells(self.plan())
                          if cell["to"]["block"] == "minecraft:stone_brick_wall"}, walls)
        for x in (16, 17, 18):
            for y in range(59, 65):
                put(capture, (x, y, 20), "dirt")
        self.save(capture)
        self.assertEqual(self.solve(), summary)

    def test_fitted_fill_does_not_move_the_hanging_boundary(self):
        self.road([[12, 72, 20], [25, 72, 20]])
        (self.site / "roads" / "settings.ae").write_text("settings roadways { max_fill = 8 }\n")
        (self.site / "roads" / "grade.ae").write_text(
            "earthwork grade { areas = [{ box = { min = [1,48,1] max = [80,94,80] } }] "
            "fill_slope = 1 cut_slope = 1 replant = none fits = [lane] }\n")
        first = self.stale(["lane", "grade"])["lane"]
        self.assertIn("Needs an earthwork", first)
        self.build(self.plan())
        self.assertEqual(self.stale(["lane", "grade"])["lane"], first)
        (self.site / "roads" / "settings.ae").write_text("settings roadways { max_fill = 7 }\n")
        self.assertIn("over low ground at stations 0 to 13", self.solve())
        self.assertFalse(pins(solved_payload(self.site, "lane", "formation")))

    def test_water_at_a_new_station(self):
        registry = terrain.registry()
        registry["blocks"]["minecraft:seagrass"] = registry["blocks"]["minecraft:air"]
        self.registry = save(self.site / ".ae-world/registry", registry)
        self.road([[12, 66, 12], [25, 66, 12]])
        for block, props in [("seagrass", {}), ("oak_leaves", {
                "distance": "7", "persistent": "true", "waterlogged": "true"})]:
            with self.subTest(block=block):
                capture = self.capture()
                put(capture, (15, 65, 12), block, **props)
                self.save(capture)
                self.assertIn("over water at station 3", self.solve())
                self.check_unclaimed("station 3", 7)

    def test_repeat_lowered_road_before_apply(self):
        self.road([[12, 65, 20], [42, 65, 20]])
        self.solve()
        self.build(self.plan())
        self.road([[12, 64, 20], [42, 64, 20]])
        self.solve()
        first = self.payloads("lane")
        self.solve()
        self.assertEqual(first, self.payloads("lane"))
        self.assertTrue(any(c["at"] == [12, 65, 17] and c["kind"] == "clear"
                            for c in planned_cells(self.plan())))

    def test_new_rock_above_a_built_road_requires_a_fitted_cut(self):
        for height in (64, 65):
            with self.subTest(height=height):
                self.setUp()
                self.road([[12, height, 20], [19, height, 20]], 1, "std_path")
                first = self.solve()
                self.assertIn("No earthwork needed.", first)
                self.build(self.plan())
                capture = self.capture()
                rock = (14, height + 1, 20)
                put(capture, rock, "stone")
                self.save(capture)
                self.assertIn("blocks the walk within clear_over_road", self.solve(stop=True))

                (self.site / "roads" / "grade.ae").write_text(
                    "earthwork grade { areas = [{ box = { min = [5,48,5] max = [90,84,81] } }] "
                    "cut_slope = 1 fill_slope = 1 replant = none fits = [lane] }\n")
                summary = self.solve()
                self.assertIn(first.split("No earthwork needed.")[0], summary)
                self.assertIn(f"Ground above the deck must be cut at {rock}.", summary)
                self.assertIn("At least one element lists this road in fits.", summary)
                self.stale(["grade"])
                self.build(self.plan(["lane"]))
                self.assertEqual(read(self.capture(), rock)["block"], "minecraft:air")
                self.assertEqual(first, self.solve())

    def test_retiring_deck_leaves_room_without_a_fitted_cut(self):
        self.road([[12, 65, 20], [19, 65, 20]], 1, "std_path")
        self.solve()
        self.build(self.plan())
        self.road([[12, 64, 20], [19, 64, 20]], 1, "std_path")
        (self.site / "roads" / "grade.ae").write_text(
            "earthwork grade { areas = [{ box = { min = [5,48,5] max = [90,84,81] } }] "
            "cut_slope = 1 fill_slope = 1 replant = none fits = [lane] }\n")
        self.assertIn("Cut 8 blocks, all replaced by the deck. No earthwork needed.", self.solve())

    def test_flush_deck_replaces_topsoil_without_an_earthwork(self):
        self.road([[12, 64, 20], [19, 64, 20]], 1, "std_path")
        first = self.solve()
        self.assertIn("Fill 0 blocks. Cut 8 blocks, all replaced by the deck. No earthwork needed.", first)
        self.build(self.plan())
        self.assertEqual(first, self.solve())

    def test_flush_deck_over_a_cavity_needs_a_support_check(self):
        for length in (1, 8):
            with self.subTest(length=length):
                self.setUp()
                self.road([[12, 64, 20], [19, 64, 20]], 1, "std_path")
                capture = self.capture()
                for x in range(12, 12 + length):
                    put(capture, (x, 63, 20), "air")
                self.save(capture)
                first = self.solve()
                self.assertIn("Fill 0 blocks. Cut 8 blocks, all replaced by the deck.", first)
                self.assertIn("Check support below the deck at (12, 63, 20). Fill any gap there or move the road.",
                              first)
                self.assertNotIn("No earthwork needed.", first)
                self.build(self.plan())
                self.assertEqual(first, self.solve())

    def test_lost_support_under_a_built_road_is_visible_on_the_next_solve(self):
        self.road([[12, 64, 20], [19, 64, 20]], 3, "std_path")
        self.assertIn("No earthwork needed.", self.solve())
        self.build(self.plan())
        capture = self.capture()
        put(capture, (14, 63, 19), "air")
        self.save(capture)
        summary = self.solve()
        self.assertIn("Check support below the deck at (14, 63, 19).", summary)
        self.assertNotIn("No earthwork needed.", summary)
        self.assertEqual(summary, self.solve())

    def test_deck_one_block_above_ground_already_has_support(self):
        self.road([[12, 65, 20], [19, 65, 20]], 1, "std_path")
        first = self.solve()
        self.assertIn("Fill 0 blocks. Cut 0 blocks. No earthwork needed.", first)
        self.build(self.plan())
        self.assertEqual(first, self.solve())

    def test_gap_below_deck_needs_fill(self):
        self.road([[12, 66, 20], [19, 66, 20]], 1, "std_path")
        first = self.solve()
        self.assertIn("Fill 8 blocks. Cut 0 blocks. Needs an earthwork.", first)
        self.assertIn("No element lists this road in fits.", first)
        event = run(self.ae, self.site, "plan", *self.inputs)[-1]
        self.assertEqual([f["code"] for f in event["findings"]], ["AE4091"])

    def test_adding_and_removing_a_fit_makes_the_road_stale(self):
        self.road([[12, 66, 20], [19, 66, 20]], 1, "std_path")
        first = self.solve()
        self.stale([])
        grade = self.site / "roads" / "grade.ae"
        grade.write_text(
            "earthwork grade { areas = [{ box = { min = [5,48,5] max = [90,84,81] } }] "
            "cut_slope = 1 fill_slope = 1 replant = none fits = [lane] }\n")
        fitted = self.stale(["lane", "grade"])["lane"]
        self.assertIn("At least one element lists this road in fits.", fitted)
        self.assertIn("any required fill", fitted)
        self.stale([])
        grade.write_text(grade.read_text().replace(" fits = [lane]", ""))
        self.assertEqual(first, self.stale(["grade", "lane"])["lane"])

    def test_street_review_points_to_stone_above_an_air_gap(self):
        self.check_overhang_review("std_street", 15)

    def test_path_review_points_to_stone_above_an_air_gap(self):
        self.check_overhang_review("std_path", 3)

    def check_overhang_review(self, kind, width):
        capture = self.capture()
        stone = (36, 67, 40)
        put(capture, stone, "stone")
        self.assertEqual(read(capture, (36, 66, 40))["block"], "minecraft:air")
        self.save(capture)
        self.road([[16, 65, 40], [44, 65, 40]], width, kind)
        grade = self.site / "roads" / "grade.ae"
        grade.write_text(
            "earthwork grade { areas = [{ box = { min = [5,48,23] max = [28,84,56] } }] "
            "cut_slope = 1 fill_slope = 2 replant = none fits = [lane] }\n")
        first = self.solve()
        self.assertIn(f"The original survey found ground above the deck at {stone}.", first)
        self.assertNotIn("(36, 66, 40)", first)
        self.assertEqual(first, self.solve())

        self.blocked_clearance("lane", stone, pending=True)
        grade.write_text(grade.read_text().replace("[28,84,56]", "[58,84,56]"))
        self.stale(["grade"])
        self.build(self.plan())
        self.assertEqual(read(self.capture(), stone)["block"], "minecraft:air")
        self.assertEqual(first, self.solve())

    def test_partial_street_fit_calls_out_the_cut_beyond_the_area(self):
        original = self.capture()
        for index, chunk in enumerate(original["chunks"]):
            if chunk["chunk"] == [2, 2]:
                original["chunks"][index] = terrain.chunk(
                    2, 2, lambda x, z: (66 if (x, z) == (36, 40) else 64, None))
        registry = terrain.registry()
        registry["blocks"]["minecraft:grass"] = registry["blocks"]["minecraft:air"]
        put(original, (36, 67, 40), "grass")
        self.registry, self.snapshot = save_capture(self.site, registry, original)
        self.road([[16, 65, 40], [44, 65, 40]], 15, "std_street")
        self.assertIn("within clear_over_road", self.solve(stop=True))

        grade = self.site / "roads" / "grade.ae"
        grade.write_text(
            "earthwork grade { areas = [{ box = { min = [5,48,23] max = [28,84,56] } }] "
            "cut_slope = 1 fill_slope = 2 replant = none fits = [lane] }\n")
        summary = self.stale(["lane", "grade"])["lane"]
        self.assertIn("The original survey found ground above the deck at (36, 66, 40).", summary)
        self.assertIn("At least one element lists this road in fits.", summary)
        self.assertIn("earthwork areas cover every cut, including near the ends", summary)
        self.assertIn("Check the plan for blocks left above the deck.", summary)

        cut = (36, 66, 40)
        (self.site / "roads" / "lane.ae").rename(self.site / "roads" / "street.ae")
        path = self.blocked_clearance("lane", cut, file="street.ae")
        self.assertFalse(any(tuple(c["at"]) == cut for c in planned_cells(path)))
        accepted = self.payloads("lane")[0]

        partial = grade.read_text()
        grade.write_text(partial.replace("[28,84,56]", "[58,84,56]"))
        self.stale(["grade"])
        path = self.plan()
        cells = {tuple(c["at"]): c for c in planned_cells(path)}
        self.assertEqual(cells[cut]["kind"], "clear")
        grade.write_text(partial)
        self.stale(["grade"])
        self.assertEqual(accepted, self.payloads("lane")[0])
        self.blocked_clearance("lane", cut, file="street.ae")
        grade.write_text(partial.replace("[28,84,56]", "[58,84,56]"))
        self.stale(["grade"])
        self.build(self.plan())
        self.stale(["lane", "grade"])
        self.settled(["lane", "grade"])

    def test_two_fits_must_clear_every_travel_column(self):
        self.road([[16, 65, 40], [44, 65, 40]], 3, "std_path")
        capture = self.capture()
        for x in (23, 29, 36):
            put(capture, (x, 66, 40), "stone")
        self.save(capture)

        def grade(name, start, end):
            (self.site / "roads" / (name + ".ae")).write_text(
                f"earthwork {name} {{ areas = [{{ box = {{ min = [{start},48,23] max = [{end},84,56] }} }}] "
                "cut_slope = 1 fill_slope = 2 replant = none fits = [lane] }\n")

        grade("west", 5, 28)
        grade("east", 30, 58)
        self.stale(["lane", "east", "west"])
        self.blocked_clearance("lane", (29, 66, 40))
        # The edge of each work area must stay at its surveyed height.
        grade("west", 5, 26)
        grade("east", 27, 58)
        self.stale(["east", "west"])
        self.build(self.plan())
        self.stale(["lane", "east", "west"])
        self.settled(["lane", "east", "west"])

    def test_raised_strip_and_step_replace_ground_through_their_top(self):
        (self.site / "roads" / "raised.ae").write_text(
            "road_type raised { strips = [{ name = path use = walk up = 1 paint = surface }] }\n")
        self.road([[12, 64, 20], [21, 65, 20]], 1, "raised")
        capture = self.capture()
        # The five low columns replace their surface, two raised blocks and one step.
        for at in [(15, 65, 20), (16, 65, 20), (16, 66, 20)]:
            put(capture, at, "stone")
        self.save(capture)
        first = self.solve()
        self.assertIn("Fill 0 blocks. Cut 8 blocks, all replaced by the deck. No earthwork needed.", first)
        self.build(self.plan())
        self.assertEqual(first, self.solve())

    def test_partial_fit_with_no_cut_outside_the_area(self):
        self.road([[16, 65, 40], [44, 65, 40]], 15, "std_street")
        (self.site / "roads" / "grade.ae").write_text(
            "earthwork grade { areas = [{ box = { min = [5,48,23] max = [28,84,56] } }] "
            "cut_slope = 1 fill_slope = 2 replant = none fits = [lane] }\n")
        summary = self.stale(["lane", "grade"])["lane"]
        self.assertIn("No earthwork needed.", summary)
        self.assertNotIn("in fits", summary)
        self.plan(["grade"])

    def test_a_path_on_rising_terrain_needs_a_fitted_cut(self):
        capture = self.capture()
        # From x 56 to x 28 the ground climbs eight blocks while the path rises three.
        for index, chunk in enumerate(capture["chunks"]):
            cx, cz = chunk["chunk"]
            if 0 <= cx <= 4 and 1 <= cz <= 3:
                capture["chunks"][index] = terrain.chunk(
                    cx, cz, lambda x, z: (max(64, 65 + (56 - x) * 8 // 28), None))
        self.save(capture)
        self.road([[56, 66, 42], [28, 69, 42]], 3, "std_path")
        self.assertIn("blocks the walk within clear_over_road", self.solve(stop=True))

        (self.site / "roads" / "grade.ae").write_text(
            "earthwork grade { areas = [{ box = { min = [16,48,26] max = [68,84,58] } }] "
            "cut_slope = 1 fill_slope = 1 replant = none fits = [lane] }\n")
        first = self.stale(["lane", "grade"])
        self.assertIn("Fill 0 blocks. Cut 180 blocks, including 75 replaced by the deck. Needs an earthwork.",
                      first["lane"])
        cells = {tuple(c["at"]): c for c in planned_cells(self.plan())}
        self.assertEqual(cells[28, 69, 42]["to"]["block"], "minecraft:bricks")
        for y in range(70, 74):
            self.assertEqual(cells[28, y, 42]["kind"], "clear")

    def towpath(self, extra=""):
        (self.site / "roads" / "towpath.ae").write_text("""road_type towpath {
  strips = [
    { name = bank use = edge width = 1 up = 1 paint = planter },
    { name = path use = walk up = 1 paint = surface }
  ]
  lines = [{ on_strip = path at = 1/2 paint = line }]
}
""")
        self.road([[12, 65, 20], [35, 65, 20]], 3, "towpath", extra=extra)
        capture = self.capture()
        put(capture, (20, 67, 19), "stone")
        put(capture, (20, 71, 21), "stone")
        self.save(capture)
        return capture

    def test_a_custom_walk_checks_above_its_raised_marking_but_not_the_bank(self):
        capture = self.towpath()
        self.solve()
        cells = {tuple(c["at"]): c for c in planned_cells(self.plan())}
        self.assertEqual(cells[20, 66, 21]["to"]["block"], "minecraft:white_concrete")

        put(capture, (20, 70, 21), "stone")
        self.save(capture)
        self.assertIn("blocks the walk within clear_over_road", self.solve(stop=True))

    def test_stone_bank_under_an_isolated_block_settles_after_apply(self):
        kit = self.site / "roads" / "data/kits/bank.aekit"
        kit.parent.mkdir(parents=True)
        kit.write_text((Path(__file__).resolve().parents[1] / "library/data/kits/plain.aekit")
                       .read_text().replace("minecraft:green_concrete", "minecraft:stone"))
        self.towpath('kit = "kits/bank.aekit"')
        self.solve()
        self.build(self.plan())
        self.assertEqual(read(self.capture(), (20, 66, 19))["block"], "minecraft:stone")
        self.solve()
        self.settled(["lane"])
        changed = self.capture()
        put(changed, (20, 67, 19), "dirt")
        self.save(changed)
        self.assertIn("minecraft:dirt covers the road at (20, 67, 19)", self.solve(stop=True))

    def test_log_deck_beside_a_tree(self):
        kit = self.site / "roads" / "data/kits/logs.aekit"
        kit.parent.mkdir(parents=True)
        kit.write_text((Path(__file__).resolve().parents[1] / "library/data/kits/plain.aekit")
                       .read_text().replace("minecraft:bricks", "minecraft:oak_log[axis=y]"))
        capture = self.capture()
        for y in range(65, 69):
            put(capture, (18, y, 12), "oak_log", axis="y")
        put(capture, (18, 69, 12), "oak_leaves", distance="1", persistent="false", waterlogged="false")
        self.save(capture)
        for z in (10, 13):
            self.road([[12, 65, z], [25, 65, z]], 3, "std_path", extra='kit = "kits/logs.aekit"')
            self.solve()
            if z == 13:
                first = self.payloads("lane")
                self.solve()
                self.assertEqual(first, self.payloads("lane"))
            self.build(self.plan())
        after = self.capture()
        self.assertEqual(read(after, (18, 65, 11))["block"], "minecraft:air")
        self.assertEqual(read(after, (18, 66, 12))["block"], "minecraft:air")

    def grow(self, trunks=(), leaves=None, placed=()):
        """Stand oak trunks on the ground, with leaves at their distances from a log."""
        capture = self.capture()
        for x, z in trunks:
            for y in range(65, 70):
                put(capture, (x, y, z), "oak_log", axis="y")
        for at, distance in (leaves or {}).items():
            put(capture, at, "oak_leaves", distance=str(distance),
                persistent="true" if at in placed else "false", waterlogged="false")
        self.save(capture)

    def blocks(self, positions):
        capture = self.capture()
        return {at: read(capture, at) for at in positions}

    def check_cells(self, original, air=(), kept=()):
        now = self.blocks([*air, *kept])
        for at in air:
            self.assertEqual(now[at]["block"], "minecraft:air", at)
        for at in kept:
            self.assertEqual(now[at], original[at], at)

    def solve_all(self):
        accept_review(self.site, solve_stale(self.ae, self.site, self.inputs))

    def test_a_road_cuts_the_leaves_of_a_standing_tree(self):
        line = [[12, 64, 32], [60, 64, 32]]
        trunk = [(20, y, 38) for y in range(65, 70)]
        # The two leaves in the road's clearance, and one that only they hold up.
        cut = [(20, 68, 35), (20, 68, 34), (20, 69, 34)]
        # Snow on a leaf that goes, and a vine on the one above the clearance.
        snow, vine = (20, 69, 35), (20, 69, 33)
        beside = [(20, 68, 37), (20, 68, 36)]
        for end in ("remove", "move"):
            with self.subTest(end=end):
                self.setUp()
                self.grow([(20, 38)], {(20, 68, 37): 1, (20, 68, 36): 2, (20, 68, 35): 3,
                                       (20, 68, 34): 4, (20, 69, 34): 5})
                registry = terrain.registry()
                faces = {face: ["false", "true"] for face in ("east", "north", "south", "up", "west")}
                for block, properties in (("snow", {"layers": ["1", "2"]}), ("vine", faces)):
                    registry["blocks"]["minecraft:" + block] = {
                        "mod": "minecraft", "traits": {"block_entity": False},
                        "states": {"default": {name: values[0] for name, values in properties.items()},
                                   "properties": properties},
                    }
                capture = self.capture()
                put(capture, snow, "snow", layers="1")
                put(capture, vine, "vine", south="true", north="false", east="false",
                    west="false", up="false")
                self.registry, self.snapshot = save_capture(self.site, registry, capture)
                original = self.blocks([*trunk, *beside, *cut, snow, vine])
                self.road(line)
                self.solve()
                first = self.payloads("lane")
                self.solve()
                self.assertEqual(first, self.payloads("lane"))
                self.build(self.plan())
                self.check_cells(original, air=[*cut, snow, vine], kept=[*trunk, *beside])
                self.solve()
                self.settled(["lane"])
                self.check_cells(original, air=[*cut, snow, vine], kept=[*trunk, *beside])
                if end == "remove":
                    self.road(line, extra="remove = yes")
                else:
                    self.road([[12, 64, 18], [60, 64, 18]])
                self.solve()
                self.build(self.plan())
                self.check_cells(original, kept=original)

    def test_a_road_fells_a_trunk_in_its_lane_and_cuts_the_tree_beside_it(self):
        line = [[12, 64, 32], [60, 64, 32]]
        felled = [*((28, y, 32) for y in range(65, 70)), (28, 70, 32), (28, 68, 33), (28, 68, 34)]
        beside = [*((28, y, 38) for y in range(65, 70)), (28, 68, 37), (28, 68, 36)]
        cut = (28, 68, 35)
        self.grow([(28, 32), (28, 38)], {(28, 70, 32): 1, (28, 68, 33): 1, (28, 68, 34): 2,
                                          (28, 68, 35): 3, (28, 68, 36): 2, (28, 68, 37): 1})
        original = self.blocks([*felled, *beside, cut])
        self.road(line)
        self.solve()
        self.build(self.plan())
        self.check_cells(original, air=[*felled, cut], kept=beside)
        self.solve()
        self.settled(["lane"])
        self.road(line, extra="remove = yes")
        self.solve()
        self.build(self.plan())
        # A felled tree stays felled. The standing one gets its leaves back.
        self.check_cells(original, air=felled, kept=[*beside, cut])

    def test_two_crossing_roads_cut_one_crown(self):
        lines = {"lane": [[12, 64, 32], [68, 64, 32]], "cross": [[48, 64, 12], [48, 64, 52]]}
        trunk = [(54, y, 38) for y in range(65, 70)]
        beside = [(54, 68, 37), (53, 68, 37), (52, 68, 37), (52, 68, 36)]
        # One leaf in each road's clearance alone, and one where the two cross.
        cut = [(52, 68, 35), (51, 68, 36), (51, 68, 35)]
        for first in lines:
            with self.subTest(first=first):
                self.setUp()
                self.grow([(54, 38)], {(54, 68, 37): 1, (53, 68, 37): 2, (52, 68, 37): 3,
                                       (52, 68, 36): 4, (52, 68, 35): 5, (51, 68, 36): 5,
                                       (51, 68, 35): 6})
                original = self.blocks([*trunk, *beside, *cut])
                for name, line in lines.items():
                    self.road(line, name=name)
                    self.solve(name)
                self.solve_all()
                self.build(self.plan())
                self.check_cells(original, air=cut, kept=[*trunk, *beside])
                self.solve_all()
                self.settled([])
                other = next(name for name in lines if name != first)
                for name in (first, other):
                    self.road(lines[name], name=name, extra="remove = yes")
                    self.solve(name)
                    self.solve_all()
                    self.build(self.plan())
                    if name == first:
                        self.check_cells(original, air=[(51, 68, 35)], kept=[*trunk, *beside])
                self.check_cells(original, kept=original)

    def test_a_built_road_beside_a_felled_tree_solves_again_without_changes(self):
        # An earlier version felled every tree whose crown reached the road, so a road it
        # built stands where the whole tree is gone, with another tree still overhead.
        line = [[12, 64, 32], [60, 64, 32]]
        gone = [*((20, y, 38) for y in range(65, 70)), (20, 68, 37), (20, 68, 36), (20, 68, 35)]
        self.road(line)
        self.solve()
        self.build(self.plan())
        self.grow([(40, 40)], {(40, 68, 39): 1, (40, 68, 38): 2, (40, 68, 37): 3})
        standing = [(40, 65, 40), (40, 68, 39), (40, 68, 38), (40, 68, 37)]
        original = self.blocks([*gone, *standing])
        self.solve()
        self.settled(["lane"])
        self.check_cells(original, air=gone, kept=standing)

    def test_a_placed_leaf_in_the_lane_stops_the_road(self):
        self.grow([(20, 38)], {(20, 68, 37): 1, (20, 68, 36): 2, (20, 68, 35): 3},
                  placed=[(20, 68, 35)])
        self.road([[12, 64, 32], [60, 64, 32]])
        reason = self.solve(stop=True)
        self.assertIn("at X 20, Y 68, Z 35", reason)
        self.assertIn("persistent=true", reason)

    def test_cover_stranded_by_restoration(self):
        line = [[12, 65, 12], [25, 65, 12]]
        self.road(line)
        self.solve()
        self.build(self.plan())
        capture = self.capture()
        put(capture, (15, 66, 12), "tall_grass", half="lower")
        put(capture, (15, 67, 12), "tall_grass", half="upper")
        self.save(capture)
        self.road([[12, 65, 25], [25, 65, 25]])
        self.solve()
        moved = planned_cells(self.plan())
        self.assertTrue(any(c["at"] == [15, 66, 12] and c["kind"] == "clear" for c in moved))

        self.road(line, extra="remove = yes")
        self.solve()
        path = self.plan()
        clears = {tuple(c["at"]) for c in planned_cells(path) if c["kind"] == "clear"}
        self.assertTrue({(15, 66, 12), (15, 67, 12)} <= clears)
        self.build(path)
        self.solve()
        self.settled(["lane"])

    def test_outer_solid_joins_a_repaired_taper_notch(self):
        """Compare the installed worker's solid and dashed plans over the same taper."""
        (self.site / "roads" / "custom.ae").write_text("""
road_type main {
  strips = [{ name = run use = drive paint = asphalt }]
  lines = [{ on_strip = run at = 0 paint = line }]
}
road_type reverse {
  strips = [{ name = run use = drive paint = asphalt }]
  lines = [{ on_strip = run at = 1 paint = line }]
}
road_type dashed {
  strips = [{ name = run use = drive paint = asphalt }]
  lines = [{ on_strip = run at = 0 paint = line on = 4 off = 2 }]
}
road_type narrow { strips = [{ name = run use = drive paint = asphalt }] }
""")
        names = []
        for kind, z, rise in (("main", 24, 4), ("reverse", 50, 5), ("dashed", 76, 4)):
            joint = [24, 65, z]
            self.road([[12, 65, z - rise], joint], 5, "narrow", name="west_" + kind)
            line = [joint, [36, 65, z + rise]]
            self.road(line[::-1] if kind == "reverse" else line, 7, kind, name="east_" + kind)
            names.extend(["east_" + kind, "west_" + kind])
        self.stale(sorted(names))
        plan = self.plan()
        blocks = {tuple(c["at"]): c["to"]["block"] for c in planned_cells(plan)}
        white = "minecraft:white_concrete"
        asphalt = "minecraft:gray_concrete"
        for z in (22, 48, 74):
            self.assertEqual(blocks[26, 65, z], white)
            self.assertEqual(blocks[28, 65, z], white)
            self.assertEqual(blocks[27, 65, z], asphalt if z == 74 else white)
            self.assertEqual(blocks[27, 65, z + 1], asphalt)
        self.assertEqual({(x, z - 52) for (x, y, z), block in blocks.items() if z > 65 and block == white},
                         {(26, 22), (28, 22), (31, 23), (32, 23), (33, 24), (36, 25), (37, 25)})
        # The choice of paint must not affect which columns survive or who builds them.
        def footprint(name, shift):
            return {(x, z - shift): (y, use, winner == name)
                    for (x, z), (_, y, use, winner) in columns(self.payloads(name)[0])}

        for prefix in ("east_", "west_"):
            self.assertEqual(footprint(prefix + "main", 0), footprint(prefix + "dashed", 52))
        self.build(plan)
        self.stale(sorted(names))
        self.settled(names)

    def test_painted_lines_in_plan_distance(self):
        """Read the actual kit blocks, including distance through the crossing in the walk."""
        (self.site / "roads/assembly.ae").write_text(
            'assembly roads { dimension = "minecraft:overworld" bounds = { min = [0, -64, 0] max = [159, 120, 159] } }\n')
        (self.site / "roads" / "custom.ae").write_text(
            "road_type custom { strips = [{ name = run use = drive paint = asphalt }] "
            "lines = [{ on_strip = run at = 5/6 paint = line on = 3 off = 3 }] }\n")
        self.road([[80, 65, 82], [128, 65, 130]], 13, "std_street", name="slant_west")
        self.road([[82, 65, 124], [124, 65, 82]], 7, "std_lane", name="slant_lane")
        self.road([[60, 65, 60], [12, 65, 12]], 13, "std_street", name="reverse")
        self.road([[12, 65, 80], [24, 65, 92]], 7, "custom", name="offset")
        self.road([[12, 65, 108], [24, 65, 114]], 13, "std_street", name="shallow")
        self.road([[12, 65, 136], [30, 65, 136], [30, 65, 154]], 13,
                  "std_street", radius=[6], name="turn")
        self.road([[48, 65, 142], [65, 65, 142]], 13, "std_street", name="straight")
        for name in ("slant_lane", "slant_west", "reverse", "offset", "shallow", "turn", "straight"):
            self.solve(name)

        painted = {tuple(c["at"]) for c in planned_cells(self.plan())
                   if c["to"]["block"] == "minecraft:white_concrete"}
        # The lane crosses the west centerline where x + z = 206. The drive half-width is 2.
        expected = {(80 + n, 65, 82 + n) for n in range(49)
                    if int(n * math.sqrt(2)) % 6 < 3 and abs(2 * n - 44) > 3}
        expected.update((60 - n, 65, 60 - n) for n in range(49) if int(n * math.sqrt(2)) % 6 < 3)
        expected.update((11 + n, 65, 82 + n) for n in (0, 1, 2, 5, 6, 9, 10))
        expected.update((12 + n, 65, 108 + (n + 1) // 2) for n in (0, 1, 2, 5, 6, 7, 10, 11, 12))
        expected.update((12 + n, 65, 136) for n in range(14) if n % 6 < 3)
        expected.update({(26, 65, 137), (29, 65, 139)})
        expected.update((30, 65, 140 + n) for n in range(15) if int(14 + 4 * math.sqrt(2) + n) % 6 < 3)
        expected.update((48 + n, 65, 142) for n in range(18) if n % 6 < 3)
        self.assertEqual(painted, expected)

    def test_saves_the_exact_corner_stations_of_a_rounded_approach(self):
        self.road([[14, 64, 50], [50, 66, 50], [80, 66, 71]], radius=[20])
        self.assertIn("Steepest climb 2/37", self.solve())
        detail = solved_payload(self.site, "lane", "detail")
        self.assertEqual(detail[:9], b"AERD\x03\x00\x00\x00\x10")
        # The lane header has no followed plan. Its 88 stations each take 18 bytes.
        self.assertEqual(detail[237:241], (88).to_bytes(4))
        start = 241 + 88 * 18
        self.assertEqual(detail[start:start + 16],
                         b"".join(value.to_bytes(4) for value in (3, 0, 37, 87)))
        self.plan()

    def meeting(self, roads, order, together):
        """Solve from fresh ground. No accepted bytes, including stores, survive between orders."""
        initial = self.site
        with tempfile.TemporaryDirectory(prefix="roadways-meeting-") as folder:
            self.site = Path(folder).resolve()
            try:
                shutil.copytree(initial, self.site, dirs_exist_ok=True)
                for name, (line, width, kind) in roads.items():
                    self.road(line, width, kind, name=name)
                design = None
                if together:
                    design = "meeting.ae"
                    with (self.site / "roads" / design).open("w") as file:
                        for name in order:
                            source = self.site / "roads" / (name + ".ae")
                            file.write(source.read_text())
                            source.unlink()

                for name in order:
                    self.solve(name, design=design)
                payloads = {name: self.payloads(name)[:3] for name in roads}
                saved = defaultdict(list)
                for name, files in payloads.items():
                    for place, row in columns(files[0]):
                        self.assertEqual(row[0], name)
                        saved[place].append(row)
                cells = planned_cells(self.plan())
                self.check_meeting(roads, saved, cells)
                return payloads, {tuple(c["at"]): c["to"]["block"] for c in cells}
            finally:
                self.site = initial

    def check_meeting(self, roads, saved, cells):
        """Compare every saved vote with the actual plan. Walk the resulting lanes by faces."""
        ranks = {"std_street": 2, "std_lane": 0, "std_freeway": 4, "std_ramp": 3, "std_avenue": 3}
        planned = defaultdict(list)
        for cell in cells:
            x, y, z = cell["at"]
            self.assertEqual(cell["kind"], "write")
            planned[x, z].append((local(cell["owner"]["element"]), y, cell["to"]["block"]))
        self.assertEqual(planned.keys(), saved.keys())
        self.assertTrue(any(len(rows) > 1 for rows in saved.values()))
        lanes = {}
        for place, rows in saved.items():
            winner, y, use, _ = min(rows, key=lambda r: (r[2], -ranks[roads[r[0]][2]], r[0]))
            self.assertEqual({r[3] for r in rows}, {winner}, place)
            self.assertEqual({c[0] for c in planned[place]}, {winner}, place)
            self.assertEqual(min(c[1] for c in planned[place]), y, place)
            if use == 0:
                self.assertIn(next(c[2] for c in planned[place] if c[1] == y),
                              ("minecraft:gray_concrete", "minecraft:white_concrete"), place)
                lanes[place] = y
                if sum(r[2] == 0 for r in rows) > 1:
                    self.assertEqual(planned[place], [(winner, y, "minecraft:gray_concrete")], place)

        pending = [next(iter(lanes))]
        seen = set(pending)
        while pending:
            x, z = pending.pop()
            for neighbor in ((x - 1, z), (x + 1, z), (x, z - 1), (x, z + 1)):
                if neighbor in lanes:
                    self.assertLessEqual(abs(lanes[x, z] - lanes[neighbor]), 1)
                    if neighbor not in seen:
                        seen.add(neighbor)
                        pending.append(neighbor)
        self.assertEqual(seen, lanes.keys(), "Disconnected lanes")

    def test_meeting_files_and_orders(self):
        street = ([[16, 65, 40], [64, 65, 40]], 13, "std_street")
        slant = ([[16, 65, 18], [64, 65, 66]], 13, "std_street")
        cases = {
            "crossing": (street, [[40, 65, 12], [40, 65, 72]]),
            "tee": (street, [[40, 65, 12], [40, 65, 40]]),
            "slant": (slant, [[18, 65, 60], [60, 65, 18]]),
            "slanted tee": (slant, [[18, 65, 60], [38, 65, 40]]),
            "ramp": ((street[0], 13, "std_freeway"), [[24, 65, 40], [72, 65, 72]]),
        }
        for case, (main, line) in cases.items():
            roads = {"west": main, "east": (line, 7, "std_ramp" if case == "ramp" else "std_lane")}
            expected = None
            for together in (False, True):
                for order in permutations(roads):
                    with self.subTest(case=case, together=together, order=order):
                        actual = self.meeting(roads, order, together)
                        if expected is None:
                            expected = actual
                        else:
                            self.assertEqual(actual, expected)
                        cells = actual[1]
                        if case in ("crossing", "tee"):
                            for z in (34, 35, 36, 37, 40):
                                self.assertEqual(cells[40, 65, z], "minecraft:gray_concrete")
                                self.assertNotIn((40, 66, z), cells)
                            self.assertEqual(cells[34, 65, 40], "minecraft:white_concrete")
                            self.assertEqual(cells[46, 65, 40], "minecraft:white_concrete")

    def test_ramp_keeps_the_freeway_height_until_the_decks_part(self):
        roads = {
            "west": ([[16, 65, 40], [72, 65, 40]], 13, "std_freeway"),
            "east": ([[24, 65, 40], [48, 65, 56], [72, 66, 72]], 7, "std_ramp"),
        }
        payloads, cells = self.meeting(roads, list(roads), False)
        parent = dict(columns(payloads["west"][0]))
        branch = dict(columns(payloads["east"][0]))
        shared = parent.keys() & branch.keys()
        self.assertTrue(shared)
        for place in shared:
            self.assertEqual(parent[place][1], branch[place][1])
        self.assertEqual(cells[72, 66, 72], "minecraft:gray_concrete")

    def walk_examples(self, kind, opened=False):
        # The original overlapping ASS-484 strips, before the face-only examples.
        strips = {
            "towpath": """{ name = bank use = edge width = 1 paint = edge },
    { name = path use = walk paint = surface }""",
            "parade": """{ name = left use = walk width = 6 paint = surface },
    { name = garden use = edge width = 3 up = 1 paint = planter },
    { name = right use = walk paint = surface }""",
        }
        body = strips[kind]
        if opened:
            body = body.replace("use = edge", "use = edge opens_walk = yes")
        limits = "min_radius = 6 max_grade = 1/8" if kind == "parade" else ""
        (self.site / "roads" / "type.ae").write_text(f"road_type {kind} {{ {limits} strips = [{body}] }}\n")
        self.road([[24, 65, 12], [24, 65, 76]], 13, "std_street", name="street")
        self.road([[24, 65, 42], [72, 65, 42]], 5 if kind == "towpath" else 15, kind, name="path")

    def test_ordinary_walk_meetings(self):
        for kind in ("towpath", "parade"):
            for order in permutations(("street", "path")):
                with self.subTest(kind=kind, order=order):
                    self.setUp()
                    self.walk_examples(kind)
                    for name in order + order:
                        self.assertNotIn("Warning.", self.solve(name))
                    cells = {tuple(cell["at"]): cell["to"] for cell in planned_cells(self.plan())}
                    for z in range(40, 45) if kind == "towpath" else range(35, 50):
                        for x in (29, 30):
                            self.assertEqual(cells[x, 66, z]["block"], "minecraft:smooth_stone_slab")
                        if z not in ((40,) if kind == "towpath" else (41, 42, 43)):
                            self.assertNotIn((31, 66, z), cells)
                    self.assertEqual(cells[28, 65, 42]["block"], "minecraft:polished_andesite")
                    self.assertEqual(cells[27, 65, 42]["block"], "minecraft:gray_concrete")

    def test_ordinary_walk_handover_and_withdrawal(self):
        for order in permutations(("street", "path")):
            with self.subTest(order=order):
                self.setUp()
                original = self.capture()
                self.walk_examples("parade", opened=True)
                for name in order:
                    self.solve(name)
                self.build(self.plan())
                self.assertEqual(read(self.capture(), (29, 66, 42))["block"], "minecraft:green_concrete")
                self.walk_examples("parade")
                for name in order:
                    self.solve(name)
                self.build(self.plan(["path"]))
                self.assertEqual(read(self.capture(), (29, 66, 42))["block"], "minecraft:smooth_stone_slab")
                for name in order:
                    self.solve(name)
                self.settled(list(order))
                for name in order:
                    self.road([], 13 if name == "street" else 15,
                              "std_street" if name == "street" else "parade", name=name, extra="remove = yes")
                for name in order:
                    self.solve(name)
                self.build(self.plan())
                for name in order:
                    self.solve(name)
                self.settled(list(order))
                self.assertEqual(self.capture()["chunks"], original["chunks"])

    def stair_walk(self, facing, shape="straight"):
        registry = terrain.registry()
        properties = {
            "facing": ["north", "east", "south", "west"],
            "half": ["bottom", "top"],
            "shape": ["straight", "inner_left", "inner_right", "outer_left", "outer_right"],
            "waterlogged": ["false", "true"],
        }
        registry["blocks"]["minecraft:stone_stairs"] = {
            "mod": "minecraft", "traits": {"block_entity": False},
            "states": {"default": {key: values[0] for key, values in properties.items()},
                       "properties": properties},
        }
        self.registry, self.snapshot = save_capture(self.site, registry, self.capture())
        (self.site / "roads" / "type.ae").write_text(
            "road_type raised { strips = [{ name = path use = walk up = 1 paint = surface }] }\n")
        self.road([[31, 65, 42], [49, 65, 42]], 1, "raised", name="high")
        kit = self.site / "roads" / "data/kits/local.aekit"
        kit.parent.mkdir(parents=True)
        plain = (ROOT / "library/data/kits/plain.aekit").read_text()
        stairs = f"minecraft:stone_stairs[facing={facing},half=bottom,shape={shape}]"
        kit.write_text(plain.replace("minecraft:polished_andesite_slab[type=bottom]", stairs))

    def test_ordinary_walk_step_uses_the_actual_kit(self):
        for facing, shape in (("east", "straight"), ("west", "straight"),
                              ("east", "outer_left"), ("east", "outer_right")):
            with self.subTest(facing=facing, shape=shape):
                self.setUp()
                self.stair_walk(facing, shape)
                self.road([[12, 65, 42], [30, 65, 42]], 1, "std_path",
                          name="low", extra='kit = "kits/local.aekit"')
                self.solve("high")
                message = self.solve("low")
                cells, _ = handover(self.payloads("low")[0])
                at = (30, 66, 42)
                if facing == "east":
                    self.assertNotIn("Warning.", message)
                    self.assertEqual(cells[at][2][1]["facing"], facing)
                else:
                    self.assertIn("Warning.", message)
                    self.assertNotIn(at, cells)
                self.assertEqual(self.solve("high").count("Warning."), int(facing == "west"))
                self.plan()

    def test_ordinary_walk_step_can_face_either_neighbor(self):
        self.stair_walk("east")
        self.road([[30, 65, 42], [30, 65, 60]], 1, "std_path",
                  name="low", extra='kit = "kits/local.aekit"')
        self.road([[12, 65, 42], [29, 65, 42]], 1, "raised", name="left")
        for name in ("high", "left", "low", "high", "left"):
            self.assertNotIn("Warning.", self.solve(name))
        cells, _ = handover(self.payloads("low")[0])
        self.assertEqual(cells[30, 66, 42][2][1]["facing"], "east")
        self.plan()

    def test_ordinary_walk_edit_replaces_a_stair_with_a_blocked_approach(self):
        self.stair_walk("east", "inner_left")
        line = [[30, 65, 12], [30, 65, 42]]
        self.road(line, 1, "std_path", name="low", extra='kit = "kits/local.aekit"')
        self.solve("high")
        message = self.solve("low")
        self.assertIn("(30, 65, 41)", message)
        self.assertIn("leave up out on strip path", message)
        self.assertIn("kit role step to a bottom slab", message)
        self.plan()

        (self.site / "roads" / "private.ae").write_text(
            "road_type private_path { strips = [{ name = path use = walk paint = join }] }\n")
        plain = (ROOT / "library/data/kits/plain.aekit").read_text()
        kit = plain.replace("    surface =", '    join = "minecraft:bricks"\n    surface =')
        (self.site / "roads" / "data/kits/private.aekit").write_text(kit)
        self.road(line, 1, "private_path", name="low", extra='kit = "kits/private.aekit"')
        for name in ("low", "high", "low"):
            self.assertNotIn("Warning.", self.solve(name))
        self.plan()

    def test_ordinary_walk_step_checks_the_finished_approach(self):
        registry = terrain.registry()
        for block in ("mud", "white_carpet"):
            registry["blocks"]["minecraft:" + block] = registry["blocks"]["minecraft:air"]
        self.registry, self.snapshot = save_capture(self.site, registry, self.capture())
        kit = self.site / "roads" / "data/kits/local.aekit"
        kit.parent.mkdir(parents=True)
        plain = (ROOT / "library/data/kits/plain.aekit").read_text()
        kit.write_text(plain.replace("minecraft:white_concrete", "minecraft:mud")
                       .replace('minecraft:smooth_stone"', 'minecraft:white_carpet"'))
        (self.site / "roads" / "type.ae").write_text("""
road_type marked {
  strips = [{ name = path use = walk paint = surface }]
  lines = [{ on_strip = path at = 0 paint = line on = 1 off = 1 }]
}
road_type raised { strips = [{ name = path use = walk up = 1 paint = sidewalk }] }
""")
        line = [[12, 65, 42], [30, 65, 42]]
        extra = 'kit = "kits/local.aekit"'
        self.road(line, 1, "marked", name="low", extra=extra)
        self.road([[12, 65, 43], [30, 65, 43]], 1, "raised", name="high", extra=extra)
        self.solve("low")
        self.solve("high")
        message = self.solve("low")
        for fragment in ("Warning.", "(14, 65, 42)", "y = 65.875", "y = 66.5",
                         "leave up out on strip path", "walk_ends = [[14, 65, 42], [15, 65, 42]]"):
            self.assertIn(fragment, message)
        (self.site / "roads" / "private.ae").write_text(
            "road_type private_path { strips = [{ name = path use = walk paint = join }] }\n")
        private = kit.read_text().replace("    surface =", '    join = "minecraft:bricks"\n    surface =')
        (kit.parent / "private.aekit").write_text(private)
        self.road(line, 1, "private_path", name="low", extra='kit = "kits/private.aekit"')
        for name in ("low", "high", "low"):
            self.assertNotIn("Warning.", self.solve(name))
        self.plan()

        ends = [[side, 65, 42] for x in range(12, 30) for side in (x, x + 1)]
        self.road(line, 1, "marked", name="low", extra=f"{extra} walk_ends = {ends}")
        for name in ("low", "high", "low"):
            self.assertNotIn("Warning.", self.solve(name))
        self.plan()

    def test_ordinary_walk_step_leaves_room_under_a_roof(self):
        for clearance, block in ((4, "bricks"), (0, "bricks"), (0, "dirt"), (0, "oak_leaves")):
            with self.subTest(clearance=clearance, block=block):
                self.setUp()
                capture = self.capture()
                roof = (30, 66 + max(1, clearance), 42)
                properties = {}
                if block == "oak_leaves":
                    properties = dict(distance="1", persistent="false", waterlogged="false")
                if block == "dirt":
                    (self.site / "roads" / "grade.ae").write_text(
                        "earthwork grade { areas = [{ box = { min = [5,48,5] max = [90,84,81] } }] "
                        "cut_slope = 1 fill_slope = 2 replant = none fits = [low] }\n")
                put(capture, roof, block, **properties)
                self.save(capture)
                self.walk_under_roof(clearance)
                self.solve("high")
                message = self.solve("low")
                self.assertIn("Warning.", message)
                self.assertIn("up = 0", message)
                self.assertIn("for high alone", message)
                cells, _ = handover(self.payloads("low")[0])
                self.assertNotIn((30, 66, 42), cells)
                self.assertNotIn(roof, cells)
                if block == "dirt":
                    self.stale(["grade"])
                self.plan()

    def walk_under_roof(self, clearance):
        (self.site / "roads" / "settings.ae").write_text(
            f"settings urban_infrastructure {{ clear_over_road = {clearance} }}\n")
        self.road([[12, 65, 42], [30, 65, 42]], 1, "std_path", name="low")
        (self.site / "roads" / "type.ae").write_text(
            "road_type raised { strips = [{ name = path use = walk up = 1 paint = surface }] }\n")
        self.road([[31, 65, 42], [49, 65, 42]], 1, "raised", name="high")

    def test_ordinary_walk_step_survives_recapture_with_zero_clearance(self):
        self.walk_under_roof(0)
        for name in ("low", "high", "low"):
            self.assertNotIn("Warning.", self.solve(name))
        self.build(self.plan())
        self.assertEqual(read(self.capture(), (30, 66, 42))["block"], "minecraft:polished_andesite_slab")
        for name in ("low", "high"):
            self.assertNotIn("Warning.", self.solve(name))
        self.settled(["low", "high"])

    def test_ordinary_walk_edit_respects_a_supported_overpass(self):
        for clearance, height in ((4, 70), (0, 67)):
            with self.subTest(clearance=clearance):
                self.setUp()
                self.walk_under_overpass(clearance, height)
                kind = self.site / "roads" / "type.ae"
                kind.write_text(kind.read_text().replace("up = 1", "up = 0"))
                for name in ("high", "low", "above", "high"):
                    self.assertNotIn("Warning.", self.solve(name))
                self.plan()

    def test_ordinary_walk_overpass_settles_with_zero_clearance(self):
        self.walk_under_overpass(0, 67)
        self.build(self.plan())
        self.assertEqual(read(self.capture(), (30, 66, 42))["block"], "minecraft:air")
        self.assertEqual(read(self.capture(), (30, 67, 42))["block"], "minecraft:bricks")
        self.check_walk_under_overpass()
        self.solve("above")
        self.settled(["low", "high", "above"])

    def walk_under_overpass(self, clearance, height):
        capture = self.capture()
        for z in (12, 55):
            for y in range(65, height):
                put(capture, (30, y, z), "stone")
        self.save(capture)
        self.walk_under_roof(clearance)
        self.road([[30, height, 12], [30, height, 55]], 1, "std_path", name="above")
        for name in ("low", "high", "above"):
            self.solve(name)
        self.check_walk_under_overpass()

    def check_walk_under_overpass(self):
        for name in ("low", "high"):
            message = self.solve(name)
            self.assertIn("Warning.", message)
            self.assertIn("for high alone", message)
            self.assertIn("up = 0", message)
        cells, _ = handover(self.payloads("low")[0])
        self.assertNotIn((30, 66, 42), cells)

    def test_ordinary_walk_edit_is_private_and_removes_the_marking(self):
        registry = terrain.registry()
        registry["blocks"]["minecraft:white_carpet"] = registry["blocks"]["minecraft:air"]
        capture = self.capture()
        for x in range(31, 51):
            put(capture, (x, 65, 42), "dirt")
        self.registry, self.snapshot = save_capture(self.site, registry, capture)
        shared = """road_type shared {
  strips = [{ name = path use = walk up = 0 paint = surface }]
  lines = [{ on_strip = path at = 0 paint = line on = 1 off = 1 }]
}
"""
        (self.site / "roads" / "type.ae").write_text(shared)
        kits = self.site / "roads" / "data/kits"
        kits.mkdir(parents=True)
        plain = (ROOT / "library/data/kits/plain.aekit").read_text()
        kit = plain.replace("minecraft:white_concrete", "minecraft:white_carpet")
        (kits / "shared.aekit").write_text(kit)
        line = [[12, 65, 42], [30, 65, 42]]
        self.road(line, 1, "shared", name="low", extra='kit = "kits/shared.aekit"')
        self.road([[50, 66, 42], [31, 66, 42]], 1, "shared", name="high",
                  extra='kit = "kits/shared.aekit"')
        self.solve("low")
        message = self.solve("high")
        self.assertIn("copy type shared and kit for low alone", message)
        self.assertIn("set up = 1 on strip path", message)
        self.assertIn("remove any lines on that strip", message)
        self.assertIn("y = 65.0625", message)
        self.assertIn("y = 67", message)
        self.apply_walk_edit(line, kit)
        self.assertEqual((self.site / "roads" / "type.ae").read_text(), shared)
        self.assertEqual((kits / "shared.aekit").read_text(), kit)
        cells, _ = handover(self.payloads("low")[0])
        self.assertEqual(cells[30, 66, 42][2][0], "minecraft:bricks")

    def apply_walk_edit(self, line, kit):
        (self.site / "roads" / "private.ae").write_text(
            "road_type private_path { strips = [{ name = path use = walk up = 1 paint = join }] }\n")
        private = kit.replace("    surface =", '    join = "minecraft:bricks"\n    surface =')
        (self.site / "roads" / "data/kits/private.aekit").write_text(private)
        self.road(line, 1, "private_path", name="low", extra='kit = "kits/private.aekit"')
        for name in ("low", "high", "low"):
            self.assertNotIn("Warning.", self.solve(name))

    def test_ordinary_walk_edit_keeps_a_native_grade_step(self):
        (self.site / "roads" / "type.ae").write_text(
            "road_type raised { strips = [{ name = path use = walk up = 1 paint = step }] }\n"
            "road_type fixed { strips = [{ name = path use = walk up = 0 paint = surface }] }\n")
        line = [[12, 65, 42], [30, 66, 42]]
        self.road(line, 1, "fixed", name="low")
        self.road([[20, 66, 43], [20, 66, 60]], 1, "raised", name="high")
        self.solve("low")
        message = self.solve("high")
        self.assertIn("y = 66.5", message)
        self.assertIn("y = 67.5", message)
        self.assertIn("set up = 1 on strip path", message)
        plain = (ROOT / "library/data/kits/plain.aekit").read_text()
        (self.site / "roads" / "data/kits").mkdir(parents=True)
        self.apply_walk_edit(line, plain)
        cells, _ = handover(self.payloads("low")[0])
        self.assertEqual(cells[20, 67, 42][2][0], "minecraft:polished_andesite_slab")

    def test_ordinary_walk_fitted_cut_at_an_end_in_both_orders(self):
        for order in permutations(("path", "other")):
            with self.subTest(order=order):
                self.setUp()
                capture = self.capture()
                for y in (65, 66):
                    put(capture, (30, y, 42), "dirt")
                self.save(capture)
                (self.site / "roads" / "grade.ae").write_text(
                    "earthwork grade { areas = [{ box = { min = [5,48,23] max = [58,84,72] } }] "
                    "cut_slope = 1 fill_slope = 2 replant = none fits = [path] }\n")
                self.road([[12, 65, 42], [30, 65, 42]], 1, "std_path", name="path")
                self.road([[31, 65, 42], [49, 65, 42]], 1, "std_path", name="other")
                for name in order + order:
                    report = self.solve(name)
                    self.assertNotIn("Warning.", report)
                    if name == "path":
                        self.assertIn("earthwork", report)
                self.stale(["grade"])
                plan = self.plan()
                changes = {tuple(cell["at"]): cell for cell in planned_cells(plan)}
                self.assertEqual(changes[30, 66, 42]["kind"], "clear")
                self.assertEqual(changes[30, 66, 42]["from"]["block"], "minecraft:dirt")

    def walk_transition(self, end, kind):
        (self.site / "roads/assembly.ae").write_text(
            'assembly roads { dimension = "minecraft:overworld" '
            'bounds = { min = [0, -64, 0] max = [95, 120, 159] } }\n')
        ground = terrain.capture("level", (96, 160))
        ground["chunks"] = [terrain.chunk(*chunk["chunk"], lambda x, z: (66, None)) for chunk in ground["chunks"]]
        self.save(ground)
        library = (ROOT / "library/roads.ae").read_text()
        body = library.split("road_type std_street {", 1)[1].split("  lines = ", 1)[0]
        (self.site / "roads/full_street.ae").write_text(
            "road_type full_street {" + body.replace("up = 1/2", "up = 1") + "}\n")
        self.road([[46, 66, 142], [86, 66, 142]], 13, kind, name="high_street")
        self.road([[66, 66, 120], [66, 66, end]], 5, "std_path", name="pond_path")
        self.stale(["high_street", "pond_path"])

    def test_walk_transition(self):
        names = ["high_street", "pond_path"]
        for end, target in product((142, 135), ("std_street", "full_street")):
            with self.subTest(end=end, target=target):
                self.setUp()
                self.walk_transition(end, target)
                self.build(self.plan())
                fresh = self.capture()["chunks"]
                step = "minecraft:air" if target == "std_street" else "minecraft:polished_andesite_slab"
                self.assertEqual(read(self.capture(), (64, 67, 135))["block"], step)

            for built in (False, True):
                with self.subTest(end=end, target=target, built=built):
                    self.setUp()
                    self.walk_transition(end, "full_street" if target == "std_street" else "std_street")
                    if built:
                        self.build(self.plan())
                    self.road([[46, 66, 142], [86, 66, 142]], 13, target, name="high_street")
                    self.stale(names)
                    self.stale([])
                    self.build(self.plan())
                    self.assertEqual(self.capture()["chunks"], fresh)
                    self.stale(names)
                    self.stale([])
                    self.settled(names)

    def test_walk_transition_preserves_obstruction_checks(self):
        for y in (67, 68):
            with self.subTest(y=y):
                self.setUp()
                self.walk_transition(135, "full_street")
                self.build(self.plan())
                capture = self.capture()
                put(capture, (64, y, 135), "bricks")
                self.save(capture)
                self.road([[46, 66, 142], [86, 66, 142]], 13, "std_street", name="high_street")
                self.assertIn("pond_path", self.solve("high_street", stop=True))

    def test_ordinary_walk_obstruction_in_both_solve_orders(self):
        for blocked in ("paint", "headroom"):
            for order in permutations(("path", "street")):
                with self.subTest(blocked=blocked, order=order):
                    self.setUp()
                    paint = "railing" if blocked == "paint" else "sidewalk"
                    (self.site / "roads" / "type.ae").write_text(f"""road_type border {{
  strips = [
    {{ name = left use = walk width = 1 paint = {paint} }},
    {{ name = lane use = drive width = 1 paint = asphalt }},
    {{ name = right use = walk paint = {paint} }}
  ]
}}
""")
                    if blocked == "headroom":
                        capture = self.capture()
                        put(capture, (31, 67, 42), "bricks")
                        self.save(capture)
                    self.road([[32, 65, 40], [32, 65, 52]], 3, "border", name="street")
                    self.road([[12, 65, 42], [30, 65, 42]], 1, "std_path", name="path",
                              extra="walk_ends = [[30, 65, 42], [31, 65, 42]]")
                    if order[0] == "path":
                        self.solve("path")
                    expected = "paint and headroom" if blocked == "paint" else "clear space at (31, 67, 42)"
                    self.assertIn(expected, self.solve("street", stop=True))

    def adjoining_path(self):
        (self.site / "roads" / "type.ae").write_text("""road_type border {
  strips = [
    { name = left use = walk width = 1 paint = sidewalk },
    { name = lane use = drive width = 1 paint = asphalt },
    { name = right use = walk paint = sidewalk }
  ]
}
""")
        self.road([[32, 65, 40], [32, 65, 52]], 3, "border", name="street")
        self.road([[12, 65, 42], [30, 65, 42]], 1, "std_path", name="path",
                  extra="walk_ends = [[30, 65, 42], [31, 65, 42]]")

    def test_slots_keep_a_connected_sidewalk_clear(self):
        self.adjoining_path()
        (self.site / "roads" / "settings.ae").write_text("settings urban_infrastructure { clear_over_road = 0 }\n")
        (self.site / "roads" / "lamps.ae").write_text(
            "fixtures lamps { carries = street slot = right part = lamp_single faces = road every = 2 }\n")
        self.stale(["path", "street", "lamps"])
        places = slots(self.payloads("street")[0])
        self.assertEqual(set(places["right"]), set(range(13)) - {2})
        self.assertEqual(places["right"][1], ((31, 66, 41), 2))
        self.assertEqual(places["right"][3], ((31, 66, 43), 2))
        self.assertEqual(set(places["left"]), set(range(13)))
        plan = self.plan()
        self.assertFalse(any(tuple(cell["at"]) == (31, 66, 42) for cell in planned_cells(plan)))
        posts = {tuple(cell["at"]) for cell in planned_cells(plan)
                 if local(cell["owner"]["element"]) == "lamps" and cell["at"][1] == 66}
        self.assertEqual(posts, {(31, 66, z) for z in range(40, 53, 2) if z != 42})

    def test_connected_sidewalk_requires_a_fitted_cut_at_the_walk_face(self):
        self.adjoining_path()
        capture = self.capture()
        seam, border = (31, 67, 42), (31, 67, 50)
        for at in (seam, border):
            put(capture, at, "stone")
        self.save(capture)
        grade = self.site / "roads" / "grade.ae"
        grade.write_text(
            "earthwork grade { areas = [{ box = { min = [5,48,23] max = [38,84,41] } }] "
            "cut_slope = 1 fill_slope = 2 replant = none fits = [street] }\n")
        names = ["path", "street", "grade"]
        self.stale(names)
        blocked = self.blocked_clearance("street", seam)
        self.assertFalse(any(tuple(c["at"]) == seam for c in planned_cells(blocked)))
        grade.write_text(grade.read_text().replace("[38,84,41]", "[38,84,46]"))
        self.stale(["grade"])
        self.build(self.plan())
        self.assertEqual(read(self.capture(), seam)["block"], "minecraft:air")
        self.assertEqual(read(self.capture(), border)["block"], "minecraft:stone")
        self.stale(names)
        self.settled(names)

    def test_ordinary_walk_warning_and_end(self):
        for order in permutations(("low", "high")):
            with self.subTest(order=order):
                self.setUp()
                (self.site / "roads" / "type.ae").write_text(
                    "road_type fixed { strips = [{ name = walk use = walk up = 0 paint = surface }] }\n"
                    "road_type raised { strips = [{ name = walk use = walk up = 1 paint = sidewalk }] }\n")
                line = [[12, 65, 42], [30, 65, 42]]
                self.road(line, 1, "fixed", name="low")
                self.road([[31, 65, 42], [49, 65, 42]], 1, "raised", name="high")
                self.assertNotIn("Warning.", self.solve(order[0]))
                message = self.solve(order[1])
                for fragment in ("Warning.", "(30, 65, 42)", "y = 66", "y = 67", "up = 1",
                                 "walk_ends = [[30, 65, 42], [31, 65, 42]]"):
                    self.assertIn(fragment, message)
                self.plan()
                type_file = self.site / "roads" / "type.ae"
                original = type_file.read_text()
                type_file.write_text(original.replace("up = 0", "up = 1"))
                for name in order:
                    self.assertNotIn("Warning.", self.solve(name))
                self.plan()
                type_file.write_text(original)
                self.road(line, 1, "fixed", name="low", extra="walk_ends = [[30, 65, 42], [31, 65, 42]]")
                for name in order + order:
                    self.assertNotIn("Warning.", self.solve(name))
                self.plan()

    def test_lane_opens_a_raised_median(self):
        roads = {
            "west": ([[16, 65, 40], [64, 65, 40]], 21, "std_avenue"),
            "east": ([[40, 65, 16], [40, 65, 64]], 7, "std_lane"),
        }
        _, cells = self.meeting(roads, list(roads), False)
        for z in (39, 40, 41):
            self.assertEqual(cells[40, 65, z], "minecraft:gray_concrete")
            self.assertNotIn((40, 66, z), cells)
            self.assertEqual(cells[30, 66, z], "minecraft:green_concrete")

    def test_three_roads_in_every_order(self):
        roads = {
            "west": ([[16, 65, 40], [64, 65, 40]], 7, "std_lane"),
            "east": ([[40, 65, 16], [40, 65, 64]], 7, "std_lane"),
            "north": ([[16, 65, 16], [64, 65, 64]], 7, "std_lane"),
        }
        expected = None
        for order in permutations(roads):
            with self.subTest(order=order):
                actual = self.meeting(roads, order, False)
                if expected is None:
                    expected = actual
                else:
                    self.assertEqual(actual, expected)

    def test_a_road_can_lose_every_column_and_solve_again(self):
        line = [[12, 65, 20], [30, 65, 20]]
        self.road(line, name="west")
        self.road(line, name="east")
        notice = ("Empty fixture slots on west include left (no strip remains), right (no strip remains). "
                  "Give fixtures another slot or their own path.")
        self.assertIn(notice, self.solve("west"))
        self.solve("east")
        self.assertIn(notice, self.solve("west"))
        self.assertTrue(all(row[3] == "east" for _, row in columns(self.payloads("west")[0])))
        self.assertEqual({local(c["owner"]["element"]) for c in planned_cells(self.plan(["west"]))}, {"east"})

    def test_height_conflict_below_zero(self):
        self.road([[16, -58, 37], [64, -58, 37]], name="street")
        self.road([[32, -55, 16], [32, -55, 64]], name="lane")
        self.assertEqual(
            "Roads street and lane are 3 blocks apart at (29, -58, 34). "
            "Raise street or lower lane by 2 blocks to join. "
            "To pass over, raise lane or lower street by 2 blocks.",
            self.solve("street", stop=True))

    def test_pass_over_measures_the_finished_lower_rail(self):
        for width, kind, clear, rail_y in ((7, "std_lane", 4, 73), (13, "std_street", 0, 74)):
            for order in permutations(("low", "high")):
                for safe in (False, True):
                    with self.subTest(width=width, order=order, safe=safe):
                        self.setUp()
                        (self.site / "roads" / "settings.ae").write_text(
                            f"settings urban_infrastructure {{ clear_over_road = {clear} }}\n")
                        height = rail_y + clear + int(safe)
                        self.road([[12, 72, 40], [64, 72, 40]], width, kind, name="low")
                        self.road([[40, height, 12], [40, height, 64]], name="high")
                        if not safe:
                            if order[0] == "high":
                                self.solve("high")
                            stop = self.solve("low", stop=True)
                            self.assertIn("Raise high by 1 block to clear the railing of low", stop)
                            self.assertIn(f", {rail_y}, ", stop)
                            self.assertNotIn("Position[", stop)
                            continue
                        for name in order + order:
                            self.solve(name)
                        low, _ = handover(self.payloads("low")[0])
                        high, _ = handover(self.payloads("high")[0])
                        z = 40 - width // 2
                        self.assertEqual(low[40, rail_y, z][2][0], "minecraft:stone_brick_wall")
                        self.assertEqual(high[40, height, z][2][0], "minecraft:gray_concrete")
                        self.assertFalse(low.keys() & high.keys())

    def test_pass_over_a_previously_accepted_lower_rail(self):
        self.road([[12, 72, 40], [64, 72, 40]], name="low")
        self.solve("low")
        self.road([[40, 77, 12], [40, 77, 64]], name="high")
        self.assertIn("Raise high by 1 block to clear the railing of low", self.solve("high", stop=True))
        self.road([[40, 78, 12], [40, 78, 64]], name="high")
        self.solve("high")
        self.solve("low")
        (self.site / "roads" / "settings.ae").write_text("settings urban_infrastructure { clear_over_road = 5 }\n")
        for name in ("high", "low"):
            self.assertIn("Raise high by 1 block to clear the railing of low", self.solve(name, stop=True))

    def test_pass_over_an_unrailed_tunnel(self):
        (self.site / "roads" / "settings.ae").write_text("settings roadways { max_cut = 1 }\n")
        self.road([[12, 60, 40], [64, 60, 40]], name="low")
        self.road([[40, 65, 12], [40, 65, 64]], name="high")
        for name in ("low", "high", "low", "high"):
            self.solve(name)
        self.assertFalse(self.rails_on(("low",)))

    def test_pass_over_an_open_rim_needs_only_the_deck_clearance(self):
        for order in permutations(("low", "high")):
            with self.subTest(order=order):
                self.setUp()
                for name, z in (("low", 40), ("north", 33), ("south", 47)):
                    self.road([[12, 72, z], [64, 72, z]], name=name)
                self.road([[12, 77, 40], [64, 77, 40]], name="high")
                for name in order + order:
                    self.solve(name)
                self.assertFalse(self.rails_on(("low",)))

    def test_height_conflict_and_high_pass(self):
        self.road([[16, 65, 40], [64, 65, 40]], name="west")
        self.road([[40, 68, 16], [40, 68, 64]], name="east")
        for name, y in (("east", 68), ("west", 65)):
            self.assertEqual(
                f"Roads west and east are 3 blocks apart at (37, {y}, 37). "
                "Raise west or lower east by 2 blocks to join. "
                "To pass over, raise east or lower west by 2 blocks.",
                self.solve(name, stop=True))

        self.road([[40, 70, 16], [40, 70, 64]], name="east")
        self.solve("east")
        self.solve("west")
        event = run(self.ae, self.site, "plan", *self.inputs)[-1]
        self.assertEqual(event["event"], "finished")
        self.assertEqual([(local(f["name"]), f["code"], f["cause"]) for f in event["findings"]],
                         [("east", "AE4091", "built_in_air")], event)
        cells = {tuple(c["at"]): local(c["owner"]["element"]) for c in planned_cells(self.site / event["path"])}
        self.assertEqual(cells[40, 65, 40], "west")
        self.assertEqual(cells[40, 70, 40], "east")

    def crossing(self, height=65, up=0):
        (self.site / "roads" / "types.ae").write_text(f"""
road_type low {{ rank = 1 strips = [{{ name = run use = drive up = {up} paint = asphalt }}] }}
road_type high {{ rank = 0 strips = [{{ name = run use = drive paint = asphalt }}] }}
""")
        self.road([[12, 65, 40], [68, 65, 40]], 1, "low", name="west")
        self.road([[40, height, 12], [40, height, 68]], 1, "high", name="north")

    def approach(self, upper="asphalt"):
        """A one-block rise with actual surface heights determined by the two kits."""
        self.crossing(66)
        path = self.site / "roads" / "types.ae"
        low, high = path.read_text().split("road_type high")
        path.write_text(low.replace("paint = asphalt", "paint = step") + "road_type high"
                        + high.replace("paint = asphalt", "paint = " + upper))
        capture = self.capture()
        for z in range(12, 69):
            if z != 40:
                put(capture, (40, 65, z), "dirt")
        self.save(capture)

    def test_unreadable_peer_markings_and_raises_only_stop_that_peer(self):
        for detail, reason in (
                ("strips = [{ name = run use = drive paint = asphalt }] "
                 "lines = [{ on_strip = run at = 1/2 paint = line on = 0 }]", "painted length"),
                ("strips = [{ name = run use = drive paint = asphalt width = 1 }, "
                 "{ name = upper use = drive up = 2 paint = asphalt }]", "lane step")):
            with self.subTest(reason=reason):
                self.setUp()
                (self.site / "roads" / "broken.ae").write_text(f"road_type invalid {{ {detail} }}\n")
                self.road([[12, 65, 20], [40, 65, 20]], name="west")
                self.road([[12, 65, 44], [40, 65, 44]], 3, "invalid", name="east")
                self.solve("west")
                self.assertIn(reason, self.solve("east", stop=True))

    def test_oversized_distant_deck_stops_only_its_own_road(self):
        for line, width, up in (
                ([[6, -15, 56], [88, -15, 56]], 79, 131),
                ([[3, -30, 56], [91, -29, 56]], 65, 144)):
            with self.subTest(up=up):
                self.setUp()
                (self.site / "roads" / "limit.ae").write_text(
                    "road_type tall { strips = [{ name = run use = drive paint = asphalt "
                    f"up = {up} }}] }}\n")
                self.road([[12, 65, 8], [40, 65, 8]], name="west")
                self.road(line, width, "tall", name="east")
                self.solve("west")
                self.assertIn("exceeds 16 MiB. Split the road", self.solve("east", stop=True))

    def test_unusable_distant_decks_stop_only_their_own_road(self):
        for y, extra, limit, message in (
                (-64, "", "", "pin below"),
                (65, "", "taper = 0", "taper must be at least"),
                (65, "min_radius = 0", "min_radius = -1", "min_radius must be between"),
                (65, "max_grade = 1/8", "max_grade = -1", "max_grade must be at least")):
            with self.subTest(message=message):
                self.setUp()
                kind = "invalid" if limit else "std_lane"
                if limit:
                    (self.site / "roads" / "broken.ae").write_text(
                        f"road_type invalid {{ {limit} strips = "
                        "[{ name = run use = drive paint = asphalt }] }\n")
                self.road([[12, 65, 20], [40, 65, 20]], name="west")
                self.road([[12, y, 44], [40, y, 44]], name="east", kind=kind, extra=extra)
                self.solve("west")
                self.assertTrue(all(row[3] == "west" for _, row in columns(self.payloads("west")[0])))
                self.assertIn(message, self.solve("east", stop=True))

    def test_a_climbing_return_stops_only_its_own_road(self):
        (self.site / "roads" / "turn.ae").write_text(
            "road_type turn { max_grade = 1/6 strips = [{ name = run use = drive paint = asphalt }] }\n")
        self.road([[12, 65, 8], [40, 65, 8]], name="west")
        self.road([[50, 65, 50], [54, 65, 50], [54, 66, 56], [50, 66, 56]], 7, "turn", name="east")

        self.assertIn("at [50, 53], at heights 65 and 66", self.solve("east", stop=True))
        self.solve("west")
        self.assertTrue(all(row[3] == "west" for _, row in columns(self.payloads("west")[0])))

    def follow_route(self, name, points):
        (self.site / "roads" / (name + ".ae")).write_text(
            f"route {name} {{ through = {points} type = std_lane width = 7 choice = follow_ground }}\n")

    def seed_route(self, name, points):
        """Accept the first road before replacing it with a handwritten follower in its own file."""
        self.follow_route(name, points)
        event = run(self.ae, self.site, "solve", name, "--component", "roadways",
                    "--solver", "route", *self.inputs)[-1]
        accept(self.site, event["result"], name, "solved", store=("roadways", ()), guard=(self.ae, self.inputs))
        self.assertIn(f"road {name}_road", (self.site / "roads" / (name + ".ae")).read_text())

    def following_bridge(self):
        self.save(terrain.capture("river"))
        (self.site / "roads" / "settings.ae").write_text("settings urban_infrastructure { clear_over_water = 0 }\n")
        line = [[12, 65, 40], [89, 65, 40]]
        self.seed_route("valley", line)
        self.follow_route("valley", line)
        self.road(line, extra="follows = valley bridge_type = std_bents")
        return self.accept_bridge(self.bridge_offer())

    def test_following_bridge_moves_with_the_route(self):
        design = self.following_bridge()
        self.assertIn("from = 23", design)
        self.assertIn("to = 56", design)
        self.assertNotIn("from_at", design)
        self.assertNotIn("to_at", design)
        self.stale(["lane_bridge_23"])
        self.plan()
        self.follow_route("valley", [[12, 65, 60], [89, 65, 60]])
        first = self.stale(["valley", "lane", "lane_bridge_23"])
        self.assertNotIn("Proposes bridge", first["lane"])
        self.assertNotIn("Needs a bridge", first["lane"])
        self.stale([])
        self.plan()
        self.follow_route("valley", [[12, 65, 60], [75, 65, 60]])
        shorter = self.stale(["valley", "lane", "lane_bridge_23"])
        self.assertIn("Covered by an existing bridge", shorter["lane"])
        self.assertNotIn("Write from =", shorter["lane"])
        self.assertNotIn("Proposes bridge", shorter["lane"])
        self.stale([])
        self.plan()

    def test_following_bridge_recommends_both_stations_when_the_start_moves(self):
        design = self.following_bridge()
        road, name, body = design.partition("bridge lane_bridge_23")
        bridge = name + body
        (self.site / "roads" / "lane.ae").write_text(road)
        path = self.site / "roads" / "arch.ae"
        path.write_text(bridge)
        for start, first, last in ((8, 27, 60), (20, 15, 48)):
            with self.subTest(start=start):
                summary = self.preview_following_move([[start, 65, 40], [89, 65, 40]])
                self.assertIn(f"Write from = {first} to = {last} on bridge lane_bridge_23", summary)
                self.assertIn("Needs a bridge", summary)
                self.assertNotIn("Proposes bridge", summary)
                self.assertEqual(path.read_text(), bridge)

    def preview_following_move(self, line):
        # An invalid old bridge can stop a stale review. Solve the plan and preview the road directly.
        self.follow_route("valley", line)
        event = run(self.ae, self.site, "solve", "valley", "--component", "roadways",
                    "--solver", "route", *self.inputs)[-1]
        accept(self.site, event["result"], "valley", "solved", store=("roadways", ()), guard=(self.ae, self.inputs))
        return self.bridge_offer()["report"]["summary"]

    def test_following_bridge_replaces_places_too_far_from_the_new_line(self):
        design = self.following_bridge()
        old = design.replace("from = 23", "from_at = [35, 65, 40]").replace("to = 56", "to_at = [68, 65, 40]")
        (self.site / "roads" / "lane.ae").write_text(old)
        summary = self.preview_following_move([[12, 65, 60], [89, 65, 60]])
        self.assertIn("20 blocks", summary)
        self.assertIn("Remove from_at and to_at. Write from = 23 to = 56 on bridge lane_bridge_23", summary)
        self.assertNotIn("Proposes bridge", summary)
        self.assertEqual((self.site / "roads" / "lane.ae").read_text(), old)

    def test_following_bridge_replaces_only_its_written_place_end(self):
        design = self.following_bridge()
        path = self.site / "roads" / "lane.ae"
        for member, place in (("from = 23", "from_at = [35, 65, 40]"),
                              ("to = 56", "to_at = [68, 65, 40]")):
            with self.subTest(place=place):
                old = design.replace(member, place)
                path.write_text(old)
                summary = self.preview_following_move([[12, 65, 60], [89, 65, 60]])
                self.assertIn("20 blocks", summary)
                self.assertIn(f"Remove {place.split()[0]}. Write from = 23 to = 56 on bridge lane_bridge_23",
                              summary)
                self.assertNotIn("Proposes bridge", summary)
                self.assertEqual(path.read_text(), old)

    def test_shortening_a_following_road_past_its_bridge_end(self):
        design = self.following_bridge()
        (self.site / "roads" / "lane.ae").write_text(design.replace("bridge_type = std_bents", ""))
        summary = self.preview_following_move([[20, 65, 40], [69, 65, 40]])
        self.assertIn("Write from = 15 to = 48 on bridge lane_bridge_23", summary)
        self.assertNotIn("Proposes bridge", summary)

    def test_following_bridge_on_a_long_viaduct_keeps_both_station_ends(self):
        capture = terrain.capture("river")
        capture["chunks"] = [terrain.chunk(*chunk["chunk"], lambda *_: (64, None))
                             for chunk in capture["chunks"]]
        self.save(capture)
        site = self.site / "roads/assembly.ae"
        site.write_text(site.read_text().replace("95, 120, 95", "223, 120, 95"))
        line = [[12, 80, 40], [157, 80, 40]]
        self.seed_route("valley", line)
        self.follow_route("valley", line)
        self.road(line, extra="follows = valley bridge_type = std_piers")
        design = self.accept_bridge(self.bridge_offer())
        self.assertIn("from = 0", design)
        self.assertIn("to = 145", design)
        self.assertNotIn("from_at", design)
        self.assertNotIn("to_at", design)
        summary = self.preview_following_move([[12, 80, 60], [157, 80, 60]])
        self.assertIn("Covered by an existing bridge", summary)
        self.assertNotIn("Proposes bridge", summary)

    def test_follower_moves_in_a_guarded_review_and_detaches(self):
        self.seed_route("valley", [[12, 65, 12], [42, 65, 12]])
        self.follow_route("valley", [[12, 65, 20], [42, 65, 20]])
        self.road([[12, 65, 12], [42, 65, 12]], extra="follows = valley")
        first = self.stale(["valley", "lane"])
        self.assertIn("Plan valley supplied main", first["lane"])
        self.assertIn("up to 8 blocks", first["lane"])
        self.assertIn("radius = []", (self.site / "roads" / "lane.ae").read_text())
        self.stale([])
        self.build(self.plan())
        self.assertNotEqual(read(self.capture(), (20, 65, 20))["block"], "minecraft:air")

        self.follow_route("valley", [[12, 65, 40], [42, 65, 40]])
        self.road([[42, 65, 40], [78, 65, 40]], name="east")
        first = self.stale(["east", "valley", "lane"], pending=("east",))
        self.assertIn("up to 20 blocks", first["lane"])
        self.stale(["east"])
        self.stale([])
        path = self.plan()
        cells = planned_cells(path)
        self.assertEqual(sum(c["at"] == [42, 65, 40] for c in cells), 1)
        self.build(path)
        self.assertEqual(read(self.capture(), (20, 65, 20))["block"], "minecraft:air")
        self.assertNotEqual(read(self.capture(), (42, 65, 40))["block"], "minecraft:air")

        self.road([[12, 65, 42], [42, 65, 40]], extra="move = former_turn")
        self.solve()
        self.follow_route("valley", [[12, 65, 52], [42, 65, 52]])
        self.stale(["east", "valley"])
        self.assertIn("[12, 65, 42]", (self.site / "roads" / "lane.ae").read_text())

    def test_a_plan_change_refuses_the_whole_guarded_offer(self):
        self.seed_route("valley", [[12, 65, 12], [42, 65, 12]])
        self.follow_route("valley", [[12, 65, 20], [42, 65, 20]])
        self.road([[12, 65, 12], [42, 65, 12]], extra="follows = valley")
        design = self.site / "roads" / "lane.ae"
        before = design.read_bytes()
        events = run(self.ae, self.site, "solve", "--stale", *self.inputs)
        review = events[-1]["review"]
        self.assertEqual(len(review), 2)
        self.assertEqual([offer["edit"]["documentChanges"][-1]["kind"] for offer in review],
                         ["solveGuard", "solveGuard"])
        with self.assertRaises(ReviewRefused):
            checked_review(self.ae, self.site, self.inputs, review[-1:])
        stripped = json.loads(json.dumps(review[0]))
        stripped["edit"]["documentChanges"].pop()
        with self.assertRaisesRegex(ValueError, "Missing solve guard"):
            accept(self.site, stripped, "valley", "solved", store=("roadways", ()))
        with self.assertRaisesRegex(ValueError, "Missing solve guard"):
            checked_review(self.ae, self.site, self.inputs, [stripped])
        stripped["files"] = [path for path in stripped["files"] if not path.endswith("evidence.json")]
        with self.assertRaisesRegex(ValueError, "Missing solve guard"):
            accept(self.site, stripped, "valley", "solved", store=("roadways", ()))
        self.follow_route("valley", [[12, 65, 32], [42, 65, 32]])
        with self.assertRaises(ReviewRefused):
            checked_review(self.ae, self.site, self.inputs, review)
        self.assertEqual(design.read_bytes(), before)
        self.assertFalse((self.site / "roads" / "data/solved/lane.detail").exists())

    def test_guarded_review_rolls_back_the_first_job_when_the_second_write_fails(self):
        self.seed_route("valley", [[12, 65, 12], [42, 65, 12]])
        self.follow_route("valley", [[12, 65, 20], [42, 65, 20]])
        self.road([[12, 65, 12], [42, 65, 12]], extra="follows = valley")
        self.check_failed_review()

        self.stale(["valley", "lane"])
        self.follow_route("valley", [[12, 65, 32], [42, 65, 32]])
        self.check_failed_review()

    def check_failed_review(self):
        """The first job has landed when a persistent failure blocks the second."""
        review = solve_stale(self.ae, self.site, self.inputs)
        self.assertEqual(list(review), ["valley", "lane"])
        before = (self.site / "roads" / "lane.ae").read_bytes()
        solution = self.site / "roads" / "data/solved/valley.solved"
        initial = {item: item.read_bytes() for item in (self.site / "roads" / "data").rglob("*") if item.is_file()}
        formation = self.site / "roads" / "data/solved/lane.formation"
        replace = Path.replace
        attempts = []

        def fail(source, target):
            if target == formation:
                attempts.append(target)
                self.assertNotEqual(solution.read_bytes(), initial.get(solution))
                raise OSError("Injected failure in second job")
            return replace(source, target)

        with patch.object(Path, "replace", fail):
            with self.assertRaisesRegex(OSError, "Injected failure"):
                accept_review(self.site, review)
        self.assertEqual(attempts, [formation])
        self.assertEqual({item: item.read_bytes() for item in (self.site / "roads" / "data").rglob("*")
                          if item.is_file()}, initial)
        self.assertEqual((self.site / "roads" / "lane.ae").read_bytes(), before)

    def test_crossing_followers_have_one_writer_after_two_passes(self):
        self.seed_route("valley", [[12, 65, 8], [78, 65, 8]])
        self.seed_route("ridge", [[84, 65, 12], [84, 65, 78]])
        self.follow_route("valley", [[12, 65, 40], [78, 65, 40]])
        self.follow_route("ridge", [[40, 65, 12], [40, 65, 78]])
        self.road([[12, 65, 8], [78, 65, 8]], name="east", extra="follows = valley")
        self.road([[84, 65, 12], [84, 65, 78]], name="north", extra="follows = ridge")
        first = self.stale(["ridge", "north", "valley", "east"], pending=("north",))
        self.assertIn("Plan valley supplied main", first["east"])
        self.assertIn("Plan ridge supplied main", first["north"])
        second = self.stale(["north"])
        self.assertNotIn("Moved the road", second["north"])
        self.stale([])
        cells = planned_cells(self.plan())
        self.assertEqual(sum(c["at"] == [40, 65, 40] for c in cells), 1)

    def interchange_design(self, turns=("right",), requests="", z=192, ramp="std_ramp"):
        """Two straight mains on level ground, with room for the full tangent leads."""
        moves = {
            "right": "from = first depart = forward to = second arrive = forward",
            "left": "from = second depart = backward to = first arrive = forward",
            "back": "from = first depart = backward to = second arrive = backward",
            "return": "from = second depart = forward to = first arrive = backward",
        }
        rows = ", ".join(f"{{ name = {turn} {moves[turn]} form = direct level = 0 }}" for turn in turns)
        design = self.site / "roads" / "valley.ae"
        additions = ""
        if design.exists():
            _, marker, tail = design.read_text().partition("\nroad ")
            additions = marker + tail
        design.write_text(
            f"interchange_type diamond {{ moves = [{rows}] }}\n"
            f"interchange valley {{ roads = [west, north] at = [192, 65, {z}] "
            f"type = diamond ramp = {ramp} {requests} }}\n" + additions)

    def mains(self, surface=lambda *_: (64, None)):
        capture = terrain.capture("freeway")
        capture["box"].update(count_x=26, count_z=28)
        capture["chunks"] = [terrain.chunk(x, z, surface)
                             for z in range(-1, 27) for x in range(-1, 25)]
        self.save(capture)
        site = self.site / "roads/assembly.ae"
        site.write_text(site.read_text().replace("95, 120, 95", "383, 120, 415"))
        self.road([[8, 65, 192], [375, 65, 192]], 13, "std_freeway", name="west")
        self.road([[192, 65, 8], [192, 65, 407]], name="north")
        self.solve("west")
        self.solve("north")

    def interchange_offer(self, refused=False):
        event = run(self.ae, self.site, "solve", "valley", "--component", "roadways",
                    "--solver", "interchange", *self.inputs, expect=int(refused))[-1]
        result = event["result"]
        if refused:
            if result is not None:
                self.assertIsNone(result["edit"], event)
            return event
        self.assertEqual(result["outcome"], "done", event)
        return result

    def interchange(self):
        result = self.interchange_offer()
        accept_offer(self.site, "valley", result, guard=(self.ae, self.inputs))
        return result["report"]["summary"]

    @separate_processes
    def test_moving_a_ramp_inside_a_freeway_bend(self):
        # Carry the entire descent to the lower street. Even a one-block rise needs a span.
        (self.site / "roads" / "settings.ae").write_text("settings roadways { max_fill = 0 }\n")
        self.mains(lambda *_: (65, None))
        self.road([[8, 74, 192], [272, 74, 192], [272, 74, 399]], 13, "std_freeway",
                  radius=[86], name="west")
        self.solve("west")
        self.interchange_design()
        self.interchange()
        west = self.site / "roads" / "west.ae"
        valley = self.site / "roads" / "valley.ae"
        west.write_text(west.read_text().replace("type = std_", "bridge_type = std_piers type = std_"))
        valley.write_text(valley.read_text().replace("type = std_ramp", "bridge_type = std_piers type = std_ramp"))
        self.accept_bridge(self.bridge_offer("west"), "west")
        self.solve("north")
        pending = ("north", "valley", "valley_right", "west", "west_bridge_0")
        first = self.stale(["valley", "valley_right", "west_bridge_0"], pending)
        self.assertIn("Proposes road member bridges = [west_bridge_0]", first["valley_right"])
        pending = ("north", "valley", "valley_right", "valley_right_bridge_0", "west", "west_bridge_0")
        second = self.stale(["north", "west", "valley", "west_bridge_0", "valley_right"], pending)
        self.assertIn("Proposes bridge valley_right_bridge_0 at stations 0 to", second["valley_right"])
        self.stale(["north", "west", "valley", "west_bridge_0", "valley_right", "valley_right_bridge_0"])
        self.stale([])
        self.assertIn("crosses = [north]", west.read_text())
        self.assertNotIn("crosses", valley.read_text())
        self.assertIn("beside = [west_bridge_0]", valley.read_text())
        repeat = ["north", "west", "valley", "west_bridge_0", "valley_right", "valley_right_bridge_0"]
        rails = self.check_built_viaduct(["west", "valley_right"], below=["north"], plans=["valley"])
        for station in range(9):
            self.assertEqual({z for x, y, z in rails if x == 28 + station and y == 75},
                             {186, 198 + station // 4})
        self.assertEqual({z for x, y, z in rails if x == 80 and y == 75}, {186, 198, 204, 211})

        west.write_text(west.read_text().replace("74, 192]", "74, 172]"))
        valley.write_text(valley.read_text().replace("at = [192, 65, 192]", "at = [192, 65, 172]"))
        first = self.stale(repeat, pending)
        self.assertIn("Moved the road", first["valley_right"])
        self.assertIn("[28, 74, 177]", valley.read_text())
        self.assertIn("from_at = [8, 74, 172]", west.read_text())
        self.assertEqual(run(self.ae, self.site, "plan", *self.inputs, expect=1)[-1]["reason"],
                         "needs_solve")
        second = self.stale(repeat)
        self.assertNotIn("Moved the road", second["valley_right"])
        self.stale([])
        moved = self.check_built_viaduct(["west", "valley_right"], below=["north"], plans=["valley"])
        self.assertIn("crosses = [north]", west.read_text())
        self.assertNotIn("crosses", valley.read_text())
        self.assertIn("beside = [west_bridge_0]", valley.read_text())
        for station in range(9):
            self.assertEqual({z for x, y, z in moved if x == 28 + station and y == 75},
                             {166, 178 + station // 4})
        self.assertEqual({z for x, y, z in moved if x == 80 and y == 75}, {166, 178, 184, 191})

    @separate_processes
    def test_interchange_offers_one_road_per_turn(self):
        self.mains()
        self.interchange_design()
        summary = self.interchange()
        self.assertIn("right proposes valley_right", summary)
        self.assertIn("Tightest curve 16 blocks", summary)
        self.assertIn("steepest climb 0/1", summary)
        design = (self.site / "roads" / "valley.ae").read_text()
        self.assertIn("follows = valley", design)
        self.assertIn("move = right", design)
        self.assertIn("type = std_ramp", design)
        self.assertIn("radius = [", design)
        self.assertIn("width = 7", design)
        self.assertTrue(solved_payload(self.site, "valley", "solved").startswith(b"AERP\x01"))
        self.assertIn("valley_right present", self.interchange())
        self.assertEqual((self.site / "roads" / "valley.ae").read_text(), design)
        self.stale(["north", "west", "valley", "valley_right"])
        self.stale([])
        cells = planned_cells(self.plan())
        owners = {local(cell["owner"]["element"]) for cell in cells}
        self.assertEqual(owners, {"west", "north", "valley_right"})

    @separate_processes
    def test_interchange_guards_names_and_followers(self):
        self.mains()
        request = "requests = [{ move = right road = orchard }]"
        self.interchange_design(requests=request)
        design = self.site / "roads" / "valley.ae"
        before = design.read_bytes()
        offer = self.interchange_offer()
        self.road([[40, 65, 32], [60, 65, 32]], name="orchard")
        with self.assertRaises(ReviewRefused):
            checked_review(self.ae, self.site, self.inputs, [offer])
        self.interchange_offer(refused=True)
        (self.site / "roads" / "orchard.ae").unlink()
        self.road([[40, 65, 32], [60, 65, 32]], name="handmade",
                  extra="follows = valley move = right")
        with self.assertRaises(ReviewRefused):
            checked_review(self.ae, self.site, self.inputs, [offer])
        self.interchange_offer(refused=True)
        self.assertEqual(design.read_bytes(), before)
        self.assertFalse((self.site / "roads" / "data/solved/valley.solved").exists())
        (self.site / "roads" / "handmade.ae").unlink()
        self.assertIn("right proposes orchard", self.interchange())
        self.assertIn("requests = []", design.read_text())
        self.assertIn("road orchard", design.read_text())
        self.interchange_design(requests="requests = [{ move = right road = duplicate }]")
        before = design.read_bytes()
        self.interchange_offer(refused=True)
        self.assertEqual(design.read_bytes(), before)
        self.interchange_design()
        self.interchange()
        self.stale(["north", "west", "valley", "orchard"])
        self.stale([])

    def test_interchange_remembers_removed_and_renamed_turns(self):
        self.mains()
        self.interchange_design()
        self.interchange()
        design = self.site / "roads" / "valley.ae"
        design.write_text(design.read_text().split("road valley_right")[0])
        self.interchange_design(("back", "right"))
        summary = self.interchange()
        self.assertIn("back proposes valley_back", summary)
        self.assertIn("valley_right missing", summary)
        self.assertNotIn("right proposes", summary)
        self.interchange_design(("back",))
        self.interchange()
        self.interchange_design(("right", "back"))
        self.assertNotIn(" proposes ", self.interchange())
        self.road([[8, 65, 212], [375, 65, 212]], 13, "std_freeway", name="west")
        self.solve("west")
        self.solve("north")
        self.interchange_design(("right", "back"), z=212)
        self.assertIn("valley_right missing", self.interchange())
        self.assertNotIn("road valley_right", design.read_text())
        self.interchange_design(("right", "back"), "requests = [{ move = right road = orchard }]", z=212)
        self.assertIn("right proposes orchard", self.interchange())
        self.assertIn("orchard present", self.interchange())
        design.write_text(design.read_text().replace("road orchard", "road mill"))
        self.assertIn("orchard renamed to mill", self.interchange())

    def test_interchange_changed_type_keeps_a_restyled_road_and_names_the_missing_turn(self):
        self.mains()
        self.interchange_design(("right", "back"))
        self.interchange()
        design = self.site / "roads" / "valley.ae"
        design.write_text(design.read_text().replace("type = std_ramp", "type = std_lane"))
        self.interchange_design(("right",))
        self.solve("west")
        self.solve("north")
        summary = self.interchange()
        self.assertIn("right last proposed valley_right", summary)
        self.assertNotIn(" proposes ", summary)
        self.assertIn("no longer has turn back", self.solve("valley_back", stop=True))
        self.interchange_design(("back", "right"))
        self.assertNotIn(" proposes ", self.interchange())
        self.assertEqual(design.read_text().count("type = std_lane"), 2)

    @separate_processes
    def test_interchange_ramp_crosses_low_ground_on_a_bridge(self):
        def surface(x, z):
            return (54 if 120 <= x < 144 and 228 <= z < 277 else 64, None)

        self.mains(surface)
        self.interchange_design()
        self.interchange()
        path = self.site / "roads" / "valley.ae"
        path.write_text(path.read_text().replace("type = std_ramp", "type = std_ramp bridge_type = std_piers"))
        bridge = "valley_right_bridge_134"
        first = self.stale(["north", "west", "valley", "valley_right"], pending=(bridge,))
        report = first["valley_right"]
        self.assertIn("Hangs over low ground at stations 135 to 180", report)
        self.assertIn(f"Proposes bridge {bridge} at stations 134 to 181", report)
        design = path.read_text().split("bridge " + bridge)[1]
        for member in ("carries = valley_right", "from = 134", "to = 181", "type = std_piers"):
            self.assertIn(member, design)
        self.stale([bridge])
        self.stale([])
        ramp = dict(columns(self.payloads("valley_right")[0]))
        for main in ("west", "north"):
            deck = dict(columns(self.payloads(main)[0]))
            shared = ramp.keys() & deck.keys()
            self.assertTrue(shared, main)
            for at in shared:
                self.assertEqual(ramp[at][1], deck[at][1])
                self.assertEqual(ramp[at][3], deck[at][3])
        cells = planned_cells(self.plan())
        owners = {local(cell["owner"]["element"]) for cell in cells}
        self.assertEqual(owners, {"north", "west", "valley_right", bridge})
        self.assertTrue(any(local(cell["owner"]["element"]) == bridge and cell["at"][1] < 65
                            and 120 <= cell["at"][0] < 144 for cell in cells))

    @separate_processes
    def test_interchange_moves_the_following_ramp_and_restores_ground(self):
        self.mains()
        self.interchange_design(("right", "back"))
        self.interchange()
        self.stale(["north", "west", "valley", "valley_back", "valley_right"])
        self.stale([])
        plan = self.plan()
        old = next(tuple(cell["at"]) for cell in planned_cells(plan)
                   if local(cell["owner"]["element"]) == "valley_right"
                   and 90 < cell["at"][0] < 155 and 235 < cell["at"][2] < 290)
        original = read(self.capture(), old)
        self.build(plan)
        self.assertNotEqual(read(self.capture(), old), original)

        design = self.site / "roads" / "valley.ae"
        design.write_text(design.read_text().replace("follows = valley", "", 1))
        self.assertIn("valley_back detached", self.interchange())
        detached = design.read_text().split("road valley_back")[1].split("road valley_right")[0]
        self.road([[8, 65, 212], [375, 65, 212]], 13, "std_freeway", name="west")
        self.interchange_design(("right", "back"), z=212)
        pending = ("north", "valley", "valley_back", "valley_right", "west")
        first = solve_stale(self.ae, self.site, self.inputs, pending)
        self.assertIn("valley", first)
        summary = first["valley_right"]["report"]["summary"]
        self.assertIn("Plan valley supplied right", summary)
        self.assertIn("up to 20 blocks", summary)
        self.assertNotIn("Moved the road", first["valley_back"]["report"]["summary"])
        accept_review(self.site, first)
        followup = solve_stale(self.ae, self.site, self.inputs)
        self.assertEqual(list(followup), list(first))
        self.assertNotIn("Moved the road", followup["valley_right"]["report"]["summary"])
        accept_review(self.site, followup)
        self.stale([])
        self.assertIn(detached, design.read_text())
        self.build(self.plan())
        self.assertEqual(read(self.capture(), old), original)
        self.stale(list(first))
        self.stale([])
        self.settled(["north", "valley_back", "valley_right", "west"])

    def test_a_distant_road_that_follows_a_named_plan_stops_only_itself(self):
        (self.site / "roads" / "valley.ae").write_text("""
interchange_type one_exit {
  moves = [
    { name = first_right from = first depart = forward to = second arrive = forward form = direct level = 0 }
  ]
}
interchange valley {
  roads = [avenue, north]
  at = [64, 65, 64]
  type = one_exit
  ramp = std_ramp
}
""")
        self.road([[12, 65, 20], [40, 65, 20]], name="west")
        self.road([[44, 65, 64], [84, 65, 64]], name="avenue")
        self.road([[64, 65, 44], [64, 65, 84]], name="north")
        for move in ("", "move = first_right"):
            with self.subTest(move=move):
                self.road([[12, 65, 44], [34, 65, 44]], kind="std_ramp",
                          name="east", extra="follows = valley " + move)
                self.solve("west")
                self.assertTrue(all(row[3] == "west" for _, row in columns(self.payloads("west")[0])))
                event = run(self.ae, self.site, "solve", "east", "--component", "roadways",
                            "--solver", "road", *self.inputs, expect=1)[-1]
                self.assertIsNone(event["result"], event)
                self.assertEqual([(local(f["name"]), f["cause"]) for f in event["findings"]],
                                 [("avenue", "absent")])

    def test_a_level_return_can_win_a_crossing(self):
        (self.site / "roads" / "loop.ae").write_text(
            "road_type circuit { rank = 10 strips = [{ name = run use = drive paint = asphalt }] }\n")
        self.road([[20, 65, 30], [44, 65, 30], [44, 65, 54], [32, 65, 54], [32, 65, 18]],
                  3, "circuit", name="east")
        self.road([[25, 65, 12], [25, 65, 45]], 3, name="west")
        self.solve("west")
        self.solve("east")
        cells = {tuple(c["at"]): local(c["owner"]["element"]) for c in planned_cells(self.plan())}
        self.assertEqual(cells[25, 65, 30], "east")

    def test_a_known_full_step_can_reach_an_unknown_raised_lane(self):
        for order in permutations(("west", "north")):
            with self.subTest(order=order):
                self.setUp()
                (self.site / "roads" / "types.ae").write_text("""
road_type climb { step = asphalt strips = [{ name = run use = drive paint = asphalt }] }
road_type raised { rank = 1 strips = [{ name = run use = drive paint = asphalt up = 1 }] }
""")
                self.road([[40, 65, 37], [40, 66, 43]], 1, "climb", name="north")
                self.road([[20, 66, 40], [60, 66, 40]], 1, "raised", name="west")
                capture = self.capture()
                for x in range(20, 61):
                    put(capture, (x, 65, 40), "dirt")
                for z in range(41, 44):
                    put(capture, (40, 65, z), "dirt")
                self.save(capture)
                for name in order:
                    self.solve(name)
                cells = {tuple(c["at"]): local(c["owner"]["element"]) for c in planned_cells(self.plan())}
                self.assertEqual(cells[40, 66, 39], "north")
                self.assertEqual(cells[40, 67, 40], "west")

    def test_a_half_block_at_the_mouth_counts_in_either_order(self):
        for first, second in permutations(("west", "north")):
            for upper in ("asphalt", "step"):
                with self.subTest(first=first, upper=upper):
                    self.setUp()
                    self.approach(upper)
                    self.solve(first)
                    if upper == "asphalt":
                        before = self.payloads(first)
                        message = self.solve(second, stop=True)
                        self.assertIn("one block" if second == "north" else "one step", message)
                        self.assertEqual(self.payloads(first), before)
                    else:
                        self.solve(second)
                        cells = {tuple(c["at"]): c["to"]["block"] for c in planned_cells(self.plan())
                                 if "to" in c}
                        for at in ((40, 65, 40), (40, 66, 39), (40, 66, 41)):
                            self.assertEqual(cells[at], "minecraft:polished_andesite_slab")

    def test_replacing_either_surface_rechecks_the_approach(self):
        self.approach("step")
        self.road([[40, 66, 12], [40, 66, 68]], 1, "high", name="north",
                  extra='kit = "kits/local.aekit"')
        kit = self.site / "roads" / "data/kits/local.aekit"
        kit.parent.mkdir(parents=True)
        kit.write_bytes((Path(__file__).resolve().parents[1] / "library/data/kits/plain.aekit").read_bytes())
        self.solve("north")
        self.solve("west")
        self.plan()
        saved = self.payloads("north")
        kit.write_text(kit.read_text().replace("minecraft:polished_andesite_slab[type=bottom]",
                                               "minecraft:polished_andesite"))
        self.assertIn("one block", self.solve("north", stop=True))
        self.assertEqual(saved, self.payloads("north"))

        # The low road now also has a full-height surface. Its old slab must not
        # veto the first solve after a type edit.
        path = self.site / "roads" / "types.ae"
        path.write_text(path.read_text().replace("paint = step", "paint = asphalt", 1))
        self.solve("north")
        self.solve("west")
        self.plan()

    def test_a_lane_that_ends_at_the_first_sidewalk_needs_extending(self):
        for name in ("north", "west"):
            with self.subTest(name=name):
                self.setUp()
                self.road([[16, 65, 40], [64, 65, 40]], 13, "std_street", name="west")
                self.road([[40, 65, 12], [40, 65, 34]], 7, "std_lane", name="north")
                message = self.solve(name, stop=True)
                self.assertIn("north", message)
                self.assertIn("west", message)
                self.assertIn("extend", message.lower())


    def test_pass_advice_includes_the_winning_raised_layer(self):
        (self.site / "roads" / "limits.ae").write_text("settings roadways { max_fill = 8 }\n")
        self.crossing(68, 1)
        for name in ("north", "west"):
            message = self.solve(name, stop=True)
            self.assertIn("Raise west or lower north by 2 blocks to join", message)
            self.assertIn("raise north or lower west by 3 blocks", message)
        self.crossing(71, 1)
        self.solve("north")
        self.solve("west")

    def disjoint_bands(self, tree, order):
        self.setUp()
        (self.site / "roads" / "types.ae").write_text("""
road_type low { rank = 0 strips = [{ name = run use = drive paint = asphalt }] }
road_type high { rank = 1 strips = [{ name = run use = drive paint = asphalt }] }
""")
        self.road([[32, 65, 40], [48, 65, 40]], 1, "low", name="west")
        self.road([[32, 65, 43], [48, 65, 43]], 1, "low", name="east")
        if "third" in order:
            self.road([[32, 65, 43], [48, 65, 43]], 1, "high", name="third")
        original = self.capture()
        if tree:
            for y in range(65, 69):
                put(original, (40, y, 40), "oak_log", axis="y")
            for z in range(41, 44):
                put(original, (40, 68, z), "oak_log", axis="z")
            for z in range(40, 45):
                put(original, (40, 69, z), "oak_leaves", distance="1", persistent="false", waterlogged="false")
        else:
            for y, half in ((65, "lower"), (66, "upper")):
                put(original, (40, y, 43), "tall_grass", half=half)
        self.save(original)
        for name in order:
            self.solve(name)
        path = self.plan(["east"] if "third" in order else [])
        cells = {}
        for name in order:
            writes, _ = handover(self.payloads(name)[0])
            for at in writes:
                self.assertNotIn(at, cells)
                cells[at] = name
        self.assertCountEqual(cells, [tuple(c["at"]) for c in planned_cells(path)])
        owner = "third" if "third" in order else "east"
        if tree:
            self.assertEqual(cells[40, 68, 43], owner)
            self.assertEqual(cells[40, 69, 43], owner)
            self.assertEqual(cells[40, 69, 42], owner)
            self.assertEqual(cells[40, 68, 40], "west")
        else:
            self.assertEqual(cells[40, 66, 43], owner)
        self.build(path)
        for name in order:
            self.solve(name)
        self.settled(order)
        for name in order:
            self.road([], 1, "high" if name == "third" else "low", name=name, extra="remove = yes")
        for name in order:
            self.solve(name)
        self.build(self.plan(["east"] if "third" in order else []))
        after = self.capture()
        for at in cells:
            expected = read(original, at) if not tree or at[1] == 65 else {"block": "minecraft:air", "properties": {}}
            self.assertEqual(read(after, at), expected, at)

    def test_disjoint_tree(self):
        for names in (("west", "east"), ("west", "east", "third")):
            for order in (names, names[::-1]):
                with self.subTest(order=order):
                    self.disjoint_bands(True, order)

    def test_disjoint_tree_beside_a_raised_drive(self):
        self.crown_beside_raised_drive("edge", "edge", 70)

    def test_disjoint_tree_beside_a_stepped_drive(self):
        self.crown_beside_raised_drive("drive", "asphalt", 71)

    def crown_beside_raised_drive(self, use, paint, height):
        for order in permutations(("west", "east")):
            with self.subTest(order=order):
                self.setUp()
                (self.site / "roads" / "types.ae").write_text(f"""
road_type low {{ strips = [{{ name = run use = drive paint = asphalt }}] }}
road_type raised {{
  strips = [
    {{ name = left use = {use} width = 1 up = 0 paint = {paint} }},
    {{ name = run use = drive up = 1 paint = asphalt }},
    {{ name = right use = {use} width = 1 up = 0 paint = {paint} }}
  ]
}}
""")
                self.road([[32, 65, 40], [48, 65, 40]], 1, "low", name="west")
                self.road([[32, 65, 43], [48, 65, 43]], 3, "raised", name="east")
                original = self.capture()
                for y in range(65, height):
                    put(original, (40, y, 40), "oak_log", axis="y")
                for z in range(40, 43):
                    put(original, (40, height, z), "oak_leaves", distance="1", persistent="false", waterlogged="false")
                self.save(original)
                for name in order:
                    self.solve(name)
                path = self.plan()
                cells = {tuple(c["at"]): c for c in planned_cells(path)}
                self.assertEqual(cells[40, height, 42]["kind"], "clear")
                self.assertEqual((40, 66, 42) in cells, use == "drive")
                self.assertIn((40, 66, 43), cells)
                self.build(path)
                for name in order:
                    self.solve(name)
                self.settled(order)
                self.road([], 1, "low", name="west", extra="remove = yes")
                self.road([], 3, "raised", name="east", extra="remove = yes")
                for name in order:
                    self.solve(name)
                self.build(self.plan())
                after = self.capture()
                for at in cells:
                    expected = read(original, at) if at[1] == 65 else {"block": "minecraft:air", "properties": {}}
                    self.assertEqual(read(after, at), expected, at)

    def test_disjoint_plant(self):
        for order in (("west", "east", "third"), ("third", "east", "west")):
            with self.subTest(order=order):
                self.disjoint_bands(False, order)

    def test_vegetation_at_a_meeting(self):
        for x, z in ((40, 40), (41, 41), (40, 41)):
            for order in permutations(("west", "north")):
                with self.subTest(trunk=(x, z), order=order):
                    self.setUp()
                    self.crossing()
                    capture = self.capture()
                    # Only north reaches the last tree. Its crown crosses west above clearance.
                    height = 70 if (x, z) == (40, 41) else 69
                    tree = {(x, y, z) for y in range(65, height)}
                    crown = {(a, height, b) for a in range(x - 1, x + 2) for b in range(z - 1, z + 2)}
                    if (x, z) == (40, 40):
                        crown.add((40, 70, 40))
                    for at in tree:
                        put(capture, at, "oak_log", axis="y")
                    for at in crown:
                        put(capture, at, "oak_leaves", distance="1", persistent="false", waterlogged="false")
                    for y, half in ((65, "lower"), (66, "upper")):
                        put(capture, (40, y, 52), "tall_grass", half=half)
                    self.save(capture)
                    for name in order:
                        self.solve(name)
                    path = self.plan()
                    cells = planned_cells(path)
                    by_place = {tuple(c["at"]): c for c in cells}
                    self.assertEqual(len(by_place), len(cells))
                    self.assertEqual(local(by_place[40, 65, 40]["owner"]["element"]), "west")
                    self.assertEqual(local(by_place[40, 65, 52]["owner"]["element"]), "north")
                    self.assertEqual(by_place[40, 66, 52]["kind"], "clear")
                    for at in (tree | crown) - {(40, 65, 40), (40, 65, 41)}:
                        self.assertEqual(by_place[at]["kind"], "clear", at)
                    self.build(path)

                    # Move both roads to unused ground so neither takes a former peer cell.
                    self.road([[52, 65, 20], [68, 65, 20]], 1, "low", name="west")
                    self.road([[20, 65, 52], [20, 65, 68]], 1, "high", name="north")
                    for name in order:
                        self.solve(name)
                    self.build(self.plan())
                    after = self.capture()
                    for y in (65, 66):
                        self.assertEqual(read(after, (40, y, 52)), read(capture, (40, y, 52)))
                    if x == 40:
                        self.assertEqual(read(after, (x, 65, z)), read(capture, (x, 65, z)))
                    for at in crown:
                        self.assertEqual(read(after, at)["block"], "minecraft:air")

    def test_only_the_winning_strip_reduces_clearance(self):
        (self.site / "roads" / "types.ae").write_text("""
road_type strip { strips = [{ name = only use = drive paint = asphalt }] }
road_type raised { strips = [{ name = only use = edge paint = curb up = 1 }] }
""")
        for name, y, kind in (("curb", 65, "raised"), ("crossing", 65, "strip"), ("upper", 70, "strip")):
            self.road([[12, y, 40], [48, y, 40]], 1, kind, name=name)
        for name in ("curb", "crossing", "upper"):
            self.solve(name)
        event = run(self.ae, self.site, "plan", *self.inputs)[-1]
        self.assertEqual(event["event"], "finished")
        self.assertCountEqual([(local(f["name"]), f["code"], f["cause"]) for f in event["findings"]],
                              [("curb", "AE5007", "sets_no_cells"),
                               ("upper", "AE4091", "built_in_air")], event)
        cells = {tuple(c["at"]): local(c["owner"]["element"]) for c in planned_cells(self.site / event["path"])}
        for x in range(12, 49):
            self.assertEqual(cells[x, 65, 40], "crossing")
            self.assertNotIn((x, 66, 40), cells)
            self.assertEqual(cells[x, 70, 40], "upper")

    def test_a_one_block_difference_joins(self):
        self.road([[8, 65, 40], [72, 65, 40]], 13, "std_street", name="wide")
        self.road([[40, 66, 8], [40, 66, 72]], 7, "std_lane", name="narrow")
        self.solve("wide")
        self.solve("narrow")
        wide, narrow = (dict(columns(self.payloads(name)[0])) for name in ("wide", "narrow"))
        shared = wide.keys() & narrow.keys()
        self.assertEqual(len(shared), 91)
        self.assertTrue(all(wide[at][3] == narrow[at][3] for at in shared))
        self.plan()

    def test_unreadable_and_removed_roads_do_not_win(self):
        line = [[12, 65, 20], [30, 65, 20]]
        self.road(line, name="west")
        self.road(line, 2, name="east")
        self.road(line, name="north", extra="remove = yes")
        self.solve("west")
        self.assertIn("width", self.solve("east", stop=True))
        self.assertTrue(all(row[3] == "west" for _, row in columns(self.payloads("west")[0])))

    def test_wrong_kind_for_a_road_type_stops_only_the_named_road(self):
        line = [[12, 65, 20], [30, 65, 20]]
        self.road(line, name="west")
        self.road(line, name="east", kind="west")
        self.solve("west")
        self.assertIn("west must be a road_type", self.solve("east", stop=True))
        self.assertTrue(all(row[3] == "west" for _, row in columns(self.payloads("west")[0])))

    def test_road_names_the_builder_and_block_it_cannot_take(self):
        site = self.site / "world.ae"
        site.write_text(site.read_text().replace('"roadways"]', '"roadways", "roadways_fixture"]'))
        (self.site / "roads" / "post.ae").write_text("fixture_marker post { points = [[12, 65, 20], [13, 65, 20]] }\n")
        result = run(self.ae, self.site, "solve", "post", "--component", "roadways_fixture",
                     "--solver", "survey", *self.inputs)[-1]["result"]
        accept(self.site, result, "post", "survey", guard=(self.ae, self.inputs))
        self.build(self.plan())

        self.road([[12, 65, 20], [30, 65, 20]], 1, "std_path")
        self.assertEqual(self.solve(stop=True),
                         "Road lane would take minecraft:stone at (12, 65, 20), built by post. "
                         "Check its ground record or move the road.")

    def test_a_new_lane_takes_a_built_street_column(self):
        self.road([[16, 65, 40], [64, 65, 40]], 13, "std_street", name="west")
        self.solve("west")
        self.build(self.plan())
        self.road([[40, 65, 16], [40, 65, 40]], name="east")
        self.solve("west")
        self.solve("east")
        self.check_handover("west", "east", (40, 65, 34))
        self.build(self.plan())
        capture = self.capture()
        self.assertEqual(read(capture, (40, 65, 34))["block"], "minecraft:gray_concrete")
        self.assertEqual(read(capture, (40, 66, 34))["block"], "minecraft:air")
        self.assertEqual(read(capture, (40, 66, 46)), SIDEWALK_STATE)

    def test_buried_lane(self):
        for order in permutations(("west", "east")):
            with self.subTest(order=order):
                self.setUp()
                self.check_buried_lane(order)

    def check_buried_lane(self, order):
        capture = self.capture()
        for y in (65, 66):
            put(capture, (40, y, 34), "dirt")
        self.save(capture)
        self.road([[16, 65, 40], [64, 65, 40]], 13, "std_street", name="west")
        self.solve("west")
        self.build(self.plan())
        self.road([[40, 65, 16], [40, 65, 40]], name="east")
        before = self.payloads("west")
        for name in order:
            reason = self.solve(name, stop=True)
            self.assertIn("Returning minecraft:dirt at 40, 66, 34 would block the lane of east", reason)
            self.assertEqual(before, self.payloads("west"))

    def test_buried_walk(self):
        self.buried_walk(fixed=True)
        for name in ("east", "west"):
            reason = self.solve(name, stop=True)
            self.assertIn("Returning minecraft:dirt at 40, 66, 40 would block the walk of east", reason)

    def test_meeting_step_takes_over_the_buried_walk(self):
        self.buried_walk(fixed=False)
        for name in ("east", "west"):
            self.solve(name)
        at = (40, 66, 40)
        west, claims = handover(self.payloads("west")[0])
        east, _ = handover(self.payloads("east")[0])
        self.assertNotIn(at, west)
        self.assertEqual(claims[at], (0, ("minecraft:dirt", {})))
        self.assertEqual(east[at][2][0], "minecraft:polished_andesite_slab")
        self.build(self.plan(["west"]))
        for name in ("west", "east"):
            self.solve(name)
        self.settled(["west", "east"])

    def buried_walk(self, fixed):
        types = """
road_type raised_walk { strips = [{ name = path use = walk up = 1 paint = surface }] }
road_type level_walk { rank = 1 strips = [{ name = path use = walk paint = surface }] }
"""
        if fixed:
            types = types.replace("use = walk paint", "use = walk up = 0 paint")
        (self.site / "roads" / "paths.ae").write_text(types)
        capture = self.capture()
        for y in (65, 66):
            put(capture, (40, y, 40), "dirt")
        self.save(capture)
        self.road([[16, 65, 40], [64, 65, 40]], 1, "raised_walk", name="west")
        self.solve("west")
        self.build(self.plan())
        self.road([[40, 65, 16], [40, 65, 64]], 1, "level_walk", name="east")

    def test_unapplied_withdrawals(self):
        line = [[12, 65, 20], [30, 65, 20]]
        self.road(line, name="west")
        self.solve("west")
        self.road(line, name="east")
        self.solve("west")
        self.solve("east")
        for name in ("west", "east"):
            self.road(line, name=name, extra="remove = yes")
        self.solve("west")
        self.assertEqual(self.payloads("west")[3][:5], b"AERG\x03")
        self.solve("east")
        self.solve("west")
        self.assertEqual(self.payloads("west")[3][:5], b"AERG\x02")
        self.settled(["east", "west"])

    def check_handover(self, keeper, writer, at):
        kept, claims = handover(self.payloads(keeper)[0])
        placed, foreign = handover(self.payloads(writer)[0])
        self.assertNotIn(at, kept)
        self.assertEqual(claims[at], (0, ("minecraft:air", {})))
        self.assertEqual(placed[at][0], 0)
        self.assertNotIn(at, foreign)
        self.assertEqual(self.payloads(writer)[3][:5], b"AERG\x03")

    def street_and_lane(self, y=65, fitted=False):
        """Build both roads and accept their settled history before changing either line."""
        self.road([[16, y, 40], [64, y, 40]], 13, "std_street", name="west")
        self.road([[40, y, 12], [40, y, 40]])
        names = ["lane", "west"]
        if fitted:
            (self.site / "roads" / "grade.ae").write_text(
                "earthwork grade { areas = [{ box = { min = [5,48,5] max = [90,84,81] } }] "
                "cut_slope = 1 fill_slope = 1 replant = none fits = [lane, west] }\n")
            names.append("grade")
        self.stale(names)
        self.build(self.plan())
        self.stale(names)
        self.settled(names)
        return names

    def move_mouth(self, y):
        names = self.street_and_lane(y, fitted=True)
        self.road([[46, y, 12], [46, y, 40]])
        self.stale(names)
        path = self.plan()
        cells = planned_cells(path)
        places = [tuple(c["at"]) for c in cells]
        self.assertEqual(len(places), len(set(places)))
        self.build(path)
        capture = self.capture()
        self.assertEqual(read(capture, (40, y + 1, 34))["block"], "minecraft:smooth_stone_slab")
        self.assertEqual(read(capture, (46, y + 1, 34))["block"], "minecraft:air")
        self.assertEqual(read(capture, (46, y, 34))["block"], "minecraft:gray_concrete")
        self.stale(names)
        self.settled(names)

        self.road([[46, y, 12], [46, y, 22]])
        self.stale(names)
        self.build(self.plan())
        self.stale(names)
        self.settled(names)
        final = self.capture()
        self.assertEqual(read(final, (46, y + 1, 34))["block"], "minecraft:smooth_stone_slab")
        initial = terrain.capture("level")
        for height in range(61, 71):
            self.assertEqual(read(final, (46, height, 26)), read(initial, (46, height, 26)))

    def test_move_mouth_on_fill(self):
        self.move_mouth(67)

    def test_move_mouth_in_cut(self):
        self.move_mouth(63)

    def build_planted_walk(self, moving=False, pair=False, applied=True, both=False, above=False):
        registry = terrain.registry()
        registry["blocks"]["minecraft:grass"] = registry["blocks"]["minecraft:air"]
        capture = self.capture()
        if above:
            put(capture, (46, 65, 35), "tall_grass", half="lower")
            put(capture, (46, 66, 35), "tall_grass", half="upper")
        elif pair:
            put(capture, (46, 64, 35), "tall_grass", half="lower")
            put(capture, (46, 65, 35), "tall_grass", half="upper")
        else:
            put(capture, (46, 65, 35), "grass")
        if both:
            for x in range(17, 64, 2):
                if x not in (39, 41):
                    put(capture, (x, 65, 35), "grass")
        self.registry, self.snapshot = save_capture(self.site, registry, capture)
        self.road([[16, 64, 40], [64, 64, 40]], 13, "std_street", name="west")
        names = ["west"]
        if moving:
            self.road([[40, 64, 12], [40, 64, 40]])
            names.insert(0, "lane")
        self.stale(names)
        if applied:
            self.build(self.plan())
            if not both:
                self.stale(names)
                self.settled(names)
            self.assertEqual(read(self.capture(), (46, 65, 35)), SIDEWALK_STATE)
        self.road([[46, 64, 12], [46, 64, 40]])
        return capture

    def join_planted_walk(self, order=None, moving=False, pair=False, applied=True, settle=True,
                          both=False, above=False):
        original = self.build_planted_walk(moving, pair, applied, both, above)
        at = (46, 65, 35)
        names = ["lane", "west"]
        if order:
            for name in order:
                self.solve(name)
        else:
            self.stale(names)
        cells, claims = handover(self.payloads("west")[0])
        other, foreign = handover(self.payloads("lane")[0])
        if not applied and pair:
            cells, other = other, cells
            self.check_unbuilt_pair_codes()
        before = read(self.capture(), at)
        self.assertEqual(cells[at], (1, (before["block"], before["properties"]), ("minecraft:air", {})))
        plant = read(original, at)
        self.assertEqual(claims[at], (0, (plant["block"], plant["properties"])))
        self.assertNotIn(at, other)
        self.assertNotIn(at, foreign)
        if above:
            self.check_plant_writer((46, 66, 35), ("minecraft:tall_grass", {"half": "upper"}))
        path = self.plan()
        self.assertEqual(sum(tuple(cell["at"]) == at for cell in planned_cells(path)), 1)
        self.build(path)
        self.assertEqual(read(self.capture(), at)["block"], "minecraft:air")
        if both:
            self.assertEqual(read(self.capture(), (37, 65, 35)), SIDEWALK_STATE)
            for x in (43, 45, 46, 47, 49):
                self.assertEqual(read(self.capture(), (x, 65, 35))["block"], "minecraft:air")
            self.stale(names)
            self.settled(names)
        if settle:
            self.stale(names)
            self.settled(names)
            if not applied and pair:
                self.check_unbuilt_pair_codes()
        if above:
            for name in order or names:
                self.solve(name)
                for y, half in ((65, "lower"), (66, "upper")):
                    pos = (46, y, 35)
                    self.check_plant_writer(pos, ("minecraft:tall_grass", {"half": half}))
                    self.assertEqual(read(self.capture(), pos)["block"], "minecraft:air")
            self.settled(names)
        self.road([[40, 64, 12], [40, 64, 40]])
        self.stale(names)
        self.build(self.plan())
        self.assertEqual(read(self.capture(), at), SIDEWALK_STATE)
        if above:
            self.assertEqual(read(self.capture(), (46, 66, 35))["block"], "minecraft:air")
        self.road([], extra="remove = yes")
        self.road([], name="west", extra="remove = yes")
        self.stale(names)
        self.build(self.plan())
        for y in range(63, 67 if above else 66):
            self.assertEqual(read(self.capture(), (46, y, 35)), read(original, (46, y, 35)))
        if both:
            for x in range(17, 64, 2):
                for y in range(63, 66):
                    pos = (x, y, 35)
                    self.assertEqual(read(self.capture(), pos), read(original, pos), pos)

    def check_unbuilt_pair_codes(self):
        """The street holds the plant while the lane paves its base and clears its top."""
        codes = formation_codes(solved_payload(self.site, "west", "formation"))
        self.assertEqual([codes[46, y, 35] for y in (64, 65)], [0, 6])

    def test_add_lane_over_grass_under_a_walk(self):
        self.join_planted_walk(["west", "lane"])

    def test_move_lane_over_grass_under_a_walk(self):
        self.join_planted_walk(["lane", "west"], moving=True)

    def test_stale_lane_over_grass_under_a_walk(self):
        self.join_planted_walk()

    def test_move_lane_over_tall_grass_under_a_walk(self):
        self.join_planted_walk(moving=True, pair=True)

    def test_pair_above_the_deck_street_first(self):
        self.join_planted_walk(["west", "lane"], above=True)

    def test_pair_above_the_deck_lane_first(self):
        self.join_planted_walk(["lane", "west"], above=True)

    def test_move_over_a_pair_above_the_deck(self):
        self.join_planted_walk(moving=True, above=True)

    def planted_lane(self, columns=(40,)):
        original = self.capture()
        for x in columns:
            for y, half in ((65, "lower"), (66, "upper")):
                put(original, (x, y, 35), "tall_grass", half=half)
        registry = terrain.registry()
        registry["blocks"]["minecraft:grass"] = registry["blocks"]["minecraft:air"]
        put(original, (46, 65, 35), "grass")
        self.registry, self.snapshot = save_capture(self.site, registry, original)
        self.road([[40, 64, 12], [40, 64, 40]])
        return original

    def check_original_pair(self, writer, keeper, raised=False, x=40):
        for y, half in ((65, "lower"), (66, "upper")):
            at = (x, y, 35)
            for name in ("lane", "west"):
                if not (self.site / "roads" / (name + ".ae")).exists():
                    continue
                cells, claims = handover(self.payloads(name)[0], allow_removed=True)
                self.assertEqual(at in cells, name == writer)
                self.assertEqual(at in claims, name == keeper)
                if name == writer:
                    target = SIDEWALK if raised and y == 65 else ("minecraft:air", {})
                    self.assertEqual(cells[at][2], target)
                if name == keeper:
                    self.assertEqual(claims[at], (0, ("minecraft:tall_grass", {"half": half})))

    @staticmethod
    def snow_registry():
        registry = terrain.registry()
        # Use the vanilla 1.20.1 registry traits, including the support below a snow layer.
        layers = [str(n) for n in range(1, 9)]
        registry["blocks"]["minecraft:snow"] = {
            "mod": "minecraft",
            "states": {"default": {"layers": "1"}, "properties": {"layers": layers}},
            "traits": {
                "block_entity": False, "replaceable": True,
                "support": [{"direction": "down", "when": {}}],
                "sturdy": [
                    {"faces": ["down"], "when": {"layers": n}} for n in layers[:-1]
                ] + [{"faces": ["down", "up", "north", "south", "west", "east"],
                      "when": {"layers": "8"}}],
            },
        }
        return registry

    def test_path_moves_off_snow_and_returns_each_layer_count(self):
        original = self.capture()
        for x, layers in ((14, "1"), (15, "8")):
            put(original, (x, 64, 12), "grass_block", snowy="true")
            put(original, (x, 65, 12), "snow", layers=layers)
        self.registry, self.snapshot = save_capture(self.site, self.snow_registry(), original)
        self.road([[12, 64, 12], [15, 64, 12]], 1, "std_path")
        self.check_snow_build(original, [(14, 12), (15, 12)])
        self.road([[12, 64, 16], [15, 64, 16]], 1, "std_path")
        self.check_snow_return(original, [(14, 12), (15, 12)])

    def test_path_refuses_snow_without_its_marked_grass(self):
        original = self.capture()
        put(original, (14, 65, 12), "snow", layers="3")
        self.registry, self.snapshot = save_capture(self.site, self.snow_registry(), original)
        self.road([[12, 64, 12], [15, 64, 12]], 1, "std_path")
        self.assertIn("cannot give back minecraft:snow at (14, 65, 12)", self.solve(stop=True))

    def test_raised_sidewalk_refuses_snow_over_unmarked_grass(self):
        original = self.capture()
        put(original, (36, 65, 34), "snow", layers="3")
        self.registry, self.snapshot = save_capture(self.site, self.snow_registry(), original)
        self.road([[16, 64, 40], [44, 64, 40]], 15, "std_street")
        self.assertIn("cannot give back minecraft:snow at (36, 65, 34)", self.solve(stop=True))

    def test_path_refuses_unsupported_snow_in_the_deck(self):
        original = self.capture()
        put(original, (14, 64, 12), "air")
        put(original, (14, 65, 12), "snow", layers="3")
        self.registry, self.snapshot = save_capture(self.site, self.snow_registry(), original)
        self.road([[12, 65, 12], [15, 65, 12]], 1, "std_path")
        self.assertIn("cannot give back minecraft:snow at (14, 65, 12)", self.solve(stop=True))

    def test_path_refuses_snow_stacked_on_a_thin_layer(self):
        original = self.capture()
        put(original, (14, 64, 12), "dirt")
        put(original, (14, 65, 12), "snow", layers="2")
        put(original, (14, 66, 12), "snow", layers="3")
        self.registry, self.snapshot = save_capture(self.site, self.snow_registry(), original)
        self.road([[12, 66, 12], [15, 66, 12]], 1, "std_path")
        self.assertIn("cannot give back minecraft:snow at (14, 66, 12)", self.solve(stop=True))

    def test_sidewalk_holds_original_snow_over_bare_dirt(self):
        original = self.capture()
        put(original, (36, 64, 35), "dirt")
        put(original, (36, 65, 35), "snow", layers="3")
        self.registry, self.snapshot = save_capture(self.site, self.snow_registry(), original)
        self.road([[16, 64, 40], [44, 64, 40]], 13, "std_street")
        self.solve()
        self.build(self.plan())
        self.solve()
        self.settled(["lane"])
        self.road([], extra="remove = yes")
        self.check_snow_return(original, [(36, 35)])
        self.assertEqual(self.capture()["chunks"], original["chunks"])

    def test_sidewalk_cannot_take_later_snow_over_a_lane_built_on_dirt(self):
        original = self.capture()
        put(original, (36, 64, 35), "dirt")
        self.registry, self.snapshot = save_capture(self.site, self.snow_registry(), original)
        line = [[16, 64, 40], [44, 64, 40]]
        self.road(line, 13)
        self.solve()
        self.build(self.plan())
        self.solve()
        capture = self.capture()
        put(capture, (36, 65, 35), "snow", layers="3")
        self.save(capture)
        self.road(line, 13, "std_street")
        self.assertIn("minecraft:snow at (36, 65, 35)", self.solve(stop=True))

    def test_a_fit_alone_cannot_clear_snow_above_a_bank(self):
        original = self.capture()
        put(original, (36, 64, 40), "dirt")
        put(original, (36, 65, 40), "grass_block", snowy="true")
        put(original, (36, 66, 40), "snow", layers="3")
        self.registry, self.snapshot = save_capture(self.site, self.snow_registry(), original)
        (self.site / "roads" / "grade.ae").write_text(
            "earthwork grade { areas = [{ box = { min = [5,48,23] max = [58,84,72] } }] "
            "cut_slope = 1 fill_slope = 2 replant = none fits = [lane] }\n")
        self.road([[16, 64, 40], [44, 64, 40]], 15, "std_street")
        self.assertIn("minecraft:snow blocks the lane within clear_over_road", self.solve(stop=True))

    def test_path_does_not_clear_new_snow_over_its_own_paving(self):
        original = self.capture()
        put(original, (14, 64, 12), "grass_block", snowy="true")
        put(original, (14, 65, 12), "snow", layers="3")
        self.registry, self.snapshot = save_capture(self.site, self.snow_registry(), original)
        self.road([[12, 64, 12], [15, 64, 12]], 1, "std_path")
        self.solve()
        self.build(self.plan())
        self.solve()
        for layers in ("4", "3"):
            with self.subTest(layers=layers):
                capture = self.capture()
                put(capture, (14, 65, 12), "snow", layers=layers)
                self.save(capture)
                self.assertIn("minecraft:snow at (14, 65, 12)", self.solve(stop=True))

    def test_street_returns_snow_on_its_curb_and_drive(self):
        original = self.capture()
        for z, layers in ((35, "4"), (40, "2")):
            put(original, (36, 64, z), "grass_block", snowy="true")
            put(original, (36, 65, z), "snow", layers=layers)
        self.registry, self.snapshot = save_capture(self.site, self.snow_registry(), original)
        self.road([[16, 64, 40], [44, 64, 40]], 15, "std_street")
        self.check_snow_build(original, [(36, 35), (36, 40)])
        self.road([], 15, "std_street", extra="remove = yes")
        self.check_snow_return(original, [(36, 35), (36, 40)])
        self.assertEqual(self.capture()["chunks"], original["chunks"])

    def check_snow_build(self, original, columns):
        self.solve()
        for built in (False, True):
            cells, claims = handover(self.payloads("lane")[0])
            for x, z in columns:
                for y in (64, 65):
                    at = (x, y, z)
                    state = read(original, at)
                    self.assertEqual(claims[at], (0, (state["block"], state["properties"])))
                self.assertEqual(cells[x, 65, z][2], ("minecraft:air", {}))
            if not built:
                self.build(self.plan())
                self.solve()
        self.settled(["lane"])

    def check_snow_return(self, original, columns):
        self.solve()
        cells, claims = handover(self.payloads("lane")[0], allow_removed=True)
        for x, z in columns:
            for y in (64, 65):
                at = (x, y, z)
                state = read(original, at)
                expected = state["block"], state["properties"]
                self.assertEqual(claims[at], (1, expected))
                self.assertEqual(cells[at][2], expected)
        self.build(self.plan())
        capture = self.capture()
        for x, z in columns:
            for y in (64, 65):
                at = (x, y, z)
                self.assertEqual(read(capture, at), read(original, at))
        self.solve()
        self.settled(["lane"])

    def test_sidewalk_restores_snow_and_its_grass(self):
        """A raised walk replaces both cells in one plan and holds both original states."""
        registry = self.snow_registry()
        original = self.capture()
        grass, snow = (36, 64, 34), (36, 65, 34)
        put(original, grass, "grass_block", snowy="true")
        put(original, snow, "snow", layers="1")
        self.registry, self.snapshot = save_capture(self.site, registry, original)
        self.road([[16, 64, 40], [44, 64, 40]], 15, "std_street")
        expected = {grass: ("minecraft:grass_block", {"snowy": "true"}),
                    snow: ("minecraft:snow", {"layers": "1"})}
        paving = {grass: {"block": "minecraft:smooth_stone", "properties": {}}, snow: SIDEWALK_STATE}

        def check_claims(holding):
            cells, claims = handover(self.payloads("lane")[0], allow_removed=bool(holding))
            for at, state in expected.items():
                self.assertEqual(claims[at], (holding, state))
                self.assertEqual(cells[at][2], state if holding else (paving[at]["block"], paving[at]["properties"]))

        def build(before, after):
            plan = self.plan()
            changes = [cell for cell in planned_cells(plan) if tuple(cell["at"]) in expected]
            self.assertEqual([tuple(cell["at"]) for cell in changes], [grass, snow])
            for cell in changes:
                at = tuple(cell["at"])
                self.assertEqual(cell["kind"], "write")
                self.assertEqual(cell["from"], before(at))
                self.assertEqual(cell["to"], after(at))
            self.build(plan)
            capture = self.capture()
            for at in expected:
                self.assertEqual(read(capture, at), after(at))
            check = run(self.ae, self.site, "index", "diff", "--snapshot", self.snapshot)[-1]
            self.assertEqual(check["verdict"], "agrees", check)

        self.solve()
        check_claims(0)
        build(lambda at: read(original, at), lambda at: paving[at])
        self.solve()
        check_claims(0)
        self.settled(["lane"])

        self.road([], 15, "std_street", extra="remove = yes")
        self.stale(["lane"])
        check_claims(1)
        build(lambda at: paving[at], lambda at: read(original, at))
        self.assertEqual(self.capture()["chunks"], original["chunks"])
        self.solve()
        self.settled(["lane"])

    def test_flat_lane_holds_a_pair_above_its_deck(self):
        original = self.planted_lane()
        self.solve()
        self.check_original_pair("lane", "lane")
        self.build(self.plan())
        for _ in range(2):
            self.solve()
            self.check_original_pair("lane", "lane")
            self.settled(["lane"])
        self.road([], extra="remove = yes")
        self.solve()
        self.build(self.plan())
        for y in range(64, 67):
            at = (40, y, 35)
            self.assertEqual(read(self.capture(), at), read(original, at))

    def test_departing_lane_passes_both_held_halves_to_its_successor(self):
        columns = (37, 40, 43)
        original = self.planted_lane(columns)
        self.solve()
        self.build(self.plan())
        self.road([], extra="remove = yes")
        self.road([[40, 64, 12], [40, 64, 40]], name="west")
        self.solve("west")
        self.solve()
        self.solve("west")
        for x in columns:
            self.check_original_pair("west", "west", x=x)
        self.settled(["lane", "west"])
        self.road([], name="west", extra="remove = yes")
        self.stale(["lane", "west"])
        self.build(self.plan(["lane"]))
        for x in columns:
            for y in range(64, 67):
                pos = (x, y, 35)
                self.assertEqual(read(self.capture(), pos), read(original, pos))

    def move_from_pair_to_grass(self, order=None):
        original = self.planted_lane()
        self.road([[16, 64, 40], [64, 64, 40]], 13, "std_street", name="west")
        names = ["lane", "west"]

        def move(x):
            self.road([[x, 64, 12], [x, 64, 40]])
            if order:
                for name in order:
                    self.solve(name)
            else:
                self.stale(names)

        self.stale(names)
        self.check_original_pair("lane", "lane")
        self.build(self.plan())
        move(46)
        self.check_original_pair("west", "lane", raised=True)
        self.build(self.plan())
        self.assertEqual(read(self.capture(), (46, 65, 35))["block"], "minecraft:air")
        self.stale(names)
        self.settled(names)
        self.check_original_pair("west", "lane", raised=True)
        move(40)
        self.check_original_pair("lane", "lane")
        self.build(self.plan())
        if order:
            self.stale(names)
            self.settled(names)
            self.check_original_pair("lane", "lane")
        self.road([], extra="remove = yes")
        if order:
            for name in order:
                self.solve(name)
        else:
            self.stale(names)
        self.check_original_pair("west", "west", raised=True)
        self.build(self.plan())
        self.stale(names)
        self.settled(names)
        self.check_original_pair("west", "west", raised=True)
        built = self.capture()
        self.assertEqual(read(built, (40, 65, 35)), SIDEWALK_STATE)
        self.assertEqual(read(built, (40, 66, 35))["block"], "minecraft:air")
        self.road([], name="west", extra="remove = yes")
        self.stale(names)
        self.build(self.plan(["lane"]))
        self.assertEqual(self.capture()["chunks"], original["chunks"])

    def test_stale_move_from_pair_to_grass(self):
        self.move_from_pair_to_grass()

    def test_lane_first_move_from_pair_to_grass(self):
        self.move_from_pair_to_grass(["lane", "west"])

    def test_street_first_move_from_pair_to_grass(self):
        self.move_from_pair_to_grass(["west", "lane"])

    def test_reopen_lane_over_a_pair(self):
        """The first lane keeps the plant even when the street takes its clear for a walk."""
        self.reopen_lane_over_a_pair(["lane", "west"])

    def test_street_first_reopens_lane_over_a_pair(self):
        self.reopen_lane_over_a_pair(["west", "lane"])

    def reopen_lane_over_a_pair(self, order):
        original = self.capture()
        pair = [(38, y, 35) for y in (65, 66)]
        for at, half in zip(pair, ("lower", "upper"), strict=True):
            put(original, at, "tall_grass", half=half)
        self.save(original)
        self.road([[16, 64, 40], [64, 64, 40]], 13, "std_street", name="west")
        names = ["lane", "west"]
        for step, x in enumerate((40, 48, 40, 54)):
            self.road([[x, 64, 12], [x, 64, 40]])
            if step == 1 and order != names:
                for name in order:
                    self.solve(name)
            else:
                self.stale(names)
            if step == 1:
                # The lane still keeps both empty cells after its mouth moves away.
                reads = self.world_reads("lane")
                for at in pair:
                    self.assertEqual(reads[at]["state"], ["minecraft:air", {}])
                # Before planning, west paves the lower half and clears the upper half.
                codes = formation_codes(solved_payload(self.site, "lane", "formation"))
                self.assertEqual([codes[at] for at in pair], [0, 6])
            if step == 2:
                lane, _ = handover(self.payloads("lane")[0])
                self.assertEqual(lane[pair[0]], (1, SIDEWALK, ("minecraft:air", {})))
                self.assertEqual(lane[pair[1]], (1, ("minecraft:air", {}), ("minecraft:air", {})))
            path = self.plan()
            writes = [tuple(cell["at"]) for cell in planned_cells(path) if cell["kind"] != "confirm"]
            self.assertEqual(len(writes), len(set(writes)))
            self.build(path)
            if step:
                self.stale(names)
                self.settled(names)
            lane, held = handover(self.payloads("lane")[0])
            street, foreign = handover(self.payloads("west")[0])
            writer, other = (lane, street) if x == 40 else (street, lane)
            # The keeper still publishes the upper clear when the street writes both layers.
            formation = solved_payload(self.site, "lane", "formation")
            self.assertEqual(formation[:5], b"AEFM\x04")
            built = self.capture()
            for at in pair:
                plant = read(original, at)
                self.assertEqual(held[at], (0, (plant["block"], plant["properties"])))
                self.assertNotIn(at, foreign)
                self.assertNotIn(at, other)
                target = SIDEWALK if x != 40 and at == pair[0] else ("minecraft:air", {})
                self.assertEqual(writer[at][2], target)
                if step == 2:
                    self.assertEqual(writer[at][0:2], (1, ("minecraft:air", {})))
                self.assertEqual(read(built, at)["block"], target[0])

        for name in names:
            self.road([], name=name, extra="remove = yes")
        self.stale(names)
        self.build(self.plan())
        self.assertEqual(self.capture()["chunks"], original["chunks"])

    def checked_plan(self, warnings=()):
        path = self.plan(warnings)
        writes = [tuple(cell["at"]) for cell in planned_cells(path) if cell["kind"] != "confirm"]
        self.assertEqual(len(writes), len(set(writes)))
        return path

    def standing_street(self, moving=False, clearance=None):
        """Accept the walk over both lane edges and the drive, optionally with a mouth to the west."""
        if clearance is not None:
            (self.site / "roads" / "settings.ae").write_text(
                f"settings urban_infrastructure {{ clear_over_road = {clearance} }}\n")
        site = self.site / "roads/assembly.ae"
        site.write_text(site.read_text().replace("95, 120, 95", "159, 120, 159"))
        capture = self.capture()
        capture["chunks"] = [terrain.chunk(*chunk["chunk"], lambda x, z: (66, None))
                             for chunk in capture["chunks"]]
        for x in (71, 74, 77):
            put(capture, (x, 67, 137), "tall_grass", half="lower")
            put(capture, (x, 68, 137), "tall_grass", half="upper")
        self.save(capture)
        self.road([[46, 66, 142], [86, 66, 142]], 13, "std_street", name="high_street")
        if moving:
            self.road([[66, 66, 120], [66, 66, 142]], name="pond_lane")
            self.stale(["high_street", "pond_lane"])
        else:
            self.solve("high_street")
        self.road([[74, 66, 120], [74, 66, 142]], name="pond_lane")
        return capture

    def join_standing_street(self, order, moving=False, clearance=None):
        original = self.standing_street(moving, clearance)
        names = ["high_street", "pond_lane"]
        if order:
            for name in order:
                self.solve(name)
        else:
            self.stale(names)
        street, claims = handover(self.payloads("high_street")[0])
        lane, foreign = handover(self.payloads("pond_lane")[0])
        decks = {71: "minecraft:light_gray_concrete", 74: "minecraft:gray_concrete",
                 77: "minecraft:light_gray_concrete"}
        path = self.checked_plan()
        writes = {tuple(cell["at"]): cell for cell in planned_cells(path) if cell["kind"] != "confirm"}
        for x, paint in decks.items():
            base = (x, 66, 137)
            soil = read(original, base)
            ground = (soil["block"], soil["properties"])
            self.assertEqual(claims[base], (0, ground))
            self.assertNotIn(base, street)
            self.assertNotIn(base, foreign)
            self.assertEqual(lane[base], (0, ground, (paint, {})))
            for y, half in ((67, "lower"), (68, "upper")):
                at = (x, y, 137)
                plant = ("minecraft:tall_grass", {"half": half})
                self.assertEqual(claims[at], (0, plant))
                self.assertEqual(street[at], (1, plant, ("minecraft:air", {})))
                self.assertNotIn(at, lane)
                self.assertNotIn(at, foreign)
            for y in (66, 67, 68):
                at = (x, y, 137)
                self.assertEqual(writes[at]["from"], read(original, at))
                self.assertEqual(writes[at]["kind"], "write" if y == 66 else "clear")
        self.build(path)
        built = self.capture()
        for x, paint in decks.items():
            self.assertEqual(read(built, (x, 66, 137))["block"], paint)
            for y in (67, 68):
                self.assertEqual(read(built, (x, y, 137))["block"], "minecraft:air")
        self.stale(names)
        self.settled(names)
        self.road([[66, 66, 120], [66, 66, 142]], name="pond_lane")
        self.stale(names)
        self.build(self.checked_plan())
        returned = self.capture()
        for x in decks:
            self.assertEqual(read(returned, (x, 67, 137)), SIDEWALK_STATE)
            self.assertEqual(read(returned, (x, 68, 137))["block"], "minecraft:air")
        for name in names:
            self.road([], name=name, extra="remove = yes")
        self.stale(names)
        self.build(self.checked_plan())
        self.assertEqual(self.capture()["chunks"], original["chunks"])

    def test_standing_street_first(self):
        self.join_standing_street(["high_street", "pond_lane"])

    def test_standing_lane_first(self):
        self.join_standing_street(["pond_lane", "high_street"])

    def test_standing_stale(self):
        self.join_standing_street(None)

    def test_standing_custom_clearance(self):
        for clearance in (1, 2):
            for order in (["high_street", "pond_lane"], ["pond_lane", "high_street"], None):
                with self.subTest(clearance=clearance, order=order):
                    self.setUp()
                    self.join_standing_street(order, clearance=clearance)

    def test_standing_moved_street_first(self):
        self.join_standing_street(["high_street", "pond_lane"], moving=True)

    def test_standing_moved_lane_first(self):
        self.join_standing_street(["pond_lane", "high_street"], moving=True)

    def test_standing_moved_stale(self):
        self.join_standing_street(None, moving=True)

    def test_standing_changed_half_stops_the_join(self):
        for clearance in (None, 1):
            with self.subTest(clearance=clearance):
                self.setUp()
                capture = self.standing_street(clearance=clearance)
                put(capture, (74, 68, 137), "tall_grass", half="lower")
                self.save(capture)
                self.solve("pond_lane", stop=True)
                self.solve("high_street", stop=True)

    def test_standing_player_block_stops_the_join(self):
        for clearance, y in ((None, 67), (1, 68)):
            with self.subTest(clearance=clearance, y=y):
                self.setUp()
                capture = self.standing_street(clearance=clearance)
                put(capture, (74, y, 137), "oak_planks")
                self.save(capture)
                self.solve("pond_lane", stop=True)
                self.solve("high_street", stop=True)

    def test_standing_missing_history_stops_the_join(self):
        self.standing_street()
        (self.site / "roads" / "data/stores/roadways/ground.aeground").unlink()
        self.assertIn("missing ground.aeground", self.solve("pond_lane", stop=True))
        self.assertIn("missing ground.aeground", self.solve("high_street", stop=True))

    def check_repeated_plant_clear(self, order, pair):
        self.build_planted_walk(pair=pair)
        names = ["lane", "west"]
        at = (46, 65, 35)
        self.stale(names)
        self.build(self.plan())
        original = ("minecraft:tall_grass", {"half": "upper"}) if pair else ("minecraft:grass", {})
        for attempt in range(3):
            if not order and attempt == 0:
                self.stale(names)
            else:
                for name in order or names[::-1]:
                    self.solve(name)
                    self.check_plant_writer(at, original)
            self.check_plant_writer(at, original)
            self.settled(names)
            self.assertEqual(read(self.capture(), at)["block"], "minecraft:air")

    def check_plant_writer(self, at, original):
        cells, claims = handover(self.payloads("west")[0])
        self.assertEqual(cells[at][0], 1)
        self.assertEqual(cells[at][2], ("minecraft:air", {}))
        self.assertEqual(claims[at], (0, original))
        other, foreign = handover(self.payloads("lane")[0])
        self.assertNotIn(at, other)
        self.assertNotIn(at, foreign)

    def test_street_first_keeps_the_same_paired_clear(self):
        self.check_repeated_plant_clear(["west", "lane"], pair=True)

    def test_lane_first_keeps_the_same_paired_clear(self):
        self.check_repeated_plant_clear(["lane", "west"], pair=True)

    def test_stale_keeps_the_same_paired_clear(self):
        self.check_repeated_plant_clear(None, pair=True)

    def test_stale_keeps_the_same_single_plant_clear(self):
        self.check_repeated_plant_clear(None, pair=False)

    def test_move_lane_away_immediately_after_build(self):
        self.join_planted_walk(settle=False)

    def test_lane_joins_an_unbuilt_raised_walk_over_tall_grass(self):
        self.join_planted_walk(pair=True, applied=False)

    def test_unbuilt_raised_walk_over_tall_grass_street_first(self):
        self.join_planted_walk(["west", "lane"], pair=True, applied=False)

    def test_lane_joins_an_unbuilt_raised_walk_over_grass(self):
        self.join_planted_walk(applied=False)

    def test_grass_at_both_mouths(self):
        self.join_planted_walk(moving=True, settle=False, both=True)

    def test_grass_at_both_mouths_keeper_first(self):
        self.join_planted_walk(["west", "lane"], moving=True, settle=False, both=True)

    def test_grass_at_both_mouths_lane_first(self):
        self.join_planted_walk(["lane", "west"], moving=True, settle=False, both=True)

    def check_successor(self, old, new, at, original, before, target):
        cells, claims = handover(self.payloads(old)[0], allow_removed=True)
        self.assertNotIn(at, cells)
        self.assertNotIn(at, claims)
        cells, claims = handover(self.payloads(new)[0])
        self.assertEqual(claims[at], (0, (original["block"], original["properties"])))
        previous = SIDEWALK if before == "smooth_stone_slab" else ("minecraft:" + before, {})
        self.assertEqual(cells[at], (int(target == "air"), previous,
                                     ("minecraft:" + target, {})))

    def built_pair_for_rename(self):
        original = self.capture()
        low, high = (20, 65, 20), (20, 66, 20)
        put(original, low, "tall_grass", half="lower")
        put(original, high, "tall_grass", half="upper")
        self.save(original)
        line = [[16, 65, 20], [36, 65, 20]]
        self.road(line, name="west")
        self.solve("west")
        self.build(self.checked_plan())
        self.road([], name="west", extra="remove = yes")
        self.road(line, name="east")
        return original

    def test_new_name_takes_a_built_lane_and_both_halves_of_its_plant(self):
        original = self.built_pair_for_rename()
        low, high = (20, 65, 20), (20, 66, 20)
        self.solve("east")
        self.solve("west")
        self.solve("east")
        self.check_successor("west", "east", low, read(original, low), "gray_concrete", "gray_concrete")
        self.check_successor("west", "east", high, read(original, high), "air", "air")
        self.settled(["west", "east"])
        self.road([], name="east", extra="remove = yes")
        self.stale(["east", "west"])
        self.build(self.checked_plan(["west"]))
        for at in (low, high):
            self.assertEqual(read(self.capture(), at), read(original, at))

    def test_cleared_pair_rename_needs_the_indexed_lower_placement(self):
        self.built_pair_for_rename()
        before = self.payloads("west")
        (self.site / ".ae-world/ownership").rename(self.site / "unavailable")
        (self.site / ".ae-world/history/entries").rename(self.site / "old_receipts")
        self.assertIn("builder evidence", self.solve("east", stop=True))
        self.assertEqual(self.payloads("west"), before)

    def test_keeper_passes_the_upper_clear_after_the_lane_repaints_the_lower_half(self):
        original = self.capture()
        low, high = (40, 65, 37), (40, 66, 37)
        put(original, low, "tall_grass", half="lower")
        put(original, high, "tall_grass", half="upper")
        self.save(original)
        self.road([[16, 65, 40], [64, 65, 40]], name="west")
        self.solve("west")
        self.build(self.checked_plan())
        self.road([[40, 65, 12], [40, 65, 40]])
        self.solve("lane")
        self.solve("west")
        self.build(self.checked_plan(["west"]))
        self.assertEqual(read(self.capture(), low)["block"], "minecraft:gray_concrete")
        self.road([], name="west", extra="remove = yes")
        self.stale(["lane", "west"])
        self.check_successor("west", "lane", low, read(original, low), "gray_concrete", "gray_concrete")
        self.check_successor("west", "lane", high, read(original, high), "air", "air")
        self.build(self.checked_plan())
        self.road([], extra="remove = yes")
        self.stale(["lane", "west"])
        self.build(self.checked_plan(["west"]))
        for at in (low, high):
            self.assertEqual(read(self.capture(), at), read(original, at))

    def test_player_replacement_cannot_pass_as_a_pair_clear(self):
        self.built_pair_for_rename()
        capture = self.capture()
        put(capture, (20, 66, 20), "oak_planks")
        self.save(capture)
        self.assertIn("minecraft:oak_planks", self.solve("east", stop=True))
        self.assertEqual(read(self.capture(), (20, 66, 20))["block"], "minecraft:oak_planks")

    def start_repaint(self):
        line = [[16, 65, 20], [36, 65, 20]]
        self.road(line, name="west")
        self.solve("west")
        self.build(self.checked_plan())
        kit = self.site / "roads" / "data/kits/other.aekit"
        kit.parent.mkdir(parents=True)
        plain = (Path(__file__).resolve().parents[1] / "library/data/kits/plain.aekit").read_text()
        kit.write_text(plain.replace("minecraft:gray_concrete", "minecraft:stone_bricks"))
        self.road(line, kind="std_ramp", name="east", extra='kit = "kits/other.aekit"')
        self.solve("east")
        self.solve("west")
        self.checked_plan(["west"])
        self.road([], name="west", extra="remove = yes")

    def plant_pair(self):
        original = self.capture()
        low, high = (20, 65, 20), (20, 66, 20)
        put(original, low, "tall_grass", half="lower")
        put(original, high, "tall_grass", half="upper")
        self.save(original)
        return original

    def repaint_pair(self, order):
        original = self.plant_pair()
        self.start_repaint()
        low, high = (20, 65, 20), (20, 66, 20)
        for name in order:
            self.solve(name)
        self.check_successor("west", "east", low, read(original, low), "gray_concrete", "stone_bricks")
        self.check_successor("west", "east", high, read(original, high), "air", "air")
        self.build(self.checked_plan(["west"]))
        self.assertEqual(read(self.capture(), low)["block"], "minecraft:stone_bricks")
        self.assertEqual(read(self.capture(), high)["block"], "minecraft:air")
        self.solve("west")
        self.solve("east")
        self.settled(["west", "east"])
        self.road([], name="east", extra="remove = yes")
        self.stale(["east", "west"])
        self.build(self.checked_plan(["west"]))
        self.assertEqual(self.capture()["chunks"], original["chunks"])

    def start_repaint_with_foreign_index(self):
        self.plant_pair()
        site = self.site
        donor = site.with_name(site.name + "-other")
        self.addCleanup(shutil.rmtree, donor)
        shutil.copytree(site, donor)
        snapshot = self.snapshot
        self.site = donor
        self.road([[16, 65, 20], [36, 65, 20]], name="other")
        self.solve("other")
        self.build(self.checked_plan())
        built = self.capture()
        self.site, self.snapshot = site, snapshot
        self.start_repaint()
        self.assertEqual(self.capture(), built)
        for name in (".ae-world/ownership", ".ae-world/history/entries"):
            shutil.rmtree(site / name)
            shutil.copytree(donor / name, site / name)

    def check_repaint_pair_refused(self):
        for name in ("east", "west"):
            before = self.payloads(name)
            self.assertIn("builder evidence", self.solve(name, stop=True))
            self.assertEqual(before, self.payloads(name))

    def test_repaint_pair_missing_builder(self):
        self.start_repaint_with_foreign_index()
        self.check_repaint_pair_refused()

    def test_repaint_pair_foreign_builder(self):
        self.start_repaint_with_foreign_index()
        self.road([], name="other", extra="remove = yes")
        site = self.site / "world.ae"
        site.write_text(site.read_text().replace('"roadways"]', '"roadways", "roadways_fixture"]'))
        (self.site / "roads" / "post.ae").write_text("fixture_marker post { points = [[12, 65, 12], [20, 65, 20]] }\n")
        result = run(self.ae, self.site, "solve", "post", "--component", "roadways_fixture",
                     "--solver", "survey", *self.inputs)[-1]["result"]
        self.assertEqual(result["report"]["summary"], "Neighbor other")
        self.check_repaint_pair_refused()

    def test_repaint_pair_refuses_player_replacements(self):
        self.plant_pair()
        self.start_repaint()
        built = self.capture()
        for at in ((20, 65, 20), (20, 66, 20)):
            with self.subTest(at=at):
                capture = self.capture()
                put(capture, at, "oak_planks")
                self.save(capture)
                for name in ("east", "west"):
                    self.solve(name, stop=True)
                self.save(built)

    def test_repaint_pair_keeper_first(self):
        self.repaint_pair(["west", "east"])

    def test_repaint_pair_winner_first(self):
        self.repaint_pair(["east", "west"])

    def test_keeper_leaves_before_the_winner_applies_its_new_paint(self):
        original = self.capture()
        at = (20, 65, 20)
        self.start_repaint()
        self.solve("west")
        self.solve("east")
        self.check_successor("west", "east", at, read(original, at), "gray_concrete", "stone_bricks")
        self.build(self.checked_plan(["west"]))
        self.assertEqual(read(self.capture(), at)["block"], "minecraft:stone_bricks")
        self.solve("east")
        (self.site / "roads" / "west.ae").unlink()
        for member in ROAD_MEMBERS:
            (self.site / "roads" / "data/solved" / ("west." + member)).unlink()
        self.solve("east")
        self.settled(["east"])
        self.road([], name="east", extra="remove = yes")
        self.solve("east")
        self.build(self.checked_plan())
        self.assertEqual(read(self.capture(), at), read(original, at))

    def test_street_leaves_immediately_after_clearing_a_pair_above_the_lane(self):
        site = self.site / "roads/assembly.ae"
        site.write_text(site.read_text().replace("[95, 120, 95]", "[159, 120, 159]"))
        original = self.capture()
        original["chunks"] = [terrain.chunk(*chunk["chunk"], lambda x, z: (66, None))
                              for chunk in original["chunks"]]
        pairs = [((x, 67, 137), (x, 68, 137)) for x in (71, 74, 77)]
        for low, high in pairs:
            put(original, low, "tall_grass", half="lower")
            put(original, high, "tall_grass", half="upper")
        self.save(original)
        self.road([[46, 66, 142], [86, 66, 142]], 13, "std_street", name="high_street")
        self.solve("high_street")
        self.build(self.checked_plan())
        self.stale(["high_street"])
        self.settled(["high_street"])
        self.road([[74, 66, 120], [74, 66, 142]], name="pond_lane")
        names = ["high_street", "pond_lane"]
        self.stale(names)
        for low, high in pairs:
            self.check_successor("pond_lane", "high_street", low, read(original, low), "smooth_stone_slab", "air")
            self.check_successor("pond_lane", "high_street", high, read(original, high), "air", "air")
        self.build(self.checked_plan())
        self.road([], name="high_street", extra="remove = yes")
        self.stale(names)
        for low, high in pairs:
            self.check_successor("high_street", "pond_lane", low, read(original, low), "air", "air")
            self.check_successor("high_street", "pond_lane", high, read(original, high), "air", "air")
        self.build(self.checked_plan())
        for pair in pairs:
            for at in pair:
                self.assertEqual(read(self.capture(), at)["block"], "minecraft:air")
        self.road([], name="pond_lane", extra="remove = yes")
        self.stale(names)
        self.build(self.checked_plan(["high_street"]))
        final = self.capture()
        for x in range(46, 87):
            for z in range(120, 149):
                for y in range(65, 69):
                    at = (x, y, z)
                    self.assertEqual(read(final, at), read(original, at), at)

    def test_departing_street_passes_its_plant_to_the_lane(self):
        original = self.build_planted_walk()
        self.stale(["lane", "west"])
        self.build(self.plan())
        self.road([], name="west", extra="remove = yes")
        self.stale(["lane", "west"])
        self.build(self.plan())
        at = (46, 65, 35)
        self.assertEqual(read(self.capture(), at)["block"], "minecraft:air")
        cells, claims = handover(self.payloads("lane")[0])
        self.assertEqual(cells[at][0], 1)
        self.assertEqual(claims[at], (0, ("minecraft:grass", {})))
        self.road([], extra="remove = yes")
        self.stale(["lane", "west"])
        self.build(self.plan(["west"]))
        self.assertEqual(read(self.capture(), at), read(original, at))

    def test_single_plants_above_lane_edges_stay_clear(self):
        registry = terrain.registry()
        registry["blocks"]["minecraft:grass"] = registry["blocks"]["minecraft:air"]
        original = self.capture()
        plants = [(x, 65, 35) for x in (37, 38, 40, 42, 43)]
        for at in plants:
            put(original, at, "grass")
        self.registry, self.snapshot = save_capture(self.site, registry, original)
        self.road([[40, 64, 12], [40, 64, 40]])
        self.solve()
        self.build(self.plan())
        for _ in range(2):
            self.solve()
            self.settled(["lane"])
            for at in plants:
                self.assertEqual(read(self.capture(), at)["block"], "minecraft:air")
        self.road([], extra="remove = yes")
        self.solve()
        self.build(self.plan())
        for at in plants:
            self.assertEqual(read(self.capture(), at), read(original, at))

    def place_petals(self, registry, original, at):
        registry["blocks"]["minecraft:pink_petals"] = {
            "mod": "minecraft",
            "states": {
                "default": {"facing": "north", "flower_amount": "1"},
                "properties": {"facing": ["north", "south", "west", "east"],
                               "flower_amount": ["1", "2", "3", "4"]},
            },
            "traits": {"block_entity": False, "support": [{"direction": "down", "when": {}}]},
        }
        put(original, at, "pink_petals", facing="west", flower_amount="3")

    def lane_over_plant(self, petals=True):
        original = self.capture()
        registry = terrain.registry()
        if petals:
            self.place_petals(registry, original, (36, 65, 35))
        else:
            registry["blocks"]["minecraft:short_grass"] = {
                "mod": "minecraft",
                "states": {"default": {}, "properties": {}},
                "traits": {"block_entity": False, "support": [{"direction": "down", "when": {}}]},
            }
            put(original, (36, 65, 35), "short_grass")
        self.registry, self.snapshot = save_capture(self.site, registry, original)
        self.road([[16, 64, 40], [44, 64, 40]], 13)
        self.solve()
        self.build(self.plan())
        self.solve()
        self.settled(["lane"])
        return original

    def test_repeat_pending_sidewalk_over_short_grass(self):
        self.repeat_pending_sidewalk(petals=False)

    def test_repeat_pending_sidewalk_over_petals(self):
        self.repeat_pending_sidewalk(petals=True)

    def test_cancel_pending_sidewalk_over_short_grass(self):
        self.cancel_pending_sidewalk(petals=False)

    def test_cancel_pending_sidewalk_over_petals(self):
        self.cancel_pending_sidewalk(petals=True)

    def test_cancel_pending_sidewalk_over_grass_needs_the_indexed_lane(self):
        self.prepare_sidewalk_cancellation(petals=False)
        pending = self.payloads("lane")
        (self.site / ".ae-world/ownership").rename(self.site / "unavailable")
        (self.site / ".ae-world/history/entries").rename(self.site / "old_receipts")
        self.assertIn("builder evidence", self.solve(stop=True))
        self.assertEqual(self.payloads("lane"), pending)

    def test_cancel_pending_sidewalk_refuses_replanted_grass(self):
        self.prepare_sidewalk_cancellation(petals=False)
        pending = self.payloads("lane")
        edited = self.capture()
        put(edited, (36, 65, 35), "short_grass")
        self.save(edited)
        self.solve(stop=True)
        self.assertEqual(self.payloads("lane"), pending)

    def prepare_sidewalk_cancellation(self, petals):
        original = self.lane_over_plant(petals)
        lane = handover(self.payloads("lane")[0])
        self.road([[16, 64, 40], [44, 64, 40]], 13, "std_street")
        self.solve()
        self.solve()
        self.road([[16, 64, 40], [44, 64, 40]], 13)
        return original, lane

    def cancel_pending_sidewalk(self, petals):
        original, lane = self.prepare_sidewalk_cancellation(petals)
        plant, soil = (36, 65, 35), (36, 64, 35)
        pending = self.payloads("lane")
        snapshot = self.snapshot
        edited = self.capture()
        if petals:
            self.place_petals(terrain.registry(), edited, plant)
        else:
            put(edited, plant, "smooth_stone")
        self.save(edited)
        self.solve(stop=True)
        self.assertEqual(self.payloads("lane"), pending)
        self.snapshot = snapshot
        for _ in range(2):
            self.solve()
            cells, claims = handover(self.payloads("lane")[0])
            for at in (plant, soil):
                self.assertEqual(cells[at], lane[0][at])
                self.assertEqual(claims[at], lane[1][at])
        self.settled(["lane"])
        self.check_plant_withdrawal(original)

    def repeat_pending_sidewalk(self, petals):
        original = self.lane_over_plant(petals)
        plant, soil = (36, 65, 35), (36, 64, 35)
        before = self.capture()
        self.assertEqual(read(before, plant)["block"], "minecraft:air")
        self.assertEqual(read(before, soil)["block"], "minecraft:gray_concrete")
        self.road([[16, 64, 40], [44, 64, 40]], 13, "std_street")
        self.solve()
        first = handover(self.payloads("lane")[0])
        paving = {plant: SIDEWALK_STATE, soil: {"block": "minecraft:smooth_stone", "properties": {}}}
        for _ in range(2):
            self.solve()
            cells, claims = handover(self.payloads("lane")[0])
            self.assertEqual((cells, claims), first)
            changes = {tuple(c["at"]): c for c in planned_cells(self.plan())}
            for at in (plant, soil):
                state = read(original, at)
                self.assertEqual(claims[at], (0, (state["block"], state["properties"])))
                self.assertEqual(changes[at]["from"], read(before, at))
                self.assertEqual(changes[at]["to"], paving[at])
                self.assertEqual(local(changes[at]["owner"]["element"]), "lane")
        self.build(self.plan())
        self.solve()
        self.settled(["lane"])
        self.check_plant_withdrawal(original)

        self.road([[16, 64, 40], [44, 64, 40]], 13)
        self.solve()
        lowered = handover(self.payloads("lane")[0])
        self.solve()
        self.assertEqual(handover(self.payloads("lane")[0]), lowered)
        self.build(self.plan())
        self.solve()
        self.settled(["lane"])
        self.check_plant_withdrawal(original)

    def test_pending_sidewalk_needs_vacant_air_and_the_indexed_predecessor(self):
        self.lane_over_plant()
        self.road([[16, 64, 40], [44, 64, 40]], 13, "std_street")
        self.solve()
        pending = self.payloads("lane")
        snapshot = self.snapshot
        for at, block in (((36, 65, 35), "oak_planks"),
                          ((36, 65, 35), "smooth_stone"),
                          ((36, 64, 35), "oak_planks"),
                          ((36, 64, 35), "smooth_stone")):
            with self.subTest(at=at, block=block):
                edited = self.capture()
                put(edited, at, block)
                self.save(edited)
                self.solve(stop=True)
                self.assertEqual(self.payloads("lane"), pending)
                self.snapshot = snapshot
        edited = self.capture()
        put(edited, (36, 65, 35), "pink_petals", facing="west", flower_amount="3")
        self.save(edited)
        self.solve(stop=True)
        self.assertEqual(self.payloads("lane"), pending)
        self.snapshot = snapshot
        guard = self.site / "roads" / "guard.ae"
        guard.write_text("protection lawn { box = { min = [36,65,35] max = [36,65,35] } }\n")
        self.assertIn("protection", self.solve(stop=True))
        self.assertEqual(self.payloads("lane"), pending)
        guard.unlink()
        (self.site / ".ae-world/ownership").rename(self.site / "unavailable")
        (self.site / ".ae-world/history/entries").rename(self.site / "old_receipts")
        self.assertIn("builder evidence", self.solve(stop=True))
        self.assertEqual(self.payloads("lane"), pending)

    def test_raising_and_lowering_a_sidewalk_keeps_petals_and_soil(self):
        original = self.lane_over_plant()
        plant, soil = (36, 65, 35), (36, 64, 35)
        petals = ("minecraft:pink_petals", {"facing": "west", "flower_amount": "3"})
        ground = read(original, soil)
        held = {plant: (0, petals), soil: (0, (ground["block"], ground["properties"]))}
        air = ("minecraft:air", {})
        walk = ("minecraft:smooth_stone", {})
        lane = ("minecraft:gray_concrete", {})
        cells, claims = handover(self.payloads("lane")[0])
        self.assertEqual(cells[plant], (1, air, air))
        self.assertEqual({at: claims[at] for at in held}, held)
        self.check_plant_withdrawal(original)

        for _ in range(2):
            for kind, upper, lower in (
                    ("std_street", (0, air, SIDEWALK), (0, lane, walk)),
                    ("std_lane", (1, SIDEWALK, air), (0, walk, lane))):
                self.road([[16, 64, 40], [44, 64, 40]], 13, kind)
                self.solve()
                cells, claims = handover(self.payloads("lane")[0])
                self.assertEqual(cells[plant], upper)
                self.assertEqual(cells[soil], lower)
                self.assertEqual({at: claims[at] for at in held}, held)
                self.build(self.plan())
                self.solve()
                self.settled(["lane"])
                cells, claims = handover(self.payloads("lane")[0])
                self.assertEqual(cells[plant], (upper[0], upper[2], upper[2]))
                self.assertEqual(cells[soil], (0, lower[2], lower[2]))
                self.assertEqual({at: claims[at] for at in held}, held)
                self.check_plant_withdrawal(original)

    def check_plant_withdrawal(self, original):
        """Withdraw on a copy of the applied site so the next edit keeps the same receipts."""
        site, snapshot = self.site, self.snapshot
        with tempfile.TemporaryDirectory(prefix="roadways-petals-") as folder:
            self.site = Path(folder).resolve()
            try:
                shutil.copytree(site, self.site, dirs_exist_ok=True)
                self.road([], extra="remove = yes")
                self.solve()
                self.build(self.plan())
                self.assertEqual(self.capture()["chunks"], original["chunks"])
            finally:
                self.site, self.snapshot = site, snapshot

    def test_raising_a_sidewalk_over_petals_needs_its_live_paving_and_clear(self):
        self.lane_over_plant()
        self.road([[16, 64, 40], [44, 64, 40]], 13, "std_street")
        guard = self.site / "roads" / "guard.ae"
        guard.write_text("protection lawn { box = { min = [36,65,35] max = [36,65,35] } }\n")
        self.assertIn("protection", self.solve(stop=True))
        guard.unlink()

        snapshot = self.snapshot
        edited = self.capture()
        put(edited, (36, 65, 35), "oak_planks")
        self.save(edited)
        self.assertIn("minecraft:oak_planks", self.solve(stop=True))
        self.snapshot = snapshot
        (self.site / ".ae-world/ownership").rename(self.site / "unavailable")
        (self.site / ".ae-world/history/entries").rename(self.site / "old_receipts")
        self.assertIn("builder evidence", self.solve(stop=True))

    def planted_rise(self, petals=False):
        """Build a level lane, then raise it into the plant it cleared."""
        registry = terrain.registry()
        registry["blocks"]["minecraft:grass"] = registry["blocks"]["minecraft:air"]
        original = self.capture()
        if petals:
            self.place_petals(registry, original, (40, 65, 35))
        else:
            put(original, (40, 65, 35), "grass")
        self.registry, self.snapshot = save_capture(self.site, registry, original)
        self.road([[40, 64, 12], [40, 64, 40]])
        self.solve()
        self.build(self.plan())
        self.road([[40, 65, 12], [40, 65, 40]])
        return original

    def test_raise_into_a_plant_clear_and_return_its_soil(self):
        self.raise_into_plant_clear(petals=False)

    def test_raise_into_a_petal_clear_and_return_its_soil(self):
        self.raise_into_plant_clear(petals=True)

    def raise_into_plant_clear(self, petals):
        original = self.planted_rise(petals)
        plant, soil = (40, 65, 35), (40, 64, 35)
        cells, claims = handover(self.payloads("lane")[0])
        state = read(original, plant)
        predecessor = (state["block"], state["properties"])
        self.assertEqual(cells[plant], (1, predecessor, ("minecraft:air", {})))
        self.assertEqual(claims[plant], (0, predecessor))
        self.solve()
        raised, held = handover(self.payloads("lane")[0])
        self.assertEqual(raised[plant], (0, ("minecraft:air", {}), cells[soil][2]))
        self.assertEqual(raised[soil], (2, cells[soil][2], ("minecraft:dirt", {})))
        self.assertEqual(held[plant], claims[plant])
        self.assertEqual(held[soil], (1, claims[soil][1]))
        self.build(self.plan())
        self.assertEqual(read(self.capture(), soil), {"block": "minecraft:dirt", "properties": {}})
        self.solve()
        self.settled(["lane"])

        self.road([[40, 64, 12], [40, 64, 40]])
        self.solve()
        descended, held = handover(self.payloads("lane")[0])
        self.assertEqual(descended[plant], (1, cells[soil][2], ("minecraft:air", {})))
        self.assertEqual(held[plant], claims[plant])
        self.assertEqual(held[soil], claims[soil])
        self.build(self.plan())
        self.road([[40, 65, 12], [40, 65, 40]])
        self.solve()
        self.build(self.plan())
        self.solve()
        self.settled(["lane"])
        self.road([], extra="remove = yes")
        self.solve()
        self.build(self.plan())
        self.assertEqual(self.capture()["chunks"], original["chunks"])

    def test_raising_into_a_plant_clear_needs_its_live_base(self):
        self.planted_rise()
        (self.site / ".ae-world/ownership").rename(self.site / "unavailable")
        (self.site / ".ae-world/history/entries").rename(self.site / "old_receipts")
        self.assertIn("builder evidence", self.solve(stop=True))

    def test_a_player_block_stops_the_rise_into_a_plant_clear(self):
        self.planted_rise()
        capture = self.capture()
        put(capture, (40, 65, 35), "oak_planks")
        self.save(capture)
        self.assertIn("minecraft:oak_planks", self.solve(stop=True))

    def test_unbuilt_mouth_moves_across_standing_grass(self):
        original = self.build_planted_walk(moving=True, applied=False, both=True)
        self.solve()
        self.solve("west")
        self.build(self.plan())
        self.assertEqual(read(self.capture(), (37, 65, 35)), SIDEWALK_STATE)
        self.road([], extra="remove = yes")
        self.road([], name="west", extra="remove = yes")
        self.stale(["lane", "west"])
        self.build(self.plan())
        self.assertEqual(read(self.capture(), (37, 65, 35)), read(original, (37, 65, 35)))

    def test_plain_lane_passes_its_plant_to_a_new_keeper(self):
        registry = terrain.registry()
        registry["blocks"]["minecraft:grass"] = registry["blocks"]["minecraft:air"]
        original = self.capture()
        at = (40, 65, 35)
        put(original, at, "grass")
        self.registry, self.snapshot = save_capture(self.site, registry, original)
        line = [[40, 64, 12], [40, 64, 40]]
        self.road(line)
        self.solve()
        self.build(self.plan())
        self.road([], extra="remove = yes")
        self.road(line, name="west")
        self.solve("west")
        self.solve()
        self.solve("west")
        self.settled(["lane", "west"])
        cells, claims = handover(self.payloads("west")[0])
        self.assertEqual(cells[at][0], 1)
        self.assertEqual(claims[at], (0, ("minecraft:grass", {})))
        self.road([], name="west", extra="remove = yes")
        self.stale(["lane", "west"])
        self.build(self.plan(["lane"]))
        self.assertEqual(read(self.capture(), at), read(original, at))

    def test_a_player_block_over_the_lane_stops_the_plant_clear(self):
        self.build_planted_walk()
        capture = self.capture()
        put(capture, (46, 65, 35), "oak_planks")
        self.save(capture)
        self.assertIn("minecraft:oak_planks", self.solve("west", stop=True))
        self.assertIn("minecraft:oak_planks", self.solve(stop=True))

    def test_an_unindexed_walk_cannot_be_cleared_for_a_lane(self):
        self.build_planted_walk()
        (self.site / ".ae-world/ownership").rename(self.site / "unavailable")
        (self.site / ".ae-world/history/entries").rename(self.site / "old_receipts")
        self.assertIn("builder evidence", self.solve("west", stop=True))
        self.assertIn("builder evidence", self.solve(stop=True))

    def test_a_protected_plant_cannot_be_cleared_or_returned(self):
        self.build_planted_walk()
        (self.site / "roads" / "guard.ae").write_text(
            "protection lawn { box = { min = [46,65,35] max = [46,65,35] } }\n")
        self.assertIn("protection", self.solve("west", stop=True))
        (self.site / "roads" / "lane.ae").unlink()
        self.road([], name="west", extra="remove = yes")
        self.assertIn("protection", self.solve("west", stop=True))

    def test_handover_in_both_orders_with_an_unapplied_move(self):
        self.street_and_lane()
        self.road([[46, 65, 12], [46, 65, 40]])
        self.solve("west")
        self.solve("lane")
        self.plan()
        self.road([[52, 65, 12], [52, 65, 40]])
        self.solve("lane")
        self.solve("west")
        self.build(self.plan())
        capture = self.capture()
        self.assertEqual(read(capture, (40, 66, 34)), SIDEWALK_STATE)
        self.assertEqual(read(capture, (46, 66, 34)), SIDEWALK_STATE)
        self.assertEqual(read(capture, (52, 66, 34))["block"], "minecraft:air")

    def test_rolled_back_lane_needs_its_design_and_saved_files_together(self):
        line = [[12, 65, 20], [32, 65, 20]]
        self.road(line)
        self.solve()
        self.build(self.plan())
        self.solve()
        self.settled(["lane"])
        # Restore the first build's world and ownership while leaving the moved road's files.
        before = self.site / "before"
        original = self.snapshot
        for name in ("roads/data", ".ae-world/bindings", ".ae-world/ownership", ".ae-world/history/entries"):
            shutil.copytree(self.site / name, before / name)
        self.road([[12, 65, 21], [32, 65, 21]])
        self.solve()
        self.build(self.plan())
        self.solve()
        self.settled(["lane"])
        self.snapshot = original
        for name in (".ae-world/ownership", ".ae-world/history/entries"):
            (self.site / name).rename(self.site / ("moved_" + Path(name).name))
            (before / name).rename(self.site / name)
        self.road(line)
        moved = self.payloads("lane")
        reason = self.solve(stop=True)
        self.assertIn("own block from an earlier build", reason)
        self.assertIn("restore the design and the saved files under data/ together", reason)
        self.assertEqual(moved, self.payloads("lane"))

        (self.site / "roads" / "data").rename(self.site / "moved")
        (before / "roads/data").rename(self.site / "roads/data")
        (self.site / ".ae-world/bindings").rename(self.site / "moved_bindings")
        (before / ".ae-world/bindings").rename(self.site / ".ae-world/bindings")
        self.solve()
        self.settled(["lane"])

    def test_handover_refuses_a_player_block(self):
        self.street_and_lane()
        capture = self.capture()
        put(capture, (46, 65, 34), "oak_planks")
        self.save(capture)
        self.road([[46, 65, 12], [46, 65, 40]])
        before = self.payloads("west")
        reason = self.solve(stop=True)
        self.assertIn("minecraft:oak_planks", reason)
        self.assertNotIn("saved files under data/", reason)
        self.assertEqual(before, self.payloads("west"))
        self.assertEqual(read(self.capture(), (46, 65, 34))["block"], "minecraft:oak_planks")

    def test_handover_refuses_missing_builder_evidence(self):
        self.street_and_lane()
        self.road([[46, 65, 12], [46, 65, 40]])
        before = self.payloads("west")
        # Receipts naming a missing index must trigger the Engine's own refusal.
        (self.site / ".ae-world/ownership").rename(self.site / "unavailable")
        event = run(self.ae, self.site, "solve", "lane", "--component", "roadways",
                    "--solver", "road", *self.inputs, expect=1)[-1]
        self.assertIsNone(event["result"], event)
        self.assertIn(("AE5003", "inconsistent"),
                      [(f["code"], f["cause"]) for f in event["findings"]], event)
        self.assertEqual(before, self.payloads("west"))

        # An imported capture with neither the ownership index nor receipts reaches the worker.
        (self.site / ".ae-world/history/entries").rename(self.site / "old_receipts")
        self.assertIn("builder evidence", self.solve(stop=True))
        self.assertEqual(before, self.payloads("west"))

    def test_third_road_takes_the_same_block_twice(self):
        self.road([[16, 65, 40], [64, 65, 40]], 13, "std_street", name="west")
        self.solve("west")
        self.build(self.plan())
        self.road([[40, 65, 12], [40, 65, 40]])
        self.solve()
        self.solve("west")
        self.build(self.plan())
        kit = self.site / "roads" / "data/kits/north.aekit"
        kit.parent.mkdir(parents=True)
        plain = (Path(__file__).resolve().parents[1] / "library/data/kits/plain.aekit").read_text()
        kit.write_text(plain.replace("minecraft:gray_concrete", "minecraft:stone_bricks"))
        self.road([[40, 65, 12], [40, 65, 40]], 7, "std_ramp", name="north",
                  extra='kit = "kits/north.aekit"')
        self.stale(["lane", "north", "west"])
        self.check_handover("west", "north", (40, 65, 34))
        self.solve("north")
        self.build(self.plan(["lane", "west"]))
        self.assertEqual(read(self.capture(), (40, 65, 34))["block"], "minecraft:stone_bricks")
        self.road([], name="north", extra="remove = yes")
        self.stale(["lane", "north", "west"])
        path = self.plan(["north"])
        # The ramp outranked the street's drive and curbs. The remaining lane loses both.
        west = [cell for cell in planned_cells(path)
                if cell.get("owner") and local(cell["owner"]["element"]) == "west" and cell["kind"] != "confirm"]
        actual = [(tuple(cell["at"]), cell["from"]["block"], cell["to"]["block"]) for cell in west]
        expected = [
            ((x, 65, z), "minecraft:stone_bricks", "minecraft:gray_concrete")
            for x in range(38, 43) for z in range(37, 41)
        ]
        expected.extend(
            ((x, 65, 36), "minecraft:light_gray_concrete", "minecraft:polished_andesite")
            for x in (37, 43)
        )
        self.assertCountEqual(actual, expected)
        self.build(path)
        self.assertEqual(read(self.capture(), (40, 65, 34))["block"], "minecraft:gray_concrete")

    def test_shared_plant_clear_returns_to_first_keeper(self):
        self.return_shared_plant("std_lane", ["west"])

    def test_raised_rail_and_plant_are_returned_by_the_first_keeper(self):
        (self.site / "roads" / "border.ae").write_text(
            "road_type border { strips = ["
            "{ name = rail use = edge width = 1 up = 1 paint = railing }, "
            "{ name = lane use = drive paint = asphalt }, "
            "{ name = path use = walk width = 1 up = 1 paint = sidewalk }] }\n")
        self.return_shared_plant("border", [])

    def test_unbuilt_plant_clear_lane_first(self):
        self.return_shared_plant("std_lane", [], ["lane", "west"])

    def test_unbuilt_plant_clear_keeper_first(self):
        self.return_shared_plant("std_lane", [], ["west", "lane"])

    def test_unbuilt_plant_clear_repeated_before_apply(self):
        self.return_shared_plant("std_lane", [], ["west", "lane", "lane"])

    def test_unbuilt_plant_clear_repeated_after_keeper(self):
        self.return_shared_plant("std_lane", [], ["lane", "west", "lane"])

    def test_keeper_leaves_after_the_winner_builds_both_halves(self):
        self.return_shared_plant("std_lane", [], ["west", "lane"], keeper_leaves_first=True)

    def return_shared_plant(self, kind, warnings, unbuilt_order=None, keeper_leaves_first=False):
        capture = self.capture()
        put(capture, (40, 65, 37), "tall_grass", half="lower")
        put(capture, (40, 66, 37), "tall_grass", half="upper")
        self.save(capture)
        self.road([[16, 65, 40], [64, 65, 40]], 7, kind, name="west")
        self.solve("west")
        if not unbuilt_order:
            self.build(self.plan())
        self.road([[40, 65, 12], [40, 65, 40]])
        for name in unbuilt_order or ["lane", "west"]:
            self.solve(name)
        self.build(self.plan(warnings))
        self.assertEqual(read(self.capture(), (40, 66, 37))["block"], "minecraft:air")
        self.road([], name="west", extra="remove = yes")
        if keeper_leaves_first:
            self.solve("lane")
            self.solve("west")
            self.solve("lane")
            for at, paint in [((40, 65, 37), "gray_concrete"), ((40, 66, 37), "air")]:
                self.check_successor("west", "lane", at, read(capture, at), paint, paint)
            self.build(self.checked_plan())
        self.road([], extra="remove = yes")
        self.stale(["lane", "west"])
        self.build(self.plan(["west"] if keeper_leaves_first else []))
        for height in (65, 66):
            self.assertEqual(read(self.capture(), (40, height, 37)), read(capture, (40, height, 37)))

    def adopt_unchanged_lane(self):
        """West holds the original ground but has only confirmed lane's 147 blocks."""
        line = [[16, 65, 20], [36, 65, 20]]
        self.road(line)
        self.solve()
        self.build(self.plan())
        self.road(line, extra="remove = yes")
        self.road(line, name="west")
        self.solve("west")
        self.solve()
        self.solve("west")
        self.settled(["lane", "west"])
        _, claims = handover(self.payloads("west")[0])
        self.assertEqual(claims[20, 65, 20], (0, ("minecraft:air", {})))

    def test_unchanged_adoption_alone_cannot_release_the_original_builder(self):
        self.adopt_unchanged_lane()
        self.archive("lane")
        self.stale(["west"])
        self.check_still_built("lane", 147)

    def test_unchanged_adoption_survives_removal_of_the_old_name(self):
        self.adopt_unchanged_lane()
        # Give the successor its own indexed writes before releasing the original builder.
        self.road([[16, 65, 20], [37, 65, 20]], name="west")
        self.solve("west")
        self.solve()
        path = self.plan(["lane"])
        writes = [c for c in planned_cells(path) if c["kind"] != "confirm"]
        self.assertCountEqual([tuple(c["at"]) for c in writes], [(37, 65, z) for z in range(17, 24)])
        self.assertTrue(all(local(c["owner"]["element"]) == "west" for c in writes))
        self.build(path)
        self.stale(["west"])
        self.settled(["lane", "west"])
        self.archive("lane")
        self.check_release(["west"], ["lane"])
        self.road([[16, 65, 30], [36, 65, 30]], name="west")
        self.solve("west")
        self.build(self.plan())
        capture = self.capture()
        for x in range(16, 38):
            for z in range(17, 24):
                self.assertEqual(read(capture, (x, 65, z))["block"], "minecraft:air")

    def climbing_ground(self, plants):
        registry = terrain.registry()
        original = self.capture()
        for index, chunk in enumerate(original["chunks"]):
            if chunk["chunk"] == [2, 2]:
                original["chunks"][index] = terrain.chunk(
                    2, 2, lambda x, z: (66 if 34 <= x <= 40 and 34 <= z <= 38 else 64, None))
        for at, block in plants.items():
            registry["blocks"]["minecraft:" + block] = registry["blocks"]["minecraft:air"]
            put(original, at, block)
        self.registry, self.snapshot = save_capture(self.site, registry, original)
        (self.site / "roads" / "grade.ae").write_text(
            "earthwork grade { areas = [{ box = { min = [5,48,23] max = [58,84,56] } }] "
            "cut_slope = 1 fill_slope = 2 replant = none fits = [lane] }\n")
        return original

    def test_climbing_street_keeps_plants_above_the_curb_and_walk_steps(self):
        plants = {(22, 65, 36): "grass", (36, 67, 35): "azure_bluet"}
        original = self.climbing_ground(plants)
        line = [[16, 63, 40], [44, 65, 40]]
        names = ["lane", "grade"]

        def check_held():
            cells, claims = handover(self.payloads("lane")[0])
            for (x, y, z), block in plants.items():
                self.assertEqual(claims[x, y, z], (0, ("minecraft:" + block, {})))
                self.assertEqual(cells[x, y, z][2], ("minecraft:air", {}))
                self.assertEqual(cells[x, y - 1, z][2][0], "minecraft:polished_andesite_slab")
            return cells, claims

        self.road(line, 13, self.full_height_walk())
        self.stale(names)
        first = check_held()
        self.road(line, 13, "full", extra="max_grade = 1/7")
        self.stale(names)
        self.assertEqual(check_held(), first)
        self.build(self.plan())
        self.stale(names)
        check_held()
        self.settled(names)

        self.road(line, 11, "full")
        self.stale(names)
        _, claims = handover(self.payloads("lane")[0])
        for at, block in plants.items():
            self.assertEqual(claims[at], (0, ("minecraft:" + block, {})))
        self.build(self.plan())
        self.road(line, 11, "full", extra="remove = yes")
        self.stale(names)
        cells, claims = handover(self.payloads("lane")[0], allow_removed=True)
        for at, block in plants.items():
            self.assertEqual(claims[at], (1, ("minecraft:" + block, {})))
            self.assertEqual(cells[at][2], claims[at][1])
        self.build(self.plan())
        final = self.capture()
        for at in plants:
            self.assertEqual(read(final, at), read(original, at))

    def narrow_climbing_street(self, stepped=True):
        """Give back the old curb and its grass while the fit cuts the same column."""
        plant = (36, 67, 34)
        soil = (36, 66, 34)
        plants = {plant: "grass", (36, 67, 35): "azure_bluet"}
        if stepped:
            plants[22, 65, 36] = "grass"
        original = self.climbing_ground(plants)
        line = [[16, 63, 40], [44, 65, 40]]
        names = ["lane", "grade"]
        self.road(line, 13, self.full_height_walk())
        self.stale(names)
        self.build(self.plan())
        old = self.capture()
        self.assertEqual(read(old, soil), {"block": "minecraft:polished_andesite_slab",
                                          "properties": {"type": "bottom", "waterlogged": "false"}})
        self.assertEqual(read(old, plant)["block"], "minecraft:air")

        self.road(line, 11, "full")
        self.stale(names)
        return original, old

    def test_narrow_climbing_street_before_apply(self):
        # Keep the old edge and omit the separate plant over the rising sidewalk.
        original, old = self.narrow_climbing_street(stepped=False)
        first_plan = planned_cells(self.plan())
        for _ in range(2):
            cells, claims = handover(self.payloads("lane")[0])
            for y in range(64, 68):
                at = (36, y, 34)
                state = read(original, at)
                before = read(old, at)
                self.assertEqual(claims[at], (1, (state["block"], state["properties"])))
                self.assertEqual(cells[at][1], (before["block"], before["properties"]))
                self.assertEqual(cells[at][2], claims[at][1])
            self.assertEqual(self.capture(), old)
            self.solve()
            self.stale([])
            self.assertEqual(planned_cells(self.plan()), first_plan)

    def test_narrow_climbing_street_needs_index_before_apply(self):
        self.narrow_climbing_street(stepped=False)
        (self.site / ".ae-world/ownership").rename(self.site / "unavailable")
        (self.site / ".ae-world/history/entries").rename(self.site / "old_receipts")
        self.assertIn("builder evidence", self.solve(stop=True))

    def check_owed_grass(self, original, removed=False, support=None):
        plant = (36, 67, 34)
        soil = (36, 66, 34)
        air = {"block": "minecraft:air", "properties": {}}
        detail, _, _, _, ground = self.payloads("lane")
        cells, claims = handover(detail, allow_removed=removed)
        self.assertEqual(claims[plant], (3, ("minecraft:grass", {})))
        self.assertIsNone(cells.get(plant))
        self.assertIsNone(cells.get(soil))
        self.assertIsNone(claims.get(soil))
        writes = ground_writes(ground)
        self.assertEqual(writes[plant], (read(original, plant), air, air, air))
        self.assertIsNone(writes.get(soil))
        self.assertEqual(read(self.capture(), plant), air)
        self.assertEqual(read(self.capture(), soil), air if support is None else support)

    def cut_climbing_street(self):
        original, old = self.narrow_climbing_street()
        plan = self.plan()
        changes = {tuple(cell["at"]): cell for cell in planned_cells(plan)}
        self.assertEqual(changes[36, 64, 34]["to"], read(original, (36, 66, 34)))
        self.assertEqual(changes[36, 65, 34]["kind"], "clear")
        self.assertEqual(changes[36, 66, 34]["kind"], "clear")
        self.assertEqual(changes[36, 66, 34]["from"], read(old, (36, 66, 34)))
        self.assertIsNone(changes.get((36, 67, 34)))
        self.build(plan)
        self.stale(["lane", "grade"])
        self.check_owed_grass(original)
        self.settled(["lane", "grade"])
        return original

    def test_narrow_climbing_street_keeps_owed_grass(self):
        original = self.cut_climbing_street()
        self.solve()
        self.stale(["grade"])
        self.check_owed_grass(original)
        self.settled(["lane", "grade"])
        self.road([], extra="remove = yes")
        self.stale(["lane", "grade"])
        self.check_owed_grass(original, removed=True)
        plan = self.plan()
        changes = {tuple(cell["at"]): cell for cell in planned_cells(plan)}
        self.assertEqual(changes[36, 66, 34]["to"], read(original, (36, 66, 34)))
        grass = changes[36, 67, 34]
        self.assertEqual(local(grass["owner"]["element"]), "grade")
        self.assertEqual(grass["from"], read(self.capture(), (36, 67, 34)))
        self.assertEqual(grass["to"], read(original, (36, 67, 34)))
        self.build(plan)
        self.stale(["lane", "grade"])
        self.settled(["lane", "grade"])
        self.assertEqual(self.capture()["chunks"], original["chunks"])
        self.road([[16, 63, 40], [44, 65, 40]], 13, "full")
        self.stale(["lane", "grade"])
        self.build(self.plan())
        self.stale(["lane", "grade"])
        self.settled(["lane", "grade"])
        self.assertEqual(handover(self.payloads("lane")[0])[1][36, 67, 34],
                         (0, ("minecraft:grass", {})))

    def test_climbing_street_returns_over_grass_restored_by_its_fit(self):
        plant = (36, 67, 34)
        original = self.climbing_ground({plant: "grass"})
        line = [[16, 63, 40], [44, 65, 40]]
        side = [[16, 63, 44], [44, 65, 44]]
        names = ["lane", "grade"]
        air = {"block": "minecraft:air", "properties": {}}

        def move(points, width=13, extra=""):
            self.road(points, width, self.full_height_walk(), extra=extra)
            self.stale(names)
            plan = self.plan()
            changes = [cell for cell in planned_cells(plan) if tuple(cell["at"]) == plant]
            self.build(plan)
            self.stale(names)
            self.settled(names)
            return changes

        move(line)
        move(line, 11)
        self.check_owed_grass(original)
        move(line)
        cells, claims = handover(self.payloads("lane")[0])
        self.assertEqual(claims[plant], (0, ("minecraft:grass", {})))
        self.assertEqual(cells[plant], (1, ("minecraft:air", {}), ("minecraft:air", {})))

        for cycle in range(2):
            restored, = move(side)
            if cycle == 0:
                self.assertEqual(local(restored["owner"]["element"]), "grade")
            self.assertEqual((restored["from"], restored["to"]), (air, read(original, plant)))
            self.assertEqual(read(self.capture(), plant), read(original, plant))
            for record in handover(self.payloads("lane")[0]):
                self.assertNotIn(plant, record)
            if cycle == 0:
                # The completed return keeps the old evidence without a live road claim.
                before = self.payloads("lane")
                self.assertEqual(before[3][:5], b"AERG\x06")
                self.assertEqual(ground_writes(before[-1])[plant],
                                 (read(original, plant), air, air, air))
                self.road(line, 13, "full")
                snapshot = self.snapshot
                edited = self.capture()
                put(edited, plant, "oak_planks")
                self.save(edited)
                self.assertIn("minecraft:oak_planks", self.solve(stop=True))
                self.assertEqual(self.payloads("lane"), before)
                self.snapshot = snapshot

            clear, = move(line)
            self.assertEqual((clear["kind"], clear["from"]), ("clear", read(original, plant)))
            self.assertEqual(read(self.capture(), plant), air)
            cells, claims = handover(self.payloads("lane")[0])
            self.assertEqual(cells[plant], (1, ("minecraft:air", {}), ("minecraft:air", {})))
            self.assertEqual(claims[plant], (0, ("minecraft:grass", {})))
            self.assertEqual(claims[36, 66, 34], (0, ("minecraft:grass_block", {"snowy": "false"})))

        move([], extra="remove = yes")
        self.assertEqual(self.capture()["chunks"], original["chunks"])

    def climbing_street_with_returned_grass(self, west=False):
        plant = (36, 67, 34)
        self.climbing_ground({plant: "grass"})
        line = [[16, 63, 40], [44, 65, 40]]
        side = [[16, 63, 44], [44, 65, 44]]
        names = ["lane", "grade"]
        if west:
            self.road([[16, 65, 55], [44, 65, 55]], name="west")
            grade = self.site / "roads" / "grade.ae"
            grade.write_text(grade.read_text().replace("[lane]", "[lane, west]"))
            names = ["lane", "west", "grade"]
        for step, (points, width) in enumerate(((line, 13), (line, 11), (line, 13), (side, 13))):
            self.road(points, width, self.full_height_walk())
            self.stale(names)
            self.build(self.plan(["west"] if west and step else []))
            self.stale(names)
            self.settled(names)

        before = self.payloads("lane")
        self.assertEqual(before[3][:5], b"AERG\x06")
        self.assertIn(plant, ground_writes(before[-1]))
        edited = self.capture()
        self.assertEqual(read(edited, plant)["block"], "minecraft:grass")
        return plant

    def test_removing_returned_grass_does_not_revive_the_debt(self):
        plant = self.climbing_street_with_returned_grass()
        edited = self.capture()
        put(edited, plant, "air")
        self.save(edited)
        self.stale(["lane", "grade"])
        self.settled(["lane", "grade"])
        after = self.payloads("lane")
        for record in handover(after[0]):
            self.assertNotIn(plant, record)
        self.assertNotIn(plant, ground_writes(after[-1]))
        self.assertEqual(after[3][:5], b"AERG\x02")
        self.assertEqual(read(self.capture(), plant)["block"], "minecraft:air")

    def test_paving_over_vacant_former_grass_uses_the_new_air_guard(self):
        plant = self.climbing_street_with_returned_grass()
        edited = self.capture()
        put(edited, plant, "air")
        self.save(edited)
        self.road([[16, 67, 34], [44, 67, 34]])
        self.stale(["lane", "grade"])
        cells, claims = handover(self.payloads("lane")[0])
        self.assertEqual(cells[plant][:2], (0, ("minecraft:air", {})))
        self.assertEqual(claims[plant], (0, ("minecraft:air", {})))
        self.build(self.plan())
        self.stale(["lane", "grade"])
        self.settled(["lane", "grade"])
        self.assertEqual(read(self.capture(), plant)["block"], cells[plant][2][0])
        self.road([], extra="remove = yes")
        self.stale(["lane", "grade"])
        self.build(self.plan())
        self.stale(["lane", "grade"])
        self.settled(["lane", "grade"])
        self.assertEqual(read(self.capture(), plant)["block"], "minecraft:air")

    def test_withdrawing_a_road_does_not_pass_returned_grass_to_a_peer(self):
        plant = self.climbing_street_with_returned_grass(west=True)
        self.road([[16, 67, 34], [44, 67, 34]], name="west")
        self.road([], extra="remove = yes")
        self.solve()
        after = self.payloads("lane")
        self.assertNotIn(plant, ground_writes(after[-1]))
        self.assertNotEqual(after[3][:5], b"AERG\x06")
        self.assertIn("minecraft:grass at (36, 67, 34), built by grade",
                      self.solve("west", stop=True))
        self.assertEqual(self.payloads("lane"), after)

    def test_narrow_climbing_street_does_not_float_grass_over_another_cut(self):
        self.cut_climbing_street()
        self.repeat_soil_cut()
        self.stale([])
        self.settled(["lane", "grade"])

    def test_repeated_cut_rejects_a_changed_fitted_surface(self):
        self.cut_climbing_street()
        self.repeat_soil_cut()
        before = self.payloads("lane")
        current = self.capture()
        put(current, (36, 64, 34), "dirt")
        self.save(current)
        self.assertIn("builder evidence", self.solve(stop=True))
        self.assertEqual(self.payloads("lane"), before)

    def repeat_soil_cut(self):
        plant = (36, 67, 34)
        soil = (36, 66, 34)
        current = self.capture()
        put(current, soil, "grass_block", snowy="false")
        self.save(current)
        self.stale(["lane", "grade"])
        # Another cleared cell shows the cut ran. The matching soil stays in place.
        self.assertFalse(planned_cells(self.plan(["lane", "grade"])))
        self.assertEqual(read(self.capture(), soil), read(current, soil))
        self.assertEqual(read(self.capture(), plant), {"block": "minecraft:air", "properties": {}})
        cells, claims = handover(self.payloads("lane")[0])
        self.assertEqual(cells[plant], (2, ("minecraft:air", {}), ("minecraft:grass", {})))
        self.assertEqual(claims[plant], (1, ("minecraft:grass", {})))
        self.assertNotIn(soil, cells)
        self.assertNotIn(soil, claims)
        self.assertNotIn(soil, ground_writes(self.payloads("lane")[-1]))

    def test_narrow_climbing_street_rejects_replaced_paving(self):
        _, old = self.narrow_climbing_street(stepped=False)
        put(old, (36, 66, 34), "bricks")
        self.save(old)
        before = self.payloads("lane")
        self.assertIn("builder evidence", self.solve(stop=True))
        self.assertEqual(self.payloads("lane"), before)

    def test_narrow_climbing_street_recognizes_dirt_but_grade_guards_its_soil(self):
        self.cut_climbing_street()
        current = self.capture()
        soil = (36, 66, 34)
        plant = (36, 67, 34)
        put(current, soil, "dirt")
        self.save(current)
        self.solve()
        cells, claims = handover(self.payloads("lane")[0])
        self.assertEqual(claims[plant], (1, ("minecraft:grass", {})))
        self.assertEqual(cells[plant], (2, ("minecraft:air", {}), ("minecraft:grass", {})))
        self.assertIsNone(cells.get(soil))
        self.assertIsNone(claims.get(soil))
        # The earthwork has a separate guard on the soil. It must refuse the changed block.
        self.assertIn("minecraft:dirt", self.refused_grade())

    def refused_grade(self):
        refusal = run(self.ae, self.site, "solve", "grade", "--component", "earthworks",
                      "--solver", "earthwork", *self.inputs, expect=1)[-1]["result"]
        self.assertEqual(refusal["outcome"], "stopped")
        self.assertIsNone(refusal["edit"])
        return refusal["report"]["summary"]

    def test_narrow_climbing_street_refuses_stone_as_support_for_owed_grass(self):
        original = self.cut_climbing_street()
        current = self.capture()
        put(current, (36, 66, 34), "stone")
        self.save(current)
        self.solve()
        self.check_owed_grass(original, support=read(current, (36, 66, 34)))

    def test_narrow_climbing_street_keeps_player_block(self):
        original = self.cut_climbing_street()
        plant = (36, 67, 34)
        current = self.capture()
        put(current, plant, "bricks")
        self.save(current)
        self.solve()
        self.assertIn("minecraft:bricks", self.refused_grade())
        self.assertEqual(read(self.capture(), plant), read(current, plant))
        self.assertEqual(ground_writes(self.payloads("lane")[-1])[plant][0], read(original, plant))
        self.assertIsNone(handover(self.payloads("lane")[0])[1].get(plant))
        put(current, plant, "air")
        self.save(current)
        self.stale(["lane", "grade"])
        self.check_owed_grass(original)
        self.settled(["lane", "grade"])

    def curb_rise(self, plants):
        """On a width 15 street the curb at z = 35 is one block below the raised soil."""
        original = self.capture()
        for index, chunk in enumerate(original["chunks"]):
            if chunk["chunk"] == [2, 2]:
                original["chunks"][index] = terrain.chunk(
                    2, 2, lambda x, z: (65 if z == 35 and x in plants else 64, None))
        registry = terrain.registry()
        for x, plant in plants.items():
            if plant is None:
                continue
            registry["blocks"]["minecraft:" + plant] = registry["blocks"]["minecraft:air"]
            put(original, (x, 66, 35), plant)
        self.registry, self.snapshot = save_capture(self.site, registry, original)
        return original

    def test_fresh_street_cannot_bury_a_curb_under_planted_soil_without_a_fit(self):
        original = self.curb_rise({36: "grass"})
        self.road([[16, 64, 40], [44, 64, 40]], 15, "std_street")
        for _ in range(2):
            reason = self.solve(stop=True)
            self.assertIn("minecraft:grass_block covers the road at (36, 65, 35)", reason)
            self.assertIn("Fit an earthwork", reason)
            self.assertEqual(read(self.capture(), (36, 66, 35)), read(original, (36, 66, 35)))

    def test_shared_curb_cannot_be_buried_by_returned_soil(self):
        for keeper, winner in permutations(("west", "east")):
            for order in permutations((keeper, winner)):
                with self.subTest(keeper=keeper, order=order):
                    self.setUp()
                    original = self.curb_rise({36: "grass", 38: "azure_bluet"})
                    self.shared_curb(keeper, winner)
                    before = self.payloads(keeper)
                    built = self.capture()
                    for name in order:
                        reason = self.solve(name, stop=True)
                        self.assertIn("minecraft:grass_block covers the road at (36, 65, 35)", reason)
                        self.assertIn("Fit an earthwork", reason)
                        self.assertEqual(self.payloads(keeper), before)
                        self.assertEqual(self.capture()["chunks"], built["chunks"])
                    self.road([], name=keeper, extra="remove = yes")
                    (self.site / "roads" / (winner + ".ae")).unlink()
                    self.solve(keeper)
                    self.build(self.plan())
                    self.assertEqual(self.capture()["chunks"], original["chunks"])

    def shared_curb(self, keeper, winner):
        """The wider street's curb wins the column formerly occupied by a raised walk."""
        line = [[16, 64, 40], [44, 64, 40]]
        self.road(line, 13, "std_street", name=keeper)
        self.solve(keeper)
        self.build(self.plan())
        self.assertEqual(read(self.capture(), (36, 65, 35)), SIDEWALK_STATE)
        self.road(line, 15, "std_street", name=winner)

    def test_repainted_walk_cannot_bury_a_shared_curb(self):
        line = [[16, 64, 40], [44, 64, 40]]
        for widened in ("east", "west"):
            for order in permutations(("east", "west")):
                with self.subTest(widened=widened, order=order):
                    self.setUp()
                    self.curb_rise({36: None})
                    self.road(line, 13, self.full_height_walk(), name="west")
                    self.solve("west")
                    self.build(self.plan())
                    kit = self.site / "roads" / "data/kits/other.aekit"
                    kit.parent.mkdir(parents=True, exist_ok=True)
                    plain = (ROOT / "library/data/kits/plain.aekit").read_text()
                    kit.write_text(plain.replace('minecraft:smooth_stone"', 'minecraft:stone_bricks"'))
                    extra = 'kit = "kits/other.aekit"'
                    self.road(line, 13, "full", name="east", extra=extra)
                    self.solve("east")
                    self.solve("west")
                    self.build(self.plan(["west"]))
                    self.assertEqual(read(self.capture(), (36, 65, 35))["block"], "minecraft:stone_bricks")
                    self.road(line, 15, "std_street", name=widened, extra=extra if widened == "east" else "")
                    for name in order:
                        # When west widens, it owns both the curb and the returning soil.
                        if widened == "west" and name == "east":
                            self.assertIn("Check the handover with west", self.solve(name))
                            continue
                        reason = self.solve(name, stop=True)
                        self.assertIn("minecraft:grass_block covers the road at (36, 65, 35)", reason)

    def test_unbuilt_shared_curb_leaves_the_original_soil_to_its_fit(self):
        line = [[16, 64, 40], [44, 64, 40]]
        for order in permutations(("west", "east")):
            with self.subTest(order=order):
                self.setUp()
                self.curb_rise({36: None})
                self.road(line, 13, "std_street", name="west")
                self.solve("west")
                self.road(line, 15, "std_street", name="east")
                self.fit_shared_curb()
                for name in order:
                    self.assertIn("Needs an earthwork.", self.solve(name))
                self.stale(["grade"])
                self.build(self.plan(["west"]))
                self.assertEqual(read(self.capture(), (36, 64, 35))["block"], "minecraft:polished_andesite")
                self.assertEqual(read(self.capture(), (36, 65, 35))["block"], "minecraft:air")

    def test_shared_curb_with_clear_air_above_it(self):
        original = self.capture()
        self.shared_curb("west", "east")
        names = ["east", "west"]
        self.stale(names)
        self.build(self.plan())
        self.assertEqual(read(self.capture(), (36, 64, 35))["block"], "minecraft:polished_andesite")
        self.assertEqual(read(self.capture(), (36, 65, 35))["block"], "minecraft:air")
        self.stale(names)
        self.settled(names)
        for name in names:
            self.road([], name=name, extra="remove = yes")
        self.stale(names)
        self.build(self.plan())
        self.assertEqual(self.capture()["chunks"], original["chunks"])

    def fit_shared_curb(self):
        (self.site / "roads" / "grade.ae").write_text(
            "earthwork grade { areas = [{ box = { min = [5,48,23] max = [58,84,56] } }] "
            "cut_slope = 1 fill_slope = 2 replant = none fits = [west, east] }\n")

    def test_fitted_shared_curb_calls_out_the_returned_soil(self):
        original = self.curb_rise({36: None})
        self.shared_curb("west", "east")
        self.fit_shared_curb()
        names = ["east", "west", "grade"]
        for name in names[:2]:
            summary = self.solve(name)
            self.assertIn("Needs an earthwork.", summary)
            self.assertIn("(36, 65, 35)", summary)
            self.assertIn("Check the plan for blocks left above the deck.", summary)
        self.stale(["grade"])
        self.build(self.plan())
        self.assertEqual(read(self.capture(), (36, 65, 35))["block"], "minecraft:air")
        self.stale(names)
        self.settled(names)
        for name in names[:2]:
            self.road([], name=name, extra="remove = yes")
        self.stale(names)
        self.build(self.plan())
        self.assertEqual(self.capture()["chunks"], original["chunks"])

    def test_a_flower_over_a_gap_above_the_curb_stays_on_its_soil(self):
        original = self.capture()
        registry = terrain.registry()
        for x in (36, 38, 40):
            put(original, (x, 66, 35), "grass_block", snowy="false")
        for x, plant in [(36, "azure_bluet"), (38, "flowering_azalea")]:
            registry["blocks"]["minecraft:" + plant] = registry["blocks"]["minecraft:air"]
            put(original, (x, 67, 35), plant)
        registry["blocks"]["minecraft:oak_sapling"] = {
            "mod": "minecraft", "traits": {"block_entity": False},
            "states": {"default": {"stage": "0"}, "properties": {"stage": ["0", "1"]}},
        }
        put(original, (40, 67, 35), "oak_sapling", stage="0")
        self.registry, self.snapshot = save_capture(self.site, registry, original)
        self.road([[16, 64, 40], [44, 64, 40]], 15, "std_street")
        self.solve()
        cells, claims = handover(self.payloads("lane")[0])
        for x in (36, 38, 40):
            for y in (66, 67):
                self.assertIsNone(cells.get((x, y, 35)))
                self.assertIsNone(claims.get((x, y, 35)))
        self.build(self.plan())
        self.solve()
        self.settled(["lane"])
        self.road([], extra="remove = yes")
        self.solve()
        self.build(self.plan())
        self.assertEqual(self.capture()["chunks"], original["chunks"])

    def test_standing_plants_keep_rock_and_site_declared_support_above_a_curb(self):
        registry = terrain.registry()
        registry["blocks"]["minecraft:moss_block"] = registry["blocks"]["minecraft:stone"]
        (self.site / "roads" / "ground.ae").write_text(
            'settings earthworks { extra_natural = [{ block = "minecraft:moss_block" }] }\n')
        original = self.capture()
        for x, substrate, plant in [(36, "stone", "brown_mushroom"), (38, "moss_block", "azure_bluet")]:
            registry["blocks"]["minecraft:" + plant] = registry["blocks"]["minecraft:air"]
            put(original, (x, 66, 35), substrate)
            put(original, (x, 67, 35), plant)
        put(original, (40, 66, 35), "stone")
        for y, half in [(67, "lower"), (68, "upper")]:
            put(original, (40, y, 35), "tall_grass", half=half)
        self.registry, self.snapshot = save_capture(self.site, registry, original)
        self.road([[16, 64, 40], [44, 64, 40]], 15, "std_street")
        self.solve()
        cells, claims = handover(self.payloads("lane")[0])
        for x in (36, 38, 40):
            for y in (66, 67, 68):
                self.assertIsNone(cells.get((x, y, 35)))
                self.assertIsNone(claims.get((x, y, 35)))
        self.build(self.plan())
        current = self.capture()
        for x in (36, 38, 40):
            for y in (66, 67, 68):
                at = (x, y, 35)
                self.assertEqual(read(current, at), read(original, at))
        self.solve()
        self.settled(["lane"])
        self.road([], extra="remove = yes")
        self.solve()
        self.build(self.plan())
        self.assertEqual(self.capture()["chunks"], original["chunks"])

    def test_site_declared_log_support_keeps_the_mushroom_above_the_curb(self):
        registry = terrain.registry()
        registry["blocks"]["minecraft:brown_mushroom"] = registry["blocks"]["minecraft:air"]
        (self.site / "roads" / "ground.ae").write_text(
            'settings earthworks { extra_natural = [{ block = "minecraft:oak_log" }] }\n')
        original = self.capture()
        put(original, (36, 66, 35), "oak_log", axis="y")
        put(original, (36, 67, 35), "brown_mushroom")
        self.registry, self.snapshot = save_capture(self.site, registry, original)
        self.road([[16, 64, 40], [44, 64, 40]], 15, "std_street")
        self.solve()
        cells, claims = handover(self.payloads("lane")[0])
        for y in (66, 67):
            self.assertIsNone(cells.get((36, y, 35)))
            self.assertIsNone(claims.get((36, y, 35)))
        self.build(self.plan())
        self.assertEqual(read(self.capture(), (36, 67, 35)), read(original, (36, 67, 35)))
        self.solve()
        self.settled(["lane"])
        self.road([], extra="remove = yes")
        self.solve()
        self.build(self.plan())
        self.assertEqual(self.capture()["chunks"], original["chunks"])

    def test_a_non_natural_support_over_the_curb_stops_before_a_plant_clear(self):
        original = self.curb_rise({36: "brown_mushroom"})
        put(original, (36, 65, 35), "air")
        put(original, (36, 66, 35), "oak_planks")
        put(original, (36, 67, 35), "brown_mushroom")
        self.save(original)
        self.road([[16, 64, 40], [44, 64, 40]], 15, "std_street")
        self.assertIn("minecraft:oak_planks", self.solve(stop=True))

    def test_a_sapling_over_replaced_soil_stops_before_losing_its_stage(self):
        registry = terrain.registry()
        registry["blocks"]["minecraft:oak_sapling"] = {
            "mod": "minecraft", "traits": {"block_entity": False},
            "states": {"default": {"stage": "0"}, "properties": {"stage": ["0", "1"]}},
        }
        original = self.capture()
        put(original, (36, 65, 35), "oak_sapling", stage="0")
        self.registry, self.snapshot = save_capture(self.site, registry, original)
        self.road([[16, 64, 40], [44, 64, 40]], 15, "std_street")
        reason = self.solve(stop=True)
        self.assertIn("cannot give back minecraft:oak_sapling at (36, 65, 35)", reason)
        self.assertIn("leave its support intact", reason)

    def test_rooted_plants_immediately_above_the_curb_keep_their_originals(self):
        registry = terrain.registry()
        original = self.capture()
        for x, plant in [(38, "flowering_azalea"), (40, "azure_bluet")]:
            registry["blocks"]["minecraft:" + plant] = registry["blocks"]["minecraft:air"]
            put(original, (x, 65, 35), plant)
        self.registry, self.snapshot = save_capture(self.site, registry, original)
        self.road([[16, 64, 40], [44, 64, 40]], 15, "std_street")
        self.solve()
        cells, claims = handover(self.payloads("lane")[0])
        for x in (38, 40):
            at = (x, 65, 35)
            plant = read(original, at)
            state = (plant["block"], plant["properties"])
            self.assertEqual(cells[at], (1, state, ("minecraft:air", {})))
            self.assertEqual(claims[at], (0, state))
        self.build(self.plan())
        self.solve()
        self.settled(["lane"])
        self.road([], extra="remove = yes")
        self.solve()
        self.build(self.plan())
        self.assertEqual(self.capture()["chunks"], original["chunks"])

    def test_cane_over_a_gap_above_the_curb_keeps_the_whole_stack(self):
        self.keep_cane_stack(2, 3)

    def test_cane_above_clearance_keeps_the_whole_stack(self):
        self.keep_cane_stack(4, 3)

    def test_cane_one_block_above_clearance_keeps_the_whole_stack(self):
        self.keep_cane_stack(3, 3)

    def test_cane_above_a_taller_clearance_keeps_the_whole_stack(self):
        self.keep_cane_stack(4, 4)

    def keep_cane_stack(self, height, clearance):
        (self.site / "roads" / "settings.ae").write_text(
            f"settings urban_infrastructure {{ clear_over_road = {clearance} }}\n")
        registry = terrain.registry()
        registry["blocks"]["minecraft:sugar_cane"] = {
            "mod": "minecraft", "traits": {"block_entity": False},
            "states": {"default": {"age": "0"}, "properties": {"age": list(map(str, range(16)))}},
        }
        original = self.capture()
        put(original, (15, 66, 35), "water", level="0")
        put(original, (16, 66, 35), "grass_block", snowy="false")
        for y in range(67, 67 + height):
            put(original, (16, y, 35), "sugar_cane", age="0")
        self.registry, self.snapshot = save_capture(self.site, registry, original)
        self.road([[16, 64, 40], [44, 64, 40]], 15, "std_street")
        self.solve()
        cells, claims = handover(self.payloads("lane")[0])
        for y in range(67, 67 + height):
            self.assertIsNone(cells.get((16, y, 35)))
            self.assertIsNone(claims.get((16, y, 35)))
        self.build(self.plan())
        current = self.capture()
        for y in range(66, 67 + height):
            at = (16, y, 35)
            self.assertEqual(read(current, at), read(original, at))
        self.solve()
        self.settled(["lane"])
        self.road([], extra="remove = yes")
        self.solve()
        self.build(self.plan())
        self.assertEqual(self.capture()["chunks"], original["chunks"])

    def test_dripleaf_above_the_curb_keeps_its_head_and_stem(self):
        registry = terrain.registry()
        original = self.capture()
        put(original, (36, 66, 35), "grass_block", snowy="false")
        for y, plant in [(67, "big_dripleaf_stem"), (68, "big_dripleaf")]:
            properties = {"facing": ["north", "south", "west", "east"], "waterlogged": ["false", "true"]}
            if y == 68:
                properties["tilt"] = ["none", "unstable", "partial", "full"]
            state = {name: values[0] for name, values in properties.items()}
            registry["blocks"]["minecraft:" + plant] = {
                "mod": "minecraft", "traits": {"block_entity": False},
                "states": {"default": state, "properties": properties},
            }
            put(original, (36, y, 35), plant, **state)
        self.registry, self.snapshot = save_capture(self.site, registry, original)
        self.road([[16, 64, 40], [44, 64, 40]], 15, "std_street")
        self.solve()
        cells, claims = handover(self.payloads("lane")[0])
        for y in (67, 68):
            self.assertIsNone(cells.get((36, y, 35)))
            self.assertIsNone(claims.get((36, y, 35)))
        self.build(self.plan())
        current = self.capture()
        for y in (66, 67, 68):
            at = (36, y, 35)
            self.assertEqual(read(current, at), read(original, at))
        self.solve()
        self.settled(["lane"])
        self.road([], extra="remove = yes")
        self.solve()
        self.build(self.plan())
        self.assertEqual(self.capture()["chunks"], original["chunks"])

    def test_tall_grass_over_a_gap_above_the_curb_keeps_both_halves(self):
        original = self.capture()
        put(original, (36, 66, 35), "grass_block", snowy="false")
        put(original, (36, 67, 35), "tall_grass", half="lower")
        put(original, (36, 68, 35), "tall_grass", half="upper")
        self.save(original)
        for z, removed in [(40, False), (56, False), (40, False), (40, True)]:
            self.road([[16, 64, z], [44, 64, z]], 15, "std_street",
                      extra="remove = yes" if removed else "")
            self.solve()
            cells, claims = handover(self.payloads("lane")[0], allow_removed=removed)
            for y in (67, 68):
                self.assertIsNone(cells.get((36, y, 35)))
                self.assertIsNone(claims.get((36, y, 35)))
            self.build(self.plan())
            current = self.capture()
            for y in (66, 67, 68):
                self.assertEqual(read(current, (36, y, 35)), read(original, (36, y, 35)))
        self.assertEqual(self.capture()["chunks"], original["chunks"])

    def test_partial_fit_leaves_grass_outside_its_areas(self):
        self.partial_curb_cut(False)

    def test_partial_fit_after_unbuilt_widening_leaves_grass_outside_its_areas(self):
        self.partial_curb_cut(True)

    def partial_curb_cut(self, widen):
        original = self.curb_rise({36: "grass"})
        put(original, (36, 65, 35), "dirt")
        put(original, (36, 66, 35), "grass_block", snowy="false")
        plant = (36, 67, 35)
        put(original, plant, "grass")
        self.save(original)
        (self.site / "roads" / "grade.ae").write_text(
            "earthwork grade { areas = [{ box = { min = [5,48,23] max = [28,84,56] } }] "
            "cut_slope = 1 fill_slope = 2 replant = none fits = [lane] }\n")
        line = [[16, 65, 40], [44, 65, 40]]
        names = ["lane", "grade"]
        if widen:
            self.road(line, 13, "std_street")
            self.stale(names)
            self.assertEqual(handover(self.payloads("lane")[0])[1][plant], (0, ("minecraft:grass", {})))
        self.road(line, 15, "std_street")
        self.assertIn("outside the Areas", self.stale(names)["grade"])
        cells, claims = handover(self.payloads("lane")[0])
        self.assertIsNone(cells.get(plant))
        self.assertIsNone(claims.get(plant))
        plan = self.plan(["grade"])
        self.assertFalse(any(tuple(cell["at"]) == plant for cell in planned_cells(plan)))
        self.build(plan)
        self.assertEqual(read(self.capture(), plant), read(original, plant))
        self.solve()
        self.stale(["grade"])
        self.settled(names)
        self.road(line, 15, "std_street", extra="remove = yes")
        self.stale(names)
        self.build(self.plan(["grade"]))
        self.assertEqual(self.capture()["chunks"], original["chunks"])

    def test_a_fitted_drive_cut_returns_both_halves_of_tall_grass(self):
        self.fitted_pair_cut(15, "std_street")

    def test_a_fitted_walk_cut_returns_both_halves_of_tall_grass(self):
        self.fitted_pair_cut(1, "std_path")

    def fitted_pair_cut(self, width, kind):
        original = self.capture()
        put(original, (36, 64, 40), "dirt")
        put(original, (36, 65, 40), "grass_block", snowy="false")
        put(original, (36, 66, 40), "tall_grass", half="lower")
        put(original, (36, 67, 40), "tall_grass", half="upper")
        self.save(original)
        self.check_fitted_plants(width, kind, original, [(36, y, 40) for y in (65, 66, 67)], 2)

    def test_a_fitted_drive_cut_returns_mushrooms_and_azaleas(self):
        registry = terrain.registry()
        original = self.capture()
        positions = []
        for x, plant in [(36, "brown_mushroom"), (38, "flowering_azalea"), (40, "azalea")]:
            registry["blocks"]["minecraft:" + plant] = registry["blocks"]["minecraft:air"]
            put(original, (x, 64, 40), "dirt")
            put(original, (x, 65, 40), "grass_block", snowy="false")
            put(original, (x, 66, 40), plant)
            positions.extend([(x, 65, 40), (x, 66, 40)])
        self.registry, self.snapshot = save_capture(self.site, registry, original)
        self.check_fitted_plants(15, "std_street", original, positions, 3)

    def check_fitted_plants(self, width, kind, original, positions, plant_count):
        (self.site / "roads" / "grade.ae").write_text(
            "earthwork grade { areas = [{ box = { min = [5,48,23] max = [58,84,72] } }] "
            "cut_slope = 1 fill_slope = 2 replant = none fits = [lane] }\n")
        names = ["lane", "grade"]
        self.road([[16, 64, 40], [44, 64, 40]], width, kind)
        summary = self.stale(names)
        self.assertIn(f"vegetation removed {plant_count}", summary["grade"])
        cells, claims = handover(self.payloads("lane")[0])
        plan = self.plan()
        changes = {tuple(cell["at"]): cell for cell in planned_cells(plan)}
        for at in positions:
            self.assertIsNone(cells.get(at))
            self.assertIsNone(claims.get(at))
            self.assertEqual(changes[at]["kind"], "clear")
            self.assertEqual(changes[at]["from"], read(original, at))
        self.build(plan)
        self.solve()
        self.stale(["grade"])
        self.settled(names)
        self.road([], extra="remove = yes")
        self.stale(names)
        plan = self.plan()
        changes = {tuple(cell["at"]): cell for cell in planned_cells(plan)}
        for at in positions:
            self.assertEqual(local(changes[at]["owner"]["element"]), "grade")
            self.assertEqual(changes[at]["to"], read(original, at))
        self.build(plan)
        self.assertEqual(self.capture()["chunks"], original["chunks"])

    def test_widening_over_a_fitted_cut_keeps_the_edge_guard_and_restores_the_hill(self):
        original = self.capture()
        original["chunks"] = [
            terrain.chunk(*chunk["chunk"], lambda x, z: (70 + max(0, min(4, 37 - x)), None))
            for chunk in original["chunks"]
        ]
        self.save(original)
        (self.site / "roads" / "grade.ae").write_text(
            "earthwork grade { areas = [{ box = { min = [10,56,10] max = [80,95,80] } }] "
            "cut_slope = 1 fill_slope = 2 replant = none fits = [lane] }\n")
        names = ["lane", "grade"]
        edge = (33, 71, 40)
        above = (33, 72, 40)

        def draw(width, remove=False):
            self.road([[40, 71, 40], [40, 71, 41]], width, "std_street",
                      extra="remove = yes" if remove else "")
            self.stale(names)
            return self.plan()

        def apply(plan):
            self.build(plan)
            check = run(self.ae, self.site, "index", "diff", "--snapshot", self.snapshot)[-1]
            self.assertEqual(check["verdict"], "agrees", check)
            self.stale(names)
            self.settled(names)
            return self.capture()

        narrow = draw(13)
        _, narrow_claims = handover(self.payloads("lane")[0])
        changes = {tuple(cell["at"]): cell for cell in planned_cells(narrow)}
        for at, block in ((edge, "stone"), (above, "dirt")):
            self.assertNotIn(at, narrow_claims)
            self.assertEqual(changes[at]["from"], {"block": "minecraft:" + block, "properties": {}})
        self.assertEqual(local(changes[edge]["owner"]["element"]), "grade")
        self.assertEqual(changes[above]["kind"], "clear")
        graded = apply(narrow)
        self.assertEqual(read(graded, edge), {"block": "minecraft:grass_block", "properties": {"snowy": "false"}})
        self.assertEqual(read(graded, above), {"block": "minecraft:air", "properties": {}})

        def widen():
            wide = draw(15)
            changes = {tuple(cell["at"]): cell for cell in planned_cells(wide)}
            self.assertEqual(changes[edge]["from"], read(graded, edge))
            self.assertEqual(local(changes[edge]["owner"]["element"]), "lane")
            apply(wide)
            _, claims = handover(self.payloads("lane")[0])
            self.assertEqual(claims[34, 71, 40], narrow_claims[34, 71, 40])
            for at in (edge, above):
                state = read(graded, at)
                self.assertEqual(claims[at], (0, (state["block"], state["properties"])))

        widen()
        self.assertEqual(apply(draw(13))["chunks"], graded["chunks"])
        widen()
        self.assertEqual(apply(draw(15, remove=True))["chunks"], original["chunks"])

    def test_a_fitted_curb_cut_returns_grass_and_a_flower_after_each_move(self):
        plants = {36: "grass", 38: "azure_bluet"}
        original = self.curb_rise(plants)
        (self.site / "roads" / "grade.ae").write_text(
            "earthwork grade { areas = [{ box = { min = [5,48,23] max = [58,84,72] } }] "
            "cut_slope = 1 fill_slope = 2 replant = none fits = [lane] }\n")
        names = ["lane", "grade"]
        for z, removed in [(40, False), (56, False), (40, False), (40, True)]:
            self.road([[16, 64, z], [44, 64, z]], 15, "std_street",
                      extra="remove = yes" if removed else "")
            summary = self.stale(names)
            cut = z == 40 and not removed
            if cut:
                self.assertIn("Needs an earthwork.", summary["lane"])
                cells, claims = handover(self.payloads("lane")[0])
                for x in plants:
                    at = (x, 66, 35)
                    self.assertIsNone(cells.get(at))
                    self.assertNotIn(at, claims)
                    self.assertNotIn((x, 65, 35), cells)
            plan = self.plan()
            changes = {tuple(cell["at"]): cell for cell in planned_cells(plan)}
            self.build(plan)
            current = self.capture()
            for x in plants:
                for y in (65, 66):
                    at = (x, y, 35)
                    if cut:
                        self.assertEqual(read(current, at)["block"], "minecraft:air")
                    else:
                        self.assertEqual(local(changes[at]["owner"]["element"]), "grade")
                        self.assertEqual(read(current, at), read(original, at))
            self.solve()
            self.stale(["grade"])
            self.settled(names)
        self.assertEqual(self.capture()["chunks"], original["chunks"])

    def test_a_player_block_over_a_fitted_curb_is_not_a_plant_clear(self):
        capture = self.curb_rise({36: "grass"})
        (self.site / "roads" / "grade.ae").write_text(
            "earthwork grade { areas = [{ box = { min = [5,48,23] max = [58,84,56] } }] "
            "cut_slope = 1 fill_slope = 2 replant = none fits = [lane] }\n")
        self.road([[16, 64, 40], [44, 64, 40]], 15, "std_street")
        self.stale(["lane", "grade"])
        first = self.payloads("lane")
        put(capture, (36, 66, 35), "bricks")
        self.save(capture)
        event = run(self.ae, self.site, "plan", *self.inputs, expect=1)[-1]
        self.assertEqual(event["event"], "refused")
        reason = self.solve(stop=True)
        self.assertIn("minecraft:bricks", reason)
        self.assertIn("(36, 66, 35)", reason)
        self.assertEqual(self.payloads("lane"), first)
        self.assertEqual(read(self.capture(), (36, 66, 35))["block"], "minecraft:bricks")

    def test_widening_an_unbuilt_street_without_a_fit_keeps_the_plant_claim(self):
        at = (36, 66, 35)
        self.curb_rise({36: "grass"})
        line = [[16, 64, 40], [44, 64, 40]]
        self.road(line, 13, "std_street")
        self.solve()
        first = self.payloads("lane")
        self.assertEqual(handover(first[0])[1][at], (0, ("minecraft:grass", {})))
        self.road(line, 15, "std_street")
        self.assertIn("Fit an earthwork", self.solve(stop=True))
        self.assertEqual(self.payloads("lane"), first)

    def test_widening_a_built_street_cannot_bury_the_curb_without_a_fit(self):
        self.built_curb_rise(repeat=False)

    def test_widening_a_settled_street_cannot_bury_the_curb_without_a_fit(self):
        self.built_curb_rise(repeat=True)

    def built_curb_rise(self, repeat):
        self.curb_rise({36: "grass"})
        line = [[16, 64, 40], [44, 64, 40]]
        self.road(line, 13, "std_street")
        self.solve()
        self.build(self.plan())
        if repeat:
            self.solve()
            self.settled(["lane"])
        prior = self.payloads("lane")
        cells, claims = handover(prior[0])
        self.assertEqual(claims[36, 64, 35], (0, ("minecraft:dirt", {})))
        self.assertEqual(cells[36, 64, 35][2], ("minecraft:smooth_stone", {}))
        self.road(line, 15, "std_street")
        reason = self.solve(stop=True)
        self.assertIn("minecraft:grass_block covers the road at (36, 65, 35)", reason)
        self.assertIn("Fit an earthwork", reason)
        self.assertEqual(self.payloads("lane"), prior)

    def test_widening_an_unbuilt_street_leaves_the_plant_to_its_fit(self):
        self.edit_unbuilt_street(15, 65)

    def test_lowering_an_unbuilt_street_leaves_the_plant_to_its_fit(self):
        self.edit_unbuilt_street(13, 64)

    def edit_unbuilt_street(self, width, end):
        at = (36, 67, 35)
        below = (36, 66, 35)
        original = self.climbing_ground({at: "grass"})
        names = ["lane", "grade"]
        grass = ("minecraft:grass", {})
        air = ("minecraft:air", {})
        self.road([[16, 63, 40], [44, 65, 40]], 13, self.full_height_walk())
        self.stale(names)
        cells, claims = handover(self.payloads("lane")[0])
        self.assertEqual(claims[at], (0, grass))
        self.assertEqual(cells[at], (1, grass, air))
        self.assertEqual(cells[below][0], 0)

        line = [[16, 63, 40], [44, end, 40]]
        self.road(line, width, "full")
        self.stale(names)
        cells, claims = handover(self.payloads("lane")[0])
        self.assertIsNone(cells.get(at))
        self.assertIsNone(claims.get(at))
        self.assertIsNone(cells.get(below))
        self.assertIsNone(claims.get(below))
        self.solve()
        self.stale(["grade"])
        self.build(self.plan())
        self.assertEqual(read(self.capture(), at)["block"], "minecraft:air")
        self.solve()
        self.stale(["grade"])
        self.settled(names)

        self.road(line, width, "full", extra="remove = yes")
        self.stale(names)
        plan = self.plan()
        restored = next(cell for cell in planned_cells(plan) if tuple(cell["at"]) == at)
        self.assertEqual(local(restored["owner"]["element"]), "grade")
        self.build(plan)
        for position in (below, at):
            self.assertEqual(read(self.capture(), position), read(original, position))

    def test_relaying_a_street_clears_the_grass_returned_by_its_fitted_earthwork(self):
        at = (36, 67, 38)
        original = self.capture()
        for index, chunk in enumerate(original["chunks"]):
            if chunk["chunk"] == [2, 2]:
                original["chunks"][index] = terrain.chunk(
                    2, 2, lambda x, z: (66 if 34 <= x <= 40 and 34 <= z <= 38 else 64, None))
        registry = terrain.registry()
        registry["blocks"]["minecraft:grass"] = registry["blocks"]["minecraft:air"]
        put(original, at, "grass")
        self.registry, self.snapshot = save_capture(self.site, registry, original)
        grade = self.site / "roads" / "grade.ae"
        grade.write_text(
            "earthwork grade { areas = [{ box = { min = [5,48,23] max = [58,84,56] } }] "
            "cut_slope = 1 fill_slope = 2 replant = none fits = [lane] }\n")
        line = [[16, 63, 40], [44, 65, 40]]
        names = ["lane", "grade"]
        grass = read(original, at)
        air = {"block": "minecraft:air", "properties": {}}

        for cycle in range(2):
            self.road(line, 13, "std_street", extra="remove = no")
            self.stale(names)
            cells, claims = handover(self.payloads("lane")[0])
            self.assertIsNone(cells.get(at))
            self.assertNotIn(at, claims)
            plan = self.plan()
            clear = next(cell for cell in planned_cells(plan) if tuple(cell["at"]) == at)
            self.assertEqual((clear["kind"], clear["from"]), ("clear", grass))
            self.build(plan)
            self.assertEqual(read(self.capture(), at), air)
            self.stale(names)
            self.settled(names)

            self.road(line, 13, "std_street", extra="remove = yes")
            self.stale(names)
            cells, claims = handover(self.payloads("lane")[0], allow_removed=True)
            self.assertNotIn(at, cells)
            self.assertNotIn(at, claims)
            plan = self.plan()
            restored = next(cell for cell in planned_cells(plan) if tuple(cell["at"]) == at)
            self.assertEqual(local(restored["owner"]["element"]), "grade")
            self.assertEqual((restored["from"], restored["to"]), (air, grass))
            self.build(plan)
            self.assertEqual(read(self.capture(), at), grass)
            self.stale(names)
            self.settled(names)

            if cycle == 0:
                self.road(line, 13, "std_street", extra="remove = no")
                guard = self.site / "roads" / "guard.ae"
                guard.write_text("protection lawn { box = { min = [36,67,38] max = [36,67,38] } }\n")
                self.assertIn("protection", self.solve(stop=True))
                guard.unlink()
                snapshot = self.snapshot
                edited = self.capture()
                put(edited, at, "oak_planks")
                self.save(edited)
                self.assertIn("minecraft:oak_planks", self.solve(stop=True))
                self.snapshot = snapshot

    def test_relaying_over_air_after_a_fitted_fill_and_return(self):
        self.relay_after_fitted_fill(plant=False)

    def test_relaying_over_grass_after_a_fitted_fill_and_return(self):
        self.relay_after_fitted_fill(plant=True)

    def relay_after_fitted_fill(self, plant):
        at = (36, 65, 40)
        original = self.capture()
        if plant:
            registry = terrain.registry()
            registry["blocks"]["minecraft:grass"] = registry["blocks"]["minecraft:air"]
            put(original, at, "grass")
            self.registry, self.snapshot = save_capture(self.site, registry, original)
        state = read(original, at)
        first = (state["block"], state["properties"])
        names = ["lane", "grade"]
        (self.site / "roads" / "grade.ae").write_text(
            "earthwork grade { areas = [{ box = { min = [5,48,23] max = [58,84,56] } }] "
            "cut_slope = 1 fill_slope = 2 replant = none fits = [lane] }\n")

        def draw(y, remove=False):
            self.road([[16, y, 40], [44, y, 40]], 13, "std_street",
                      extra="remove = yes" if remove else "remove = no")
            self.stale(names)
            return handover(self.payloads("lane")[0], allow_removed=remove)

        def apply(warnings=()):
            self.build(self.plan(warnings))
            self.stale(names)
            self.settled(names)
            return read(self.capture(), at)

        cells, claims = draw(65)
        self.assertEqual(claims[at], (0, first))
        paving = cells[at][2]
        flat_warnings = [] if plant else ["grade"]
        built = apply(flat_warnings)
        draw(66)
        fill = apply()
        self.assertEqual(fill["block"], "minecraft:dirt")
        soil = (fill["block"], fill["properties"])
        cells, claims = draw(65)
        self.assertEqual(cells[at], (0, soil, paving))
        self.assertEqual(claims[at], (0, soil))
        self.assertEqual(apply(), built)

        cells, claims = draw(65, remove=True)
        self.assertEqual(cells[at], (2, paving, soil))
        self.assertEqual(claims[at], (1, soil))
        plan = self.plan()
        if plant:
            returned = next(c for c in planned_cells(plan) if tuple(c["at"]) == at)
            self.assertEqual(local(returned["owner"]["element"]), "grade")
            self.assertEqual(returned["to"], state)
        self.build(plan)
        self.assertEqual(read(self.capture(), at), read(original, at))
        cells, claims = draw(65)
        self.assertEqual(cells[at], (0, first, paving))
        self.assertEqual(claims[at], (0, first))
        self.assertEqual(apply(flat_warnings), built)
        draw(65, remove=True)
        self.assertEqual(apply(["grade"]), read(original, at))

    def test_relaying_a_moved_street_over_a_returned_cut(self):
        self.relay_over_cut(reverse=False)

    def test_relaying_a_street_after_moving_back_over_a_cut(self):
        self.relay_over_cut(reverse=True)

    def test_relaying_a_street_immediately_after_withdrawal_keeps_the_petals(self):
        self.relay_over_cut(reverse=False, petals=True)

    def relay_over_cut(self, reverse, petals=False):
        grass = (35, 67, 37)
        flower = (36, 67, 37)
        original = self.climbing_ground({grass: "grass", flower: "azure_bluet"})
        if petals:
            registry = terrain.registry()
            registry["blocks"]["minecraft:azure_bluet"] = registry["blocks"]["minecraft:air"]
            self.place_petals(registry, original, grass)
            self.registry, self.snapshot = save_capture(self.site, registry, original)
        names = ["lane", "grade"]
        cut = [[16, 63, 40], [44, 65, 40]]
        deck = [[16, 64, 43], [44, 66, 43]]
        plants = (grass, flower)
        positions = [*plants, *((x, y - 1, z) for x, y, z in plants)]

        def draw(line, remove=False, first_cut=False):
            self.road(line, 13, self.full_height_walk(), extra="remove = yes" if remove else "remove = no")
            summary = self.stale(names)
            if first_cut:
                self.assertIn("vegetation removed 2", summary["grade"])
            return handover(self.payloads("lane")[0], allow_removed=remove)

        def apply(plan, settle=True):
            self.build(plan)
            if settle:
                self.stale(names)
                self.settled(names)
            snapshot = self.capture()
            return [read(snapshot, at) for at in positions]

        cells, claims = draw(cut, first_cut=True)
        plan = self.plan()
        changes = {tuple(cell["at"]): cell for cell in planned_cells(plan)}
        for at in plants:
            self.assertIsNone(cells.get(at))
            self.assertNotIn(at, claims)
            clear = changes[at]
            self.assertEqual(clear["kind"], "clear")
            self.assertIsNone(clear["owner"])
            self.assertEqual(clear["from"], read(original, at))
        first = apply(plan)

        cells, claims = draw(deck)
        self.assertNotIn(grass, claims)
        self.assertEqual(claims[flower], (0, ("minecraft:air", {})))
        built = apply(self.plan())
        if reverse:
            draw(cut)
            self.assertEqual(apply(self.plan()), first)
            draw(deck)
            self.assertEqual(apply(self.plan()), built)

        def withdraw(owner):
            draw(deck, remove=True)
            plan = self.plan()
            for at in plants:
                restored = next(c for c in planned_cells(plan) if tuple(c["at"]) == at)
                self.assertEqual(local(restored["owner"]["element"]), owner)
                self.assertEqual(restored["to"], read(original, at))
            self.assertEqual(apply(plan, settle=not petals),
                             [read(original, at) for at in positions])

        withdraw("grade")
        if not reverse and not petals:
            self.road(deck, 13, "full", extra="remove = no")
            prior = self.payloads("lane")
            guard = self.site / "roads" / "guard.ae"
            guard.write_text("protection lawn { box = { min = [35,67,37] max = [35,67,37] } }\n")
            self.assertIn("protection", self.solve(stop=True))
            guard.unlink()
            snapshot = self.snapshot
            edited = self.capture()
            put(edited, flower, "oak_planks")
            self.save(edited)
            self.assertIn("minecraft:oak_planks", self.solve(stop=True))
            self.snapshot = snapshot
            index = self.site / ".ae-world/ownership"
            unavailable = index.rename(self.site / "unavailable")
            event = run(self.ae, self.site, "solve", "lane", "--component", "roadways",
                        "--solver", "road", *self.inputs, expect=1)[-1]
            self.assertIsNone(event["result"], event)
            self.assertIn(("AE5003", "inconsistent"),
                          [(f["code"], f["cause"]) for f in event["findings"]], event)
            unavailable.rename(index)
            self.assertEqual(prior, self.payloads("lane"))
        cells, claims = draw(deck)
        for at, action in ((grass, 1), (flower, 0)):
            state = read(original, at)
            plant = (state["block"], state["properties"])
            self.assertEqual(cells[at][:2], (action, plant))
            self.assertEqual(claims[at], (0, plant))
        self.assertEqual(cells[grass][2], ("minecraft:air", {}))
        self.assertEqual(cells[flower][2][0], "minecraft:polished_andesite_slab")
        if not reverse:
            # Repeat the accepted proposal against the same capture before applying its plan.
            self.solve()
            self.stale(["grade"])
            self.assertEqual(handover(self.payloads("lane")[0]), (cells, claims))
        self.assertEqual(apply(self.plan()), built)
        withdraw("lane")
        if petals:
            # This time the lane returned the plant and still has its giving-back claim.
            cells, claims = draw(deck)
            state = read(original, grass)
            patch = (state["block"], state["properties"])
            self.assertEqual(cells[grass], (1, patch, ("minecraft:air", {})))
            self.assertEqual(claims[grass], (0, patch))
            self.assertEqual(claims[positions[2]], (0, ("minecraft:grass_block", {"snowy": "false"})))
            self.assertEqual(apply(self.plan()), built)
            withdraw("lane")

    def test_climbing_bend_and_fitted_earthwork(self):
        def street(middle):
            self.road([[16, 63, 20], middle, [72, 68, 53]], 13, "std_street", [16])

        street([55, 65, 20])
        (self.site / "roads" / "grade.ae").write_text(
            "earthwork grade { areas = [{ box = { min = [5,48,5] max = [90,84,81] } }] "
            "cut_slope = 1 fill_slope = 1 replant = none fits = [lane] }\n")
        first = self.stale(["lane", "grade"])
        self.assertIn("Length 89 blocks. Tightest curve 16 blocks. Steepest climb 3/49.", first["lane"])
        self.assertIn("Fill 740 blocks. Cut 520 blocks, including 439 replaced by the deck. Needs an earthwork.",
                      first["lane"])
        self.assertEqual(set(slots(self.payloads("lane")[0])),
                         {"curb_left", "curb_right", "walk_left", "walk_right"})
        path = self.plan()
        cells = planned_cells(path)
        steps = [cell for cell in cells if cell.get("to", {}).get("block") == "minecraft:polished_andesite_slab"]
        self.assertTrue(steps)
        self.assertEqual(steps[0]["to"]["properties"], {"type": "bottom", "waterlogged": "false"})
        self.build(path)
        capture = self.capture()
        for x, y, z in [(16, 63, 20), (72, 68, 53)]:
            self.assertIn(read(capture, (x, y - 1, z))["block"], {"minecraft:dirt", "minecraft:grass_block"})
            self.assertNotEqual(read(capture, (x, y, z))["block"], "minecraft:air")
        again = self.stale(["lane", "grade"])
        self.assertEqual(first["lane"], again["lane"])
        self.assertEqual(first["grade"], again["grade"])
        self.settled(["lane", "grade"])

        street([44, 65, 40])
        moved = self.stale(["lane", "grade"])
        path = self.plan()
        self.assertTrue(any(cell["kind"] == "clear" for cell in planned_cells(path)))
        self.build(path)
        self.assertEqual(self.stale(["lane", "grade"]), moved)
        self.settled(["lane", "grade"])

    def test_corner_move_restores_only_held_vegetation(self):
        capture = self.capture()
        for y in range(65, 69):
            put(capture, (47, y, 32), "oak_log", axis="y")
        for x in (46, 47, 48):
            for z in (31, 32, 33):
                put(capture, (x, 69, z), "oak_leaves", distance="1", persistent="false", waterlogged="false")
        put(capture, (47, 65, 38), "tall_grass", half="lower")
        put(capture, (47, 66, 38), "tall_grass", half="upper")
        self.save(capture)

        self.road([[16, 65, 16], [47, 65, 16], [47, 65, 54]], radius=[4])
        self.assertIn("No earthwork needed.", self.solve())
        first = self.payloads("lane")
        self.solve()
        self.assertEqual(first, self.payloads("lane"))
        cells, claims = handover(first[0])
        self.assertEqual(cells[47, 66, 38][0], 1)
        self.assertEqual(claims[47, 66, 38], (0, ("minecraft:tall_grass", {"half": "upper"})))
        path = self.plan()
        clears = {tuple(c["at"]) for c in planned_cells(path) if c["kind"] == "clear"}
        self.assertIn((47, 66, 38), clears)
        self.assertIn((47, 69, 32), clears)
        self.build(path)
        self.solve()
        self.settled(["lane"])
        cells, claims = handover(self.payloads("lane")[0])
        self.assertEqual(cells[47, 66, 38][0], 1)
        self.assertEqual(claims[47, 66, 38], (0, ("minecraft:tall_grass", {"half": "upper"})))

        self.road([[16, 65, 16], [60, 65, 16], [47, 65, 54]], radius=[4])
        self.solve()
        self.build(self.plan())
        after = self.capture()
        for at in [(47, 65, 32), (47, 65, 38), (47, 66, 38)]:
            self.assertEqual(read(after, at), read(capture, at))
        for at in [(47, 66, 32), (47, 69, 32), (47, 65, 24)]:
            self.assertEqual(read(after, at)["block"], "minecraft:air")
        self.solve()
        self.settled(["lane"])

    def test_house_before_and_after_a_solve(self):
        self.road([[16, 65, 20], [30, 65, 20]])
        original = self.snapshot
        capture = self.capture()
        put(capture, (20, 65, 20), "oak_planks")
        self.save(capture)
        self.assertIn("minecraft:oak_planks", self.solve(stop=True))
        self.snapshot = original
        self.solve()
        self.save(capture)
        event = run(self.ae, self.site, "plan", *self.inputs, expect=1)[-1]
        self.assertEqual(event["event"], "refused")
        self.assertTrue(any(local(f["name"]) == "lane" for f in event["findings"]), event)
        self.assertEqual(read(self.capture(), (20, 65, 20))["block"], "minecraft:oak_planks")

    def test_moved_keeper_tapers_under_a_disjoint_crown(self):
        (self.site / "roads" / "types.ae").write_text("""
road_type single { rank = 0 strips = [{ name = run use = drive paint = asphalt }] }
road_type main { rank = 1 strips = [{ name = run use = drive paint = asphalt }] }
""")
        self.road([[24, 65, 32], [24, 65, 48]], 1, "single", name="keeper")
        self.solve("keeper")
        self.road([[16, 65, 40], [56, 65, 40]], 1, "main", name="alpha")
        self.solve("alpha")
        self.road([[40, 65, 46], [64, 65, 46]], 5, "single", name="keeper")
        self.road([[16, 65, 46], [40, 65, 46]], 1, "single", name="narrow")
        self.road([[32, 65, 43], [48, 65, 43]], 1, "single", name="third")

        capture = self.capture()
        for y in range(65, 69):
            put(capture, (40, y, 41), "oak_log", axis="y")
        for z in range(40, 45):
            put(capture, (40, 68, z), "oak_log", axis="z")
        put(capture, (40, 69, 44), "oak_leaves", distance="1", persistent="false", waterlogged="false")
        self.save(capture)
        self.solve("alpha")
        writes, _ = handover(self.payloads("alpha")[0])
        self.assertEqual(writes[40, 68, 44][0], 1)

    def test_moved_keeper_still_checks_the_lane_at_its_planted_crossing(self):
        self.build_planted_walk()
        self.stale(["lane", "west"])
        self.build(self.plan())
        self.stale(["lane", "west"])
        self.settled(["lane", "west"])
        self.road([[16, 64, 80], [64, 64, 80]], 13, "std_street", name="west")
        self.solve("west")
        self.solve("lane")
        self.build(self.plan())
        self.assertEqual(read(self.capture(), (46, 65, 35))["block"], "minecraft:air")
        self.assertEqual(read(self.capture(), (46, 64, 35))["block"], "minecraft:gray_concrete")

    def test_shared_rail_checks_the_taper_at_the_far_end_of_an_accepted_walk(self):
        capture = self.capture()
        for i, chunk in enumerate(capture["chunks"]):
            if chunk["chunk"] == [2, 2]:
                capture["chunks"][i] = terrain.chunk(
                    2, 2, lambda x, z: (57 if (x, z) == (32, 40) else 64, None))
        self.save(capture)
        (self.site / "roads" / "type.ae").write_text(
            "road_type wide { taper = 72 strips = [{ name = run use = drive paint = asphalt }] }\n")
        self.road([[12, 65, 40], [36, 65, 40]], 3, "std_path", name="a")
        self.road([[30, 65, 40], [84, 65, 40]], 3, "std_path", name="b")
        self.road([[65, 65, 8], [65, 65, 80]], 13, "wide", name="c")
        self.road([[65, 65, 80], [65, 65, 92]], 3, name="d")
        for name in ("c", "b", "a"):
            self.solve(name)
        self.assertIn((32, 66, 39), self.rails_on(("a",)))

    def test_saved_edge_reaches_a_taper_beyond_the_original_neighborhood(self):
        self.road([[12, 65, 12], [32, 65, 12]], name="a")
        self.road([[12, 65, 22], [32, 65, 22]], name="b")
        self.road([[12, 65, 32], [62, 65, 32]], name="c")
        self.road([[62, 65, 32], [82, 65, 32]], 5, name="d")
        self.solve("a")
        before = self.payloads("a")
        self.solve("a")
        self.assertEqual(self.payloads("a"), before)

    def test_a_far_road_can_arrive_without_making_a_third_road_stale(self):
        self.road([[12, 65, 12], [32, 65, 12]])
        self.road([[12, 65, 48], [32, 65, 48]], name="west")
        self.road([[12, 65, 84], [32, 65, 84]], name="south")
        self.stale(["lane", "south", "west"])
        self.road([[12, 65, 50], [32, 65, 50]], name="west")
        self.stale(["west"])
        self.road([[22, 65, 8], [22, 65, 20]], name="west")
        self.stale(["lane", "west"])
        self.stale([])

    def test_changed_neighbor_type_switches_the_winner_at_a_shared_column(self):
        style = self.site / "roads" / "types.ae"
        style.write_text(
            "road_type cross { rank = 1 strips = [{ name = run use = drive paint = asphalt }] }\n"
            "road_type local { rank = 1 strips = [{ name = run use = drive paint = asphalt }] }\n")
        self.road([[12, 65, 12], [32, 65, 12]], 1, "cross", name="west")
        self.road([[22, 65, 8], [22, 65, 20]], 1, "local")
        self.stale(["lane", "west"])
        self.assertEqual(dict(columns(self.payloads("lane")[0]))[22, 12][-1], "lane")
        self.stale([])
        style.write_text(style.read_text().replace("rank = 1", "rank = 2", 1))
        self.stale(["lane", "west"])
        self.assertEqual(dict(columns(self.payloads("lane")[0]))[22, 12][-1], "west")
        self.stale([])

    def test_disjoint_history_does_not_make_the_other_road_stale(self):
        self.road([[12, 65, 12], [25, 65, 12]])
        self.road([[12, 65, 32], [25, 65, 32]], name="west")
        self.stale(["lane", "west"])
        # Compare two solves with the same saved columns, after the first full-height survey.
        self.solve("west")
        first = self.world_reads("west")
        far = (15, 65, 12)
        self.assertNotIn(far, first)
        self.assertIn((15, 65, 32), first)
        self.assertIn(far, self.world_reads("lane"))

        capture = self.capture()
        put(capture, far, "tall_grass", half="lower")
        put(capture, (15, 66, 12), "tall_grass", half="upper")
        self.save(capture)
        event = run(self.ae, self.site, "plan", *self.inputs, expect=1)[-1]
        self.assertEqual([(local(f["name"]), f["cause"]) for f in event["findings"]], [("lane", "stale")])
        self.assertIn("minecraft:tall_grass", self.solve("lane", stop=True))
        self.assertEqual(first, self.world_reads("west"))
        self.solve("west")
        self.assertEqual(first, self.world_reads("west"))

    def test_earthworks_still_checks_a_distant_pending_return(self):
        self.road([[12, 65, 12], [25, 65, 12]])
        self.road([[12, 65, 32], [25, 65, 32]], name="west")
        self.stale(["lane", "west"])
        self.build(self.plan())
        self.road([], extra="remove = yes")
        self.stale(["lane", "west"])
        far = (15, 65, 12)
        self.assertEqual(self.world_reads("west")[far]["state"], ["minecraft:gray_concrete", {}])
        self.build(self.plan(["west"]))
        self.stale(["lane", "west"])
        self.assertNotIn(far, self.world_reads("west"))
        self.settled(["lane", "west"])

    def test_moved_crossing_still_records_the_old_keeper_and_new_writer(self):
        self.street_and_lane()
        self.road([[46, 65, 12], [46, 65, 40]])
        self.stale(["lane", "west"])
        old = (40, 65, 34)
        new = (46, 65, 34)
        capture = self.capture()
        for name in ("lane", "west"):
            reads = self.world_reads(name)
            for at in (old, new):
                state = read(capture, at)
                self.assertEqual(reads[at]["state"], [state["block"], state["properties"]])
        put(capture, old, "oak_planks")
        self.save(capture)
        event = run(self.ae, self.site, "plan", *self.inputs, expect=1)[-1]
        self.assertEqual({local(f["name"]) for f in event["findings"] if f["cause"] == "stale"},
                         {"lane", "west"})
        self.assertIn("minecraft:oak_planks", self.solve("west", stop=True))

    def test_disjoint_roads_repeat_and_remove(self):
        self.road([[12, 65, 12], [25, 65, 12]])
        self.road([[12, 65, 32], [25, 65, 32]], name="west")
        self.stale(["lane", "west"])
        before = self.payloads("west")
        self.solve("west")
        self.assertEqual(before, self.payloads("west"))
        self.build(self.plan())
        self.stale(["lane", "west"])
        self.settled(["lane", "west"])

        self.road([[12, 65, 12], [25, 65, 12]], extra="remove = yes")
        self.stale(["lane", "west"])
        self.build(self.plan(["west"]))
        self.solve()
        self.solve("west")
        self.settled(["lane", "west"])
        capture = self.capture()
        self.assertEqual(read(capture, (15, 65, 12))["block"], "minecraft:air")
        self.assertEqual(read(capture, (15, 65, 32))["block"], "minecraft:gray_concrete")

    def test_deleting_a_built_road_blocks_the_plan_and_missing_ground_stops_the_neighbor(self):
        self.road([[12, 65, 12], [25, 65, 12]])
        self.road([[12, 65, 32], [25, 65, 32]], name="west")
        self.stale(["lane", "west"])
        self.build(self.plan())
        self.stale(["lane", "west"])
        self.archive("lane")
        self.check_still_built("lane", 14 * 7, stale=True)
        self.assertIn("Road lane is missing. Restore the element and use removal first.",
                      self.solve("west", stop=True))

    def test_deleting_the_last_built_road_before_or_after_solving_removal_blocks(self):
        line = [[12, 65, 12], [25, 65, 12]]
        for marked in (False, True):
            with self.subTest(marked=marked):
                self.setUp()
                self.road(line)
                self.solve()
                self.build(self.plan())
                self.solve()
                if marked:
                    self.road(line, extra="remove = yes")
                    self.solve()
                    self.plan()
                self.archive("lane")
                self.check_still_built("lane", 14 * 7)
                self.assertEqual(read(self.capture(), (15, 65, 12))["block"], "minecraft:gray_concrete")

    def test_renaming_a_built_road_without_a_handover_leaves_the_old_name_standing(self):
        line = [[12, 65, 12], [25, 65, 12]]
        self.road(line)
        self.solve()
        self.build(self.plan())
        self.archive("lane")
        self.road(line, name="east")
        self.assertIn("Road lane is missing", self.solve("east", stop=True))
        self.check_still_built("lane", 14 * 7, stale=True)

    def test_deleting_an_unbuilt_road_has_no_standing_blocks(self):
        self.road([[12, 65, 12], [25, 65, 12]])
        self.solve()
        self.plan()
        self.archive("lane")
        self.settled([])

    def test_deleting_the_last_road_after_restoring_ground_releases_its_record(self):
        original = self.capture()
        for y, half in ((65, "lower"), (66, "upper")):
            put(original, (15, y, 12), "tall_grass", half=half)
        self.save(original)
        line = [[12, 65, 12], [25, 65, 12]]
        self.road(line)
        self.solve()
        self.build(self.plan())
        self.road(line, extra="remove = yes")
        self.solve()
        path = self.plan()
        restored = {tuple(c["at"]) for c in planned_cells(path)
                    if c["kind"] == "write" and c["owner"]["role"] == "roadways:ground"}
        self.assertEqual(restored, {(15, 65, 12), (15, 66, 12)})
        self.build(path)
        self.solve()
        self.settled(["lane"])
        self.assertEqual(self.capture()["chunks"], original["chunks"])
        self.archive("lane")
        self.check_release([], ["lane"])
        self.road(line, name="east")
        self.solve("east")
        self.plan()

    def take_out_crossing(self, leaving, staying):
        """Use the complete, independently built survivor as the expected street after withdrawal."""
        lines = {"west": [[16, 65, 48], [80, 65, 48]], "lane": [[48, 65, 80], [48, 65, 16]]}
        self.road(lines[staying], 13, "std_street", name=staying)
        self.solve(staying)
        self.build(self.plan())
        single = self.capture()["chunks"]

        self.setUp()
        original = self.capture()["chunks"]
        self.road(lines["west"], 13, "std_street", name="west")
        self.solve("west")
        self.build(self.plan())
        self.solve("west")
        self.road(lines["lane"], 13, "std_street")
        names = ["lane", "west"]
        self.stale(names)
        self.build(self.plan())
        self.stale(names)
        self.settled(names)
        _, first = handover(self.payloads("west")[0])
        self.assertIn((48, 65, 48), first)

        self.road(lines[leaving], 13, "std_street", name=leaving, extra="remove = yes")
        self.stale(names)
        self.build(self.plan())
        self.stale(names)
        self.settled(names)
        self.assertEqual(self.capture()["chunks"], single)
        _, claims = handover(self.payloads(staying)[0])
        self.assertEqual(claims[48, 65, 48], first[48, 65, 48])
        self.archive(leaving)
        # When the first keeper leaves, the survivor confirms some unchanged paving.
        self.check_release([staying], ["west"] if leaving == "west" else [])

        self.road(lines[staying], 13, "std_street", name=staying, extra="remove = yes")
        self.solve(staying)
        self.build(self.plan())
        self.solve(staying)
        self.settled([staying])
        self.archive(staying)
        self.check_release([])
        self.assertEqual(self.capture()["chunks"], original)

    def test_removing_the_second_street_closes_the_first_streets_gap(self):
        self.take_out_crossing("lane", "west")

    def test_removing_the_original_keeper_passes_its_ground_to_the_second_street(self):
        self.take_out_crossing("west", "lane")

    def test_finished_lane_check_stops_before_replacing_any_file(self):
        registry = terrain.registry()
        registry["blocks"]["minecraft:torch"] = {
            "mod": "minecraft", "traits": {"block_entity": False},
            "states": {"default": {}, "properties": {}},
        }
        self.registry, self.snapshot = save_capture(self.site, registry, terrain.capture("level"))
        self.road([[12, 65, 12], [25, 65, 12]], extra='kit = "kits/local.aekit"')
        kit = self.site / "roads" / "data/kits/local.aekit"
        kit.parent.mkdir(parents=True)
        kit.write_bytes((Path(__file__).resolve().parents[1] / "library/data/kits/plain.aekit").read_bytes())
        self.solve()
        before = self.payloads("lane")
        plain = kit.read_text()
        for block in ("minecraft:water", "minecraft:torch"):
            with self.subTest(block=block):
                kit.write_text(plain.replace("minecraft:gray_concrete", block))
                self.assertIn("lane surface breaks", self.solve(stop=True))
                self.assertEqual(self.payloads("lane"), before)

        (self.site / "roads" / "trail.ae").write_text(
            "road_type trail { strips = [{ name = path use = walk paint = surface }] }\n")
        self.road([[12, 64, 12], [25, 64, 12]], 3, "trail", extra='kit = "kits/local.aekit"')
        kit.write_text(plain.replace("minecraft:bricks", "minecraft:torch"))
        self.assertIn("walk surface breaks", self.solve(stop=True))
        self.assertEqual(self.payloads("lane"), before)

    def test_height_of_the_finished_lane_includes_partial_blocks(self):
        self.road([[12, 65, 20], [35, 65, 20]], 3, "split")
        design = self.site / "roads" / "split.ae"
        design.write_text("""road_type split {
  step = asphalt
  strips = [
    { name = a use = drive width = 1 paint = step },
    { name = b use = drive width = 1 paint = asphalt },
    { name = c use = drive up = 1 paint = asphalt }
  ]
}
""")
        # The first top is a bottom slab at 65.5. A full step on the middle strip reaches 67.
        self.assertIn("more than one block", self.solve(stop=True))
        design.write_text(design.read_text().replace("paint = step", "paint = asphalt"))
        self.solve()
        self.plan()

    def test_a_thin_step_does_not_hide_a_wall_under_it(self):
        registry = terrain.registry()
        registry["blocks"]["minecraft:white_carpet"] = {
            "mod": "minecraft", "traits": {"block_entity": False},
            "states": {"default": {}, "properties": {}}}
        self.registry, self.snapshot = save_capture(self.site, registry, terrain.capture("level"))
        kit = self.site / "roads" / "data/kits/tiles.aekit"
        kit.parent.mkdir(parents=True)
        plain = (Path(__file__).resolve().parents[1] / "library/data/kits/plain.aekit").read_text()
        kit.write_text(plain.replace("minecraft:white_concrete", "minecraft:white_carpet"))
        self.road([[12, 65, 20], [35, 65, 20]], 3, "narrow", extra='kit = "kits/tiles.aekit"')
        design = self.site / "roads" / "narrow.ae"
        design.write_text("""road_type narrow {
  step = line
  strips = [
    { name = a use = drive width = 1 paint = line },
    { name = b use = drive width = 1 paint = railing },
    { name = c use = drive up = 1 paint = asphalt }
  ]
}
""")
        # The middle wall reaches 24/16 even with a carpet at 17/16 above its base.
        self.assertIn("more than one block", self.solve(stop=True))
        self.road([[12, 65, 20], [35, 66, 20]], 1, "narrow", extra='kit = "kits/tiles.aekit"')
        design.write_text(
            "road_type narrow { step = line strips = [{ name = lane use = drive paint = railing }] }\n")
        self.solve()

    def wet_edge(self):
        registry = terrain.registry()
        registry["blocks"]["minecraft:mangrove_roots"] = {
            "mod": "minecraft", "traits": {"block_entity": False},
            "states": {"default": {"waterlogged": "false"},
                       "properties": {"waterlogged": ["false", "true"]}}}
        self.registry, self.snapshot = save_capture(self.site, registry, terrain.capture("level"))
        kit = self.site / "roads" / "data/kits/tiles.aekit"
        kit.parent.mkdir(parents=True)
        plain = (Path(__file__).resolve().parents[1] / "library/data/kits/plain.aekit").read_text()
        kit.write_text(plain.replace("minecraft:light_gray_concrete",
                                     "minecraft:polished_andesite_slab[type=bottom,waterlogged=true]"))
        self.road([[12, 65, 20], [35, 65, 20]], 3, "narrow", extra='kit = "kits/tiles.aekit"')
        (self.site / "roads" / "narrow.ae").write_text("""settings earthworks {
  extra_natural = [
    { block = "minecraft:mangrove_roots" },
    { block = "minecraft:polished_andesite_slab" }
  ]
}
road_type narrow {
  strips = [
    { name = a use = edge width = 1 paint = edge },
    { name = b use = drive paint = asphalt },
    { name = c use = edge width = 1 paint = edge }
  ]
}
""")
        capture = self.capture()
        for z in (19, 21):
            for x in range(12, 36):
                put(capture, (x, 65, z), "mangrove_roots", waterlogged="true")
            for x in (11, 36):
                put(capture, (x, 65, z), "dirt")
        for z in (18, 22):
            for x in range(12, 36):
                if (x, z) != (20, 18):
                    put(capture, (x, 65, z), "dirt")
        return capture

    def test_wet_paving_must_not_open_a_water_source_to_a_dry_neighbor(self):
        capture = self.wet_edge()
        self.save(capture)
        self.assertIn("Water would flow into this cell", self.solve(stop=True))
        put(capture, (20, 65, 18), "water", level="7")
        self.save(capture)
        self.assertIn("strengthen flowing water", self.solve(stop=True))
        put(capture, (20, 65, 18), "water", level="1")
        self.save(capture)
        self.solve()
        put(capture, (20, 65, 18), "dirt")
        self.save(capture)
        self.solve()

    def test_replacing_a_wet_slab_must_keep_the_fall_below_it_fed(self):
        capture = self.wet_edge()
        put(capture, (20, 65, 18), "dirt")
        put(capture, (20, 65, 19), "polished_andesite_slab", type="top", waterlogged="true")
        put(capture, (20, 65, 20), "dirt")
        put(capture, (20, 64, 19), "water", level="8")
        self.save(capture)
        self.assertIn("cut off flowing water", self.solve(stop=True))
        put(capture, (20, 64, 19), "water", level="0")
        self.save(capture)
        self.solve()

    def test_a_wet_edge_must_not_turn_a_fall_into_a_source(self):
        capture = self.wet_edge()
        put(capture, (20, 65, 18), "water", level="8")
        put(capture, (20, 66, 18), "water", level="0")
        put(capture, (20, 65, 17), "dirt")
        self.save(capture)
        self.solve()
        put(capture, (20, 65, 17), "water", level="0")
        self.save(capture)
        self.assertIn("neighboring sources", self.solve(stop=True))

    def test_a_wall_across_a_climb_rises_more_than_one_block(self):
        self.road([[12, 65, 20], [35, 66, 20]], 3, "narrow")
        design = self.site / "roads" / "narrow.ae"
        for paint in ("railing", "asphalt", "step"):
            with self.subTest(paint=paint):
                design.write_text("road_type narrow { step = " + paint +
                                  " strips = [{ name = lane use = drive paint = asphalt }] }\n")
                if paint == "railing":
                    self.assertIn("more than one block", self.solve(stop=True))
                else:
                    self.solve()

    def test_a_bridge_moves_its_footing_away_from_a_fall_beside_a_dry_gap(self):
        """The proposed bridge must keep the opening dry even after the deck is built."""
        capture = terrain.capture("river")
        capture["chunks"] = [
            terrain.chunk(*chunk["chunk"], lambda x, z: (61, 62) if 36 <= x < 68 else (64, None))
            for chunk in capture["chunks"]
        ]
        names = ["lane", "lane_bridge_23"]

        def propose():
            self.save(capture)
            (self.site / "roads" / "settings.ae").write_text("settings urban_infrastructure { clear_over_water = 0 }\n")
            self.road([[12, 65, 40], [89, 65, 40]], extra="bridge_type = std_piers")
            self.accept_bridge(self.bridge_offer())
            self.stale(names[1:])

        propose()
        corner = (42, 59, 39)
        self.assertIn(corner, {tuple(cell["at"]) for cell in planned_cells(self.plan())})

        # A source above the footing feeds a fall beside a dry opening. Filling the
        # bottom would divert the water into the opening, which no element writes.
        for y in range(59, 62):
            put(capture, (42, y, 39), "water", level="8")
        put(capture, (41, 60, 39), "air")
        self.assertEqual(read(capture, (41, 61, 39))["block"], "minecraft:grass_block")
        self.save(capture)
        # Changing a saved footing is still a refusal. Start the wet case from
        # the original design, with no previously accepted supports.
        event = run(self.ae, self.site, "solve", names[1], "--component", "urban_infrastructure",
                    "--solver", "bridge", *self.inputs, expect=1)[-1]
        self.assertIn("This block changed since the Saved solution was accepted",
                      event["result"]["report"]["summary"])
        self.setUp()
        propose()
        path = self.plan()
        writes = {tuple(cell["at"]) for cell in planned_cells(path)}
        self.assertNotIn(corner, writes)
        self.assertIn((46, 59, 39), writes)
        self.assertNotIn((41, 60, 39), writes)
        self.build(path)
        built = self.capture()
        for at in (corner, (42, 60, 39), (41, 60, 39), (41, 61, 39)):
            self.assertEqual(read(built, at), read(capture, at))
        self.stale(names)
        self.settled(names)

        design = self.site / "roads" / "lane.ae"
        design.write_text(design.read_text().replace("{", "{ remove = yes"))
        self.stale(names)
        self.build(self.plan())
        self.stale(names)
        self.settled(names)
        self.assertEqual(self.capture()["chunks"], capture["chunks"])

    def test_withdrawal_beside_a_contained_fall_and_its_foot(self):
        self.road([[12, 65, 20], [35, 65, 20]], 1, "narrow")
        (self.site / "roads" / "narrow.ae").write_text(
            "road_type narrow { strips = [{ name = lane use = drive paint = asphalt }] }\n")
        self.solve()
        self.build(self.plan())
        self.road([], 1, "narrow", extra="remove = yes")
        capture = self.capture()
        for y in range(65, 69):
            put(capture, (20, y, 19), "water", level="0" if y == 68 else "8")
            for x, z in ((19, 19), (21, 19), (20, 18), (20, 20)):
                if y != 65 or z != 20:
                    put(capture, (x, y, z), "dirt")
        self.save(capture)
        self.assertIn("Water would flow into this cell", self.solve(stop=True))

        # A dry slab can accept a source, but not a stream falling onto it.
        put(capture, (20, 64, 19), "polished_andesite_slab", type="bottom", waterlogged="false")
        self.save(capture)
        self.assertIn("Water would flow into this cell", self.solve(stop=True))
        put(capture, (20, 64, 19), "polished_andesite_slab", type="bottom", waterlogged="true")
        self.save(capture)
        self.solve()

        # Extending the fall below deck level carries the water past the opening.
        put(capture, (20, 64, 19), "water", level="8")
        self.save(capture)
        self.solve()
        self.plan()

    def test_withdrawing_a_lane_beside_a_stream_prefers_a_nearer_drop(self):
        self.road([[12, 65, 20], [35, 65, 20]], 1, "narrow")
        (self.site / "roads" / "narrow.ae").write_text(
            "road_type narrow { strips = [{ name = lane use = drive paint = asphalt }] }\n")
        self.solve()
        self.build(self.plan())
        self.road([], 1, "narrow", extra="remove = yes")
        capture = self.capture()
        put(capture, (20, 65, 19), "water", level="0")
        for z in (17, 18, 19):
            for x in (19, 21):
                put(capture, (x, 65, z), "dirt")
        put(capture, (20, 65, 18), "dirt")
        put(capture, (20, 65, 17), "dirt")
        self.save(capture)
        self.assertIn("Water would flow into this cell", self.solve(stop=True))

        # The existing outlet has a direct drop. The lane would take a longer route.
        put(capture, (20, 65, 18), "water", level="1")
        put(capture, (20, 64, 18), "water", level="8")
        self.save(capture)
        self.solve()
        self.plan()

    def test_a_newly_open_wet_face_keeps_its_shorter_outlet(self):
        capture = self.wet_edge()
        put(capture, (20, 65, 18), "dirt")
        put(capture, (12, 65, 18), "air")
        put(capture, (11, 65, 19), "water", level="1")
        put(capture, (11, 64, 19), "water", level="8")
        put(capture, (10, 65, 19), "water", level="0")
        for x, z in ((9, 19), (10, 18), (10, 20), (11, 18), (11, 20), (12, 20)):
            put(capture, (x, 65, z), "dirt")
        self.save(capture)
        self.solve()

        # A tied route opens both outlets.
        put(capture, (12, 64, 18), "air")
        self.save(capture)
        self.assertIn("Water would flow into this cell", self.solve(stop=True))
        put(capture, (12, 64, 18), "dirt")

        # Without the shorter outlet, the same wet edge floods the dry bank.
        put(capture, (11, 65, 19), "dirt")
        put(capture, (11, 64, 19), "dirt")
        self.save(capture)
        self.assertIn("Water would flow into this cell", self.solve(stop=True))

    def test_a_passing_fall_can_keep_an_existing_stream_fed(self):
        capture = self.wet_edge()
        kit = self.site / "roads" / "data/kits/tiles.aekit"
        kit.write_text(kit.read_text().replace("polished_andesite_slab[type=bottom,waterlogged=true]",
                                               "mangrove_roots[waterlogged=true]"))
        put(capture, (20, 65, 19), "polished_andesite_slab", type="bottom", waterlogged="true")
        put(capture, (20, 65, 18), "water", level="1")
        put(capture, (20, 65, 20), "dirt")
        for y in (64, 65, 66):
            put(capture, (20, y, 17), "water", level="0" if y == 66 else "8")
            for x, z in ((19, 17), (21, 17), (20, 16), (20, 18)):
                if z != 18 or y != 65:
                    put(capture, (x, y, z), "dirt")
        self.save(capture)
        self.solve()

        for y in (64, 65, 66):
            put(capture, (20, y, 17), "dirt")
        self.save(capture)
        self.assertIn("cut off flowing water", self.solve(stop=True))

    def test_a_sealed_bottom_slab_cannot_divert_water_from_a_withdrawn_lane(self):
        self.road([[12, 65, 20], [35, 65, 20]], 1, "narrow")
        (self.site / "roads" / "narrow.ae").write_text(
            "road_type narrow { strips = [{ name = lane use = drive paint = asphalt }] }\n")
        self.solve()
        self.build(self.plan())
        saved = self.payloads("lane")
        self.road([], 1, "narrow", extra="remove = yes")
        capture = self.capture()
        for x in range(17, 24):
            for z in (17, 18, 19):
                put(capture, (x, 65, z), "dirt")
        put(capture, (20, 65, 19), "polished_andesite_slab", type="top", waterlogged="true")
        put(capture, (20, 64, 18), "water", level="0")
        for x in (19, 21):
            put(capture, (x, 65, 18), "water", level="0")
        for x in (18, 22):
            put(capture, (x, 65, 18), "water", level="1")
            put(capture, (x, 64, 18), "water", level="8")
        # A wet top slab or a new source can occupy the outlet before the lane opens.
        for block, properties in (
                ("polished_andesite_slab", {"type": "bottom", "waterlogged": "false"}),
                ("polished_andesite_slab", {"type": "top", "waterlogged": "false"}),
                ("polished_andesite_slab", {"type": "top", "waterlogged": "true"}),
                ("water", {"level": "0"}),
                ("water", {"level": "1"})):
            with self.subTest(block=block, properties=properties):
                put(capture, (20, 65, 18), block, **properties)
                self.save(capture)
                self.assertIn("Water would flow into this cell", self.solve(stop=True))
                self.assertEqual(self.payloads("lane"), saved)

        # The contained fall remains open with solid sides and no competing sources.
        for x in (18, 19, 21, 22):
            put(capture, (x, 65, 18), "stone")
        for x in (18, 22):
            put(capture, (x, 64, 18), "stone")
        put(capture, (20, 65, 18), "water", level="1")
        put(capture, (20, 64, 18), "water", level="8")
        self.save(capture)
        self.solve()
        plan = self.plan()
        clear, = [cell for cell in planned_cells(plan) if cell["at"] == [20, 65, 20]]
        self.assertEqual(clear["kind"], "clear")
        self.build(plan)
        self.assertEqual(read(self.capture(), (20, 65, 20))["block"], "minecraft:air")

    def test_a_sponge_must_not_drain_the_water_beside_the_road(self):
        registry = terrain.registry()
        for name in ("sponge", "wet_sponge"):
            registry["blocks"]["minecraft:" + name] = registry["blocks"]["minecraft:stone"]
        self.registry, self.snapshot = save_capture(self.site, registry, terrain.capture("level"))
        self.road([[12, 65, 20], [35, 65, 20]], 1, "narrow", extra='kit = "kits/blocks.aekit"')
        (self.site / "roads" / "narrow.ae").write_text(
            "road_type narrow { strips = [{ name = lane use = drive paint = asphalt }] }\n")
        kit = self.site / "roads" / "data/kits/blocks.aekit"
        kit.parent.mkdir(parents=True)
        plain = (Path(__file__).resolve().parents[1] / "library/data/kits/plain.aekit").read_text()
        dry = plain.replace("minecraft:gray_concrete", "minecraft:sponge")
        kit.write_text(dry)
        capture = self.capture()
        for at in ((19, 65, 19), (21, 65, 19), (20, 65, 18), (20, 65, 20)):
            put(capture, at, "dirt")
        self.save(capture)
        self.solve()
        put(capture, (20, 65, 19), "water", level="0")
        self.save(capture)
        kit.write_text(dry.replace("minecraft:sponge", "minecraft:wet_sponge"))
        self.solve()
        before = self.payloads("lane")
        kit.write_text(dry)
        self.assertIn("absorb water", self.solve(stop=True))
        self.assertEqual(self.payloads("lane"), before)

    def test_a_dry_slab_stays_dry_when_both_sources_have_closer_drops(self):
        capture = self.capture()
        for z, outlet in ((19, 18), (21, 22)):
            put(capture, (20, 65, z), "water", level="0")
            put(capture, (20, 65, outlet), "water", level="1")
            put(capture, (20, 64, outlet), "water", level="8")
            for x in (19, 21):
                put(capture, (x, 65, z), "dirt")
                put(capture, (x, 65, outlet), "dirt")
        put(capture, (20, 65, 17), "dirt")
        put(capture, (20, 65, 23), "dirt")
        self.save(capture)
        self.road([[12, 65, 20], [35, 65, 20]], 1, "narrow")
        (self.site / "roads" / "narrow.ae").write_text(
            "road_type narrow { strips = [{ name = lane use = drive paint = step }] }\n")
        self.solve()
        self.plan()
        before = self.payloads("lane")
        for blocked in (18, 22):
            with self.subTest(blocked=blocked):
                put(capture, (20, 65, blocked), "dirt")
                self.save(capture)
                self.assertIn("form a source", self.solve(stop=True))
                self.assertEqual(self.payloads("lane"), before)
                put(capture, (20, 65, blocked), "water", level="1")

    def test_sources_at_both_sides_of_a_lane(self):
        capture = self.capture()
        for x in range(10, 38):
            for z in range(18, 23):
                if z in (19, 21) and 11 <= x <= 36:
                    put(capture, (x, 65, z), "water", level="0")
                else:
                    put(capture, (x, 65, z), "dirt")
        self.save(capture)
        self.road([[12, 65, 20], [35, 65, 20]], 1, "narrow", extra='kit = "kits/narrow.aekit"')
        (self.site / "roads" / "narrow.ae").write_text(
            "road_type narrow { strips = [{ name = lane use = drive paint = asphalt }] }\n")
        kit = self.site / "roads" / "data/kits/narrow.aekit"
        kit.parent.mkdir(parents=True)
        plain = (Path(__file__).resolve().parents[1] / "library/data/kits/plain.aekit").read_text()
        kit.write_text(plain)
        self.solve()
        self.plan()
        before = self.payloads("lane")
        kit.write_text(plain.replace("minecraft:gray_concrete", "minecraft:polished_andesite_slab[type=bottom]"))
        self.assertIn("form a source", self.solve(stop=True))
        self.assertEqual(self.payloads("lane"), before)

    def test_repaint_must_leave_a_preexisting_matching_block(self):
        capture = self.capture()
        put(capture, (17, 65, 20), "gray_concrete")
        self.save(capture)
        line = [[12, 65, 20], [35, 65, 20]]
        self.road(line)
        self.solve()
        before = self.payloads("lane")
        self.road(line, kind="std_path")
        self.assertIn("minecraft:gray_concrete", self.solve(stop=True))
        self.assertEqual(self.payloads("lane"), before)

    def test_withdrawal_does_not_release_water_into_the_old_lane(self):
        self.road([[12, 65, 20], [35, 65, 20]], 1, "narrow")
        (self.site / "roads" / "narrow.ae").write_text(
            "road_type narrow { strips = [{ name = lane use = drive paint = asphalt }] }\n")
        self.solve()
        self.build(self.plan())
        before = self.payloads("lane")
        original = self.snapshot
        self.road([], 1, "narrow", extra="remove = yes")
        # The Engine flags the unsupported source above before the lowered-block check.
        for water, reason in (((20, 65, 19), "Water would flow into this cell"),
                              ((20, 66, 20), "leave minecraft:water unsupported")):
            with self.subTest(source=water):
                self.snapshot = original
                capture = self.capture()
                if water[1] == 65:
                    for bank in ((19, 65, 19), (21, 65, 19), (20, 65, 18)):
                        put(capture, bank, "dirt")
                put(capture, water, "water", level="0")
                self.save(capture)
                self.assertIn(reason, self.solve(stop=True))
                self.assertEqual(self.payloads("lane"), before)

    def test_empty_line_can_withdraw_a_built_road(self):
        self.road([[12, 65, 20], [35, 65, 20]])
        self.solve()
        self.build(self.plan())
        self.road([], extra="remove = yes")
        self.solve()
        self.build(self.plan())
        self.solve()
        self.settled(["lane"])
        self.assertEqual(read(self.capture(), (17, 65, 20))["block"], "minecraft:air")

    def test_stale_kit_and_rejected_store_offer(self):
        self.road([[12, 65, 12], [25, 65, 12]], extra='kit = "kits/local.aekit"')
        kit = self.site / "roads" / "data/kits/local.aekit"
        kit.parent.mkdir(parents=True)
        kit.write_bytes((Path(__file__).resolve().parents[1] / "library/data/kits/plain.aekit").read_bytes())
        self.solve()
        before = self.payloads("lane")
        kit.write_text(kit.read_text().replace("minecraft:gray_concrete", "minecraft:bricks"))
        event = run(self.ae, self.site, "plan", *self.inputs, expect=1)[-1]
        self.assertEqual([(f["code"], f["cause"]) for f in event["findings"]], [("AE3005", "stale")])
        result = run(self.ae, self.site, "solve", "lane", "--component", "roadways",
                     "--solver", "road", *self.inputs)[-1]["result"]
        moves = validate_offer(self.site, result, "lane", ROAD_MEMBERS, store=ROAD_STORE, guard=(self.ae, self.inputs))
        self.assertEqual(len(moves), 5)
        self.assertEqual(self.payloads("lane"), before)
        moves[-1][0].write_bytes(b"changed")
        with self.assertRaises(ReviewRefused):
            accept(self.site, result, "lane", ROAD_MEMBERS, store=ROAD_STORE, guard=(self.ae, self.inputs))
        self.assertEqual(self.payloads("lane"), before)
        self.solve()
        self.assertNotEqual(self.payloads("lane"), before)
        self.assertTrue(any(cell["to"]["block"] == "minecraft:bricks" for cell in planned_cells(self.plan())))

    def test_protection_and_upper_half(self):
        self.road([[12, 65, 12], [25, 65, 12]])
        guard = self.site / "roads" / "guard.ae"
        guard.write_text("protection well { box = { min = [15,65,12] max = [15,65,12] } }\n")
        self.assertIn("protection", self.solve(stop=True))
        guard.unlink()
        capture = self.capture()
        put(capture, (15, 65, 12), "tall_grass", half="lower")
        put(capture, (15, 66, 12), "tall_grass", half="upper")
        self.save(capture)
        self.road([[12, 66, 12], [25, 66, 12]])
        self.assertEqual(
            "The road covers only the top of minecraft:tall_grass at (15, 66, 12). Raise or lower the line.",
            self.solve(stop=True))

    def test_limits_and_missing_kit_role(self):
        self.road([[12, 80, 12], [25, 80, 12]])
        self.assertIn("over low ground at stations 0 to 13", self.solve())
        self.check_unclaimed("stations 0 to 13", 14 * 7)
        self.road([[12, 65, 12], [25, 65, 12]], width=9223372036854775807)
        self.assertIn("width", self.solve(stop=True))
        self.road([[12, 65, 12], [25, 65, 12]], extra='kit = "kits/short.aekit"')
        kit = self.site / "roads" / "data/kits/short.aekit"
        kit.parent.mkdir(parents=True)
        kit.write_text('kit short { version = 1 roles = { asphalt = "minecraft:bricks" } legend = { a = asphalt } }\n')
        self.assertIn("lacks the role edge", self.solve(stop=True))


if __name__ == "__main__":
    from road_runner import run_fixtures

    run_fixtures(sys.argv)
