"""Exercise junctions with the pinned worker, private captures and real ownership receipts."""

from collections import namedtuple
from hashlib import sha256
from io import BytesIO
import json
from pathlib import Path
import struct
import sys
import tempfile
import zlib

from ae import local, ROAD_MEMBERS, ROAD_STORE, accept, run, solved_payload
from capture import planned_cells
from fixture_java import separate_processes
from gate_meetings import connected
import roads


Column = namedtuple("Column", "road strip use top height water headroom")
Fitting = namedtuple("Fitting", "part origin turn offset")
Answer = namedtuple("Answer", "center radius columns cells claims fittings roles drive_on clearance")


def read_junction(payload, formation):
    """Decode the two payloads independently of the author's placement and guard checks."""
    stream = BytesIO(payload)

    def word():
        return struct.unpack(">i", stream.read(4))[0]

    def token():
        return stream.read(stream.read(1)[0]).decode("ascii")

    def position():
        x, z, y = struct.unpack(">iii", stream.read(12))
        return x, y, z

    def state():
        return token(), {token(): token() for _ in range(word())}

    if stream.read(5) != b"AERJ\3" or word() != 4 or token() != "junction":
        raise AssertionError("Expected an AERJ 3 revision 4 junction")
    name = token()
    removed = stream.read(1)[0]
    stream.read(4 * 32)
    drive_on, _, _, clearance = struct.unpack(">iqqi", stream.read(24))
    members = []
    for _ in range(word()):
        members.append(token())
        stream.read(32)
    if stream.read(32) != sha256(formation).digest():
        raise AssertionError(f"Unbound formation for {name}")
    center, radius = (None, 0) if removed else (position(), word())
    columns = {}
    for _ in range(word()):
        at = position()
        road = members[word()]
        strip = token()
        use = stream.read(1)[0]
        headroom = stream.read(1)[0]
        if headroom not in (0, 1, 2) or use == 0 and headroom != 1 or use == 1 and headroom == 1:
            raise AssertionError(f"Incorrect junction headroom at {at}")
        columns[at] = Column(road, strip, use, word(), word(), stream.read(1)[0], headroom)
    cells = {}
    roles = {}
    for _ in range(word()):
        at = position()
        action = stream.read(1)[0]
        roles[at] = token()
        cells[at] = action, state(), state()
    claims = {}
    for _ in range(word()):
        at = position()
        claims[at] = stream.read(1)[0], state()
    fittings = {}
    peaks = {at: c.top for at, c in columns.items()}
    for _ in range(word()):
        at = position()
        if at in fittings or cells[at][0] != 0:
            raise AssertionError(f"Duplicate or missing fitting placement at {at}")
        fittings[at] = Fitting(token(), position(), stream.read(1)[0], position())
        x, y, z = at
        base = x, center[1], z
        if y <= columns[base].top:
            raise AssertionError(f"Fitting inside the deck at {at}")
        peaks[base] = max(peaks[base], y)
    if stream.read() != struct.pack(">I", zlib.crc32(payload[:-4])):
        raise AssertionError(f"Wrong checksum for {name}")

    pins = [(x, z, y - 1, peak - y + 1 + clearance, 0)
            for (x, y, z), peak in peaks.items()]
    if rows(formation) != pins:
        raise AssertionError(f"Incorrect junction pins for {name}")
    return Answer(center, radius, columns, cells, claims, fittings, roles, drive_on, clearance)


def rows(formation):
    """Read the standing rows without relying on the solver's choice of claim encoding."""
    if formation[:4] != b"AEFM":
        raise AssertionError("Missing formation")
    count = struct.unpack_from(">i", formation, 5)[0]
    return [struct.unpack_from(">iiiii", formation, 9 + 20 * i) for i in range(count)]


