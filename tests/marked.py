"""Exercise marked meetings with the installed worker and the locked plain kit."""

from collections import defaultdict
from math import hypot
from pathlib import Path
import sys

from ae import local, run, solved_payload
from capture import planned_cells
from gate_detail import REVISION, Reader
from junctions import Junctions
from proof import terrain
import roads


TYPES = ("std_crossing", "std_signals", "std_crosswalk")
SHAPES = ("Crossing", "T intersection", "Slanted crossing")
SIDES = ("right", "left")
HERE = Path(__file__).resolve().parent
KIT = HERE.parent / "library/data/kits/plain.aekit"
BASE = (48, 65, 48)
FACING = ("east", "south", "west", "north")
VECTORS = ((1, 0), (0, 1), (-1, 0), (0, -1))
SIGNAL = ("curb", "curb", "planter", "amber", "red", "face")
SIGN = ("curb", "curb", "line", "face")
BLOCKS = {"curb": "polished_andesite", "planter": "green_concrete", "amber": "yellow_concrete",
          "red": "red_concrete", "face": "observer", "line": "white_concrete"}


def crossing(site, line, width=13, ends=(8, 88)):
    """Run the second street in reverse, from the south toward the north."""
    site.road([[ends[0], 65, 48], [ends[1], 65, 48]], width, "std_street", name="west")
    site.road(line, width, "std_street")


def diagonal(site):
    """The nominal curb offset can fall outside its station on a 45-degree walk."""
    crossing(site, [[88, 65, 88], [8, 65, 8]])
    (site.site / "roads" / "meeting.ae").write_text(
        "junction meeting { roads = [west, lane] at = [48, 65, 48] type = std_signals }\n")


def station_bands(site, name):
    """Read the independent road's walked stations and assigned strip columns."""
    reader = Reader(solved_payload(site, name, "detail"))
    if (reader.take(5) != b"AERD\3" or reader.word() != REVISION or reader.token() != "road"
            or reader.token() != name or reader.choice(1)):
        raise AssertionError(f"Expected a standing AERD for {name}")
    reader.take(4 * 32 + 24)
    if reader.choice(1):
        raise AssertionError("Expected an unfollowed line")
    reader.take(2 * 32)
    stations = []
    for _ in reader.count(18):
        stations.append(reader.position())
        reader.take(6)
    reader.take(4 * reader.word())
    if reader.word():
        raise AssertionError("Expected a level road")
    bands = defaultdict(dict)
    for _ in reader.count(21):
        x, z, index, y = (reader.word() for _ in range(4))
        reader.choice(2)
        strip = reader.token()
        reader.token()
        bands[index][x, y, z] = strip
    return stations, bands


def paint(answer):
    """Read the finished deck rather than counting a white panel as a stripe."""
    return {(x, col.top, z) for (x, _, z), col in answer.columns.items()
            if answer.roles[x, col.top, z] == "line"}


