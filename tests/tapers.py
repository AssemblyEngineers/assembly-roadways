"""Solve tapers through the installed Engine worker and inspect their planned blocks."""

import sys

from ae import local, run
from capture import planned_cells
from junctions import Junctions
import roads


class Tapers(Junctions):
    def test_taper_lane_and_path_meet_in_either_order(self):
        for lane_west in (True, False):
            for first in ("west", "east"):
                with self.subTest(lane_west=lane_west, first=first):
                    self.setUp()
                    self.path_meeting(lane_west, first)

    def test_taper_level_paths_meet(self):
        self.path_meeting(None, "west")

    def test_taper_a_wider_path_can_continue_a_narrow_lane(self):
        self.road([[40, 65, 40], [16, 65, 40]], 3, "std_lane", name="west")
        self.road([[40, 65, 40], [64, 65, 40]], 7, "std_path", name="east")
        self.solve("east")
        self.solve("west")
        cells = {tuple(c["at"]): c for c in planned_cells(self.plan())}
        self.assertEqual(cells[40, 65, 40]["to"]["block"], "minecraft:gray_concrete")
        self.assertEqual(cells[41, 65, 40]["to"]["block"], "minecraft:bricks")

    def path_meeting(self, lane_west, first):
        """Check the shared column and both approaches against the installed plan."""
        west = [[16, 65, 40], [40, 65, 40]]
        east = [[40, 65, 40], [64, 65, 40]]
        for name, line, lane in (("west", west, lane_west is True),
                                 ("east", east, lane_west is False)):
            wide = lane or lane_west is None and name == "west"
            self.road(line, 7 if wide else 3, "std_lane" if lane else "std_path", name=name)
        self.solve(first)
        self.solve("east" if first == "west" else "west")
        cells = {tuple(c["at"]): c for c in planned_cells(self.plan())}
        for x in range(16, 65):
            lane = lane_west is not None and (x == 40 or (x < 40) == lane_west)
            expected = "minecraft:gray_concrete" if lane else "minecraft:bricks"
            for z in range(39, 42):
                self.assertEqual(cells[x, 65, z]["to"]["block"], expected)
                self.assertNotIn((x, 66, z), cells)
        if lane_west is None:
            for x, width in ((16, 7), (40, 3)):
                self.assertEqual({z for a, y, z in cells if a == x and y == 65},
                                 set(range(40 - width // 2, 41 + width // 2)))
        # The drive wins a mixed meeting. The path-only control breaks the tie by name.
        winner = "west" if lane_west else "east"
        self.assertEqual(local(cells[40, 65, 40]["owner"]["element"]), winner)

    def test_taper_a_raised_walk_cannot_open_a_lane(self):
        (self.site / "roads" / "custom.ae").write_text("""
road_type raised {
  strips = [{ name = path use = walk paint = surface up = 2 }]
}
""")
        self.road([[16, 65, 40], [40, 65, 40]], 7, "std_lane", name="west")
        self.road([[40, 65, 40], [64, 65, 40]], 3, "raised", name="east")
        for name in ("west", "east"):
            self.assertIn("The walk cannot meet the lane", self.solve(name, stop=True))

    def test_taper_a_raised_curb_cannot_supply_a_walk(self):
        self.curb_at_path("opens_walk = yes")
        for name in ("west", "east"):
            self.assertIn("The walk cannot meet the lane", self.solve(name, stop=True))

    def test_taper_a_freestanding_curb_yields_to_the_walk(self):
        for order in (("west", "east", "curb"), ("curb", "east", "west")):
            with self.subTest(order=order):
                self.setUp()
                self.curb_at_path("")
                for name in order:
                    self.solve(name)
                event = run(self.ae, self.site, "plan", *self.inputs)[-1]
                self.assertEqual(event["event"], "finished")
                self.assertEqual([(local(f["name"]), f["code"], f["cause"]) for f in event["findings"]],
                                 [("curb", "AE5007", "sets_no_cells")], event)
                cells = {tuple(c["at"]): c for c in planned_cells(self.site / event["path"])}
                for z in (39, 40, 41):
                    cell = cells[41, 65, z]
                    self.assertEqual(local(cell["owner"]["element"]), "east")
                    self.assertEqual(cell["to"]["block"], "minecraft:bricks")
                    self.assertNotIn((41, 66, z), cells)
                    self.assertNotIn((41, 67, z), cells)

    def curb_at_path(self, opening):
        (self.site / "roads" / "custom.ae").write_text(f"""
road_type barrier {{
  strips = [{{ name = curb use = edge paint = curb up = 2 {opening} }}]
}}
""")
        self.road([[16, 65, 40], [40, 65, 40]], 7, "std_lane", name="west")
        self.road([[40, 65, 40], [64, 65, 40]], 3, "std_path", name="east")
        self.road([[41, 65, 39], [41, 65, 41]], 1, "barrier", name="curb")

    def test_taper_a_bordered_walk_meets_the_lane_through_its_center(self):
        (self.site / "roads" / "custom.ae").write_text("""
road_type bordered {
  strips = [
    { name = left use = edge width = 1 paint = curb up = 2 },
    { name = walk use = walk paint = surface },
    { name = right use = edge width = 1 paint = curb up = 2 }
  ]
}
""")
        self.road([[16, 65, 40], [40, 65, 40]], 7, "std_lane", name="west")
        self.road([[40, 65, 40], [64, 65, 40]], 3, "bordered", name="east")
        self.solve("west")
        self.solve("east")
        cells = {tuple(c["at"]): c for c in planned_cells(self.plan())}
        self.assertEqual(cells[40, 65, 40]["to"]["block"], "minecraft:gray_concrete")
        self.assertEqual(cells[41, 65, 40]["to"]["block"], "minecraft:bricks")

    def test_taper_keeps_both_slots_when_an_edge_has_no_column(self):
        for y in (64, 65):
            with self.subTest(y=y):
                self.setUp()
                (self.site / "roads" / "types.ae").write_text("""
road_type short {
  strips = [
    { name = left use = edge width = 1 paint = edge },
    { name = drive use = drive paint = asphalt },
    { name = right use = edge width = 1 paint = edge }
  ]
}
road_type narrow { strips = [{ name = drive use = drive paint = asphalt }] }
""")
                self.road([[40, y, 40], [41, y, 41]], 3, "short", name="middle")
                self.road([[36, y, 36], [40, y, 40]], 1, "narrow", name="west")
                self.road([[41, y, 41], [45, y, 45]], 1, "narrow", name="east")
                self.solve("middle")
                self.solve("west")
                self.solve("east")
                self.solve("middle")
                detail, _, host, _, _ = self.payloads("middle")
                band = dict(roads.columns(detail))
                # Both tapers reach full width at station 1. Only the right edge survives.
                self.assertEqual({at for at, row in band.items() if row[2] == 1}, {(39, 41), (40, 42)})
                self.assertEqual({at for at, row in band.items() if row[3] != "middle"}, {(41, 41)})
                self.assertEqual(band[41, 41][3], "east")
                expected = {(39, y, 41), (40, y, 42), (40, y, 40), (40, y, 41)}
                cells, claims = roads.handover(detail)
                self.assertEqual(set(cells), expected)
                self.assertEqual(set(claims), expected)

                # Both right columns are one step from (40, 41). The smaller z wins.
                slots = roads.slots(detail)
                self.assertEqual(list(slots), ["left", "right"])
                self.assertEqual(slots, {"left": {}, "right": {1: ((39, y + 1, 41), 1)}})

                # Planning checks both AEUI declarations and every point against the detail.
                self.assertEqual(host[:5], b"AEUI\x05")
                plan = planned_cells(self.plan())
                self.assertEqual({tuple(cell["at"]) for cell in plan if local(cell["owner"]["element"]) == "middle"},
                                 expected)
                self.assertEqual({tuple(cell["at"]) for cell in plan if cell["owner"]["role"] == "roadways:edge"},
                                 {(39, y, 41), (40, y, 42)})

    def test_taper_paint_below_a_climbing_step_with_a_distant_junction(self):
        self.road([[12, 64, 65], [23, 65, 76]], 13, "std_street", name="uphill")
        self.road([[23, 65, 76], [32, 65, 85]], 7, "std_lane", name="downhill")
        self.check_paint_below_step((17, 64, 70))

    def test_taper_paint_below_a_raised_lane_step_with_a_distant_junction(self):
        (self.site / "roads" / "custom.ae").write_text("""
road_type raised {
  rank = 2
  strips = [
    { name = left use = edge width = 2 paint = curb },
    { name = high use = drive width = 1 up = 1 paint = asphalt },
    { name = run use = drive paint = asphalt },
    { name = low use = drive width = 1 paint = asphalt },
    { name = right use = edge width = 2 paint = curb }
  ]
  lines = [{ on_strip = run at = 1/2 paint = line on = 3 off = 3 }]
}
road_type narrow { strips = [{ name = lane use = drive paint = asphalt }] }
""")
        self.road([[16, 65, 88], [40, 65, 88]], 9, "raised", name="uphill")
        self.road([[40, 65, 88], [64, 65, 88]], 3, "narrow", name="downhill")
        self.check_paint_below_step((36, 65, 88))

    def check_paint_below_step(self, at):
        self.crossing()
        self.junction(["west", "lane"])
        names = ["downhill", "lane", "uphill", "west", "meeting"]
        self.stale(names)
        plan = self.plan()
        cells = {tuple(c["at"]): c for c in planned_cells(plan)}
        x, y, z = at
        self.assertEqual(cells[at]["to"]["block"], "minecraft:white_concrete")
        self.assertEqual(cells[x, y + 1, z]["to"], {
            "block": "minecraft:polished_andesite_slab",
            "properties": {"type": "bottom", "waterlogged": "false"},
        })
        self.assertEqual(local(cells[at]["owner"]["element"]), "uphill")
        self.assertEqual(local(cells[x, y + 1, z]["owner"]["element"]), "uphill")
        self.build(plan)
        self.stale(names)
        self.settled(names)

    def test_taper_cannot_seal_a_turn_lane_between_a_median_and_a_walk(self):
        (self.site / "roads" / "custom.ae").write_text("""
road_type narrow { strips = [{ name = through use = drive paint = asphalt }] }
road_type divided {
  strips = [
    { name = through use = drive paint = asphalt },
    { name = divide use = edge width = 2 paint = planter up = 2 },
    { name = turn use = drive width = 1 paint = asphalt },
    { name = path use = walk width = 3 paint = sidewalk up = 2 }
  ]
}
""")
        self.road([[16, 65, 40], [40, 65, 40]], 3, "narrow", name="west")
        self.road([[40, 65, 40], [60, 65, 40]], 11, "divided", name="middle")
        self.road([[60, 65, 40], [84, 65, 40]], 3, "narrow", name="east")
        message = self.solve("middle", stop=True)
        self.assertIn("A drive strip ends inside the taper without an opening.", message)
        self.assertIn("Open the median", message)

    def test_taper_cannot_box_in_a_drive_on_the_narrow_road(self):
        (self.site / "roads" / "custom.ae").write_text("""
road_type wide {
  strips = [
    { name = left use = drive width = 5 paint = asphalt },
    { name = median use = edge width = 3 paint = planter up = 2 },
    { name = right use = drive paint = asphalt }
  ]
}
road_type narrow {
  strips = [
    { name = left use = drive width = 2 paint = asphalt },
    { name = first use = edge width = 3 paint = planter up = 2 },
    { name = center use = drive width = 1 paint = asphalt },
    { name = second use = edge width = 3 paint = planter up = 2 },
    { name = right use = drive paint = asphalt }
  ]
}
""")
        self.road([[16, 65, 40], [40, 65, 40]], 15, "wide", name="west")
        self.road([[40, 65, 40], [60, 65, 40]], 13, "narrow", name="middle")
        self.road([[60, 65, 40], [84, 65, 40]], 15, "wide", name="east")
        message = self.solve("middle", stop=True)
        self.assertIn("A drive strip ends inside the taper without an opening.", message)
        self.assertIn("Open the median", message)

        # Widen the pocket into the median without reaching a through lane.
        (self.site / "roads" / "extra.ae").write_text(
            "road_type extra { strips = [{ name = run use = drive paint = asphalt }] }\n")
        self.road([[43, 65, 40], [57, 65, 40]], 1, "extra", name="inside")
        message = self.solve("middle", stop=True)
        self.assertIn("A drive strip ends inside the taper without an opening.", message)

        # The lane now leaves the middle road, but stops inside both partners' medians.
        (self.site / "roads" / "inside.ae").unlink()
        self.road([[39, 65, 40], [61, 65, 40]], 13, "narrow", name="overlap")
        message = self.solve("middle", stop=True)
        self.assertIn("A drive strip ends inside the taper without an opening.", message)

    def test_taper_street_to_lane(self):
        design = {
            "west": ([[16, 65, 40], [40, 65, 40]], 13, "std_street"),
            "east": ([[40, 65, 40], [64, 65, 40]], 7, "std_lane"),
        }
        first = self.meeting(design, ["west", "east"], False)
        self.assertEqual(first, self.meeting(design, ["east", "west"], True))
        _, blocks = first
        for x, radius in enumerate((3, 3, 4, 4, 5, 5, 5, 6, 6)):
            self.assertEqual({z for a, y, z in blocks if a == 40 - x and y == 65},
                             set(range(40 - radius, 41 + radius)))
        self.assertEqual(blocks[40, 65, 37], "minecraft:polished_andesite")
        self.assertNotIn((40, 66, 37), blocks)
        self.assertEqual(blocks[32, 66, 34], "minecraft:smooth_stone_slab")

    def test_taper_walk_narrowing(self):
        self.check_walk("right", False, (16, 17, 18, 22, 23, 24, 28, 29, 30, 34, 35, 36))

    def test_taper_walk_widening(self):
        self.check_walk("left", True, (16, 20, 21, 22, 26, 27, 28, 32, 33, 34, 38, 39))

    def check_walk(self, hand, reverse, dashes):
        """Check the walk's actual coordinates, including the unpainted meeting mouth."""
        site = self.site / "roads/assembly.ae"
        site.write_text(site.read_text().replace("95, 120, 95", "143, 120, 143"))
        (self.site / "roads" / "settings.ae").write_text(f"settings roadways {{ drive_on = {hand} }}\n")
        street = [[16, 65, 104], [40, 65, 104]]
        lane = [[40, 65, 104], [64, 65, 104]]
        self.road(street[::-1] if reverse else street, 13, "std_street", name="taper_west")
        self.road(lane[::-1] if reverse else lane, 7, "std_lane", name="taper_lane")
        self.stale(["taper_lane", "taper_west"])
        blocks = {tuple(c["at"]): c["to"]["block"] for c in planned_cells(self.plan())}
        self.assertEqual({at for at, block in blocks.items() if block == "minecraft:white_concrete"},
                         {(x, 65, 104) for x in dashes})
        for x in range(16, 65):
            radius = 6 if x <= 33 else 5 if x <= 36 else 4 if x <= 38 else 3
            drive = 3 if x <= 35 else 2
            self.assertEqual({z for a, y, z in blocks if a == x and y == 65},
                             set(range(104 - radius, 105 + radius)))
            for z in range(104 - radius, 105 + radius):
                offset = abs(z - 104)
                if offset <= drive:
                    role = "white_concrete" if z == 104 and x in dashes else "gray_concrete"
                elif offset == drive + 1:
                    role = "polished_andesite" if x <= 40 else "light_gray_concrete"
                else:
                    role = "smooth_stone"
                self.assertEqual(blocks[x, 65, z], "minecraft:" + role, (x, z))
            walks = {z for a, y, z in blocks if a == x and y == 66}
            self.assertEqual(walks,
                             {z for z in range(104 - radius, 105 + radius) if abs(z - 104) > drive + 1})
            if x > 16 and walks:
                for step in (-1, 1):
                    self.assertTrue(any((z - 104) * step > 0 and (x - 1, 66, z) in blocks
                                        for z in walks), (x, step))

    def test_taper_fractional_lines_follow_their_own_strip(self):
        (self.site / "roads" / "custom.ae").write_text("""
road_type main {
  strips = [
    { name = foot use = walk width = 1 paint = sidewalk up = 1 },
    { name = inner use = edge width = 2 paint = curb },
    { name = track use = drive paint = asphalt },
    { name = outer use = edge width = 3 paint = edge }
  ]
  lines = [
    { on_strip = track at = 1/4 paint = amber },
    { on_strip = track at = 1/2 paint = line }
  ]
}
road_type narrow {
  strips = [
    { name = left use = edge width = 2 paint = edge },
    { name = way use = drive paint = asphalt },
    { name = right use = edge width = 1 paint = edge }
  ]
}
""")
        self.road([[12, 65, 40], [32, 65, 40]], 7, "std_lane", name="west")
        self.road([[32, 65, 40], [56, 65, 40]], 13, "main", name="middle")
        self.road([[56, 65, 40], [76, 65, 40]], 7, "narrow", name="east")
        self.stale(["east", "middle", "west"])
        blocks = {tuple(c["at"]): c["to"]["block"] for c in planned_cells(self.plan())}
        # The west boundaries mirror each other despite the extra left strip. At the east
        # end the right edge stays wider. The six-column drive at x=52 takes its right middle.
        for x in range(33, 56):
            center = 41 if x in (50, 51, 52, 54, 55) else 40
            quarter = 40 if x in (54, 55) else 39
            self.assertEqual({z for a, y, z in blocks if a == x and y == 65
                              and blocks[a, y, z] == "minecraft:white_concrete"}, {center})
            self.assertEqual({z for a, y, z in blocks if a == x and y == 65
                              and blocks[a, y, z] == "minecraft:yellow_concrete"}, {quarter})
        self.assertEqual(blocks[36, 65, 37], "minecraft:polished_andesite")
        self.assertEqual(blocks[36, 65, 43], "minecraft:light_gray_concrete")
        self.assertEqual([blocks[52, 65, z] for z in range(38, 44)],
                         ["minecraft:gray_concrete", "minecraft:yellow_concrete",
                          "minecraft:gray_concrete", "minecraft:white_concrete",
                          "minecraft:gray_concrete", "minecraft:gray_concrete"])

    def test_taper_keeps_a_one_column_walk(self):
        self.check_moving_strip(9, 7, "walk width = 1 up = 1 paint = sidewalk",
                                "edge width = 2 paint = curb", 66, 42)

    def test_taper_keeps_a_one_column_median(self):
        self.check_moving_strip(13, 11, "edge width = 1 up = 2 paint = curb",
                                "drive width = 2 paint = asphalt", 67, 44)

    def check_moving_strip(self, wide, narrow, raised, right, height, full_z):
        """A translated strip stays one column wide and moves once at the tie."""
        (self.site / "roads" / "custom.ae").write_text(f"""
road_type mixed {{
  strips = [
    {{ name = left use = edge width = 2 paint = curb }},
    {{ name = run use = drive paint = asphalt }},
    {{ name = raised use = {raised} }},
    {{ name = right use = {right} }}
  ]
}}
""")
        self.road([[16, 65, 40], [40, 65, 40]], wide, "mixed", name="west")
        self.road([[40, 65, 40], [64, 65, 40]], narrow, "mixed", name="east")
        self.stale(["east", "west"])
        plan = self.plan()
        actual = {tuple(c["at"]) for c in planned_cells(plan) if c["at"][1] == height}
        expected = {(x, height, full_z if x <= 36 else full_z - 1) for x in range(16, 65)}
        self.assertEqual(actual, expected)
        self.build(plan)
        self.stale(["east", "west"])
        self.settled(["east", "west"])

    def test_taper_shared_offset_endpoint_keeps_its_own_gap(self):
        (self.site / "roads" / "custom.ae").write_text("""
road_type main {
  strips = [{ name = run use = drive paint = asphalt }]
  lines = [
    { on_strip = run at = 2/3 paint = line on = 3 off = 3 },
    { on_strip = run at = 5/6 paint = line on = 3 off = 3 }
  ]
}
road_type narrow { strips = [{ name = run use = drive paint = asphalt }] }
""")
        self.road([[12, 65, 12], [24, 65, 24]], 5, "narrow", name="west")
        self.road([[24, 65, 24], [39, 65, 39]], 7, "main", name="east")
        self.stale(["east", "west"])
        blocks = {tuple(c["at"]): c["to"]["block"] for c in planned_cells(self.plan())}
        self.assertEqual(blocks[38, 65, 40], "minecraft:gray_concrete")

    def test_taper_moving_solid_stripe_connects_in_both_directions(self):
        (self.site / "roads" / "custom.ae").write_text("""
road_type main {
  strips = [{ name = run use = drive paint = asphalt }]
  lines = [{ on_strip = run at = 3/5 paint = line }]
}
road_type narrow { strips = [{ name = run use = drive paint = asphalt }] }
""")
        self.road([[12, 65, 12], [27, 65, 27]], 7, "main", name="forward")
        self.road([[27, 65, 27], [39, 65, 39]], 5, "narrow", name="east")
        self.road([[80, 65, 80], [65, 65, 65]], 7, "main", name="reverse")
        self.road([[65, 65, 65], [53, 65, 53]], 5, "narrow", name="west")
        self.stale(["east", "forward", "reverse", "west"])
        blocks = {tuple(c["at"]): c["to"]["block"] for c in planned_cells(self.plan())}
        expected = set()
        for start, direction in ((12, 1), (80, -1)):
            expected.update((start + direction * (n - 1), 65, start + direction * (n + 1))
                            for n in range(14))
            expected.add((start + direction * 14, 65, start + direction * 14))
            expected.add((start + direction * 13, 65, start + direction * 14))
        self.assertEqual({at for at, block in blocks.items()
                          if block == "minecraft:white_concrete"}, expected)

    def test_taper_returning_stripe_prefers_regular_sample(self):
        (self.site / "roads" / "custom.ae").write_text("""
road_type main {
  strips = [{ name = run use = drive paint = asphalt }]
  lines = [{ on_strip = run at = 1/2 paint = line }]
}
road_type narrow { strips = [{ name = run use = drive paint = asphalt }] }
""")
        self.road([[12, 65, 12], [48, 65, 48], [48, 65, 68], [25, 65, 68],
                   [25, 65, 12]], 7, "main", name="west")
        self.road([[25, 65, 12], [25, 65, 4]], 5, "narrow", name="east")
        self.stale(["east", "west"])
        blocks = {tuple(c["at"]): c["to"]["block"] for c in planned_cells(self.plan())}
        self.assertEqual(blocks[25, 65, 26], "minecraft:white_concrete")

    def test_taper_solid_stripe_connects_adjacent_offsets(self):
        self.check_solid_connectors([("3/4", "line")], "white")

    def test_taper_same_fraction_solids_share_a_connector(self):
        self.check_solid_connectors([("3/4", "line"), ("3/4", "amber")], "yellow")

    def test_taper_distinct_fractions_round_to_the_same_connector(self):
        self.check_solid_connectors([("3/4", "line"), ("4/5", "amber")], "yellow")

    def test_taper_repeated_solid_wins_the_shared_connector(self):
        self.check_solid_connectors([("3/4", "line"), ("3/4", "amber"), ("3/4", "line")], "white")

    def check_solid_connectors(self, markings, color):
        """Both travel directions use the same 15 cells as the single-stripe control."""
        lines = ", ".join(f"{{ on_strip = run at = {at} paint = {paint} }}" for at, paint in markings)
        (self.site / "roads" / "custom.ae").write_text(f"""
road_type main {{
  strips = [{{ name = run use = drive paint = asphalt }}]
  lines = [{lines}]
}}
road_type narrow {{ strips = [{{ name = run use = drive paint = asphalt }}] }}
""")
        self.road([[12, 65, 12], [27, 65, 27]], 7, "main", name="forward")
        self.road([[27, 65, 27], [39, 65, 39]], 5, "narrow", name="east")
        self.road([[80, 65, 80], [65, 65, 65]], 7, "main", name="reverse")
        self.road([[65, 65, 65], [53, 65, 53]], 5, "narrow", name="west")
        names = ["east", "forward", "reverse", "west"]
        self.stale(names)
        plan = self.plan()
        blocks = {tuple(c["at"]): c["to"]["block"] for c in planned_cells(plan)}
        expected = set()
        for start, direction in ((12, 1), (80, -1)):
            expected.update((start + direction * (n - 1), 65, start + direction * (n + 2))
                            for n in range(13))
            expected.add((start + direction * 13, 65, start + direction * 15))
            expected.add((start + direction * 12, 65, start + direction * 14))
        actual = {at: block for at, block in blocks.items() if block != "minecraft:gray_concrete"}
        self.assertEqual(actual, {at: f"minecraft:{color}_concrete" for at in expected})
        self.build(plan)
        self.stale(names)
        self.settled(names)

    def test_taper_solid_stripe_widens_on_a_slant(self):
        (self.site / "roads" / "custom.ae").write_text("""
road_type main {
  strips = [{ name = run use = drive paint = asphalt }]
  lines = [{ on_strip = run at = 3/5 paint = line }]
}
road_type narrow { strips = [{ name = run use = drive paint = asphalt }] }
""")
        for start, joint, end in (([12, 65, 12], [24, 65, 24], [39, 65, 39]),
                                  ([12, 65, 18], [24, 65, 24], [48, 65, 36])):
            self.road([start, joint], 5, "narrow", name="west")
            self.road([joint, end], 7, "main", name="east")
            self.stale(["east", "west"])
            blocks = {tuple(c["at"]): c["to"]["block"] for c in planned_cells(self.plan())}
            stripe = {(x, z) for (x, y, z), block in blocks.items()
                      if block == "minecraft:white_concrete"}
            self.assertIn((25, 25), stripe)
            if start[2] == 12:
                self.assertIn((26, 28), stripe)
            else:
                self.assertIn((27, 27), stripe)
            pending = [(25, 25)]
            while pending:
                x, z = pending.pop()
                stripe.remove((x, z))
                pending.extend(p for p in stripe if max(abs(p[0] - x), abs(p[1] - z)) == 1
                               and p not in pending)
            self.assertFalse(stripe)

    def test_taper_one_block_dash_over_a_moving_solid_line(self):
        self.check_overlapping_lines(1)

    def test_taper_two_block_dash_over_a_moving_solid_line(self):
        self.check_overlapping_lines(2)

    def check_overlapping_lines(self, on):
        """Only the last active role changes at an overlapping sample."""
        (self.site / "roads" / "custom.ae").write_text(f"""
road_type main {{
  strips = [{{ name = run use = drive paint = asphalt }}]
  lines = [
    {{ on_strip = run at = 3/5 paint = line }},
    {{ on_strip = run at = 3/5 paint = amber on = {on} off = {4 - on} }}
  ]
}}
road_type narrow {{ strips = [{{ name = run use = drive paint = asphalt }}] }}
""")
        for reverse, z in ((False, 40), (True, 70)):
            line = [[16, 65, z], [40, 65, z]]
            self.road(line[::-1] if reverse else line, 7, "main", name=f"main_{z}")
            self.road([[40, 65, z], [64, 65, z]], 5, "narrow", name=f"narrow_{z}")
        names = ["main_40", "main_70", "narrow_40", "narrow_70"]
        self.stale(names)
        plan = self.plan()
        actual = {tuple(c["at"]): c["to"]["block"] for c in planned_cells(plan)
                  if c["to"]["block"] != "minecraft:gray_concrete"}
        expected = {}
        for reverse, z in ((False, 40), (True, 70)):
            for x in range(16, 40):
                offset = 0 if x > 36 else -1 if reverse else 1
                phase = 40 - x if reverse else x - 16
                expected[x, 65, z + offset] = ("minecraft:yellow_concrete" if phase % 4 < on
                                               else "minecraft:white_concrete")
        self.assertEqual(actual, expected)
        self.build(plan)
        self.stale(names)
        self.settled(names)

    def test_taper_moving_dash_and_fixed_neighbor_keep_their_own_phases(self):
        (self.site / "roads" / "custom.ae").write_text("""
road_type main {
  strips = [{ name = run use = drive paint = asphalt }]
  lines = [
    { on_strip = run at = 1/3 paint = amber },
    { on_strip = run at = 3/5 paint = line on = 3 off = 3 }
  ]
}
road_type narrow { strips = [{ name = run use = drive paint = asphalt }] }
""")
        self.road([[24, 65, 24], [39, 65, 39]], 7, "main", name="west")
        self.road([[39, 65, 39], [51, 65, 51]], 5, "narrow", name="east")
        self.stale(["east", "west"])
        blocks = {tuple(c["at"]): c["to"]["block"] for c in planned_cells(self.plan())}
        expected = {(23 + n, 65, 25 + n) for n in (0, 1, 2, 5, 6, 9, 10, 13)}
        expected.update({(37, 65, 38), (38, 65, 38)})
        self.assertEqual({at for at, block in blocks.items()
                          if block == "minecraft:white_concrete"}, expected)
        self.assertEqual({at for at, block in blocks.items()
                          if block == "minecraft:yellow_concrete"},
                         {(25 + n, 65, 23 + n) for n in range(15)})

    def test_taper_avenue_to_street(self):
        design = {
            "west": ([[16, 65, 40], [40, 65, 40]], 21, "std_avenue"),
            "east": ([[64, 65, 40], [40, 65, 40]], 13, "std_street"),
        }
        _, blocks = self.meeting(design, ["east", "west"], False)
        for z in (39, 40, 41):
            self.assertEqual(blocks[32, 66, z], "minecraft:green_concrete")
            self.assertEqual(blocks[40, 65, z], "minecraft:gray_concrete")
            self.assertNotIn((40, 66, z), blocks)
        self.assertEqual(blocks[36, 66, 40], "minecraft:green_concrete")
        self.assertEqual(blocks[36, 66, 41], "minecraft:green_concrete")
        self.assertEqual(blocks[37, 66, 40], "minecraft:green_concrete")
        self.assertIsNone(blocks.get((37, 66, 39)))
        self.assertIsNone(blocks.get((37, 66, 41)))

    def test_taper_both_ends_of_a_short_road(self):
        design = {
            "west": ([[16, 65, 40], [40, 65, 40]], 7, "std_lane"),
            "turn": ([[49, 65, 40], [40, 65, 40]], 13, "std_street"),
            "east": ([[49, 65, 40], [72, 65, 40]], 7, "std_lane"),
        }
        files, blocks = self.meeting(design, ["west", "east", "turn"], False)
        saved = dict(roads.columns(files["turn"][0]))
        for x in (40, 49):
            self.assertEqual({z for a, z in saved if a == x}, set(range(37, 44)))
            self.assertNotIn((x, 66, 37), blocks)
        self.assertEqual(blocks[44, 66, 34], "minecraft:smooth_stone_slab")

    def test_taper_slant_repairs_the_edge(self):
        design = {
            "west": ([[16, 65, 26], [40, 65, 40]], 7, "std_lane"),
            "east": ([[40, 65, 40], [64, 65, 54]], 13, "std_street"),
        }
        self.check_edges(design)

    def test_taper_trims_an_exterior_notch(self):
        design = {
            "west": ([[16, 65, 35], [40, 65, 40]], 21, "std_avenue"),
            "east": ([[40, 65, 40], [64, 65, 45]], 13, "std_street"),
        }
        self.check_edges(design)

    def test_taper_refuses_an_isolated_sidewalk(self):
        self.road([[37, 65, 41], [40, 65, 40]], 13, "std_street", name="west")
        self.road([[40, 65, 40], [43, 65, 39]], name="east")
        message = self.solve("west", stop=True)
        self.assertIn("disconnected edge at (", message)
        self.assertIn("Lengthen the taper", message)

    def check_edges(self, design):
        _, blocks = self.meeting(design, ["east", "west"], False)
        footprint = {(x, z) for x, _, z in blocks}

        def sides(x, z):
            return {(x - 1, z), (x + 1, z), (x, z - 1), (x, z + 1)}

        for x, z in footprint:
            for missing in sides(x, z) - footprint:
                self.assertLess(len(sides(*missing) & footprint), 3, missing)

    def test_taper_slant_and_climb(self):
        self.road([[16, 63, 16], [40, 65, 40]], 21, "std_avenue", name="west")
        self.road([[40, 65, 40], [64, 67, 64]], 13, "std_street", name="east")
        (self.site / "roads" / "grade.ae").write_text(
            "earthwork grade { areas = [{ box = { min = [0,48,0] max = [90,84,90] } }] "
            "cut_slope = 1 fill_slope = 1 replant = none fits = [west, east] }\n")
        self.solve("east")
        self.solve("west")
        self.stale(["grade"])
        plan = self.plan()
        cells = planned_cells(plan)
        self.assertTrue(any(c.get("to", {}).get("block") == "minecraft:polished_andesite_slab"
                            for c in cells))
        self.build(plan)
        capture = self.capture()
        self.assertEqual(roads.read(capture, (40, 65, 40))["block"], "minecraft:gray_concrete")
        self.assertEqual(roads.read(capture, (40, 66, 40))["block"], "minecraft:air")
        self.assertEqual(roads.read(capture, (32, 65, 32))["block"], "minecraft:green_concrete")

    def test_taper_uses_the_moving_strip_for_markings(self):
        (self.site / "roads" / "custom.ae").write_text(
            "road_type custom { rank = 5 strips = ["
            "{ name = a use = walk width = 2 up = 1 paint = sidewalk }, "
            "{ name = b use = drive paint = asphalt }, "
            "{ name = c use = edge width = 1 paint = curb }] "
            "lines = [{ on_strip = b at = 0 paint = line }] }\n")
        self.road([[16, 65, 40], [40, 65, 40]], 13, "custom", name="west")
        self.road([[40, 65, 40], [64, 65, 40]], name="east")
        self.solve("west")
        self.solve("east")
        cells = planned_cells(self.plan())
        paint = {tuple(c["at"]) for c in cells if c["to"]["block"] == "minecraft:white_concrete"}
        self.assertIn((32, 65, 36), paint)
        self.assertIn((39, 65, 37), paint)
        self.assertNotIn((39, 65, 36), paint)

    def test_taper_reports_the_joint_and_required_length(self):
        (self.site / "roads" / "custom.ae").write_text(
            "road_type custom { taper = 2 strips = [{ name = lane use = drive paint = asphalt }] }\n")
        for x, y in ((40, 65), (20, -61)):
            with self.subTest(x=x, y=y):
                self.road([[x - 16, y, 40], [x, y, 40]], 25, "custom", name="street")
                self.road([[x, y, 40], [x + 24, y, 40]], name="lane")
                self.assertEqual(
                    f"Road street needs a taper of at least 9 blocks at ({x}, {y}, 40) "
                    "to keep its edges connected to lane. Increase taper or reduce the width change.",
                    self.solve("street", stop=True))

    def test_taper_stops_at_the_hanging_end_or_when_too_short(self):
        self.road([[16, 72, 40], [40, 72, 40]], 13, "std_street", name="west")
        self.road([[40, 72, 40], [64, 72, 40]], name="east")
        message = self.solve("west", stop=True)
        self.assertIn("inside its taper", message)
        self.assertIn("Move the last end", message)
        self.road([[40, 72, 40], [16, 72, 40]], 13, "std_street", name="west")
        self.assertIn("Move the first end", self.solve("west", stop=True))

        (self.site / "roads" / "custom.ae").write_text(
            "road_type custom { taper = 2 strips = [{ name = lane use = drive paint = asphalt }] }\n")
        self.road([[16, 65, 40], [40, 65, 40]], 13, "custom", name="west")
        self.road([[40, 65, 40], [64, 65, 40]], name="east")
        self.assertIn("taper of at least 3 blocks", self.solve("west", stop=True))
        self.solve("east")


if __name__ == "__main__":
    from road_runner import run_fixtures

    run_fixtures(sys.argv, "tapers")
