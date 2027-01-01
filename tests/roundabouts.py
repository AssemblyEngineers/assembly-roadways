"""Exercise roundabouts with the pinned worker, real plans and private offline captures."""

from dataclasses import dataclass
from pathlib import Path
import re
import sys

from capture import save_capture
from fixture_java import separate_processes
from gate_meetings import connected
from marked import BASE, KIT, SIGN, VECTORS, Marked, paint, station_bands
from proof import terrain
from roundabout_draw import draw
import roads


DOCS = Path(__file__).resolve().parents[1] / "docs/types.md"
STREETS = ("north", "west")
DRIVE = {"lanes", "west", "east"}
BLOCKS = {"asphalt": "gray_concrete", "curb": "polished_andesite", "sidewalk": "smooth_stone",
          "planter": "green_concrete", "surface": "bricks", "line": "white_concrete",
          "basin": "light_blue_concrete"}


@dataclass(frozen=True)
class Ring:
    """Expected boundaries, independent of the fitted core and any rounded extensions."""

    radius: int
    width: int
    walk: int
    source: str
    splitter: int = 0
    square: bool = False
    rim: int = 0
    half_walk: bool = False

    @property
    def lane_end(self):
        return self.radius + 1 + self.width

    @property
    def outside(self):
        return self.lane_end + 1 + self.walk

    def distance(self, center, at):
        x, z = abs(at[0] - center[0]), abs(at[2] - center[2])
        if self.square:
            return max(x, z) ** 2
        # An axial tip is outside its own circle, except for the center.
        return x * x + z * z + int(x + z > 0 and x * z == 0)

    def bands(self):
        """Each tuple gives the inclusive limit, strip, use, visible role and rise."""
        if self.rim:
            yield self.radius - self.rim, "ring_island_1", 1, "surface" if self.square else "planter", 1
            yield self.radius, "ring_island_0", 1, "sidewalk", 1
        else:
            yield self.radius, "ring_island_0", 1, "planter", 0
        yield self.radius + 1, "ring_inner", 1, "curb", 0
        yield self.lane_end, "ring_drive", 0, "asphalt", 0
        yield self.lane_end + 1, "ring_outer", 1, "curb", 0
        if self.walk:
            yield self.outside, "ring_walk", 2, "sidewalk", 1