class Junctions(roads.Roads):
    def plan(self, warnings=(), empty=()):
        """Require exactly the expected no-op findings, including their cause."""
        event = run(self.ae, self.site, "plan", *self.inputs)[-1]
        self.assertEqual(event["event"], "finished")
        findings = sorted((local(f["name"]), f["code"], f["cause"]) for f in event["findings"])
        expected = [(name, "AE5007", "nothing_written") for name in warnings]
        expected.extend((name, "AE5007", "sets_no_cells") for name in empty)
        self.assertEqual(findings, sorted(expected), event)
        path = self.site / event["path"]
        self.assertFalse(json.loads((path / "manifest.json").read_bytes())["blocking"])
        return path

    def junction(self, names, at=(40, 65, 40), corner=4, extra="", design=""):
        (self.site / "roads" / "corners.ae").write_text(
            f"junction_type rounded {{ corner = {corner} {design} }}\n")
        (self.site / "roads" / "meeting.ae").write_text(
            f"junction meeting {{ roads = [{', '.join(names)}] at = {list(at)} "
            f"type = rounded {extra} }}\n")

    def solve_junction(self, stop=False):
        event = run(self.ae, self.site, "solve", "meeting", "--component", "roadways",
                    "--solver", "junction", *self.inputs, expect=int(stop))[-1]
        answer = event["result"]
        self.assertIsNotNone(answer, event)
        if stop:
            self.assertEqual(answer["outcome"], "stopped")
            self.assertIsNone(answer["edit"])
            self.assertFalse(answer["files"])
        else:
            accept(self.site, answer, "meeting", ("solved", "formation"), store=ROAD_STORE, guard=(self.ae, self.inputs))
        return answer["report"]["summary"]

    def answer(self, name="meeting"):
        return read_junction(*(solved_payload(self.site, name, member)
                               for member in ("solved", "formation")))

    def crossing(self, x=40, y=65, stem=False):
        self.road([[16, y, 40], [78, y, 40]], 13, "std_street", name="west")
        self.road([[x, y, 12], [x, y, 40 if stem else 78]])

    def verify(self, names, path, junction="meeting"):
        """Expect one writer, pin and held original at each occupied layer, even after a move."""
        answer = self.answer(junction)
        owners = {at: junction for at in answer.columns}
        lanes = {(x, z) for (x, _, z), col in answer.columns.items() if col.use == 0}
        writes, claims = {}, {}
        for name in [*names, junction]:
            if name == junction:
                cells, held = answer.cells, answer.claims
            else:
                detail = solved_payload(self.site, name, "detail")
                cells, held = roads.handover(detail)
                pins = {(x, y + 1, z) for x, z, y, _, _ in
                        rows(solved_payload(self.site, name, "formation"))}
                expected = set()
                for (x, z), (_, y, use, winner) in roads.columns(detail):
                    at = x, y, z
                    if at in answer.columns:
                        self.assertEqual(winner, junction, at)
                    elif winner == name:
                        self.assertNotIn(at, owners)
                        owners[at] = name
                        expected.add(at)
                        if use == 0:
                            lanes.add((x, z))
                self.assertEqual(pins, expected)
            for at, (action, _, target) in cells.items():
                self.assertNotIn(at, writes, f"{name} and {writes.get(at)} both write {at}")
                writes[at] = name, action, target
            for at, (holding, original) in held.items():
                self.assertNotIn(at, claims, at)
                claims[at] = name, holding, original

        connected(lanes, 1)
        # The adjoining road can leave the junction at a different deck height.
        by_plan = {(x, z): name for (x, _, z), name in owners.items()}
        self.assertEqual(len(by_plan), len(owners))
        for at, name in owners.items():
            self.assertEqual(writes[at][:2], (name, 0))
        for (x, y, z), column in answer.columns.items():
            for height in range(y + 1, column.top + 1):
                self.assertEqual(writes[x, height, z][:2], (junction, 0))
        for at, (name, action, _) in writes.items():
            if action == 0:
                self.assertEqual(claims[at][1], 0, at)
                x, _, z = at
                self.assertEqual(by_plan[x, z], name)
        seen = set()
        for cell in planned_cells(path):
            at = tuple(cell["at"])
            self.assertNotIn(at, seen)
            seen.add(at)
            if at in writes and writes[at][1] == 0 and cell["kind"] == "write":
                name, _, (block, properties) = writes[at]
                self.assertEqual(local(cell["owner"]["element"]), name)
                self.assertEqual(cell["to"], {"block": block, "properties": properties})
        return answer, claims

    def test_junction_corner_only_respects_both_traffic_settings(self):
        for side in ("left", "right"):
            with self.subTest(side=side):
                self.setUp()
                (self.site / "roads" / "settings.ae").write_text(f"settings roadways {{ drive_on = {side} }}\n")
                self.crossing()
                self.junction(["west", "lane"])
                names = ["lane", "west"]
                self.stale([*names, "meeting"])
                path = self.plan()
                answer, _ = self.verify(names, path)
                self.assertEqual(answer.drive_on, int(side == "left"))
                self.build(path)
                self.stale([*names, "meeting"])
                self.settled([*names, "meeting"])

    def raised_walk(self):
        registry = roads.terrain.registry()
        registry["blocks"]["minecraft:torch"] = {
            "mod": "minecraft", "traits": {"block_entity": False},
            "states": {"default": {}, "properties": {}},
        }
        self.registry, self.snapshot = roads.save_capture(
            self.site, registry, roads.terrain.capture("level"))
        kit = self.site / "roads" / "data/kits/local.aekit"
        kit.parent.mkdir(parents=True)
        plain = (Path(__file__).resolve().parents[1] / "library/data/kits/plain.aekit").read_text()
        kit.write_text(plain.replace("minecraft:bricks", "minecraft:torch"))
        (self.site / "roads" / "custom.ae").write_text("""
road_type raised {
  strips = [{ name = run use = walk up = 1 paint = surface }]
  lines = [{ on_strip = run at = 0 paint = asphalt }]
}
""")
        self.road([[40, 64, 12], [40, 64, 78]], 1, "raised", extra='kit = "kits/local.aekit"')
        return kit, plain

    def test_junction_checks_the_finished_meeting_step(self):
        for fitted in (False, True):
            with self.subTest(fitted=fitted):
                self.setUp()
                self.junction_meeting_step(fitted)

    def junction_meeting_step(self, fitted):
        registry = roads.terrain.registry()
        registry["blocks"]["minecraft:white_carpet"] = registry["blocks"]["minecraft:air"]
        self.registry, self.snapshot = roads.save_capture(self.site, registry, self.capture())
        kit = self.site / "roads" / "data/kits/local.aekit"
        kit.parent.mkdir(parents=True)
        plain = (roads.ROOT / "library/data/kits/plain.aekit").read_text()
        kit.write_text(plain.replace("minecraft:bricks", "minecraft:white_carpet"))
        (self.site / "roads" / "custom.ae").write_text(
            "road_type raised { strips = [{ name = run use = walk up = 1 paint = surface }] }\n")
        self.road([[16, 65, 40], [78, 65, 40]], 1, "std_path", name="west")
        self.road([[38, 65, 41], [38, 65, 78]], 1, "raised")
        self.junction(["west"], corner=1, extra='kit = "kits/local.aekit"')
        if fitted:
            capture = self.capture()
            roads.put(capture, (38, 70, 40), "dirt")
            self.save(capture)
            (self.site / "roads" / "grade.ae").write_text(
                "earthwork grade { areas = [{ box = { min = [5,48,5] max = [90,84,81] } }] "
                "cut_slope = 1 fill_slope = 2 replant = none fits = [west] }\n")
            self.solve("west")
            self.assertIn("cannot reach the junction in one step", self.solve_junction(stop=True))
        for name in ("west", "lane", "west"):
            self.solve(name)
        cells, _ = roads.handover(roads.solved_payload(self.site, "west", "detail"))
        self.assertEqual(cells[38, 66, 40][2][0], "minecraft:polished_andesite_slab")
        self.assertIn("cannot reach the junction in one step", self.solve_junction(stop=True))
        kit.write_text(plain)
        self.solve_junction()
        if fitted:
            self.stale(["grade"])
        self.plan()

    def test_junction_checks_an_accepted_peer_below_the_walk(self):
        kit, plain = self.raised_walk()
        self.solve()
        cells, _ = roads.handover(solved_payload(self.site, "lane", "detail"))
        self.assertEqual(cells[40, 64, 38][2][0], "minecraft:torch")
        self.assertEqual(cells[40, 65, 38][2][0], "minecraft:gray_concrete")
        self.road([[16, 64, 40], [78, 64, 40]], 1, "raised", name="west")
        self.junction(["west", "lane"], at=(40, 64, 40), corner=0)
        problem = "The approach of lane has a missing or impassable layer."
        self.assertEqual(self.solve_junction(stop=True), problem)
        self.assertEqual(self.solve("west", stop=True), problem)
        self.assertIn("cannot carry traffic", self.solve(stop=True))
        # Changing the far end invalidates that saved paint even at the same contact.
        self.road([[40, 64, 12], [40, 64, 79]], 1, "raised", extra='kit = "kits/local.aekit"')
        self.assertNotIn("junction approach layers", self.solve("west"))
        kit.write_text(plain)
        self.solve()
        self.solve("west")
        self.solve_junction()
        plan = {tuple(cell["at"]): cell for cell in planned_cells(self.plan())}
        for height in (64, 65):
            self.assertEqual(local(plan[40, height, 38]["owner"]["element"]), "lane")
        self.assertEqual(plan[40, 64, 38]["to"]["block"], "minecraft:bricks")
        self.assertEqual(plan[40, 65, 38]["to"]["block"], "minecraft:gray_concrete")

    def test_junction_repairs_a_shared_kit_in_either_order(self):
        for order in (["lane", "west"], ["west", "lane"], None):
            with self.subTest(order=order):
                self.setUp()
                kit, plain = self.raised_walk()
                self.solve()
                self.road([[16, 64, 40], [78, 64, 40]], 1, "raised", name="west",
                          extra='kit = "kits/local.aekit"')
                self.solve("west")
                self.junction(["west", "lane"], at=(40, 64, 40), corner=0)
                for name in ("lane", "west"):
                    self.assertIn("cannot carry traffic", self.solve(name, stop=True))
                kit.write_text(plain)
                if order:
                    first, second = order
                    self.assertIn(f"junction approach layers on {second}.", self.solve(first))
                    self.assertEqual(self.solve_junction(stop=True),
                                     f"The approach of {second} has a missing or impassable layer.")
                    self.assertNotIn("junction approach layers", self.solve(second))
                    self.solve_junction()
                else:
                    self.stale(["lane", "west", "meeting"])
                plan = {tuple(c["at"]): c for c in planned_cells(self.plan())}
                for at, name in (((40, 64, 38), "lane"), ((38, 64, 40), "west")):
                    self.assertEqual(local(plan[at]["owner"]["element"]), name)
                    self.assertEqual(plan[at]["to"]["block"], "minecraft:bricks")

    def test_junction_reopens_both_approaches_in_either_order(self):
        for order in (["lane", "west"], ["west", "lane"], None):
            with self.subTest(order=order):
                self.setUp()
                (self.site / "roads" / "custom.ae").write_text(
                    "road_type single { strips = [{ name = run use = drive paint = asphalt }] }\n")
                self.road([[40, 65, 12], [40, 65, 78]], 1, "single")
                self.road([[16, 65, 40], [78, 65, 40]], 1, "single", name="west")
                self.junction(["west", "lane"], corner=3)
                self.assertNotIn("junction approach layers", self.solve())
                self.solve("west")
                for name, at in (("lane", (40, 65, 38)), ("west", (38, 65, 40))):
                    saved = solved_payload(self.site, name, "detail")
                    self.assertEqual(dict(roads.columns(saved))[at[0], at[2]][3], "meeting")
                    self.assertNotIn(at, roads.handover(saved)[0])
                self.junction(["west", "lane"], corner=0)
                self.assertEqual(self.solve_junction(stop=True),
                                 "The approach of lane has a missing or impassable layer.")
                if order:
                    first, second = order
                    self.assertIn(f"junction approach layers on {second}.", self.solve(first))
                    self.assertNotIn("junction approach layers", self.solve(second))
                    self.solve_junction()
                else:
                    self.stale(["lane", "west", "meeting"])
                self.verify(["lane", "west"], self.plan())

    def test_junction_pair_shares_a_road(self):
        (self.site / "roads" / "custom.ae").write_text(
            "road_type single { strips = [{ name = run use = drive paint = asphalt }] }\n")
        self.road([[16, 65, 40], [78, 65, 40]], 1, "single", name="west")
        for x, name in ((40, "lane"), (64, "east")):
            self.road([[x, 65, 12], [x, 65, 78]], 1, "single", name=name)
        self.junction(["west", "lane"], corner=0)
        (self.site / "roads" / "second.ae").write_text(
            "junction second { roads = [west, east] at = [64, 65, 40] type = rounded }\n")
        names = ["east", "lane", "west", "meeting", "second"]
        self.stale(names)
        path = self.plan()
        writers = {tuple(c["at"]): local(c["owner"]["element"]) for c in planned_cells(path)}
        for center, junction in ((40, "meeting"), (64, "second")):
            self.assertEqual(writers[center, 65, 40], junction)
            for x in (center - 2, center + 2):
                self.assertEqual(writers[x, 65, 40], "west")
        self.build(path)
        self.stale(names)
        self.settled(names)

    def test_junction_crossing_and_tee(self):
        for stem in (False, True):
            with self.subTest(stem=stem):
                self.setUp()
                self.crossing(stem=stem)
                self.junction(["west", "lane"])
                names = ["lane", "west"]
                summaries = self.stale(names + ["meeting"])
                self.assertIn(f"Arms {3 if stem else 4}.", summaries["meeting"])
                path = self.plan()
                answer, _ = self.verify(names, path)
                self.assertEqual(answer.center, (40, 65, 40))
                self.assertEqual(answer.columns[40, 65, 34].use, 0)
                self.assertNotIn((40, 66, 34), answer.cells)
                self.assertEqual(answer.columns[40, 65, 46].use, 2 if stem else 0)
                self.assertNotIn((40, 65, 40), {at for at, (_, _, target) in
                                                 answer.cells.items()
                                                 if target[0] == "minecraft:white_concrete"})
                self.build(path)
                self.stale(names + ["meeting"])
                self.settled(names + ["meeting"])

    def test_junction_walk_height_change_and_withdrawal(self):
        original = self.capture()
        names = ["lane", "west", "meeting"]
        self.crossing()
        self.road([[40, 65, 12], [40, 65, 78]], 13, "std_street")
        self.junction(["west", "lane"])
        self.stale(names)
        first = self.plan()
        self.build(first)
        self.stale(names)
        self.settled(names)
        half = self.capture()
        for at in ((20, 66, 34), (33, 66, 33), (34, 66, 20)):
            self.assertEqual(roads.read(half, at), {
                "block": "minecraft:smooth_stone_slab",
                "properties": {"type": "bottom", "waterlogged": "false"},
            })

        self.road([[16, 65, 40], [78, 65, 40]], 13, self.full_height_walk(), name="west")
        self.road([[40, 65, 12], [40, 65, 78]], 13, "full")
        self.stale(names)
        second = self.plan()
        self.build(second)
        self.stale(names)
        self.settled(names)
        full = self.capture()
        for at in ((20, 66, 34), (33, 66, 33), (34, 66, 20)):
            self.assertEqual(roads.read(full, at), {"block": "minecraft:smooth_stone", "properties": {}})

        self.road([], extra="remove = yes")
        self.road([], name="west", extra="remove = yes")
        self.junction(["west", "lane"], extra="remove = yes")
        self.stale(names)
        withdrawal = self.plan()
        self.build(withdrawal)
        restored = self.capture()
        for plan in (first, second, withdrawal):
            for cell in planned_cells(plan):
                at = tuple(cell["at"])
                self.assertEqual(roads.read(restored, at), roads.read(original, at), at)

    def test_junction_rounded_walks_and_curbs(self):
        self.crossing()
        self.road([[40, 65, 12], [40, 65, 78]], 13, "std_street")
        self.junction(["west", "lane"])
        self.stale(["lane", "west", "meeting"])
        answer, _ = self.verify(["lane", "west"], self.plan())
        self.assertEqual(answer.radius, 10)
        for dx in (-1, 1):
            for dz in (-1, 1):
                for x, z, block in ((4, 5, "gray_concrete"), (5, 5, "polished_andesite"),
                                    (7, 7, "smooth_stone")):
                    at = 40 + dx * x, 65, 40 + dz * z
                    self.assertEqual(answer.cells[at][2][0], "minecraft:" + block)
                corner = 40 + dx * 7, 66, 40 + dz * 7
                self.assertEqual(answer.cells[corner][2][0], "minecraft:smooth_stone_slab")
                self.assertEqual(answer.claims[corner], (0, ("minecraft:air", {})))
                self.assertNotIn((40 + dx * 8, 65, 40 + dz * 7), answer.columns)

    @separate_processes
    def test_junction_slanted_crossing_and_five_arms(self):
        center = [48, 65, 48]
        examples = [
            {"across": [[8, 65, 48], [87, 65, 48]], "diagonal": [[80, 65, 80], [16, 65, 16]]},
            {"north": [center, [48, 65, 8]], "east": [center, [87, 65, 48]],
             "southeast": [center, [74, 65, 84]], "southwest": [center, [22, 65, 84]],
             "west": [center, [8, 65, 48]]},
        ]
        for design in examples:
            with self.subTest(roads=list(design)):
                self.setUp()
                for name, line in design.items():
                    self.road(line, 13, "std_street", name=name)
                self.junction(list(reversed(design)), center, 3)
                names = sorted(design)
                summaries = self.stale(names + ["meeting"])
                self.assertIn(f"Arms {4 if len(names) == 2 else 5}.", summaries["meeting"])
                path = self.plan()
                answer, _ = self.verify(names, path)
                self.assertEqual(answer.center, tuple(center))
                self.build(path)
                self.stale(names + ["meeting"])
                self.settled(names + ["meeting"])

    def test_junction_added_to_built_crossing_and_moved_in_one_stale_run(self):
        # Both streets give back raised sidewalk layers where the corner opens the lanes.
        self.built_crossing(65, 13, "std_street", 8, 48, 41, [])

    def planted_junction(self, snowy):
        original = self.capture()
        registry = self.snow_registry()
        petals, snow = (40, 65, 40), (41, 65, 40)
        self.place_petals(registry, original, petals)
        roads.put(original, (41, 64, 40), "grass_block", snowy=snowy)
        roads.put(original, snow, "snow", layers="3")
        self.registry, self.snapshot = roads.save_capture(self.site, registry, original)
        self.crossing(y=64)
        self.junction(["west", "lane"], at=(40, 64, 40))
        return original

    def test_junction_holds_and_returns_petals_and_snow_with_their_grass(self):
        original = self.planted_junction("true")
        petals, snow = (40, 65, 40), (41, 65, 40)
        names = ["lane", "west", "meeting"]
        self.stale(names)
        path = self.plan()
        answer, claims = self.verify(names[:2], path)
        states = {}
        for at in (petals, snow, (40, 64, 40), (41, 64, 40)):
            state = roads.read(original, at)
            states[at] = state["block"], state["properties"]
            self.assertEqual(claims[at], ("meeting", 0, states[at]))
            self.assertEqual(answer.cells[at][1], states[at])
        for at in (petals, snow):
            self.assertEqual(answer.cells[at], (1, states[at], ("minecraft:air", {})))

        self.build(path)
        built = self.capture()
        for at in states:
            block, properties = answer.cells[at][2]
            self.assertEqual(roads.read(built, at), {"block": block, "properties": properties})
        self.stale(names)
        self.settled(names)
        settled = self.answer()
        for at, state in states.items():
            self.assertEqual(settled.claims[at], (0, state))

        self.road([], extra="remove = yes")
        self.road([], name="west", extra="remove = yes")
        self.junction(["west", "lane"], at=(40, 64, 40), extra="remove = yes")
        self.stale(names)
        removed = self.answer()
        for at, state in states.items():
            self.assertEqual(removed.claims[at], (1, state))
            self.assertEqual(removed.cells[at][2], state)
        self.build(self.plan())
        restored = self.capture()
        for at in states:
            self.assertEqual(roads.read(restored, at), roads.read(original, at))

    def test_junction_passes_plants_to_the_streets(self):
        original, cells = self.settle_planted_handover()
        self.road([], extra="remove = yes")
        self.road([], name="west", extra="remove = yes")
        self.stale(["lane", "west", "meeting"])
        self.check_planted_return(original, cells, ["meeting"])

    def settle_planted_handover(self):
        original = self.planted_junction("true")
        cells = [(x, y, 40) for x in (40, 41) for y in (64, 65)]
        names = ["lane", "west", "meeting"]
        self.stale(names)
        self.build(self.plan())
        self.stale(names)
        self.settled(names)
        self.junction(["west", "lane"], at=(40, 64, 40), extra="remove = yes")
        self.stale(names)
        _, claims = self.verify(names[:2], self.plan())
        for at in cells:
            state = roads.read(original, at)
            self.assertEqual(claims[at], ("west", 0, (state["block"], state["properties"])))
        writes, _ = roads.handover(solved_payload(self.site, "west", "detail"))
        for x in (40, 41):
            air = ("minecraft:air", {})
            paving = ("minecraft:gray_concrete", {})
            self.assertEqual(writes[x, 64, 40], (0, paving, paving))
            self.assertEqual(writes[x, 65, 40], (1, air, air))
        self.build(self.plan())
        self.stale(names)
        # The withdrawn junction sets no cells. Both streets confirm their existing work.
        settled = roads.Roads.plan(self, names)
        self.assertTrue(all(cell["kind"] == "confirm" for cell in planned_cells(settled)))
        return original, cells

    def check_planted_return(self, original, cells, warnings):
        before = self.capture()
        restored_cells = {}
        for name in ("lane", "west"):
            writes, claims = roads.handover(solved_payload(self.site, name, "detail"), True)
            for at in cells:
                if at in claims:
                    self.assertNotIn(at, restored_cells)
                    state = roads.read(original, at)
                    expected = state["block"], state["properties"]
                    self.assertEqual(claims[at], (1, expected))
                    guard = roads.read(before, at)
                    self.assertEqual(writes[at], (2, (guard["block"], guard["properties"]), expected))
                    restored_cells[at] = name
        self.assertCountEqual(restored_cells, cells)
        path = roads.Roads.plan(self, warnings)
        returned = [tuple(cell["at"]) for cell in planned_cells(path) if tuple(cell["at"]) in cells]
        self.assertCountEqual(returned, cells)
        for x in (40, 41):
            self.assertLess(returned.index((x, 64, 40)), returned.index((x, 65, 40)))
        self.build(path)
        restored = self.capture()
        for at in cells:
            self.assertEqual(roads.read(restored, at), roads.read(original, at))

    def test_junction_archived_after_passing_plants_to_the_streets(self):
        original, cells = self.archive_planted_junction()
        self.road([], extra="remove = yes")
        self.road([], name="west", extra="remove = yes")
        self.stale(["lane", "west"])
        self.check_planted_return(original, cells, [])
        self.stale(["lane", "west"])
        settled = roads.Roads.plan(self, ["lane", "west"])
        self.assertTrue(all(cell["kind"] == "confirm" for cell in planned_cells(settled)))

    def archive_planted_junction(self):
        result = self.settle_planted_handover()
        archive = tempfile.TemporaryDirectory()
        self.addCleanup(archive.cleanup)
        for path in [self.site / "roads" / "meeting.ae", self.site / "roads" / "data/solved/meeting.solved",
                     self.site / "roads" / "data/solved/meeting.formation"]:
            path.rename(Path(archive.name) / path.name)

        self.solve("west")
        self.stale(["lane"])
        self.settled(["lane", "west"])
        return result

    def test_junction_archived_plants_pass_to_lane_when_west_leaves(self):
        self.pass_plants_to_lane(keeper_first=False, archived=True)

    def test_junction_archived_plants_pass_to_lane_when_west_solves_first(self):
        self.pass_plants_to_lane(keeper_first=True, archived=True)

    def test_junction_plants_pass_to_lane_when_west_leaves(self):
        self.pass_plants_to_lane(keeper_first=False)

    def test_junction_plants_pass_to_lane_when_west_solves_first(self):
        self.pass_plants_to_lane(keeper_first=True)

    def pass_plants_to_lane(self, keeper_first, archived=False):
        if archived:
            original, cells = self.archive_planted_junction()
            warnings = []
        else:
            original, cells = self.settle_planted_handover()
            warnings = ["meeting"]
        names = ["lane", "west", *warnings]
        self.road([], name="west", extra="remove = yes")
        if keeper_first:
            self.solve("west")
            self.solve("lane")
            if not archived:
                self.stale(["meeting"])
        else:
            self.stale(names)
        writes, claims = roads.handover(solved_payload(self.site, "lane", "detail"))
        _, old_claims = roads.handover(solved_payload(self.site, "west", "detail"), True)
        for at in cells:
            state = roads.read(original, at)
            self.assertEqual(claims[at], (0, (state["block"], state["properties"])))
            self.assertNotIn(at, old_claims)
            if at[1] == 65:
                air = ("minecraft:air", {})
                self.assertEqual(writes[at], (1, air, air))
            else:
                paving = ("minecraft:gray_concrete", {})
                self.assertEqual(writes[at], (0, paving, paving))

        self.build(roads.Roads.plan(self, warnings))
        self.stale(names)
        settled = roads.Roads.plan(self, names)
        self.assertTrue(all(cell["kind"] == "confirm" for cell in planned_cells(settled)))
        self.road([], extra="remove = yes")
        self.stale(names)
        self.check_planted_return(original, cells, ["west", *warnings])
        self.stale(names)
        settled = roads.Roads.plan(self, names)
        self.assertTrue(all(cell["kind"] == "confirm" for cell in planned_cells(settled)))

    def test_junction_member_is_told_to_fit_the_junction_too(self):
        middle, mouth = (40, 66, 40), (22, 66, 40)
        capture = self.capture()
        roads.put(capture, middle, "dirt")
        roads.put(capture, mouth, "dirt")
        self.save(capture)
        self.crossing()
        self.junction(["west", "lane"])
        self.assertEqual(
            self.solve("west", stop=True),
            "minecraft:dirt blocks the lane within clear_over_road. "
            "Add an earthwork whose areas cover this ground, with fits = [west, meeting] "
            "(the junction belongs there too), or adjust the line and strips to leave room.")

        capture = self.capture()
        roads.put(capture, mouth, "air")
        self.save(capture)
        for name in ("west", "lane"):
            self.solve(name)
        self.assertEqual(
            self.solve_junction(stop=True),
            "minecraft:dirt blocks the junction travel surface within clear_over_road. "
            "Add an earthwork whose areas cover this ground, with fits = [meeting, west, lane], "
            "or adjust the line and strips to leave room.")

        capture = self.capture()
        roads.put(capture, mouth, "dirt")
        self.save(capture)
        (self.site / "roads" / "grade.ae").write_text(
            "earthwork grade { areas = [{ box = { min = [5,48,5] max = [90,84,81] } }] "
            "cut_slope = 1 fill_slope = 2 replant = none fits = [west, lane, meeting] }\n")
        for name in ("west", "lane"):
            self.solve(name)
        self.solve_junction()
        self.stale(["grade"])
        self.build(self.plan())
        for at in (middle, mouth):
            self.assertEqual(roads.read(self.capture(), at)["block"], "minecraft:air")

    def test_junction_refuses_snow_on_unmarked_grass(self):
        self.planted_junction("false")
        self.assertEqual(self.solve_junction(stop=True),
                         "The junction cannot give back minecraft:snow at (41, 65, 40). "
                         "Move the junction to leave its support intact.")

    def test_junction_refuses_new_snow_matching_its_old_clear(self):
        self.planted_junction("true")
        self.stale(["lane", "west", "meeting"])
        self.build(self.plan())
        self.solve_junction()
        capture = self.capture()
        roads.put(capture, (41, 65, 40), "snow", layers="3")
        self.save(capture)
        self.assertIn("cannot replace minecraft:snow at (41, 65, 40) without builder evidence",
                      self.solve_junction(stop=True))

    def test_junction_refuses_to_cover_only_the_top_of_tall_grass(self):
        capture = self.capture()
        roads.put(capture, (40, 65, 40), "tall_grass", half="lower")
        roads.put(capture, (40, 66, 40), "tall_grass", half="upper")
        self.save(capture)
        self.crossing(y=66)
        self.junction(["west", "lane"], at=(40, 66, 40))
        self.assertEqual(self.solve_junction(stop=True),
                         "The junction covers only the top of minecraft:tall_grass at (40, 66, 40). "
                         "Raise or lower the junction and its approaches to keep both halves together.")

    def test_junction_refuses_an_unclaimed_plant_clear(self):
        capture = self.capture()
        roads.put(capture, (40, 65, 40), "tall_grass", half="lower")
        self.save(capture)
        self.crossing(y=64)
        self.junction(["west", "lane"], at=(40, 64, 40))
        self.assertEqual(self.solve_junction(stop=True),
                         "Cannot give back the plant at (40, 65, 40). "
                         "Move the junction to leave the plant and its support intact.")

    def test_junction_crown_reaches_a_disjoint_road(self):
        self.crossing()
        self.junction(["west", "lane"])
        (self.site / "roads" / "types.ae").write_text(
            "road_type narrow { rank = 0 strips = [{ name = run use = drive paint = asphalt }] }\n")
        self.road([[46, 65, 50], [46, 65, 60]], 1, "narrow", name="remote")
        capture = self.capture()
        for y in range(65, 71):
            roads.put(capture, (44, y, 44), "oak_log", axis="y")
        for z in range(45, 51):
            roads.put(capture, (44, 70, z), "oak_log", axis="z")
        for x in (45, 46):
            roads.put(capture, (x, 70, 50), "oak_log", axis="x")
        roads.put(capture, (46, 71, 50), "oak_leaves", distance="1", persistent="false", waterlogged="false")
        self.save(capture)
        for name in ("west", "lane", "remote"):
            self.solve(name)
        self.solve_junction()
        self.assertEqual(self.answer().cells[46, 70, 50][0], 1)
        self.build(self.plan())

    def test_junction_move_covers_the_clear_above_a_tall_plant(self):
        capture = self.capture()
        roads.put(capture, (40, 65, 34), "tall_grass", half="lower")
        roads.put(capture, (40, 66, 34), "tall_grass", half="upper")
        self.save(capture)
        self.built_crossing(65, 13, "std_street", 8, 48, 41, [])
        answer = self.answer()
        claims = {name: roads.handover(solved_payload(self.site, name, "detail"))[1]
                  for name in ("lane", "west")}
        keepers = []
        for height, half in ((65, "lower"), (66, "upper")):
            at = (40, height, 34)
            self.assertEqual(answer.cells[at][0], 0)
            self.assertNotIn(at, answer.claims)
            names = [name for name, held in claims.items() if at in held]
            self.assertEqual(len(names), 1)
            keepers.append(names[0])
            self.assertEqual(claims[names[0]][at], (0, ("minecraft:tall_grass", {"half": half})))
        self.assertEqual(keepers[0], keepers[1])

    def test_junction_opening_needs_a_cut_but_an_ordinary_walk_can_keep_its_overhang(self):
        self.road([[16, 65, 40], [64, 65, 40]], 13, "std_street")
        self.junction(["lane"], design="marks = [{ name = crossing back = 1 deep = 3 paint = line }]")
        capture = self.capture()
        opening, border = (40, 67, 34), (37, 67, 34)
        for at in (opening, border):
            roads.put(capture, at, "stone")
        self.save(capture)
        grade = self.site / "roads" / "grade.ae"
        grade.write_text(
            "earthwork grade { areas = [{ box = { min = [5,48,23] max = [38,84,56] } }] "
            "cut_slope = 1 fill_slope = 2 replant = none fits = [lane, meeting] }\n")
        self.stale(["lane", "meeting", "grade"])
        answer = self.answer()
        self.assertEqual(answer.columns[40, 65, 34].headroom, 2)
        self.assertEqual(answer.columns[37, 65, 34].headroom, 0)
        self.blocked_clearance("meeting", opening)

        grade.write_text(grade.read_text().replace("[38,84,56]", "[58,84,56]"))
        self.stale(["grade"])
        self.build(self.plan())
        self.stale(["lane", "meeting", "grade"])
        self.settled(["lane", "meeting", "grade"])

    def test_junction_path_keeps_its_walk_clear(self):
        self.road([[16, 65, 40], [64, 65, 40]], 3, "std_path")
        self.junction(["lane"])
        capture = self.capture()
        stone = (40, 66, 40)
        roads.put(capture, stone, "stone")
        self.save(capture)
        (self.site / "roads" / "grade.ae").write_text(
            "earthwork grade { areas = [{ box = { min = [5,48,23] max = [39,84,56] } }] "
            "cut_slope = 1 fill_slope = 2 replant = none fits = [lane, meeting] }\n")
        self.stale(["lane", "meeting", "grade"])
        self.assertEqual(self.answer().columns[40, 65, 40].headroom, 1)
        self.blocked_clearance("meeting", stone)

    def test_junction_fill_without_a_fit(self):
        self.crossing(y=67)
        self.junction(["west", "lane"], at=(40, 67, 40))
        summary = self.stale(["lane", "west", "meeting"])["meeting"]
        self.assertIn("Needs an earthwork. No element lists this junction in fits.", summary)

    def test_junction_fitted_lane_keeps_its_unchanged_approaches(self):
        # The lane owns no raised layers and its surviving approaches already stand.
        self.built_crossing(67, 7, "std_lane", 4, 46, 42, ["lane"])

    def built_crossing(self, y, width, kind, corner, shift, center, unchanged):
        names = ["lane", "west"]
        self.road([[16, y, 40], [78, y, 40]], 13, "std_street", name="west")
        self.road([[40, y, 12], [40, y, 78]], width, kind)
        grade = self.site / "roads" / "grade.ae"
        template = ("earthwork grade { areas = [{ box = { min = [5,48,5] max = [90,84,81] } }] "
                    "cut_slope = 1 fill_slope = 1 replant = none fits = [%s] }\n")
        fitted = ["grade"] if y == 67 else []
        if fitted:
            grade.write_text(template % "lane, west")
        self.stale(names + fitted)
        self.build(self.plan())
        self.stale(names + fitted)
        self.settled(names + fitted)
        old = {at: name for name in names
               for at in roads.handover(solved_payload(self.site, name, "detail"))[1]}

        self.junction(names, (40, y, 40), corner=corner)
        if fitted:
            grade.write_text(template % "lane, west, meeting")
        all_names = names + ["meeting"] + fitted
        summaries = self.stale(all_names)
        if fitted:
            self.assertIn("At least one element lists this junction in fits.", summaries["meeting"])
            self.assertIn("any required fill", summaries["meeting"])
        path = self.plan(unchanged)
        answer, claims = self.verify(names, path)
        self.assertEqual(answer.center, (40, y, 40))
        self.assertTrue(answer.claims)
        for at, keeper in old.items():
            self.assertEqual(claims[at][0], keeper, at)
            self.assertNotIn(at, answer.claims)
        for name in names:
            cells, _ = roads.handover(solved_payload(self.site, name, "detail"))
            restored = {at for at, (action, _, _) in cells.items() if action == 2}
            if name in unchanged:
                self.assertFalse(restored)
            else:
                self.assertTrue(restored)
                for x, height, z in restored:
                    self.assertEqual(height, y + 1)
                    self.assertEqual(answer.columns[x, y, z].top, y)
                    self.assertEqual(old[x, height, z], name)
        self.build(path)
        self.stale(all_names)
        self.settled(all_names)

        self.road([[shift, y, 12], [shift, y, 78]], width, kind)
        self.stale(all_names)
        path = self.plan()
        moved, claims = self.verify(names, path)
        # The nearest contact includes the outside column sharing a side with the moved road.
        self.assertEqual(moved.center, (center, y, 40))
        self.assertNotEqual(moved.columns, answer.columns)
        self.assertEqual(claims[40, y, 40][0], old[40, y, 40])
        self.build(path)
        self.assertEqual(roads.read(self.capture(), (40, y + 1, 34))["block"],
                         "minecraft:smooth_stone_slab")
        self.assertEqual(roads.read(self.capture(), (shift, y + 1, 34))["block"],
                         "minecraft:air")
        self.stale(all_names)
        self.settled(all_names)

    def test_junction_ignores_removed_peers_and_preserves_unrelated_road_bytes(self):
        self.road([[12, 65, 88], [80, 65, 88]], 3, "std_path", name="path")
        self.solve("path")
        before = [solved_payload(self.site, "path", member) for member in ROAD_MEMBERS]
        self.crossing()
        self.junction(["west", "lane"])
        self.solve("path")
        self.assertEqual(before, [solved_payload(self.site, "path", member)
                                  for member in ROAD_MEMBERS])
        self.junction(["west", "lane"], extra="remove = yes")
        self.stale(["lane", "path", "west", "meeting"])
        self.assertFalse(self.answer().columns)
        self.assertEqual(before, [solved_payload(self.site, "path", member)
                                  for member in ROAD_MEMBERS])

    def test_junction_step_uses_its_own_kit_and_binds_the_full_state(self):
        (self.site / "roads" / "custom.ae").write_text("""
road_type two_levels {
  strips = [
    { name = lower use = drive paint = asphalt },
    { name = higher use = drive paint = asphalt width = 1 up = 1 }
  ]
}
""")
        self.road([[16, 65, 40], [78, 65, 40]], 3, "two_levels", name="west")
        kit = self.site / "roads" / "data/kits/custom.aekit"
        kit.parent.mkdir(parents=True)
        plain = (Path(__file__).resolve().parents[1] / "library/data/kits/plain.aekit").read_text()
        kit.write_text(plain.replace("minecraft:gray_concrete", "minecraft:bricks"))
        self.junction(["west"], extra='kit = "kits/custom.aekit"')
        self.stale(["west", "meeting"])
        path = self.plan()
        answer, _ = self.verify(["west"], path)
        self.assertEqual(answer.cells[40, 65, 40][2][0], "minecraft:bricks")
        self.assertEqual(answer.cells[40, 66, 40][2],
                         ("minecraft:polished_andesite_slab", {"type": "bottom", "waterlogged": "false"}))
        before = solved_payload(self.site, "west", "detail")
        kit.write_text(plain.replace("minecraft:gray_concrete", "minecraft:stone_bricks"))
        self.stale(["meeting"])
        self.assertEqual(before, solved_payload(self.site, "west", "detail"))
        self.assertEqual(self.answer().cells[40, 65, 40][2][0], "minecraft:stone_bricks")
        self.plan()
        kit.write_text(plain.replace("minecraft:polished_andesite_slab[type=bottom]",
                                    "minecraft:polished_andesite_slab"))
        self.stale(["meeting"])
        path = self.plan()
        self.verify(["west"], path)
        step = next(cell for cell in planned_cells(path) if cell["at"] == [40, 66, 40])
        self.assertEqual(step["to"], {"block": "minecraft:polished_andesite_slab",
                                      "properties": {"type": "bottom", "waterlogged": "false"}})
        kit.write_text(plain.replace("railing = ", "unused = ").replace("r = railing", "r = unused"))
        self.assertIn("lacks the role railing", self.solve_junction(stop=True))

    def test_junction_refuses_invalid_meetings_and_unsupported_features(self):
        self.crossing()
        self.junction(["west", "lane"], at=(24, 65, 40))
        self.assertIn("at", self.solve_junction(stop=True))
        self.junction(["west", "lane"])
        self.road([[40, 66, 12], [40, 66, 78]])
        self.assertIn("at", self.solve_junction(stop=True))
        self.crossing()
        self.road([[40, 65, 12], [40, 65, 78]], extra="remove = yes")
        self.assertIn("lane", self.solve_junction(stop=True))
        self.crossing()
        self.road([[16, 65, 40], [78, 65, 40]], name="extra")
        self.assertIn("extra", self.solve_junction(stop=True))
        (self.site / "roads" / "extra.ae").unlink()
        for field, row in (("ring", "radius = 8 width = 3 paint = asphalt curb = curb"),
                           ("island", "paint = planter")):
            self.junction(["lane", "west"], design=f"{field} = [{{ {row} }}]")
            self.assertIn(field, self.solve_junction(stop=True))


if __name__ == "__main__":
    from road_runner import run_fixtures

    run_fixtures(sys.argv, "junctions")
