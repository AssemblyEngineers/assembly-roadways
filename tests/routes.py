"""Exercise route review and planning in an offline site with the pinned Engine."""

import json
from pathlib import Path
import shutil
import sys
import tempfile
import unittest

from ae import local, ROAD_MEMBERS, ROAD_STORE, Review, ReviewRefused, accept, plan, run, solve_stale, solved_payload
from capture import planned_cells, save_capture
from fixture import reset_uses, build_snapshot
from gate_engine import accept_review
from proof import terrain
from roads import columns, ground_writes, handover, put, read


class Routes(unittest.TestCase):
    step = "[[16, 64, 96], [32, 64, 96], [33, 65, 96], [48, 65, 96]]"

    def setUp(self):
        folder = tempfile.TemporaryDirectory(prefix="roadways-routes-")
        self.addCleanup(folder.cleanup)
        self.site = Path(folder.name).resolve()
        shutil.copytree(self.fixture, self.site, dirs_exist_ok=True)
        reset_uses(self.site)
        for name in ("first.ae", "second.ae"):
            (self.site / "roads" / name).unlink()
        (self.site / "roads/assembly.ae").write_text(
            'assembly roads { dimension = "minecraft:overworld" bounds = { min = [0, -64, 0] max = [255, 120, 191] } }\n')
        self.ae = self.runtime / "ae"
        self.design = self.site / "roads" / "valley.ae"
        self.solution = self.site / "roads" / "data/solved/valley.solved"
        self.capture = terrain.capture("valley")
        self.save()

    def save(self):
        registry, snapshot = save_capture(self.site, terrain.registry(), self.capture)
        self.inputs = ("--registry", registry, "--snapshot", snapshot)

    def solve(self, extra="", stopped=False, line="[[16, 65, 96], [240, 65, 96]]",
              road_type="std_street", width=13, expected_findings=()):
        self.design.write_text(
            f"route valley {{ through = {line} type = {road_type} width = {width} {extra} }}\n")
        result = self.offer(stopped)
        if stopped:
            self.assertEqual(result["outcome"], "stopped", result)
            self.assertIsNone(result["edit"])
            self.assertFalse(result["files"])
        else:
            first = not self.solution.exists()
            changes = result["edit"]["documentChanges"]
            expected = ["solvedFile", "solverStore"]
            if first:
                expected.append("designFile")
            expected.extend(["solutionBindings", "solveGuard"])
            self.assertEqual([c["kind"] for c in changes], expected, changes)
            self.accept_route(result)
            if first:
                # These cases inspect the route's own plan and the named inputs in isolation.
                # Withdraw the unbuilt follower before planning. Its history must stay.
                self.assertIn("road valley_road", self.design.read_text())
                self.design.write_text(self.design.read_text().split("road valley_road")[0])
            event = run(self.ae, self.site, "plan", *self.inputs)[-1]
            self.assertEqual(event["event"], "finished", event)
            findings = [(local(f["name"]), f["code"], f["cause"]) for f in event["findings"]]
            self.assertCountEqual(findings, expected_findings, event)
            if "start_road" not in extra and "end_road" not in extra:
                self.assertFalse(planned_cells(self.site / event["path"]))
        return result["report"]

    def offer(self, stopped=False):
        event = run(self.ae, self.site, "solve", "valley", "--component", "roadways",
                    "--solver", "route", *self.inputs, expect=int(stopped))[-1]
        result = event["result"]
        self.assertIsNotNone(result, event)
        self.assertEqual(result["outcome"], "stopped" if stopped else "done", event)
        return result

    def accept_route(self, result):
        accept(self.site, result, "valley", "solved", store=("roadways", ()), guard=(self.ae, self.inputs))

    def stale(self, expected):
        review = solve_stale(self.ae, self.site, self.inputs)
        self.assertEqual(list(review), expected)
        if review:
            accept_review(self.site, review)
        return review

    def test_review_and_repeat(self):
        preview = self.solve(stopped=True)
        self.assertFalse(self.solution.exists())
        self.assertIn("choice = follow_ground", preview["summary"])
        self.assertIn("choice = favor_shorter", preview["summary"])
        self.assertIn("0 blocks on bridges", preview["summary"])
        self.assertIn("87 blocks on bridges", preview["summary"])
        self.assertEqual(preview["summary"].count("steepest grade"), 2)

        ground = self.solve("choice = follow_ground")
        self.assertIn("first road is selected", ground["summary"])
        first = self.solution.read_bytes()
        payload = solved_payload(self.site, "valley", "solved")
        self.assertTrue(payload.startswith(b"AERP\x02"))
        self.assertEqual(payload.count(b"\x04main"), 2)
        self.assertIn("Proposes road valley_road", ground["summary"])
        repeat = self.solve("choice = follow_ground")
        self.assertIn("Last proposed road valley_road", repeat["summary"])
        self.assertNotIn("Proposes road", repeat["summary"])
        self.assertEqual(first, self.solution.read_bytes())

        shorter = self.solve("choice = favor_shorter")
        self.assertIn("second road is selected", shorter["summary"])
        self.assertNotEqual(payload, solved_payload(self.site, "valley", "solved"))

    def test_review_members_can_be_copied_into_a_road(self):
        preview = self.solve(stopped=True)
        rows = preview["summary"].splitlines()
        lines = [i for i, row in enumerate(rows) if row.startswith("line = ")]
        self.assertEqual(len(lines), 2)

        # Clear the ground below both decks so this checks the members independently of cut work.
        self.capture["chunks"] = [
            terrain.chunk(*chunk["chunk"], lambda x, z: (48, None))
            for chunk in self.capture["chunks"]
        ]
        self.save()
        for i in lines:
            members = "\n".join(rows[i:i + 2])
            self.design.write_text(f"road valley {{\n{members}\ntype = std_street width = 13\n}}\n")
            self.solve_road("valley")

    def test_two_point_review_accepts_an_empty_radius_list(self):
        report = self.solve(line="[[16, 65, 96], [48, 65, 96]]")
        rows = report["summary"].splitlines()
        index = next(i for i, row in enumerate(rows) if row.startswith("line = "))
        members = "\n".join(rows[index:index + 2])
        self.assertEqual(members, "line = [[16, 65, 96], [48, 65, 96]]\nradius = []")
        self.solution.unlink()
        self.design.write_text(f"road valley {{\n{members}\ntype = std_street width = 13\n}}\n")
        self.solve_road("valley")

    def test_a_copied_path_keeps_snow_only_on_marked_grass(self):
        from roads import Roads

        self.narrow_site()
        for x, layers in ((18, "1"), (19, "8")):
            put(self.capture, (x, 64, 96), "grass_block", snowy="true")
            put(self.capture, (x, 65, 96), "snow", layers=layers)
        for marked in (True, False):
            if not marked:
                put(self.capture, (18, 64, 96), "grass_block", snowy="false")
            registry, snapshot = save_capture(self.site, Roads.snow_registry(), self.capture)
            self.inputs = ("--registry", registry, "--snapshot", snapshot)
            report = self.solve(line="[[16, 64, 96], [20, 64, 96]]", road_type="std_path", width=1)
            rows = report["summary"].splitlines()
            if marked:
                self.assertNotIn("Warning.", report["summary"])
            else:
                self.assertIn("Warning. Cannot give back the plant minecraft:snow at (18, 65, 96)", report["summary"])
            self.solution.unlink()
            members = "\n".join(row for row in rows if row.startswith(("line = ", "radius = ")))
            self.design.write_text(f"road valley {{\n{members}\ntype = std_path width = 1\n}}\n")
            copy = self.solve_road("valley", stopped=not marked)
            if not marked:
                self.assertIn("cannot give back minecraft:snow at (18, 65, 96)", copy["report"]["summary"])

    def cane_stack(self):
        self.narrow_site()
        registry = terrain.registry()
        registry["blocks"]["minecraft:sugar_cane"] = {
            "mod": "minecraft", "traits": {"block_entity": False},
            "states": {"default": {"age": "0"}, "properties": {"age": list(map(str, range(16)))}},
        }
        registry["blocks"]["minecraft:sand"] = registry["blocks"]["minecraft:stone"]
        put(self.capture, (32, 64, 96), "sand")
        put(self.capture, (32, 64, 97), "water", level="0")
        for y in (65, 66):
            put(self.capture, (32, y, 96), "sugar_cane", age="0")
        registry_hash, snapshot = save_capture(self.site, registry, self.capture)
        self.inputs = ("--registry", registry_hash, "--snapshot", snapshot)

    def test_a_copied_line_cannot_split_a_cane_stack(self):
        self.check_cane_warning()

    def test_a_bridge_warns_about_cane_below_the_deck(self):
        (self.site / "roads" / "settings.ae").write_text(
            "settings roadways { max_fill = 1 }\n"
            "settings urban_infrastructure { clear_over_water = 1 }\n")
        self.check_cane_warning(bridge=32)

    def test_a_path_warns_about_cane_above_zero_clearance(self):
        (self.site / "roads" / "settings.ae").write_text("settings urban_infrastructure { clear_over_road = 0 }\n")
        self.check_cane_warning(y=65, road_type="std_path", width=1)

    def test_a_path_can_cover_the_lower_half_of_tall_grass_at_zero_clearance(self):
        self.narrow_site()
        (self.site / "roads" / "settings.ae").write_text("settings urban_infrastructure { clear_over_road = 0 }\n")
        put(self.capture, (32, 65, 96), "tall_grass", half="lower")
        put(self.capture, (32, 66, 96), "tall_grass", half="upper")
        self.save()
        report = self.solve(line="[[16, 65, 96], [48, 65, 96]]", road_type="std_path", width=1)
        self.assertNotIn("Warning.", report["summary"])
        rows = report["summary"].splitlines()
        index = next(i for i, row in enumerate(rows) if row.startswith("line = "))
        members = "\n".join(rows[index:index + 2])
        self.solution.unlink()
        self.design.write_text(f"road valley {{\n{members}\ntype = std_path width = 1\n}}\n")
        self.solve_road("valley")

    def check_cane_warning(self, y=66, road_type="std_lane", width=7, bridge=0):
        self.cane_stack()
        line = f"[[16, {y}, 96], [48, {y}, 96]]"
        report = self.solve(line=line, road_type=road_type, width=width)
        rows = report["summary"].splitlines()
        self.assertIn(f"{bridge} blocks on bridges", report["summary"])
        members = [row for row in rows if row.startswith(("line = ", "radius = "))]
        self.assertEqual(members, [f"line = {line}", "radius = []"])
        affected = 65 if y == 66 else 66
        plant = (f"Warning. Cannot give back the plant minecraft:sugar_cane at (32, {affected}, 96). "
                 "Move the line to leave the plant and its support intact.")
        warnings = [row for row in rows if row.startswith("Warning.")]
        expected = [plant]
        if width == 7 and not bridge:
            expected.insert(0, "Warning. Standing fill reaches water in 1 deck column. "
                            "Check the shoreline and earthwork before building.")
        self.assertEqual(warnings, expected)
        if bridge:
            self.assertIn("over water is 1 block", report["summary"])
        self.solution.unlink()
        copied = "\n".join(members)
        self.design.write_text(f"road valley {{\n{copied}\ntype = {road_type} width = {width}\n}}\n")
        stopped = self.solve_road("valley", stopped=True)
        if y == 66:
            self.assertEqual(stopped["report"]["summary"], plant.removeprefix("Warning. "))
        else:
            self.assertEqual(stopped["report"]["summary"],
                             "The road cannot give back minecraft:sugar_cane at (32, 66, 96). "
                             "Move the line to leave its support intact.")

    def level_route(self):
        self.capture["chunks"] = [
            terrain.chunk(*chunk["chunk"], lambda x, z: (64, None))
            for chunk in self.capture["chunks"]
        ]
        self.save()
        self.design.write_text(
            "route valley { through = [[16, 65, 96], [48, 65, 96]] type = std_lane width = 7 }\n")

    def test_first_proposal_checks_name_and_follower_at_solve_and_acceptance(self):
        self.level_route()
        original = self.design.read_bytes()
        offer = self.offer()
        self.assertEqual(offer["edit"]["documentChanges"][-1]["kind"], "solveGuard")
        claimed = self.site / "roads" / "claimed.ae"
        for name, link, reason in (("valley_road", "", "occupied"),
                                   ("west", "follows = valley", "found [west]")):
            with self.subTest(name=name):
                claimed.write_text(f"road {name} {{ line = [[16, 65, 96], [48, 65, 96]] "
                                   f"type = std_lane width = 7 {link} }}\n")
                with self.assertRaisesRegex(ReviewRefused, r"solve roads\.valley again"):
                    self.accept_route(offer)
                event = run(self.ae, self.site, "solve", "valley", "--component", "roadways",
                            "--solver", "route", *self.inputs, expect=1)[-1]
                self.assertIn(reason, event["result"]["report"]["summary"])
                self.assertIsNone(event["result"]["edit"])
                self.assertFalse(self.solution.exists())
                self.assertEqual(original, self.design.read_bytes())
        claimed.unlink()
        self.design.write_text(self.design.read_text().replace("width = 7", "width = 7 road = orchard"))
        self.accept_route(self.offer())
        self.assertIn("road orchard {", self.design.read_text())
        self.assertIn("follows = valley", self.design.read_text())
        self.assertNotIn("move =", self.design.read_text())

    def test_a_renamed_or_deleted_road_never_reopens_the_proposal(self):
        self.level_route()
        self.accept_route(self.offer())
        original = solved_payload(self.site, "valley", "solved")
        self.design.write_text(self.design.read_text().replace("road valley_road", "road orchard"))
        renamed = self.offer()
        self.assertIn("Last proposed road valley_road", renamed["report"]["summary"])
        self.assertIn("valley_road unverified", renamed["report"]["summary"])
        self.accept_route(renamed)
        self.assertEqual(original, solved_payload(self.site, "valley", "solved"))
        self.design.write_text(self.design.read_text().split("road orchard")[0])
        deleted = self.offer()
        self.assertIn("Last proposed road valley_road", deleted["report"]["summary"])
        self.accept_route(deleted)
        self.assertNotIn("road valley_road", self.design.read_text())
        self.assertEqual(original, solved_payload(self.site, "valley", "solved"))
        self.stale([])
        self.assertFalse(planned_cells(plan(self.ae, self.site, self.inputs)))

    def test_a_through_edit_moves_the_follower_until_the_road_is_detached(self):
        self.level_route()
        self.accept_route(self.offer())
        self.stale(["valley_road"])
        self.stale([])
        self.assertTrue(planned_cells(plan(self.ae, self.site, self.inputs)))
        self.assertIn("valley_road present", self.offer()["report"]["summary"])
        self.design.write_text(self.design.read_text().replace(
            "through = [[16, 65, 96], [48, 65, 96]]",
            "through = [[16, 65, 96], [32, 66, 96], [48, 65, 96]]"))
        review = self.stale(["valley", "valley_road"])
        self.assertIn("Plan valley supplied main", review["valley_road"]["report"]["summary"])
        self.assertIn("line = [[16, 65, 96], [32, 66, 96], [48, 65, 96]]", self.design.read_text())
        self.assertIn("radius = [0]", self.design.read_text())
        self.stale([])
        plan(self.ae, self.site, self.inputs)

        detached = self.design.read_text().replace("  follows = valley\n", "")
        detached = detached.replace("line = [[16, 65, 96], [32, 66, 96], [48, 65, 96]]",
                                    "line = [[16, 65, 86], [32, 66, 86], [48, 65, 86]]")
        self.design.write_text(detached)
        self.stale(["valley_road"])
        self.design.write_text(detached.replace("through = [[16, 65, 96]", "through = [[16, 66, 96]"))
        self.stale(["valley"])
        self.assertIn("line = [[16, 65, 86], [32, 66, 86], [48, 65, 86]]", self.design.read_text())
        self.assertEqual(self.design.read_text().count("road valley_road"), 1)
        self.stale([])
        plan(self.ae, self.site, self.inputs)

    def test_building_then_moving_a_route_restores_the_old_ground(self):
        self.level_route()
        self.accept_route(self.offer())
        self.stale(["valley_road"])
        before = solved_payload(self.site, "valley", "solved")
        path = plan(self.ae, self.site, self.inputs)
        occupied = [tuple(c["at"]) for c in planned_cells(path) if c["kind"] == "write"]
        self.assertTrue(occupied)
        first = self.build_route(self.route_plan())
        self.assertNotEqual(read(first, (32, 65, 96)), read(self.capture, (32, 65, 96)))
        self.stale(["valley", "valley_road"])
        self.assertEqual(before, solved_payload(self.site, "valley", "solved"))
        self.stale([])

        self.design.write_text(self.design.read_text().replace(
            "through = [[16, 65, 96], [48, 65, 96]]", "through = [[16, 65, 112], [48, 65, 112]]"))
        self.stale(["valley", "valley_road"])
        self.stale([])
        moved = self.build_route(self.route_plan())
        for at in occupied:
            self.assertEqual(read(moved, at), read(self.capture, at), at)
        self.assertNotEqual(read(moved, (32, 65, 112)), read(self.capture, (32, 65, 112)))
        self.stale(["valley", "valley_road"])
        self.stale([])
        final = run(self.ae, self.site, "plan", *self.inputs)[-1]
        self.assertEqual([(local(f["name"]), f["cause"]) for f in final["findings"]],
                         [("valley_road", "nothing_written")])
        self.assertFalse([cell for cell in planned_cells(self.site / final["path"])
                          if cell["kind"] != "confirm"])

    def test_water_clearance_is_a_guarded_input_to_the_route(self):
        self.narrow_site()
        self.capture["chunks"] = [
            terrain.chunk(*chunk["chunk"], lambda x, z: (58, 62))
            for chunk in self.capture["chunks"]
        ]
        self.save()
        stopped = self.solve(line="[[16, 66, 96], [48, 66, 96]]", road_type="std_lane", width=7, stopped=True)
        self.assertIn("at Y69 or higher", stopped["summary"])
        line = "[[16, 69, 96], [48, 69, 96]]"
        report = self.solve(line=line, road_type="std_lane", width=7)
        self.assertIn("over water is 6 blocks", report["summary"])
        first = self.solution.read_bytes()
        self.stale([])
        self.solve(line=line, road_type="std_lane", width=7)
        self.assertEqual(self.solution.read_bytes(), first)

        settings = self.site / "roads" / "settings.ae"
        settings.write_text("settings urban_infrastructure { clear_over_water = 7 }\n")
        event = run(self.ae, self.site, "plan", *self.inputs, expect=1)[-1]
        self.assertEqual([(local(f["name"]), f["cause"]) for f in event["findings"]],
                         [("valley", "stale")])
        stopped = self.solve(line=line, road_type="std_lane", width=7, stopped=True)
        self.assertIn("at Y70 or higher", stopped["summary"])
        self.assertEqual(self.solution.read_bytes(), first)
        settings.write_text("settings urban_infrastructure { clear_over_water = 0 }\n")
        low = "[[16, 64, 96], [48, 64, 96]]"
        report = self.solve(line=low, road_type="std_lane", width=7)
        self.assertIn("over water is 1 block", report["summary"])

    def test_a_saved_plan_needs_an_engine_currency_check_before_following(self):
        self.solve("choice = follow_ground")
        road = self.site / "roads" / "west.ae"
        road.write_text("road west { line = [[16, 65, 60], [240, 65, 60]] "
                        "width = 13 type = std_street follows = valley }\n")
        original = road.read_bytes()
        self.design.write_text(self.design.read_text().replace("96", "92"))
        event = run(self.ae, self.site, "solve", "west", "--component", "roadways",
                    "--solver", "road", *self.inputs, expect=1)[-1]
        self.assertIsNone(event["result"], event)
        self.assertEqual([(local(f["name"]), f["cause"]) for f in event["findings"]],
                         [("valley", "stale")])
        self.assertEqual(road.read_bytes(), original)

    def test_a_named_road_must_reach_the_end_of_the_route(self):
        west = self.site / "roads" / "west.ae"
        west.write_text("road west { line = [[16, 65, 12], [16, 65, 128]] width = 7 type = std_lane }\n")
        event = run(self.ae, self.site, "solve", "west", "--component", "roadways",
                    "--solver", "road", *self.inputs)[-1]
        accept(self.site, event["result"], "west", ROAD_MEMBERS, store=ROAD_STORE, guard=(self.ae, self.inputs))
        report = self.solve("choice = follow_ground start_road = west")
        self.assertIn("first road is selected", report["summary"])
        self.assertIn(b"\x04west", solved_payload(self.site, "valley", "solved"))

        saved = self.solution.read_bytes()
        report = self.solve("choice = follow_ground end_road = west", stopped=True)
        self.assertIn("does not meet road west", report["summary"])
        self.assertEqual(saved, self.solution.read_bytes())

    def solve_road(self, name, stopped=False):
        event = run(self.ae, self.site, "solve", name, "--component", "roadways",
                    "--solver", "road", *self.inputs, expect=int(stopped))[-1]
        self.assertEqual(event["result"]["outcome"], "stopped" if stopped else "done", event)
        return event["result"]

    def narrow_site(self, height=lambda x, z: 64):
        """Keep a nine-block corridor so the route cannot turn away from a continuation."""
        site = self.site / "roads/assembly.ae"
        site.write_text(site.read_text().replace("[0, -64, 0]", "[0, 39, 92]")
                        .replace("[255, 120, 191]", "[255, 120, 100]"))
        self.capture["chunks"] = [
            terrain.chunk(*chunk["chunk"], lambda x, z: (height(x, z), None))
            for chunk in self.capture["chunks"]
        ]
        self.save()

    def test_generated_road_plans_a_bridge_and_tunnel_from_one_route(self):
        def surface(x, z):
            if 20 <= x <= 40:
                return 54, 62
            return (84 if 56 <= x <= 77 else 64), None

        self.capture["chunks"] = [terrain.chunk(*chunk["chunk"], surface) for chunk in self.capture["chunks"]]
        self.save()
        (self.site / "roads" / "settings.ae").write_text("settings urban_infrastructure { clear_over_water = 0 }\n")
        self.design.write_text("route valley { through = [[10, 65, 40], [88, 65, 40]] "
                               "type = std_lane width = 7 choice = favor_shorter }\n")
        self.accept_route(self.offer())
        generated = self.design.read_text()
        self.assertIn("road valley_road {", generated)
        self.assertIn("follows = valley", generated)
        self.design.write_text(generated.replace(
            "follows = valley", "follows = valley bridge_type = std_bents tunnel_type = std_bored"))

        self.settle_route()
        design = self.design.read_bytes()
        self.assertIn(b"bridge valley_road_bridge_9", design)
        self.assertIn(b"tunnel valley_road_tunnel_46", design)
        first = solved_payload(self.site, "valley", "solved")
        path = plan(self.ae, self.site, self.inputs)
        owners = {local(c["owner"]["element"]) for c in planned_cells(path) if c["owner"] is not None}
        self.assertTrue({"valley_road", "valley_road_bridge_9", "valley_road_tunnel_46"} <= owners, owners)
        cut = (56, 66, 37)
        self.assertEqual(read(self.capture, cut)["block"], "minecraft:stone")
        self.assertEqual(self.saved_ground(cut), read(self.capture, cut))
        built = self.build_route(path)
        self.assertEqual(read(built, cut)["block"], "minecraft:air")
        self.settle_route()
        self.stale([])
        repeated = self.offer()
        self.assertIn("Last proposed road valley_road", repeated["report"]["summary"])
        self.accept_route(repeated)
        self.settle_route()
        self.stale([])
        self.assertEqual(design, self.design.read_bytes())
        self.assertEqual(first, solved_payload(self.site, "valley", "solved"))
        self.assertFalse(planned_cells(self.route_plan()))
        self.assertEqual(self.saved_ground(cut), read(self.capture, cut))

        # Hold a point on the same line and solve the changed route and follower again.
        self.design.write_bytes(design.replace(b"[88, 65, 40]", b"[48, 65, 40], [88, 65, 40]", 1))
        self.assertIn(b"through = [[10, 65, 40], [48, 65, 40], [88, 65, 40]]", self.design.read_bytes())
        self.settle_route()
        self.stale([])
        self.assertNotEqual(first, solved_payload(self.site, "valley", "solved"))
        self.assertEqual(self.saved_ground(cut), read(self.capture, cut))
        self.assertFalse(planned_cells(self.route_plan()))

        edited = self.design.read_text()
        self.assertIn("from_at = [56, 65, 40]", edited)
        self.design.write_text(edited.replace("from_at = [56, 65, 40]", "from_at = [57, 65, 40]"))
        self.assert_route_stop(cut)
        self.design.write_text(edited)
        self.capture = built
        put(self.capture, cut, "bricks")
        self.save()
        self.assert_route_stop(cut)

    def test_built_railed_tunnel_keeps_the_route(self):
        self.capture["chunks"] = [
            terrain.chunk(*chunk["chunk"], lambda x, z: (84 if 24 <= x <= 40 else 64, None))
            for chunk in self.capture["chunks"]
        ]
        self.save()
        (self.site / "roads" / "types.ae").write_text(
            "road_type guarded { max_grade = 0 tunnel_railings = yes strips = ["
            "{ name = left use = edge width = 1 paint = edge }, "
            "{ name = lane use = drive paint = asphalt }, "
            "{ name = right use = edge width = 1 paint = edge }] }\n"
            "tunnel_type mine { method = bored min_cover = 3 clear_height = 6 "
            "lining = [{ part = lining }] }\n")
        self.design.write_text("route valley { through = [[16, 65, 96], [48, 65, 96]] "
                               "type = guarded width = 7 choice = favor_shorter }\n")
        self.accept_route(self.offer())
        self.design.write_text(self.design.read_text().replace("follows = valley", "follows = valley tunnel_type = mine"))
        self.settle_route()
        first = solved_payload(self.site, "valley", "solved")
        built = self.build_route(self.route_plan())
        self.assertEqual(read(built, (32, 66, 93))["block"], "minecraft:stone_brick_wall")
        self.assertEqual(read(built, (32, 70, 93))["block"], "minecraft:air")
        self.settle_route()
        self.stale([])
        self.assertEqual(first, solved_payload(self.site, "valley", "solved"))
        self.assertFalse(planned_cells(self.route_plan()))

    def test_built_bridge_keeps_the_route_and_requires_live_owned_blocks(self):
        self.narrow_site()
        line = "[[16, 72, 96], [48, 72, 96]]"
        self.design.write_text(f"route valley {{ through = {line} type = std_lane width = 7 "
                               "choice = favor_shorter road = lane }\n")
        self.accept_route(self.offer())
        self.assertIn("road lane {", self.design.read_text())
        self.design.write_text(self.design.read_text().replace(
            "follows = valley", "follows = valley bridge_type = std_piers"))
        self.settle_route()
        first = solved_payload(self.site, "valley", "solved")
        path = self.route_plan()
        cells = planned_cells(path)
        body = next(c for c in cells if local(c["owner"]["element"]) == "lane_bridge_0" and c["at"] == [16, 71, 96])
        wall = next(c for c in cells if c["to"]["block"] == "minecraft:stone_brick_wall")
        at = tuple(body["at"])
        self.assertEqual(body["from"]["block"], "minecraft:air")
        self.assertEqual(self.saved_ground(at), body["from"])
        built = self.build_route(path)
        self.settle_route()
        self.assertEqual(first, solved_payload(self.site, "valley", "solved"))
        self.assertEqual(self.saved_ground(at), body["from"])
        self.assertFalse([c for c in planned_cells(self.route_plan()) if c["kind"] != "confirm"])

        # A bridge's stone can also be natural. Its old abutment still needs the written stretch.
        (self.site / "roads" / "settings.ae").write_text(
            'settings earthworks { extra_natural = [{ block = "minecraft:stone_bricks" }] }\n')
        design = self.design.read_text()
        self.assertIn("from = 0", design)
        self.design.write_text(design.replace("from = 0", "from = 1"))
        self.assert_route_stop(at)
        crossing = design.replace("carries = lane", "carries = upper crosses = [lane]")
        self.design.write_text(crossing + "road upper { line = [[32, 84, 92], [32, 84, 100]] "
                               "type = std_lane width = 7 }\n")
        self.assert_route_stop(at)
        self.design.write_text(design)
        for cell, block, properties in (
                ((32, 75, 96), "stone_bricks", {}),
                (at, "bricks", {}),
                (tuple(wall["at"]), "stone_brick_wall", {**wall["to"]["properties"], "waterlogged": "true"})):
            with self.subTest(at=cell):
                self.capture = json.loads(json.dumps(built))
                put(self.capture, cell, block, **properties)
                self.save()
                self.assert_route_stop(cell)
                self.assertEqual(first, solved_payload(self.site, "valley", "solved"))

    def settle_route(self):
        """Accept each complete review, including the road's carrier proposals."""
        for _ in range(5):
            events = run(self.ae, self.site, "solve", "--stale", *self.inputs)
            last = events[-1]
            self.assertEqual(last["event"], "finished", last)
            names = [local(e["element"]) for e in events if e["event"] == "job"]
            if not names and not last.get("pending"):
                return
            if names:
                accept_review(self.site, Review(self.ae, self.site, self.inputs, names, last["review"]))
        self.fail("Route and carriers did not settle")

    def route_plan(self):
        event = run(self.ae, self.site, "plan", *self.inputs)[-1]
        self.assertEqual(event["event"], "finished", event)
        path = self.site / event["path"]
        self.assertFalse(json.loads((path / "manifest.json").read_bytes())["blocking"], event)
        return path

    def build_route(self, path):
        snapshot, receipt = build_snapshot(self.runtime, self.site, self.inputs[-1], path)
        check = run(self.ae, self.site, "check", receipt, "--snapshot", snapshot)[-1]
        self.assertEqual(check["verdict"], "landed")
        self.inputs = (*self.inputs[:-1], snapshot)
        return json.loads((self.site / ".ae-world/snapshots" / (snapshot + ".json")).read_bytes())

    def saved_ground(self, at):
        ground = self.site / "roads" / "data/stores/roadways/ground.aeground"
        originals = {at: None}
        ground_writes(ground.read_bytes(), originals)
        return originals[at]

    def assert_route_stop(self, at):
        event = run(self.ae, self.site, "solve", "valley", "--component", "roadways",
                    "--solver", "route", *self.inputs, expect=1)[-1]
        result = event["result"]
        self.assertIsNone(result["edit"])
        self.assertIn("Cannot verify the original ground at " + str(at), result["report"]["summary"])

    def continuation(self, taper=8, other_type=False, clipped=False):
        (self.site / "roads" / "types.ae").write_text(
            "settings urban_infrastructure { clear_over_road = 0 }\n"
            f"road_type raised {{ max_grade = 0 taper = {taper} strips = ["
            "{ name = left use = edge width = 1 up = 1 paint = curb }, "
            "{ name = lane use = drive paint = asphalt }, "
            "{ name = right use = edge width = 1 up = 1 paint = curb }] }\n"
            "road_type narrow { max_grade = 0 strips = ["
            "{ name = lane use = drive paint = asphalt }, "
            "{ name = verge use = edge width = 1 paint = edge }] }\n")
        kind = "narrow" if other_type else "raised"
        if clipped:
            (self.site / "roads" / "tail.ae").write_text(
                f"road tail {{ line = [[0, 65, 96], [4, 65, 96]] width = 3 type = {kind} }}\n")
        (self.site / "roads" / "west.ae").write_text(
            f"road west {{ line = [[4, 65, 96], [16, 65, 96]] width = 5 type = {kind} }}\n")
        if clipped:
            accept(self.site, self.solve_road("tail"), "tail", ROAD_MEMBERS, store=ROAD_STORE, guard=(self.ae, self.inputs))
        accept(self.site, self.solve_road("west"), "west", ROAD_MEMBERS, store=ROAD_STORE, guard=(self.ae, self.inputs))

    def ordinary(self, line, stopped=False):
        (self.site / "roads" / "east.ae").write_text(f"road east {{ line = {line} width = 9 type = raised }}\n")
        result = self.solve_road("east", stopped)
        if stopped:
            return result["report"]["summary"]
        accept(self.site, result, "east", ROAD_MEMBERS, store=ROAD_STORE, guard=(self.ae, self.inputs))
        return handover(solved_payload(self.site, "east", "detail"))[0]

    def test_taper_checks_the_shifted_raised_edge(self):
        self.narrow_site()
        self.continuation()
        line = "[[16, 65, 96], [48, 65, 96]]"
        report = self.solve("start_road = west avoid = [{ box = { min = [17, 66, 98] "
                            "max = [17, 66, 98] } }]", stopped=True, line=line, road_type="raised", width=9)
        self.assertIn("box 1 in avoid", report["summary"])
        self.assertFalse(self.solution.exists())
        cells = self.ordinary(line)
        self.assertEqual(cells[17, 66, 98][0], 0)
        self.assertNotIn((17, 65, 100), cells)

    def test_taper_leaves_the_clipped_band_free(self):
        self.narrow_site()
        self.continuation()
        line = "[[16, 65, 96], [48, 65, 96]]"
        self.solve("start_road = west avoid = [{ box = { min = [17, 65, 100] "
                   "max = [17, 65, 100] } }]", line=line, road_type="raised", width=9)
        self.assertNotIn((17, 65, 100), self.ordinary(line))

    def test_taper_matches_the_reversed_end_of_another_type(self):
        self.narrow_site()
        self.continuation(other_type=True)
        line = "[[48, 65, 96], [16, 65, 96]]"
        report = self.solve("end_road = west avoid = [{ box = { min = [17, 66, 98] "
                            "max = [17, 66, 98] } }]", stopped=True, line=line, road_type="raised", width=9)
        self.assertIn("box 1 in avoid", report["summary"])
        cells = self.ordinary(line)
        self.assertEqual(cells[17, 66, 98][0], 0)
        self.assertNotIn((17, 66, 94), cells)

    def test_taper_needs_a_known_bare_profile_only_for_a_continuation(self):
        self.narrow_site()
        self.continuation(other_type=True, clipped=True)
        report = self.solve("start_road = west", stopped=True, line="[[16, 65, 96], [48, 65, 96]]",
                            road_type="raised", width=9)
        self.assertIn("full strip layout of road west", report["summary"])
        self.assertFalse(self.solution.exists())
        # A crossing needs only the saved deck, even if a different road clipped its far end.
        self.solve("start_road = west", line="[[16, 65, 96], [16, 65, 100]]", road_type="raised", width=9)

    def test_taper_needs_enough_length_and_standing_ground(self):
        line = "[[16, 65, 96], [48, 65, 96]]"
        for taper, height, reason in ((1, 64, "taper of at least 2 blocks"),
                                     (8, 80, "inside its taper")):
            with self.subTest(reason=reason):
                self.setUp()
                self.narrow_site(lambda x, z: 64 if x <= 16 else height)
                self.continuation(taper)
                report = self.solve("start_road = west", stopped=True, line=line, road_type="raised", width=9)
                self.assertIn(reason, report["summary"])
                self.assertIn(reason, self.ordinary(line, stopped=True))

    def test_the_host_requires_room_below_a_tunnel_deck(self):
        self.narrow_site()
        (self.site / "roads" / "types.ae").write_text(
            "road_type raised { max_grade = 0 strips = [{ name = lane use = drive paint = asphalt }] }\n")
        floor = "[[16, 39, 96], [48, 39, 96]]"
        report = self.solve(stopped=True, line=floor, road_type="raised", width=9)
        self.assertIn("pin below", report["summary"])
        self.assertIn("pin below", self.ordinary(floor, stopped=True))
        (self.site / "roads" / "east.ae").unlink()
        higher = "[[16, 40, 96], [48, 40, 96]]"
        report = self.solve(line=higher, road_type="raised", width=9)
        self.assertIn("32 blocks in tunnel", report["summary"])
        self.ordinary(higher)

    def connection(self, line, width, kind, ends, reason=None, expected_findings=(), refresh=None):
        """Compare the route with an ordinary road on the same written line."""
        (self.site / "roads" / "middle.ae").write_text(
            f"road middle {{ line = {line} width = {width} type = {kind} }}\n")
        road = self.solve_road("middle", stopped=reason is not None)
        (self.site / "roads" / "middle.ae").unlink()
        if reason:
            self.assertIn(reason, road["report"]["summary"])
        if refresh:
            # The comparison road opened rails. Restore the named road's current solution
            # after removing that design, before planning the route alone.
            accept(self.site, self.solve_road(refresh), refresh, ROAD_MEMBERS, store=ROAD_STORE, guard=(self.ae, self.inputs))
        route = self.solve(ends, stopped=reason is not None, line=line, road_type=kind, width=width,
                           expected_findings=expected_findings)
        if reason:
            self.assertIn(reason, route["summary"])
            self.assertFalse(self.solution.exists())

    def named(self, name, line, width, kind):
        (self.site / "roads" / f"{name}.ae").write_text(
            f"road {name} {{ line = {line} width = {width} type = {kind} }}\n")
        accept(self.site, self.solve_road(name), name, ROAD_MEMBERS, store=ROAD_STORE, guard=(self.ae, self.inputs))

    def test_a_taper_can_join_a_lane_and_a_path_in_either_direction(self):
        for proposed, named in (("std_lane", "std_path"), ("std_path", "std_lane")):
            with self.subTest(proposed=proposed):
                self.setUp()
                self.narrow_site()
                self.named("west", "[[16, 65, 96], [40, 65, 96]]", 3, named)
                self.connection("[[40, 65, 96], [64, 65, 96]]", 7, proposed, "start_road = west")

    def test_a_taper_cannot_open_onto_a_raised_walk(self):
        for proposed, named in (("std_lane", "raised"), ("raised", "std_lane")):
            with self.subTest(proposed=proposed):
                self.setUp()
                self.narrow_site()
                (self.site / "roads" / "raised.ae").write_text(
                    "road_type raised { strips = [{ name = path use = walk up = 2 paint = surface }] }\n")
                self.named("east", "[[40, 65, 96], [64, 65, 96]]", 3, named)
                self.connection("[[16, 65, 96], [40, 65, 96]]", 7, proposed, "end_road = east",
                                "walk cannot meet the lane")

    def test_a_lane_needs_to_reach_the_drive_beyond_the_sidewalk(self):
        self.named("west", "[[16, 65, 40], [64, 65, 40]]", 13, "std_street")
        self.connection("[[40, 65, 12], [40, 65, 34]]", 7, "std_lane", "end_road = west", "ends short")
        self.connection("[[40, 65, 12], [40, 65, 40]]", 7, "std_lane", "end_road = west")

    def test_a_turn_lane_cannot_end_inside_both_tapers(self):
        (self.site / "roads" / "types.ae").write_text("""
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
        self.named("west", "[[16, 65, 40], [40, 65, 40]]", 3, "narrow")
        self.named("east", "[[60, 65, 40], [84, 65, 40]]", 3, "narrow")
        self.connection("[[40, 65, 40], [60, 65, 40]]", 11, "divided",
                        "start_road = west end_road = east", "drive strip ends inside the taper")

    def test_the_named_drive_must_be_reachable_in_one_step(self):
        (self.site / "roads" / "types.ae").write_text("""
road_type raised { rank = 10 strips = [{ name = lane use = drive up = 3 paint = asphalt }] }
road_type level { rank = 0 strips = [{ name = lane use = drive paint = asphalt }] }
""")
        self.named("crossroad", "[[40, 65, 20], [40, 65, 60]]", 1, "raised")
        self.connection("[[16, 65, 40], [40, 65, 40]]", 1, "level", "end_road = crossroad", "one block")

    def test_a_join_must_reach_the_next_station_even_when_the_ramps_diverge(self):
        for rank, rise in ((4, 1), (0, 1), (4, 0)):
            with self.subTest(rank=rank, rise=rise):
                self.setUp()
                (self.site / "roads" / "types.ae").write_text(
                    f"road_type lower {{ rank = {rank} max_grade = 1 strips = ["
                    "{ name = lane use = drive paint = asphalt }] }\n"
                    "road_type upper { rank = 2 max_grade = 1 strips = ["
                    "{ name = lane use = drive paint = asphalt }] }\n")
                self.named("crossroad", "[[16, 64, 40], [39, 64, 40], [40, 65, 40]]", 1, "lower")
                line = f"[[40, {65 + rise}, 40], [41, {66 + rise}, 40], [64, {66 + rise}, 40]]"
                reason = ("one block" if rank == 4 else "one step") if rise else None
                self.connection(line, 1, "upper", "start_road = crossroad", reason)

    def test_a_saved_drive_slab_changes_the_height_of_a_join(self):
        for paint, height in (("step", 65), ("asphalt", 65), ("step", 64)):
            with self.subTest(paint=paint, height=height):
                self.setUp()
                (self.site / "roads" / "types.ae").write_text(
                    "road_type lower { rank = 4 max_grade = 1 strips = ["
                    f"{{ name = lane use = drive paint = {paint} }}] }}\n"
                    "road_type upper { rank = 2 max_grade = 1 strips = ["
                    "{ name = lane use = drive paint = asphalt }] }\n")
                self.named("crossroad", "[[40, 64, 20], [40, 64, 60]]", 1, "lower")
                line = f"[[16, {height}, 40], [40, {height}, 40]]"
                reason = "one block" if paint == "step" and height == 65 else None
                self.connection(line, 1, "upper", "end_road = crossroad choice = favor_shorter", reason)

    def border(self, left="edge", right="edge"):
        (self.site / "roads" / "types.ae").write_text(f"""
road_type border {{
  strips = [
    {{ name = left use = edge width = 1 paint = {left} }},
    {{ name = street use = drive paint = asphalt }},
    {{ name = right use = edge width = 1 paint = {right} }}
  ]
}}
""")

    def test_a_drive_winning_a_border_must_meet_the_named_drive(self):
        for rise in (3, 1, 0):
            with self.subTest(rise=rise):
                self.setUp()
                self.border()
                (self.site / "roads" / "raised.ae").write_text(
                    f"road_type raised {{ rank = 0 strips = [{{ name = lane use = drive up = {rise} "
                    "paint = asphalt }] }\n")
                self.named("crossroad", "[[40, 65, 20], [40, 65, 60]]", 3, "border")
                self.connection("[[16, 65, 40], [39, 65, 40]]", 1, "raised", "end_road = crossroad",
                                "one step" if rise == 3 else None)

    def test_the_hanging_walk_needs_a_passable_named_crossing(self):
        for paint in ("edge up = 1", "railing"):
            with self.subTest(paint=paint):
                self.setUp()
                self.border(paint)
                (self.site / "roads" / "middle.ae").write_text(
                    "road middle { line = [[40, 72, 40], [64, 72, 40]] width = 3 type = std_path }\n")
                self.named("lane", "[[40, 72, 12], [40, 72, 64]]", 7, "border")
                self.connection("[[40, 72, 40], [64, 72, 40]]", 3, "std_path", "start_road = lane", "the walk")

    def test_the_named_hanging_walk_needs_a_passable_proposed_crossing(self):
        for rise in (1, 0):
            with self.subTest(rise=rise):
                self.setUp()
                self.border(f"edge up = {rise}", f"edge up = {rise}")
                self.named("path", "[[40, 72, 40], [64, 72, 40]]", 3, "std_path")
                self.connection("[[40, 72, 40], [40, 72, 64]]", 7, "border", "start_road = path",
                                "the walk" if rise else None,
                                expected_findings=[("path", "AE4091", "built_in_air"),
                                                   ("path", "AE4173", "uncarried")])

    def test_a_sidewalk_cannot_carry_a_hanging_path_across_a_mixed_street(self):
        self.named("path", "[[40, 72, 40], [64, 72, 40]]", 3, "std_path")
        self.connection("[[40, 72, 40], [40, 72, 64]]", 13, "std_street", "start_road = path", "the walk")

    def test_the_walk_must_meet_the_surviving_approach_in_both_directions(self):
        for reverse in (False, True):
            for raise_by in (1, 0):
                with self.subTest(reverse=reverse, raise_by=raise_by):
                    self.setUp()
                    (self.site / "roads" / "path_type.ae").write_text(
                        "road_type path_type { max_grade = 0 strips = ["
                        f"{{ name = run use = walk up = {raise_by} paint = surface }}] }}\n")
                    path = "[[40, 71, 40], [64, 71, 40]]"
                    lane = "[[40, 70, 40], [40, 70, 64]]"
                    reason = "the walk" if raise_by else None
                    if reverse:
                        self.named("lane", lane, 7, "std_lane")
                        self.connection(path, 3, "path_type", "start_road = lane", reason,
                                        expected_findings=[("lane", "AE4091", "built_in_air")])
                    else:
                        self.named("path", path, 3, "path_type")
                        self.connection(lane, 7, "std_lane", "start_road = path choice = favor_shorter", reason,
                                        expected_findings=[("path", "AE4091", "built_in_air"),
                                                           ("path", "AE4173", "uncarried")])

    def test_a_hanging_station_farther_along_the_path_keeps_its_approach_open(self):
        for end in (112, 64):
            with self.subTest(end=end):
                self.setUp()
                self.border("edge up = 1", "edge up = 1")
                self.named("path", f"[[40, 65, 40], [{end}, 65, 40]]", 3, "std_path")
                self.connection("[[40, 65, 40], [40, 65, 64]]", 7, "border",
                                "start_road = path", "the walk" if end == 112 else None)

    def test_a_saved_slab_changes_the_finished_height_of_the_walk(self):
        for lane_y in (72, 71):
            with self.subTest(lane_y=lane_y):
                self.setUp()
                (self.site / "roads" / "slab.ae").write_text(
                    "road_type slab { strips = [{ name = run use = walk paint = step }] }\n")
                self.named("path", "[[40, 71, 40], [64, 71, 40]]", 3, "slab")
                self.connection(f"[[40, {lane_y}, 40], [40, {lane_y}, 64]]", 7, "std_lane",
                                "start_road = path choice = favor_shorter", "the walk" if lane_y == 72 else None,
                                expected_findings=[("path", "AE4091", "built_in_air"),
                                                   ("path", "AE4173", "uncarried")])

    def test_a_hanging_path_can_cross_flush_edges_and_keep_its_open_passage(self):
        line = "[[40, 72, 40], [64, 72, 40]]"
        (self.site / "roads" / "middle.ae").write_text(
            f"road middle {{ line = {line} width = 3 type = std_path }}\n")
        self.named("lane", "[[40, 72, 12], [40, 72, 64]]", 7, "std_lane")
        self.connection(line, 3, "std_path", "start_road = lane choice = favor_shorter",
                        refresh="lane",
                        expected_findings=[("lane", "AE4091", "built_in_air"),
                                           ("lane", "AE4173", "uncarried")])

    def meeting(self, clearance, west, east, keeper=None):
        """The named roads share only the column at (32, 96), halfway along the route."""
        self.capture["chunks"] = [
            terrain.chunk(*chunk["chunk"], lambda x, z: (63, None))
            for chunk in self.capture["chunks"]
        ]
        self.save()
        (self.site / "roads" / "settings.ae").write_text(
            f"settings urban_infrastructure {{ clear_over_road = {clearance} }}\n"
            "road_type flat { max_grade = 0 strips = [{ name = lane use = drive paint = asphalt }] }\n"
            "road_type slope { max_grade = 1 strips = [{ name = lane use = drive paint = asphalt }] }\n")
        if keeper is not None:
            (self.site / "roads" / "center.ae").write_text(
                f"road center {{ line = [[32, {keeper}, 90], [32, {keeper}, 102]] width = 1 type = flat }}\n")
        for name, y, start, end in (("west", west, 16, 32), ("east", east, 32, 48)):
            (self.site / "roads" / f"{name}.ae").write_text(
                f"road {name} {{ line = [[{start}, {y}, 96], [{end}, {y}, 96]] width = 1 type = flat }}\n")
        for name in ("west", "east"):
            accept(self.site, self.solve_road(name), name, ROAD_MEMBERS, store=ROAD_STORE, guard=(self.ae, self.inputs))
        if abs(west - east) == 1:
            saved = dict(columns(solved_payload(self.site, "west", "detail")))
            self.assertEqual(saved[32, 96], ("west", west, 0, "east" if keeper is None else "center"))

    def test_the_route_cannot_extend_a_join_across_three_heights(self):
        for clearance in (0, 1):
            for first, second, proposed in ((64, 66, 65), (64, 65, 66), (65, 66, 64)):
                for west, east in ((first, second), (second, first)):
                    with self.subTest(clearance=clearance, proposed=proposed, west=west, east=east):
                        self.setUp()
                        self.meeting(clearance, west, east)
                        report = self.solve("start_road = west end_road = east", stopped=True,
                                            line=f"[[16, {proposed}, 96], [48, {proposed}, 96]]",
                                            road_type="flat", width=1)
                        for part in ("Point 2", "west", "east", "valley", "1 block", f"(32, {proposed}, 96)"):
                            self.assertIn(part, report["summary"])
                        self.assertFalse(self.solution.exists())

    def test_the_route_can_join_one_deck_and_pass_the_other(self):
        self.meeting(1, 64, 66)
        self.solve("start_road = west end_road = east", line="[[16, 64, 96], [48, 64, 96]]",
                   road_type="flat", width=1, expected_findings=[("east", "AE4091", "built_in_air")])

    def test_a_step_can_pass_under_the_higher_winner(self):
        self.meeting(1, 66, 67)
        (self.site / "roads" / "under.ae").write_text(f"road under {{ line = {self.step} width = 1 type = slope }}\n")
        self.solve_road("under")
        (self.site / "roads" / "under.ae").unlink()
        self.solve("start_road = west end_road = east", line=self.step, road_type="slope", width=1,
                   expected_findings=[("east", "AE4091", "built_in_air"), ("west", "AE4091", "built_in_air")])

    def test_a_step_needs_room_below_the_lower_winner(self):
        self.meeting(1, 67, 66)
        report = self.solve("start_road = west end_road = east", stopped=True,
                            line=self.step, road_type="slope", width=1)
        self.assertIn("clearance at road east", report["summary"])
        self.assertIn("(32, 64, 96)", report["summary"])

    def test_a_surrendered_deck_still_needs_bare_separation(self):
        self.meeting(2, 66, 67)
        report = self.solve("start_road = west end_road = east", stopped=True,
                            line="[[16, 64, 96], [48, 64, 96]]", road_type="flat", width=1)
        self.assertIn("clearance at road west", report["summary"])

    def test_an_unnamed_winner_does_not_grant_extra_room(self):
        self.meeting(1, 66, 67, keeper=66)
        report = self.solve("start_road = west end_road = east", stopped=True,
                            line=self.step, road_type="slope", width=1)
        self.assertIn("clearance at road west", report["summary"])
        self.assertIn("(32, 64, 96)", report["summary"])

    def test_the_lower_road_needs_room_for_its_tunnel_rail(self):
        self.capture["chunks"] = [
            terrain.chunk(*chunk["chunk"], lambda x, z: (64, None))
            for chunk in self.capture["chunks"]
        ]
        self.save()
        (self.site / "roads" / "upper.ae").write_text(
            "settings roadways { max_cut = 0 }\n"
            "road upper { line = [[16, 65, 12], [16, 65, 128]] width = 7 type = std_lane }\n"
            "road_type lower { max_grade = 0 tunnel_railings = yes strips = ["
            "{ name = left use = edge width = 1 paint = edge }, "
            "{ name = lane use = drive paint = asphalt }, "
            "{ name = right use = edge width = 1 paint = edge }] }\n")
        event = run(self.ae, self.site, "solve", "upper", "--component", "roadways",
                    "--solver", "road", *self.inputs)[-1]
        accept(self.site, event["result"], "upper", ROAD_MEMBERS, store=ROAD_STORE, guard=(self.ae, self.inputs))
        report = self.solve("start_road = upper", stopped=True,
                            line="[[16, 60, 96], [240, 60, 96]]", road_type="lower", width=7)
        self.assertIn("clearance at road upper", report["summary"])
        self.assertIn("height of at least 66", report["summary"])
        self.assertFalse(self.solution.exists())

    def test_missing_ground_stops_the_search(self):
        chunk = next(c for c in self.capture["chunks"] if c["chunk"] == [8, 6])
        chunk.clear()
        chunk.update({"chunk": [8, 6], "status": "ungenerated"})
        self.save()
        report = self.solve(stopped=True)
        self.assertIn("Fetch the box", report["summary"])
        self.assertTrue(report["stops"])
        self.assertFalse(self.solution.exists())

    def test_a_protected_edge_stops_even_with_a_clear_center(self):
        (self.site / "roads" / "garden.ae").write_text(
            "protection garden { box = { min = [240, 65, 102] max = [240, 65, 102] } }\n")
        report = self.solve(stopped=True)
        self.assertIn("protection", report["summary"])
        self.assertFalse(self.solution.exists())


if __name__ == "__main__":
    from road_runner import run_fixtures

    run_fixtures(sys.argv, "routes")