class Marked(Junctions):
    def design(self, kind, names=("west", "lane"), center=BASE, extra=""):
        (self.site / "roads" / "meeting.ae").write_text(
            f"junction meeting {{ roads = [{', '.join(names)}] at = {list(center)} "
            f"type = {kind} {extra} }}\n")

    def land(self, names, junction="meeting", warnings=()):
        """Require the Engine plan, exact ownership and a second plan with only confirmations."""
        path = self.plan(warnings)
        answer, _ = self.verify(names, path, junction)
        self.build(path)
        capture = self.capture()
        for at in answer.fittings:
            block, properties = answer.cells[at][2]
            self.assertEqual(roads.read(capture, at), {"block": block, "properties": properties})
        self.stale([*names, junction])
        self.settled([*names, junction])

    def check_part(self, answer, origin, turn, name, stack):
        """Compare every cell and full state with the kit in the arriving driver's frame."""
        x, y, z = origin
        base = answer.columns[x, answer.center[1], z]
        self.assertIn(base.use, (1, 2))
        self.assertEqual(y, base.top + 1)
        dx, dz = VECTORS[turn]
        expected = {(x, y + i, z): ((0, i, 0), role) for i, role in enumerate(stack)}
        if name == "signal":
            expected[x - dz, y + 5, z + dx] = (0, 5, 1), "amber"
        actual = {at: f for at, f in answer.fittings.items() if f.origin == origin}
        self.assertEqual(set(actual), set(expected))
        for at, (offset, role) in expected.items():
            self.assertEqual(actual[at], (name, origin, turn, offset))
            self.assertEqual(answer.roles[at], role)
            properties = {"facing": FACING[turn], "powered": "false"} if role == "face" else {}
            self.assertEqual(answer.cells[at][2], ("minecraft:" + BLOCKS[role], properties))
            self.assertEqual(answer.claims[at], (0, ("minecraft:air", {})))
            col = answer.columns[at[0], answer.center[1], at[2]]
            if col.use == 0:
                self.assertGreater(at[1], col.top + answer.clearance)
                self.assertFalse(any((at[0], h, at[2]) in answer.cells
                                     for h in range(col.top + 1, at[1])))

    def arms(self, answer, shape, side, names=("west", "lane")):
        """Identify each approach from the saved station walk, independent of junction paint."""
        result = []
        cx, _, cz = answer.center
        for name in names:
            stations, bands = station_bands(self.site, name)
            middle = stations.index(answer.center)
            directions = (-1,) if shape == SHAPES[1] and name == "lane" else (-1, 1)
            for direction in directions:
                edge = middle
                while True:
                    x, _, z = stations[edge + direction]
                    if (x - cx) ** 2 + (z - cz) ** 2 > answer.radius ** 2:
                        break
                    edge += direction
                near = "right" if (direction < 0) == (side == "right") else "left"
                result.append((stations, bands, edge, direction, near))
        return result

    def check_arms(self, answer, shape, side, signals, names=("west", "lane")):
        """Check each transverse band, stop line, lowered walk and near-side support."""
        expected = set()
        origins = set()
        arrows = []
        heights = {}
        if shape == SHAPES[2]:
            for owner in ("west", "lane", "meeting"):
                if owner == "meeting":
                    cells = answer.cells
                else:
                    cells, _ = roads.handover(solved_payload(self.site, owner, "detail"))
                for (x, y, z), (action, _, _) in cells.items():
                    if action == 0:
                        heights[x, z] = max(heights.get((x, z), y), y)
        cx, _, cz = answer.center
        for stations, bands, edge, direction, near in self.arms(answer, shape, side, names):
            def station(back):
                return edge + direction * back

            x, _, z = stations[station(5)]
            x0, _, z0 = stations[station(4)]
            turn = VECTORS.index((x - x0, z - z0))
            dx, dz = VECTORS[turn]
            crossing_cells = {}
            for back in range(1, 4):
                band = bands[station(back)]
                crossing_cells.update(band)
                lanes = {at for at, strip in band.items() if strip == "lanes"}
                self.assertTrue(lanes)
                before = len(expected)
                for at in band:
                    self.assertEqual(answer.columns[at].top, 65, at)
                if shape == SHAPES[2]:
                    # For three drive offsets, only the walked centerline stays unpainted.
                    expected.update(lanes.difference(stations))
                else:
                    self.assertEqual(len(lanes), 7)
                    expected.update(p for p in lanes if ((p[0] - cx) * dz - (p[2] - cz) * dx) % 2)
                self.assertGreater(len(expected), before, (stations[station(back)], back))

            if shape == SHAPES[2]:
                # Follow the real completed cells, including any layers left to the road.
                level = {at: strip for at, strip in crossing_cells.items()
                         if heights[at[0], at[2]] == at[1]}
                pending = [at for at in level if at in expected]
                reached = set()
                while pending:
                    x, y, z = pending.pop()
                    strip = level.pop((x, y, z), None)
                    if strip is not None:
                        reached.add(strip)
                        pending.extend((x + dx, y, z + dz) for dx, dz in VECTORS)
                self.assertTrue({"walk_left", "walk_right"} <= reached,
                                (stations[station(1)], reached))

            if signals:
                band = bands[station(5)]
                lanes = {p for p, strip in band.items() if strip == "lanes"}
                curb, = (p for p, strip in band.items() if strip == "curb_" + near)
                origin = curb[0], 66, curb[2]
                self.check_part(answer, origin, turn, "signal", SIGNAL)
                origins.add(origin)
                stops = sorted(lanes, key=lambda p: (p[0] - x) * dz - (p[2] - z) * dx,
                               reverse=side == "right")[:len(lanes) // 2]
                self.assertTrue(stops)
                expected.update(stops)

            # Use the road's overall heading for traffic. On a slant the last walked
            # step can be perpendicular to the direction of travel.
            x, _, z = stations[edge - direction]
            dx = direction * (stations[-1][0] - stations[0][0])
            dz = direction * (stations[-1][2] - stations[0][2])
            length = hypot(dx, dz)
            dx, dz = dx / length, dz / length
            across = 1 if shape == SHAPES[2] else 2
            sign = 1 if side == "right" else -1
            arrows.append((x + sign * dz * across, z - sign * dx * across, -dx, -dz))
        self.assertEqual(paint(answer), expected)
        for at in expected:
            self.assertEqual(answer.cells[at][2], ("minecraft:white_concrete", {}))
        self.assertEqual({f.origin for f in answer.fittings.values()}, origins)
        return arrows

    def test_marked_built_crossing_reports_an_impossible_road_width(self):
        site = self.site / "roads/assembly.ae"
        site.write_text(site.read_text().replace("95, 120, 95", "159, 120, 159"))
        main = [[12, 65, 40], [147, 65, 40]]
        self.road(main, 13, "std_street", name="main")
        self.road([[100, 65, 12], [100, 65, 75]], 13, "std_street", name="cross")
        self.design("std_crossing", ("main", "cross"), (100, 65, 40))
        self.stale(["cross", "main", "meeting"])
        self.build(self.plan())
        self.road(main, 13, "std_avenue", name="main")
        reason = ("Road main has width 13. The fixed strips take 14 blocks and the remaining "
                  "strip needs at least 1. Set width to an odd number of at least 15 "
                  "or choose a different type.")
        expected = {"reason": reason, "subject": {"element": "roads.main", "member": "width"},
                    "box": {"min": main[0], "max": main[0]}}
        for name in ("main", "cross", "meeting"):
            solver = "junction" if name == "meeting" else "road"
            result = run(self.ae, self.site, "solve", name, "--component", "roadways",
                         "--solver", solver, *self.inputs, expect=1)[-1]["result"]
            self.check_stopped(result, expected)
        batch = run(self.ae, self.site, "solve", "--stale", *self.inputs, expect=1)[-1]
        self.assertEqual(batch["event"], "refused")
        self.assertEqual(local(batch["findings"][0]["name"]), "cross")
        self.check_stopped(batch["result"], expected)

    def check_stopped(self, result, expected):
        self.assertEqual(result["outcome"], "stopped")
        self.assertIsNone(result["edit"])
        self.assertFalse(result["files"])
        self.assertEqual(result["report"]["stops"], [expected])

    def test_marked_only_named_invalid_roads_stop_a_crossing(self):
        self.road([[16, 65, 40], [78, 65, 40]], 13, "std_street", name="west")
        self.road([[40, 65, 12], [40, 65, 78]], 13, "std_street")
        self.design("std_crossing", ("west", "lane"), (40, 65, 40))
        self.road([[16, 65, 40], [78, 65, 40]], 13, "std_avenue", name="broken")
        self.solve("west")
        self.solve_junction()
        self.assertEqual({arm.road for arm in self.answer().columns.values()}, {"west", "lane"})
        (self.site / "roads" / "broken.ae").unlink()

        self.road([[40, 65, 12], [40, 65, 78]], extra="remove = yes")
        command = ("solve", "meeting", "--component", "roadways", "--solver", "junction")
        result = run(self.ae, self.site, *command, *self.inputs, expect=1)[-1]["result"]
        self.check_stopped(result, {
            "reason": "Road lane is missing, removed or not a road.",
            "subject": {"element": "roads.meeting", "member": "roads"},
            "box": {"min": [40, 65, 40], "max": [40, 65, 40]},
        })
        (self.site / "roads" / "lane.ae").unlink()
        missing = run(self.ae, self.site, *command, *self.inputs, expect=1)[-1]
        self.assertIsNone(missing["result"])
        self.assertIn(("meeting", "unknown_read"),
                      [(local(f["name"]), f["cause"]) for f in missing["findings"]])

    def built_crossing_for_signals(self):
        """Save every block of the plain meeting, including its rounded walks and curbs."""
        crossing(self, [[48, 65, 80], [48, 65, 16]], ends=(16, 80))
        names = ["lane", "west"]
        self.stale(names)
        self.build(self.plan())
        self.stale(names)
        self.settled(names)
        plain = self.capture()["chunks"]
        self.design("std_signals")
        self.stale([*names, "meeting"])
        return plain

    def check_withdrawn_signals(self, plain):
        """A withdrawn junction has no cells. Its roads confirm the entire plain crossing."""
        self.assertIsNone(self.answer().center)
        path = self.plan(["lane", "west"], empty=["meeting"])
        self.assertFalse([cell for cell in planned_cells(path) if cell["kind"] != "confirm"])
        self.archive("meeting", ("solved", "formation"))
        self.check_release(["lane", "west"])
        self.assertEqual(self.capture()["chunks"], plain)

    def test_marked_signal_withdrawal_restores_the_plain_crossing_before_deletion(self):
        plain = self.built_crossing_for_signals()
        self.land(["lane", "west"])
        self.assertNotEqual(self.capture()["chunks"], plain)
        self.design("std_signals", extra="remove = yes")
        names = ["lane", "west", "meeting"]
        self.stale(names)
        self.build(self.plan())
        self.stale(names)
        self.check_withdrawn_signals(plain)

    def test_marked_deleting_built_signals_blocks_the_plan(self):
        self.built_crossing_for_signals()
        path = self.plan()
        writes = [c for c in planned_cells(path)
                  if c["kind"] == "write" and local(c["owner"]["element"]) == "meeting"]
        self.assertTrue(writes)
        self.land(["lane", "west"])
        self.archive("meeting", ("solved", "formation"))
        self.check_still_built("meeting", len(writes), stale=True)
        self.assertIn("Junction meeting is missing", self.solve("west", stop=True))

    def test_marked_unbuilt_signals_can_leave_without_an_apply(self):
        plain = self.built_crossing_for_signals()
        self.design("std_signals", extra="remove = yes")
        names = ["lane", "west", "meeting"]
        self.stale(names)
        self.check_withdrawn_signals(plain)

    def test_marked_signal_on_a_ramp_arm(self):
        self.road([[48, 65, 8], [48, 65, 88]], 21, "std_avenue", name="north")
        self.road([[8, 65, 48], [40, 65, 48]], 7, "std_ramp", name="ramp")
        self.design("std_signals", ("north", "ramp"), (40, 65, 48))
        self.stale(["north", "ramp", "meeting"])
        answer = self.answer()
        self.assertEqual(len({part.origin for part in answer.fittings.values()}), 3)
        for at, material in (((39, 66, 37), "smooth_stone"), ((38, 66, 37), "smooth_stone_slab")):
            self.assertEqual(answer.cells[at][2][0], "minecraft:" + material)
        # The avenue's median separates the two carriageways.
        self.build(self.plan())
        self.stale(["north", "ramp", "meeting"])
        self.settled(["north", "ramp", "meeting"])
        self.setUp()
        self.road([[8, 65, 48], [40, 65, 48]], 7, "std_ramp", name="ramp")
        self.design("std_signals", ("north", "ramp"), (40, 65, 48))
        self.road([[48, 65, 8], [48, 65, 88]], 21, self.full_height_walk("std_avenue"), name="north")
        self.stale(["north", "ramp", "meeting"])
        answer = self.answer()
        self.assertEqual(answer.radius, 10)
        self.assertEqual(len({part.origin for part in answer.fittings.values()}), 3)
        self.plan()

    def test_marked_library(self):
        """Use fresh sites for each traffic rule and geometry, sharing only the unchanged roads."""
        figures = defaultdict(dict)
        for shape in SHAPES:
            for side in SIDES:
                with self.subTest(shape=shape, side=side):
                    self.setUp()
                    (self.site / "roads" / "settings.ae").write_text(f"settings roadways {{ drive_on = {side} }}\n")
                    if shape == SHAPES[2]:
                        # This slant supports whole bars on both arms for all three types.
                        crossing(self, [[51, 65, 84], [45, 65, 12]], 9, (12, 84))
                    else:
                        end = 48 if shape == SHAPES[1] else 16
                        crossing(self, [[48, 65, 80], [48, 65, end]], ends=(16, 80))
                    for kind in TYPES:
                        self.design(kind)
                        if kind == TYPES[0] or shape == SHAPES[2]:
                            self.stale(["lane", "west", "meeting"])
                        else:
                            self.solve_junction()
                        answer = self.answer()
                        self.assertEqual(answer.center, BASE)
                        self.assertEqual(answer.drive_on, SIDES.index(side))
                        arrows = self.check_arms(answer, shape, side, kind == "std_signals")
                        figures[kind][shape, side] = answer, arrows
                        print(kind, shape, side, len(paint(answer)), "painted cells",
                              len(answer.fittings), "part cells", flush=True)
                        if (kind, shape, side) == ("std_signals", SHAPES[0], "right"):
                            self.stale(["lane", "west", "meeting"])
                            self.land(["lane", "west"])
        if self.output and all(len(views) == len(SHAPES) * len(SIDES) for views in figures.values()):
            from junction_draw import draw
            for kind, views in figures.items():
                draw(self.output, kind, views, SHAPES, SIDES)

    def low_site(self, top):
        """A one-chunk capture for the exact examples, including three layers at the world floor."""
        capture = self.capture()
        capture["box"].update(cx=0, cz=0, count_x=1, count_z=1)
        chunk = terrain.chunk(0, 0, lambda x, z: (63, None))
        if top == -62:
            blocks = {block["block"]: block for block in chunk["palette"]}
            chunk["palette"] = [blocks["minecraft:" + name] for name in
                                ("bedrock", "dirt", "grass_block", "air")]
            chunk["runs"] = [0, 256, 1, 256, 2, 256, 3, 381 * 256]
        capture["chunks"] = [chunk]
        self.save(capture)
        (self.site / "roads/assembly.ae").write_text(
            'assembly roads { dimension = "minecraft:overworld" bounds = { min = [0, -64, 0] max = [15, 120, 15] } }\n')

    def test_marked_mill_lane(self):
        self.low_site(-62)
        self.road([[0, -61, 7], [15, -61, 7]], name="mill_lane")
        (self.site / "roads" / "mill_crossing.ae").write_text(
            "junction mill_crossing { roads = [mill_lane] at = [7, -61, 7] type = std_crosswalk }\n")
        self.stale(["mill_lane", "mill_crossing"])
        answer = self.answer("mill_crossing")
        self.assertEqual(answer.center, (7, -61, 7))
        self.assertEqual(paint(answer), {(x, -61, z) for x in (6, 7, 8) for z in (5, 7, 9)})
        self.land(["mill_lane"], "mill_crossing")

    def test_marked_raised_crossing(self):
        self.low_site(63)
        self.road([[0, 64, 7], [15, 64, 7]], 13, "std_street")
        (self.site / "roads" / "raised.ae").write_text("""
junction_type raised_crossing {
  corner = 2
  marks = [
    { name = crossing back = 2 deep = 3 on = 2 off = 1 paint = line up = 1 }
  ]
}
""")
        self.design("raised_crossing", ["lane"], (7, 64, 7))
        self.stale(["lane", "meeting"])
        answer = self.answer()
        self.assertEqual(paint(answer), {(x, 65, z) for x in (6, 7, 8) for z in (4, 5, 7, 8, 10)})
        self.assertEqual({p for p, role in answer.roles.items() if role == "step"},
                         {(x, 65, z) for x in (5, 9) for z in range(4, 11)})
        for x in (6, 7, 8):
            for z in range(1, 14):
                self.assertEqual(answer.columns[x, 64, z].top, 65)
        self.land(["lane"])

    def test_marked_grade_starts_just_outside_the_arm(self):
        west_line = [[16, 65, 48], [58, 65, 48], [66, 66, 48], [80, 66, 48]]
        north_line = [[48, 65, 80], [48, 65, 16]]
        self.road(west_line, 13, "std_street", name="west")
        self.road(north_line, 13, "std_street")
        self.design("std_crossing")
        self.stale(["lane", "west", "meeting"])
        answer = self.answer()
        self.assertEqual(answer.radius, 10)
        west, _ = roads.handover(solved_payload(self.site, "west", "detail"))
        for z in range(42, 55):
            self.assertNotIn((62, 65, z), answer.columns)
            self.assertNotIn((62, 65, z), west)
            self.assertEqual(west[62, 66, z][0], 0)
        self.assertEqual(answer.roles[61, 65, 45], "line")
        for z in (42, 43, 53, 54):
            self.assertEqual(answer.cells[60, 66, z][2][0], "minecraft:smooth_stone_slab")
            self.assertEqual(answer.cells[61, 66, z][2][0], "minecraft:smooth_stone")
        self.land(["lane", "west"])
        self.setUp()
        self.design("std_crossing")
        self.road(west_line, 13, self.full_height_walk(), name="west")
        self.road(north_line, 13, "full")
        self.stale(["lane", "west", "meeting"])
        answer = self.answer()
        self.assertEqual(answer.radius, 10)
        for z in range(42, 55):
            self.assertEqual(answer.roles[61, 66, z], "step")
        self.land(["lane", "west"])
        self.junction(["west", "lane"], BASE, corner=4, design=(
            "marks = [{ name = stop back = 3 deep = 1 lanes = entering paint = line }]"))
        self.stale(["lane", "west", "meeting"])
        answer = self.answer()
        for z in range(42, 55):
            height = 67 if z in (42, 43, 53, 54) else 66
            self.assertEqual(answer.roles[61, height, z], "step")
        self.assertEqual(answer.roles[61, 65, 45], "line")
        self.assertEqual(answer.roles[61, 65, 48], "asphalt")
        self.land(["lane", "west"], warnings=["lane", "west"])

    def test_marked_grade_descends_to_the_first_unowned_walk(self):
        self.road([[16, 65, 48], [57, 65, 48], [65, 64, 48], [80, 64, 48]],
                  13, "std_street", name="west")
        self.road([[48, 65, 80], [48, 65, 16]], 13, "std_street")
        self.design("std_crossing")
        self.stale(["lane", "west", "meeting"])
        answer = self.answer()
        west, _ = roads.handover(solved_payload(self.site, "west", "detail"))
        for z in (42, 43, 53, 54):
            self.assertEqual(answer.columns[61, 65, z].top, 65)
            self.assertEqual(west[62, 65, z][2][0], "minecraft:smooth_stone")
            self.assertEqual(west[63, 65, z][2][0], "minecraft:smooth_stone_slab")
        self.land(["lane", "west"])

    def test_marked_flat_band_replaces_raised_band_and_its_steps(self):
        self.road([[16, 65, 48], [80, 65, 48]], 13, "std_street")
        self.junction(["lane"], BASE, corner=0, design="""
  marks = [
    { name = raised back = 1 deep = 3 paint = amber up = 1 },
    { name = flat back = 1 deep = 3 paint = line }
  ]
""")
        self.stale(["lane", "meeting"])
        answer = self.answer()
        self.assertNotIn("step", answer.roles.values())
        self.assertEqual(paint(answer), {(x, 65, z) for x in (47, 48, 49) for z in range(45, 52)})
        for x in (46, 50):
            for z in range(45, 52):
                self.assertEqual(answer.columns[x, 65, z].top, 65)
        self.land(["lane"])

    def test_marked_openings_need_bearing_kit_paint(self):
        registry = terrain.registry()
        registry["blocks"]["minecraft:torch"] = {
            "mod": "minecraft", "traits": {"block_entity": False},
            "states": {"default": {}, "properties": {}},
        }
        self.registry, self.snapshot = roads.save_capture(self.site, registry, terrain.capture("level"))
        self.road([[16, 65, 48], [80, 65, 48]], 13, "std_street")
        kit = self.site / "roads" / "data/kits/test.aekit"
        kit.parent.mkdir(parents=True)
        self.design("std_crosswalk", names=["lane"], extra='kit = "kits/test.aekit"')
        for role, block in (("curb", "polished_andesite"), ("walk", "smooth_stone")):
            with self.subTest(role=role):
                kit.write_text(KIT.read_text().replace(f'"minecraft:{block}"', '"minecraft:torch"'))
                reason = self.solve_junction(stop=True)
                self.assertIn("opened " + role, reason)
                self.assertIn("bearing surface", reason)

        # The crossing can be uneven within the drive, even with no walk on either side.
        self.road([[16, 65, 48], [80, 65, 48]], 7, "std_lane")
        kit.write_text(KIT.read_text().replace("minecraft:gray_concrete", "minecraft:stone_brick_wall")
                       .replace("minecraft:white_concrete", "minecraft:smooth_stone_slab[type=bottom]"))
        self.assertIn("crosswalk has a step above half a block", self.solve_junction(stop=True))

        # The edges of a lane without walks remain decorative even at the crossing.
        self.road([[16, 65, 48], [80, 65, 48]], 7, "std_lane")
        kit.write_text(KIT.read_text().replace("minecraft:light_gray_concrete", "minecraft:torch"))
        self.stale(["lane", "meeting"])
        self.assertEqual(self.answer().cells[48, 65, 45][2][0], "minecraft:torch")

    def test_marked_opening_rejects_stone_in_capture_or_returned_by_keeper(self):
        for built in (False, True):
            with self.subTest(built=built):
                self.setUp()
                self.road([[16, 65, 48], [80, 65, 48]], 13, "std_street")
                capture = self.capture()
                for x in range(47, 50):
                    for z in (42, 43):
                        roads.put(capture, (x, 65, z), "dirt")
                        roads.put(capture, (x, 66, z), "stone")
                self.save(capture)
                signs = "parts = [{ part = sign_post back = 5 side = near }]"
                if built:
                    self.stale(["lane"])
                    self.build(self.plan())
                    self.stale(["lane"])
                    self.junction(["lane"], BASE, corner=4, design=signs)
                    self.stale(["lane", "meeting"])
                    self.land(["lane"], warnings=["lane"])
                mark = "marks = [{ name = crossing back = 1 deep = 3 on = 1 off = 1 paint = line }]"
                self.junction(["lane"], BASE, corner=4, design=signs + " " + mark)
                if built:
                    self.assertIn("minecraft:stone", self.solve("lane", stop=True))
                self.assertIn("minecraft:stone", self.solve_junction(stop=True))

    def test_marked_opening_built_walks_beside_existing_signs(self):
        """The roads keep the originals. An active sign must not hold the old walks in place."""
        for mode, count in (("cross", 48), ("mid", 12)):
            with self.subTest(mode=mode):
                self.setUp()
                names = ["lane"]
                if mode == "cross":
                    crossing(self, [[48, 65, 80], [48, 65, 16]], ends=(16, 80))
                    names.append("west")
                else:
                    self.road([[16, 65, 48], [80, 65, 48]], 13, "std_street")
                self.stale(names)
                self.build(self.plan())
                self.stale(names)
                self.settled(names)

                signs = "parts = [{ part = sign_post back = 5 side = near }]"
                self.junction(names, BASE, corner=4, design=signs)
                self.stale([*names, "meeting"])
                path = self.plan([names[-1]])
                self.verify(names, path)
                self.build(path)
                self.stale([*names, "meeting"])
                self.settled([*names, "meeting"])
                old = self.answer()
                before = self.capture()
                mark = "marks = [{ name = crossing back = 1 deep = 3 on = 1 off = 1 paint = line }]"
                self.junction(names, BASE, corner=4, design=signs + " " + mark)
                self.stale([*names, "meeting"])
                path = self.plan()
                answer, claims = self.verify(names, path)
                opened = {
                    at for at in old.cells
                    if at[1] == 66 and at not in answer.cells and at not in old.fittings
                    and (at[0], 65, at[2]) in answer.columns
                    and answer.columns[at[0], 65, at[2]].top == 65
                    and roads.read(before, at)["block"] == "minecraft:smooth_stone_slab"
                }
                self.assertEqual(len(opened), count)
                self.assertEqual(answer.fittings, old.fittings)
                for at in opened:
                    self.assertIn(claims[at][0], names)
                    self.assertEqual(claims[at][1:], (1, ("minecraft:air", {})))
                self.build(path)
                after = self.capture()
                for at in opened:
                    self.assertEqual(roads.read(after, at)["block"], "minecraft:air")
                for at in answer.fittings:
                    self.assertEqual(roads.read(after, at), roads.read(before, at))
                self.stale([*names, "meeting"])
                self.settled([*names, "meeting"])

    def test_marked_part_cannot_occupy_the_opened_walk(self):
        self.road([[16, 65, 48], [80, 65, 48]], 21, "std_avenue", name="west")
        self.road([[48, 65, 80], [48, 65, 16]], 21, "std_avenue")
        self.junction(["west", "lane"], BASE, corner=4, design="""
  marks = [{ name = crossing back = 1 deep = 1 paint = line }]
  parts = [{ part = sign_post back = 1 side = both }]
""")
        self.assertIn("obstructs the travel clearance", self.solve_junction(stop=True))

    def test_marked_projecting_post_uses_the_former_walk_layer_once(self):
        """A new post can take two former raised layers on an unmarked walk."""
        (self.site / "roads" / "promenade.ae").write_text("""
road_type promenade {
  strips = [
    { name = left use = walk width = 3 up = 1 paint = sidewalk },
    { name = lanes use = drive paint = asphalt },
    { name = right use = walk width = 3 up = 1 paint = sidewalk }
  ]
}
""")
        self.road([[48, 65, 80], [48, 65, 16]], 13, "promenade")
        self.road([[16, 65, 48], [80, 65, 48]], 13, "promenade", name="west")
        names = ["lane", "west"]
        self.stale(names)
        self.build(self.plan())
        self.stale(names)
        self.settled(names)

        kit = self.site / "roads" / "data/kits/project.aekit"
        kit.parent.mkdir(parents=True)
        kit.write_text(KIT.read_text().replace(
            "{ at = [0, 3, 0] role = face }",
            "{ at = [0, 3, 0] role = face },\n    { at = [0, 0, 1] role = curb }"))
        # Lower the walks in the road type while the original pavement is still built.
        promenade = self.site / "roads" / "promenade.ae"
        promenade.write_text(promenade.read_text().replace("up = 1", "up = 0"))
        self.junction(names, BASE, corner=4, extra='kit = "kits/project.aekit"', design="""
  marks = [{ name = crossing back = 1 deep = 3 paint = line }]
  parts = [{ part = sign_post back = 4 side = far }]
""")
        wide = promenade.read_text()
        promenade.write_text(wide.replace("width = 3", "width = 2"))
        self.road([[48, 65, 80], [48, 65, 16]], 11, "promenade")
        self.road([[16, 65, 48], [80, 65, 48]], 11, "promenade", name="west")
        self.assertIn("blocks the walk", self.solve_junction(stop=True))
        promenade.write_text(wide)
        self.road([[48, 65, 80], [48, 65, 16]], 13, "promenade")
        self.road([[16, 65, 48], [80, 65, 48]], 13, "promenade", name="west")
        self.solve_junction()
        for name in names:
            self.solve(name)
        self.stale(["meeting"])
        path = self.plan()
        answer, claims = self.verify(names, path)
        self.assertEqual(len(answer.fittings), 20)
        self.assertTrue(any(f.offset == (0, 0, 1) for f in answer.fittings.values()))
        self.assertEqual(len({f.origin for f in answer.fittings.values()}), 4)
        self.assertEqual({claims[at][0] for at in answer.fittings if at[1] == 66}, set(names))
        self.build(path)
        self.stale([*names, "meeting"])
        self.settled([*names, "meeting"])

        self.junction(names, BASE, corner=4, design=(
            "marks = [{ name = crossing back = 1 deep = 3 paint = line }]"))
        self.stale([*names, "meeting"])
        path = self.plan()
        changed, _ = self.verify(names, path)
        self.assertFalse(changed.fittings)
        self.build(path)
        after = self.capture()
        for at in answer.fittings:
            self.assertEqual(roads.read(after, at)["block"], "minecraft:air")
        self.stale([*names, "meeting"])
        self.settled([*names, "meeting"])

    def test_marked_tight_bend(self):
        """The walk bend left a single block and two uneven pieces. Build the proposed crossing."""
        self.road([[16, 65, 40], [40, 65, 40], [40, 65, 76]], radius=[8])
        self.design("std_crosswalk", ["lane"], (38, 65, 42))
        message = self.solve_junction(stop=True)
        self.assertIn("whole, parallel bars", message)
        self.assertIn("nearest usable place on this road is (32, 65, 40)", message)
        self.assertFalse((self.site / "roads" / "data/solved/meeting.solved").exists())
        self.design("std_crosswalk", ["lane"], (32, 65, 40))
        self.stale(["lane", "meeting"])
        answer = self.answer()
        self.assertEqual(answer.center, (32, 65, 40))
        self.assertEqual(paint(answer), {(x, 65, z) for x in (31, 32, 33) for z in (38, 40, 42)})
        self.land(["lane"])

    def test_marked_bend_skips_blocked_clearance(self):
        self.road([[16, 65, 40], [40, 65, 40], [40, 65, 76]], radius=[8])
        capture = self.capture()
        roads.put(capture, (32, 66, 40), "glass")
        self.save(capture)
        self.design("std_crosswalk", ["lane"], (32, 65, 40))
        self.assertIn("needs clear space", self.solve_junction(stop=True))
        self.design("std_crosswalk", ["lane"], (38, 65, 42))
        for solve in (self.solve, self.solve_junction):
            message = solve(stop=True)
            self.assertIn("nearest usable place on this road is (40, 65, 48)", message)
        self.design("std_crosswalk", ["lane"], (40, 65, 48))
        self.solve_junction()
        self.assertEqual(self.answer().center, (40, 65, 48))

    def test_marked_bend_skips_the_active_junction(self):
        self.road([[16, 65, 40], [40, 65, 40], [40, 65, 76]], radius=[8])
        (self.site / "roads" / "first.ae").write_text(
            "junction first { roads = [lane] at = [32, 65, 40] type = std_crosswalk }\n")
        self.design("std_crosswalk", ["lane"], (38, 65, 42))
        command = ("solve", "first", "--component", "roadways", "--solver", "junction")
        result = run(self.ae, self.site, *command, *self.inputs, expect=1)[-1]["result"]
        self.assertEqual(result["outcome"], "stopped")
        for message in (result["report"]["summary"], self.solve_junction(stop=True)):
            self.assertIn("nearest usable place on this road is (40, 65, 48)", message)
        self.design("std_crosswalk", ["lane"], (40, 65, 48))
        self.stale(["lane", "first", "meeting"])
        self.assertEqual(self.answer("first").center, (32, 65, 40))
        self.assertEqual(self.answer().center, (40, 65, 48))

    def test_marked_slant_without_a_whole_crossing(self):
        self.road([[16, 65, 16], [64, 65, 64]])
        self.design("std_crosswalk", ["lane"], (40, 65, 40))
        self.assertIn("No usable place on this road", self.solve_junction(stop=True))

    def test_marked_bend_skips_a_crossing_over_unsupported_ground(self):
        self.road([[16, 65, 40], [40, 65, 40], [40, 65, 76]], radius=[8])
        capture = self.capture()
        roads.put(capture, (32, 64, 42), "water", level="0")
        self.save(capture)
        self.design("std_crosswalk", ["lane"], (32, 65, 40))
        self.assertIn("would hang over water", self.solve_junction(stop=True))
        self.design("std_crosswalk", ["lane"], (38, 65, 42))
        for first, second in ((self.solve, self.solve_junction), (self.solve_junction, self.solve)):
            for solve in (first, second):
                message = solve(stop=True)
                self.assertIn("nearest usable place on this road is (40, 65, 48)", message)
                self.assertNotIn("(32, 65, 40)", message)
        self.design("std_crosswalk", ["lane"], (40, 65, 48))
        self.solve_junction()
        self.assertEqual(self.answer().center, (40, 65, 48))
        self.assertEqual(len(paint(self.answer())), 9)

    def test_marked_bend_needs_captured_ground_for_both_solvers(self):
        self.road([[16, 65, 40], [40, 65, 40], [40, 65, 76]], radius=[8])
        capture = self.capture()
        capture["box"].update(cz=3, count_z=capture["box"]["count_z"] - 4)
        capture["chunks"] = [chunk for chunk in capture["chunks"] if chunk["chunk"][1] >= 3]
        self.save(capture)
        self.design("std_crosswalk", ["lane"], (38, 65, 42))
        for solve in (self.solve, self.solve_junction):
            self.assertIn("nearest usable place on this road is (40, 65, 51)", solve(stop=True))

    def test_marked_slant_with_a_shortened_arm(self):
        crossing(self, [[57, 65, 84], [39, 65, 12]], 9, (12, 84))
        self.design("std_crosswalk")
        self.assertIn("whole, parallel bars", self.solve_junction(stop=True))

    def test_marked_gentle_bend(self):
        self.road([[8, 65, 16], [66, 65, 16], [66, 65, 88]], radius=[40])
        self.design("std_crosswalk", ["lane"], (28, 65, 16))
        self.stale(["lane", "meeting"])
        self.assertEqual(paint(self.answer()), {(x, 65, z) for x in (27, 28, 29) for z in (14, 16, 18)})

    def test_marked_custom_bend_checks_the_actual_pattern(self):
        self.road([[16, 65, 40], [40, 65, 40], [40, 65, 76]], radius=[8])
        self.junction(["lane"], (38, 65, 42), corner=0, design=(
            "marks = [{ name = school back = 1 deep = 3 on = 2 off = 1 paint = amber }]"))
        self.assertIn("Mark school on road lane", self.solve_junction(stop=True))
        self.junction(["lane"], (38, 65, 42), corner=0, design=(
            "marks = [{ name = school back = 1 deep = 3 paint = amber }]"))
        self.stale(["lane", "meeting"])
        self.assertTrue(any(role == "amber" for role in self.answer().roles.values()))

    def test_marked_custom_type_and_posts(self):
        self.road([[16, 65, 48], [80, 65, 48]], 13, "std_street")
        self.junction(["lane"], BASE, corner=0, design="""
  marks = [
    { name = band back = 1 deep = 2 on = 2 off = 1 paint = amber },
    { name = hold back = 2 deep = 1 lanes = entering paint = line }
  ]
  parts = [{ part = sign_post back = 4 side = both }]
""")
        self.stale(["lane", "meeting"])
        answer = self.answer()
        self.assertEqual({at for at, role in answer.roles.items() if role == "amber"},
                         {(x, 65, z) for x in (48, 49) for z in (45, 46, 48, 49, 51)})
        self.assertEqual(paint(answer), {(40, 65, z) for z in (49, 50, 51)}
                         | {(56, 65, z) for z in (45, 46, 47)})
        origins = {(x, 66, z) for x in (38, 58) for z in (44, 52)}
        self.assertEqual({f.origin for f in answer.fittings.values()}, origins)
        for origin in origins:
            self.check_part(answer, origin, 0 if origin[0] == 58 else 2, "sign_post", SIGN)
        self.land(["lane"])

    def test_marked_missing_entry_and_unsafe_placement(self):
        self.road([[16, 65, 48], [80, 65, 48]], 13, "std_street")
        self.junction(["lane"], BASE, design="marks = [{ name = band back = 1 deep = 1 paint = ink }]")
        self.assertIn("lacks the role ink", self.solve_junction(stop=True))
        self.junction(["lane"], BASE, design="parts = [{ part = missing back = 1 }]")
        self.assertIn("lacks the part missing", self.solve_junction(stop=True))
        kit = self.site / "roads" / "data/kits/low.aekit"
        kit.parent.mkdir(parents=True)
        kit.write_text(KIT.read_text().replace("[0, 5, 1]", "[0, 1, 1]"))
        self.junction(["lane"], BASE, design="parts = [{ part = signal back = 2 }]",
                      extra='kit = "kits/low.aekit"')
        self.assertIn("obstructs the travel clearance", self.solve_junction(stop=True))

    def test_marked_signal_gap_needs_a_cut_above_clearance(self):
        self.road([[16, 65, 48], [80, 65, 48]], 13, "std_street")
        self.junction(["lane"], BASE, design="parts = [{ part = signal back = 2 }]")
        capture = self.capture()
        gap = (57, 70, 45)
        roads.put(capture, gap, "stone")
        self.save(capture)
        grade = self.site / "roads" / "grade.ae"
        grade.write_text(
            "earthwork grade { areas = [{ box = { min = [5,48,23] max = [50,84,68] } }] "
            "cut_slope = 1 fill_slope = 2 replant = none fits = [lane, meeting] }\n")
        self.stale(["lane", "meeting", "grade"])
        answer = self.answer()
        self.assertEqual(answer.clearance, 4)
        self.assertIn((57, 71, 45), answer.fittings)
        self.assertNotIn(gap, answer.cells)
        self.blocked_clearance("meeting", gap)

        grade.write_text(grade.read_text().replace("[50,84,68]", "[88,84,68]"))
        self.stale(["grade"])
        self.plan()

    def test_marked_zero_clearance_still_needs_air_over_travel(self):
        (self.site / "roads" / "settings.ae").write_text(
            "settings urban_infrastructure { clear_over_road = 0 }\n")
        self.road([[16, 65, 48], [80, 65, 48]], 13, "std_street")
        kit = self.site / "roads" / "data/kits/feet.aekit"
        kit.parent.mkdir(parents=True)
        feet = """
part feet {
  cells = [
    { at = [0, 0, 0] role = curb },
    { at = [0, 0, 1] role = curb }
  ]
}
"""
        kit.write_text(KIT.read_text() + feet)
        self.junction(["lane"], BASE, design="parts = [{ part = feet back = 2 }]",
                      extra='kit = "kits/feet.aekit"')
        self.assertIn("obstructs the travel clearance", self.solve_junction(stop=True))

        kit.write_text(KIT.read_text() + feet.replace(
            "{ at = [0, 0, 1] role = curb }",
            "{ at = [0, 1, 0] role = curb }, { at = [0, 1, 1] role = curb }"))
        capture = self.capture()
        blocked = self.capture()
        roads.put(blocked, (57, 65, 45), "dirt")
        roads.put(blocked, (57, 66, 45), "stone")
        self.save(blocked)
        self.assertIn("minecraft:stone", self.solve_junction(stop=True))
        self.save(capture)
        self.stale(["lane", "meeting"])
        answer = self.answer()
        self.assertEqual(answer.clearance, 0)
        self.assertEqual(answer.columns[57, 65, 45].top, 65)
        self.assertNotIn((57, 66, 45), answer.cells)
        self.assertIn((57, 67, 45), answer.fittings)
        self.land(["lane"])

    def test_marked_missing_station_side(self):
        diagonal(self)
        self.junction(["west", "lane"], BASE, design="parts = [{ part = signal back = 5 }]")
        message = self.solve_junction(stop=True)
        self.assertIn("Part signal has no supporting column on road lane", message)
        self.assertIn("(65, 65, 65)", message)

    def test_marked_empty_arriving_band_and_deeper_stop(self):
        diagonal(self)
        def stop(depth):
            self.junction(["west", "lane"], BASE, design=(
                "marks = [{ name = stop back = 5 deep = " + str(depth)
                + " lanes = entering paint = line }]"))

        stop(1)
        message = self.solve_junction(stop=True)
        self.assertIn("Mark stop has no selected lanes on road lane", message)
        self.assertIn("(65, 65, 65)", message)
        self.assertIn("setback", message)
        stop(2)
        self.stale(["lane", "west", "meeting"])
        answer = self.answer()
        stations, bands = station_bands(self.site, "lane")
        first = stations.index((65, 65, 65))
        self.assertFalse(set(bands[first]) & paint(answer))
        self.assertTrue(set(bands[first - 1]) & paint(answer))


if __name__ == "__main__":
    from road_runner import run_fixtures

    run_fixtures(sys.argv, "marked")