class Roundabouts(Marked):
    def crossing_streets(self, width=13, kind="std_street"):
        self.road([[8, 65, 48], [88, 65, 48]], width, kind, name="west")
        self.road([[48, 65, 8], [48, 65, 88]], 13, "std_street", name="north")

    def custom(self, row):
        self.junction(["west", "north"], BASE, corner=0,
                      design=f"ring = [{{ {row} paint = asphalt curb = curb }}] "
                             "island = [{ paint = planter }]")

    def check_column(self, answer, at, source, strip, use, role, up, half_walk=False):
        x, y, z = at
        column = answer.columns[at]
        self.assertEqual((column.road, column.strip, column.use, column.top),
                         (source, strip, use, y + up), at)
        for height in range(y, y + up + 1):
            cell = x, height, z
            self.assertEqual(answer.roles[cell], role, cell)
            expected = ("minecraft:" + BLOCKS[role], {})
            if half_walk and role == "sidewalk" and height > y:
                expected = ("minecraft:smooth_stone_slab", {"type": "bottom", "waterlogged": "false"})
            self.assertEqual(answer.cells[cell][2], expected, cell)

    def check_bands(self, answer, ring):
        """Check the whole island and annulus, including both faces of every raised band."""
        cx, y, cz = answer.center
        self.assertGreaterEqual(answer.radius, ring.outside)
        lanes = set()
        for dx in range(-ring.outside, ring.outside + 1):
            for dz in range(-ring.outside, ring.outside + 1):
                at = cx + dx, y, cz + dz
                distance = ring.distance(answer.center, at)
                if distance > ring.outside ** 2:
                    continue
                column = answer.columns[at]
                if distance > ring.lane_end ** 2:
                    # Mouths and tangent corners can open an outer band.
                    if column.strip == "ring_splitter":
                        self.check_column(answer, at, ring.source, "ring_splitter", 1, "curb", 1)
                        continue
                    if column.use == 0:
                        self.assertEqual((column.top, answer.roles[at]), (y, "asphalt"), at)
                        continue
                    if column.strip == "median":
                        self.check_column(answer, at, "west", "median", 1, "planter", 1)
                        continue
                    if column.strip == "ring_outer":
                        self.check_column(answer, at, ring.source, "ring_outer", 1, "curb", 0)
                        continue
                band = next(b for b in ring.bands() if distance <= b[0] ** 2)
                self.check_column(answer, at, ring.source, *band[1:], half_walk=ring.half_walk)
                if band[1] == "ring_drive":
                    lanes.add((at[0], at[2]))
        self.assertEqual(lanes, {(x, z) for (x, _, z), c in answer.columns.items()
                                 if c.strip == "ring_drive"})
        connected(lanes, 1)
        return lanes

    def check_mouths(self, answer, names, ring, lanes):
        """Use the saved road walks to trace each travel side into the annulus by faces."""
        cx, y, cz = answer.center
        expected_dividers = set()
        divider_offsets = range(-((ring.splitter - 1) // 2), ring.splitter // 2 + 1)
        arms = 0
        for name in names:
            stations, bands = station_bands(self.site, name)
            middle = stations.index(answer.center)
            for end in (0, len(stations) - 1):
                if end == middle:
                    continue
                arms += 1
                direction = 1 if end > middle else -1
                ex, _, ez = stations[end]
                dx, dz = ex - cx, ez - cz
                near, far = set(), set()
                for index in range(middle + direction, end + direction, direction):
                    for at, strip in bands[index].items():
                        if strip not in DRIVE or ring.distance(answer.center, at) <= ring.lane_end ** 2:
                            continue
                        x, _, z = at
                        side = (x - cx) * dz - (z - cz) * dx
                        if answer.drive_on:
                            side = -side
                        if ring.splitter:
                            # These divided mouths are cardinal, so the cross product gives
                            # the signed offset after division by the length of the arm.
                            offset = side // (abs(dx) + abs(dz))
                            if (ring.distance(answer.center, at) <= ring.outside ** 2
                                    and offset in divider_offsets):
                                expected_dividers.add(at)
                                self.assertEqual(answer.columns[at].strip, "ring_splitter", at)
                                continue
                        if at in answer.columns:
                            column = answer.columns[at]
                            self.assertEqual((column.use, column.top), (0, y), at)
                        if side >= 0:
                            near.add((x, z))
                        if side <= 0:
                            far.add((x, z))
                for travel in (near, far):
                    self.assertTrue(travel, name)
                    connected(lanes | travel, 1)
                if ring.splitter:
                    ux, uz = dx // abs(dx or 1), dz // abs(dz or 1)
                    start = ring.lane_end + int(ring.square)
                    for r in range(start, start + 1 + ring.walk):
                        self.assertIn((cx + r * ux, y, cz + r * uz), expected_dividers)
        self.assertEqual(expected_dividers,
                         {at for at, c in answer.columns.items() if c.strip == "ring_splitter"})
        return arms

    def solve_ring(self, names, ring, count, center=BASE, junction="meeting"):
        members = [*names, junction]
        summary = self.stale(members)[junction]
        self.assertIn(f"Arms {count}.", summary)
        path = self.plan()
        answer, _ = self.verify(names, path, junction)
        self.assertEqual(answer.center, center)
        lanes = self.check_bands(answer, ring)
        self.assertEqual(self.check_mouths(answer, names, ring, lanes), count)
        self.build(path)
        snapshot = self.capture()
        for at, (action, _, target) in answer.cells.items():
            if action == 0:
                block, properties = target
                self.assertEqual(roads.read(snapshot, at), {"block": block, "properties": properties}, at)
        self.stale(members)
        self.settled(members)
        print(f"{count} arms, {len(lanes)} lane columns, {len(answer.fittings)} fitting cells. "
              f"Built and settled. {summary}", flush=True)
        return answer

    def lane_tee(self):
        self.road([[8, 65, 48], [88, 65, 48]], name="west")
        self.road([[48, 65, 48], [48, 65, 8]], name="north")

    def test_roundabout_lane(self):
        self.lane_tee()
        self.custom("radius = 3 width = 3 splitter = 1")
        ring = Ring(3, 3, 0, "north", splitter=1)
        answer = self.solve_ring(STREETS, ring, 3)
        self.assertFalse(any(c.use == 2 for c in answer.columns.values()))
        draw(self.output, "lane", "Three-arm lane", answer, ring)

    def test_roundabout_even_splitter(self):
        self.lane_tee()
        (self.site / "roads" / "settings.ae").write_text("settings roadways { drive_on = left }\n")
        self.custom("radius = 3 width = 3 walk = 2 sidewalk = sidewalk splitter = 2")
        ring = Ring(3, 3, 2, "north", splitter=2)
        answer = self.solve_ring(STREETS, ring, 3)
        self.assertEqual(answer.drive_on, 1)

    def test_roundabout_library(self):
        self.crossing_streets()
        self.design("std_roundabout", ["west", "north"])
        ring = Ring(8, 5, 2, "north", splitter=1, rim=2, half_walk=True)
        answer = self.solve_ring(STREETS, ring, 4)
        expected = set()
        origins = set()
        for turn, (dx, dz) in enumerate(VECTORS):
            for back in (1, 2, 3):
                distance = answer.radius + back
                for offset in (-3, -1, 1, 3):
                    expected.add((48 + distance * dx + offset * dz, 65,
                                  48 + distance * dz - offset * dx))
                for offset in (-6, -5, 5, 6):
                    at = 48 + distance * dx + offset * dz, 65, 48 + distance * dz - offset * dx
                    self.assertEqual(answer.columns[at].top, 65, at)
            distance = answer.radius + 5
            origin = 48 + distance * dx + 4 * dz, 66, 48 + distance * dz - 4 * dx
            self.check_part(answer, origin, turn, "sign_post", SIGN)
            origins.add(origin)
        self.assertEqual(paint(answer), expected)
        self.assertEqual({f.origin for f in answer.fittings.values()}, origins)
        draw(self.output, "std_roundabout", "Four-arm street roundabout", answer, ring)

    @separate_processes
    def test_roundabout_avenue(self):
        self.crossing_streets(21, "std_avenue")
        self.custom("radius = 20 lanes = 2 width = 5 walk = 2 sidewalk = sidewalk")
        ring = Ring(20, 10, 2, "west")
        answer = self.solve_ring(STREETS, ring, 4)
        for sign in (-1, 1):
            for offset in (-1, 0, 1):
                at = 48 + sign * 32, 65, 48 + offset
                self.check_column(answer, at, "west", "median", 1, "planter", 1)
        draw(self.output, "avenue", "Two-lane ring with an avenue", answer, ring)

    def plaza(self):
        """Install the published streets and type verbatim on a larger, level site."""
        design = DOCS.read_text()
        examples = design.split("junction_type fountain_square {", 1)[1]
        square = examples.split("junction_type raised_crossing", 1)[0]
        streets = design.split("road north_street {", 1)[1].split("```", 1)[0]
        (self.site / "roads" / "square.ae").write_text("junction_type fountain_square {" + square)
        (self.site / "roads" / "plaza.ae").write_text("road north_street {" + streets)
        site = self.site / "roads/assembly.ae"
        site.write_text(site.read_text().replace("95, 120, 95", "223, 120, 223"))
        registry = terrain.registry()
        blocks = registry["blocks"]
        blocks["minecraft:light_blue_concrete"] = blocks["minecraft:gray_concrete"]
        self.registry, self.snapshot = save_capture(self.site, registry, terrain.capture("grid"))

        # Give the assembly kit a raised stone rim, a blue basin and a central jet.
        kit = self.site / "roads" / "data/kits/plaza.aekit"
        kit.parent.mkdir(parents=True, exist_ok=True)
        plain = KIT.read_text().replace("roles = {", 'roles = {\n    basin = "minecraft:light_blue_concrete"')
        fountain = {(x, 0, z): "curb" if x*x + z*z > 5 else "basin"
                    for x in range(-3, 4) for z in range(-3, 4) if x*x + z*z <= 9}
        fountain.update({(0, 0, 0): "curb", (0, 1, 0): "curb", (0, 2, 0): "line"})
        for dx, dz in VECTORS:
            fountain[dx, 2, dz] = "basin"
        cells = ",\n".join(f"    {{ at = {list(at)} role = {role} }}" for at, role in fountain.items())
        kit.write_text(plain + "\npart fountain {\n  cells = [\n" + cells + "\n  ]\n}\n")
        return fountain

    @separate_processes
    def test_roundabout_square(self):
        fountain = self.plaza()
        names = [direction + "_street" for direction in
                 ("east", "north", "southeast", "southwest", "west")]
        ring = Ring(16, 7, 2, "east_street", square=True, rim=4)
        answer = self.solve_ring(names, ring, 5, (100, 64, 100), "plaza")
        origin = 100, 66, 100
        self.assertEqual(len(answer.fittings), len(fountain))
        for offset, role in fountain.items():
            at = tuple(a + b for a, b in zip(origin, offset, strict=True))
            self.assertEqual(answer.fittings[at], ("fountain", origin, 0, offset))
            self.assertEqual(answer.roles[at], role)
            self.assertEqual(answer.cells[at][2], ("minecraft:" + BLOCKS[role], {}))
        draw(self.output, "fountain_square", "Five-arm fountain square", answer, ring)

    def test_roundabout_minimum(self):
        self.crossing_streets()

        def design(radius):
            self.custom(f"radius = {radius} width = 2")

        design(1)
        message = self.solve_junction(stop=True)
        minimum = int(re.search(r"least fitting ring radius is (\d+) blocks", message)[1])
        self.assertGreater(minimum, 1)
        design(minimum - 1)
        self.assertIn(f"least fitting ring radius is {minimum} blocks", self.solve_junction(stop=True))
        design(minimum)
        self.solve_ring(STREETS, Ring(minimum, 2, 0, "north"), 4)
        self.custom("radius = 8 width = 5 splitter = 7")
        self.assertIn("splitter", self.solve_junction(stop=True))


if __name__ == "__main__":
    from road_runner import run_fixtures

    run_fixtures(sys.argv, "roundabouts")
