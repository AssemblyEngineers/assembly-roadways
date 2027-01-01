"""Rehearse the meeting assertions on synthetic captures and closed-file offers."""

from copy import deepcopy
import json
from pathlib import Path
from struct import pack
import tempfile
import unittest
from unittest.mock import Mock, call, patch
from zlib import crc32

from ae import local, Review, ROAD_MEMBERS, ROAD_STORE, fingerprint, store_digest
from gate_cases import CASES
from gate_detail import Detail, REVISION, Reader
from gate_diff import AIR, MIN_Y, Capture, source_capture
from gate_engine import Session
from gate_index import check_index
from gate_meetings import (ASPHALT, CURB, EDGE, LINE, WALK, WALK_TOP, Meeting, connected, prepare_meeting,
                           restored, verify_meeting)
from gate_stop import height_stop, verify_height_stop


def state(block):
    return {"block": block, "properties": {}}


def put(capture, at, block):
    x, y, z = at
    capture.chunks[x // 16, z // 16][(y - MIN_Y) * 256 + z % 16 * 16 + x % 16] = (
        state(block) if isinstance(block, str) else block)


def flat():
    case = CASES["crossing"]
    return source_capture(json.loads(case.world.read_bytes()), case.box)


def build(meeting, initial):
    """Lay the intended voted strips without a worker or a server."""
    capture = Capture("built", 1, {k: cells.copy() for k, cells in initial.chunks.items()})
    strips = meeting.footprint()
    details = {name: Detail({}, {}, {}) for name in strips}
    plan = {}
    for x, z in set().union(*strips.values()):
        votes = {n: cols[x, z] for n, cols in strips.items() if (x, z) in cols}
        winner = min(votes, key=lambda n: (votes[n], n != "west"))
        for name, use in votes.items():
            details[name].columns[x, z] = (meeting.height, use, winner)
        use = votes[winner]
        block = ASPHALT if use == 0 else WALK if use == 2 else EDGE
        if use == 1 and winner == "west" and meeting.kind != "ramp":
            block = CURB
        if meeting.kind == "taper" and (x in (16, 17, 18, 22, 23, 24, 28, 29, 30, 34, 35, 36)
                                       and z == 40):
            block = LINE
        elif use == 0 and winner == "west" and (x, z) in ((16, 40), (16, 18)):
            block = LINE
        for y in range(meeting.height, 65):
            put(capture, (x, y, z), AIR)
        for y in range(65, meeting.height):
            put(capture, (x, y, z), "minecraft:dirt")
        for y in range(meeting.height, meeting.height + 1 + int(use == 2)):
            at = (x, y, z)
            target = WALK_TOP if use == 2 and y > meeting.height else state(block)
            put(capture, at, target)
            source = initial.at(at)
            details[winner].cells[at] = (0, "paint", source, target)
            details[winner].claims[at] = (0, source)
            plan[at] = {"at": at, "kind": "write", "from": source, "to": target,
                        "owner": {"element": "roads." + winner}}
    return capture, details, plan


class MeetingTest(unittest.TestCase):
    def test_all_layouts_have_the_intended_overlaps_and_lanes(self):
        expected = {"crossing": 91, "tee": 49, "slant": 105, "ramp": 91, "taper": 7,
                    "handover": 49, "handover-cut": 49}
        initial = flat()
        for name, count in expected.items():
            for step in CASES[name].steps:
                with self.subTest(case=name, step=step.name):
                    meeting = step.meeting
                    built, details, plan = build(meeting, initial)
                    decisions = meeting.check_decisions(details, initial, plan, initial)
                    self.assertEqual(len(decisions["shared"]), 0 if step.name == "withdraw" else count)
                    surface = meeting.surface(built)
                    self.assertEqual(len(surface["components"]), 2 if step.name == "withdraw" else 1)

    def test_ramp_has_the_correct_offset_ends_and_shoulders(self):
        lane = Meeting("ramp").footprint()["lane"]
        self.assertEqual(len(lane), 439)
        self.assertEqual(lane[25, 38], 0)
        self.assertEqual(lane[71, 74], 0)
        self.assertNotIn((26, 37), lane)
        self.assertEqual(lane[26, 38], 1)
        self.assertEqual(lane[70, 74], 1)

    def test_rejects_missing_wrong_second_owner_and_stale_ground(self):
        initial = flat()
        meeting = Meeting("tee")
        _, details, plan = build(meeting, initial)
        at = (40, 65, 34)
        cell = plan[at]
        for mutation in ({"owner": None}, {"owner": {"element": "roads.west"}}, {"co_owners": ["roads.west"]},
                         {"to": state(WALK)}):
            with self.subTest(mutation=mutation), self.assertRaisesRegex(ValueError, "owner"):
                plan[at] = {**cell, **mutation}
                meeting.check_decisions(details, initial, plan, initial)
        del plan[at]
        with self.assertRaisesRegex(ValueError, "Missing plan owner"):
            meeting.check_decisions(details, initial, plan, initial)
        plan[at] = cell
        details["west"].cells[at] = details["lane"].cells[at]
        with self.assertRaisesRegex(ValueError, "Duplicate road writer"):
            meeting.check_decisions(details, initial, plan, initial)
        del details["west"].cells[at]
        details["lane"].claims[at] = (0, state(WALK))
        with self.assertRaisesRegex(ValueError, "changed original"):
            meeting.check_decisions(details, initial, plan, initial)

    def test_rejects_omissions_even_when_nearby_lanes_still_connect(self):
        initial = flat()
        meeting = Meeting("crossing", end=72)
        built, details, plan = build(meeting, initial)
        del details["lane"].columns[40, 32]
        with self.assertRaisesRegex(ValueError, "footprint"):
            meeting.check_decisions(details, initial, plan, initial)
        for at, block in [((40, 65, 36), CURB), ((40, 66, 34), WALK),
                          ((41, 65, 30), AIR["block"]), ((40, 69, 28), WALK),
                          ((40, 62, 28), AIR["block"]), ((32, 66, 34), AIR["block"])]:
            with self.subTest(at=at), self.assertRaises(ValueError):
                previous = built.at(at)
                put(built, at, block)
                try:
                    meeting.surface(built)
                finally:
                    put(built, at, previous)
        with self.assertRaisesRegex(ValueError, "Disconnected"):
            connected({(1, 2), (2, 3)}, 1)

    def test_taper_uses_the_measured_width_and_closes_the_walk(self):
        meeting = Meeting("taper")
        built, _, _ = build(meeting, flat())
        radii = [max(z - 40 for x, z in meeting.footprint()["west"] if x == row)
                 for row in range(40, 31, -1)]
        self.assertEqual(radii, [3, 3, 4, 4, 5, 5, 5, 6, 6])
        # At the halfway station both drive boundaries round toward the center.
        west = meeting.footprint()["west"]
        self.assertEqual([west[36, z] for z in range(35, 46)], [2, 2, 1, 0, 0, 0, 0, 0, 1, 2, 2])
        self.assertEqual([west[38, z] for z in range(36, 45)], [2, 1, 0, 0, 0, 0, 0, 1, 2])
        for at in ((40, 66, 37), (36, 65, 43)):
            put(built, at, WALK)
            with self.assertRaises(ValueError):
                meeting.surface(built)
            put(built, at, AIR["block"] if at[1] == 66 else CURB)

    def test_taper_rejects_a_shifted_last_block_even_with_the_right_paint_count(self):
        meeting = Meeting("taper")
        built, _, _ = build(meeting, flat())
        self.assertEqual(meeting.surface(built)["markings"], 12)
        put(built, (36, 65, 40), ASPHALT)
        put(built, (36, 65, 41), LINE)
        with self.assertRaisesRegex(ValueError, "Wrong taper marking"):
            meeting.surface(built)

    def test_ground_returns_on_fill_and_in_cut_including_beyond_the_deck(self):
        initial = flat()
        for name in ("handover", "handover-cut"):
            with self.subTest(case=name):
                build_step, move, withdraw = CASES[name].steps
                old, _, first = build(build_step.meeting, initial)
                moved, _, second = build(move.meeting, initial)
                final, _, _ = build(withdraw.meeting, initial)
                height = move.meeting.height
                top = 66 if height == 67 else 63
                # Measure from the two rectangular decks, including the diagonal
                # around the shortened lane's corner and the street's north face.
                for capture, end in ((moved, 40), (final, 22)):
                    for x in range(37, 50):
                        for z in range(12, 34):
                            distance = min(34 - z, max(43 - x, 0) + max(z - end, 0))
                            if not distance:
                                continue
                            surface = max(64, 66 - distance // 2) if height == 67 else min(64, 62 + distance)
                            for y in range(61, 67):
                                block = ("minecraft:stone" if y < surface - 2 else
                                         "minecraft:dirt" if y < surface else
                                         initial.at((x, 64, z)) if y == surface else AIR)
                                put(capture, (x, y, z), block)
                steps = [{"after": "old", "writes": list(first.values())},
                         {"after": "moved", "writes": list(second.values())}, {}]
                session = Mock(result={"start": "source", "steps": steps})
                session.snapshot.side_effect = {"source": initial, "old": old, "moved": moved}.__getitem__
                for step, capture, positions in (
                        (move, moved, [(41, 20), (42, 20)]),
                        (withdraw, final, [(46, 23), (46, 24), (46, 32), (46, 33), (42, 23)])):
                    session.result["steps"] = steps[:2] if step is move else steps
                    evidence = restored(session, capture, step.meeting)
                    changed_back = slope_changes = 0
                    prior = old if step is move else moved
                    occupied = set().union(*step.meeting.footprint().values())
                    old_columns = {(x, z) for x, _, z in first}
                    if step is withdraw:
                        old_columns.update((x, z) for x, _, z in second)
                    for x, z in old_columns - occupied:
                        for y in range(61, 69):
                            at = x, y, z
                            if prior.at(at) != capture.at(at):
                                changed_back += capture.at(at) == initial.at(at)
                                slope_changes += capture.at(at) != initial.at(at)
                    self.assertEqual(evidence["changed_back"], changed_back)
                    self.assertEqual(evidence["slope_changes"], slope_changes)
                    self.assertEqual(evidence["slope_top"], top)
                    self.assertGreater(evidence["slope_columns"], 0)
                    for x, z in positions:
                        at = (x, height, z)
                        prior = capture.at(at)
                        put(capture, at, ASPHALT)
                        with self.assertRaisesRegex(ValueError, "Old ground"):
                            restored(session, capture, step.meeting)
                        put(capture, at, prior)
                probes = [(46, 64, 26), (37, 48, 18), (46, top, 33), (46, top - 2, 33)]
                if height == 67:
                    probes += [(46, 65, 24), (46, 65, 25), (42, 65, 23), (46, 65, 31)]
                for at in probes:
                    prior = final.at(at)
                    put(final, at, AIR)
                    with self.assertRaisesRegex(ValueError, "Old ground"):
                        restored(session, final, withdraw.meeting)
                    put(final, at, prior)

    def test_first_keeper_survives_move_settlement_and_withdrawal(self):
        initial = flat()
        for name in ("handover", "handover-cut"):
            first, move, withdraw = (step.meeting for step in CASES[name].steps)
            _, details, plan = build(first, initial)
            original = first.check_decisions(details, initial, plan, initial)
            prior = {row["at"]: row["keeper"] for row in original["keepers"]}
            for meeting in (move, withdraw):
                _, details, plan = build(meeting, initial)
                for at, cell in plan.items():
                    writer = local(cell["owner"]["element"])
                    if at in prior and prior[at] != writer:
                        details[prior[at]].claims[at] = details[writer].claims.pop(at)
                decisions = meeting.check_decisions(details, initial, plan, initial, original)
                self.assertGreater(decisions["continuous"], 0)
                at = (40, meeting.height, 34)
                self.assertIn({"at": at, "keeper": "lane", "writer": "west"}, decisions["handovers"])
                details["west"].claims[at] = details["lane"].claims.pop(at)
                for previous in (original, decisions):
                    with self.assertRaisesRegex(ValueError, "first keeper"):
                        meeting.check_decisions(details, initial, plan, initial, previous)
                original = decisions

    def test_cut_claims_keep_the_first_captured_slope_through_withdrawal(self):
        initial = flat()
        first, move, withdraw = (step.meeting for step in CASES["handover-cut"].steps)
        old, details, plan = build(first, initial)
        prior = first.check_decisions(details, initial, plan, initial)
        grass = initial.at((44, 64, 12))
        for z in range(12, 34):
            put(old, (44, 61, z), "minecraft:dirt")
            put(old, (44, 63, z), grass)
            put(old, (44, 64, z), AIR)
        moved, details, plan = build(move, old)
        for row in prior["keepers"]:
            at = row["at"]
            if at in plan:
                writer = local(plan[at]["owner"]["element"])
                del details[writer].claims[at]
                details[row["keeper"]].claims[at] = (0, row["original"])

        covered = (44, 63, 12)
        departing = (44, 63, 26)
        self.assertEqual(details["lane"].claims[covered], (0, grass))
        for wrong in (initial.at(covered), {"block": grass["block"], "properties": {"snowy": "true"}}):
            details["lane"].claims[covered] = (0, wrong)
            with self.assertRaisesRegex(ValueError, "changed original"):
                move.check_decisions(details, old, plan, initial, prior)
        details["lane"].claims[covered] = (0, grass)
        accepted = move.check_decisions(details, old, plan, initial, prior)
        self.assertIn({"at": covered, "keeper": "lane", "original": grass}, accepted["keepers"])
        for detail in details.values():
            for at, (action, role, _, target) in detail.cells.items():
                detail.cells[at] = action, role, moved.at(at), target
        settled = move.check_decisions(details, moved, {}, initial, accepted)
        details["lane"].claims[covered] = (0, moved.at(covered))
        with self.assertRaisesRegex(ValueError, "changed original"):
            move.check_decisions(details, moved, {}, initial, accepted)

        _, details, plan = build(withdraw, moved)
        for row in settled["keepers"]:
            at = row["at"]
            if at in plan:
                writer = local(plan[at]["owner"]["element"])
                del details[writer].claims[at]
                details[row["keeper"]].claims[at] = (0, row["original"])
        details["lane"].claims[departing] = (1, grass)
        withdraw.check_decisions(details, moved, plan, initial, settled)
        details["lane"].claims[departing] = (1, initial.at(departing))
        with self.assertRaisesRegex(ValueError, "changed original"):
            withdraw.check_decisions(details, moved, plan, initial, settled)

    def test_actual_index_and_zero_writes_required_after_build(self):
        meeting = Meeting("tee")
        built, _, _ = build(meeting, flat())
        session = Mock(result={"steps": [{"step": "build", "receipt": "r"}]})
        session.finished.side_effect = [{"receipt": "r", "records": 2}, {"verdict": "agrees", "read": 1}]
        with patch("gate_index.live_index", return_value={(0, 0, 0): "west", (1, 0, 0): "lane"}), \
                self.assertRaisesRegex(ValueError, "ownership index"):
            verify_meeting(session, built, meeting)
        session.finished.side_effect = [{"receipt": "r", "records": 2}, {"verdict": "agrees", "read": 2}]
        session.plan.return_value = ({"plan_id": "p"}, Path("unused"))
        with patch("gate_meetings.check_index"), patch("gate_meetings.prepare_meeting"), patch("gate_meetings.plan_cells",
                return_value={(40, 65, 34): {"kind": "write"}}):
            with self.assertRaisesRegex(ValueError, "write again"):
                verify_meeting(session, built, meeting)


class HeightTest(unittest.TestCase):
    def refusal(self, name):
        y = 65 if name == "west" else 68
        point = [37, y, 37]
        reason = (f"Roads west and east are 3 blocks apart at (37, {y}, 37). "
                  "Raise west or lower east by 2 blocks to join. "
                  "To pass over, raise east or lower west by 2 blocks.")
        stop = {"reason": reason, "subject": {"element": "roads." + name, "member": "line"},
                "box": {"min": point, "max": point}}
        return {"event": "refused", "findings": [{"name": "roads." + name, "code": "AE8026", "cause": "stopped"}],
                "result": {"outcome": "stopped", "refused": None, "job": "a" * 64, "files": [],
                           "edit": None, "report": {"summary": reason, "stops": [stop]}}}

    def test_rejects_wrong_direction_amount_or_output(self):
        event = self.refusal("west")
        height_stop(event, "west")
        for original, wrong in (("Raise west", "Raise east"), ("by 2 blocks", "by 3 blocks"),
                                ("3 blocks apart", "4 blocks apart"),
                                ("(37, 65, 37)", "Position[x=37, y=65, z=37]")):
            altered = deepcopy(event)
            report = altered["result"]["report"]
            report["summary"] = report["summary"].replace(original, wrong)
            report["stops"][0]["reason"] = report["summary"]
            with self.assertRaisesRegex(ValueError, "advice"):
                height_stop(altered, "west")
        event["result"]["files"] = ["solution"]
        with self.assertRaisesRegex(ValueError, "no offer"):
            height_stop(event, "west")

    def test_stopped_job_cannot_change_the_private_output(self):
        with tempfile.TemporaryDirectory() as folder:
            session = Mock(case=CASES["wrong-height"], site=Path(folder))
            session.inputs.return_value = ()
            target = session.site / "roads" / "data/solved/west.detail"
            target.parent.mkdir(parents=True)
            target.write_bytes(b"old")

            def stop(*args, **kwargs):
                target.write_bytes(b"changed")
                return [self.refusal("west")]

            with patch("gate_stop.run", side_effect=stop), self.assertRaisesRegex(ValueError, "Changed output"):
                verify_height_stop(session, Mock())
            session.plan.assert_not_called()

    def test_case_stops_both_solves_without_plan_or_apply(self):
        case = CASES["wrong-height"]
        result = {"world": json.loads(case.world.read_bytes()), "steps": []}
        with tempfile.TemporaryDirectory() as folder:
            session = Session(Path(folder), Mock(), case, result, Mock())
            session.site = Path(folder)
            (session.site / "roads").mkdir()
            session.server.target.return_value = ()
            session.finished = Mock(return_value={"path": "registry.json"})
            session.capture = Mock(return_value=flat())
            session.build = Mock()
            with patch("gate_stop.run", side_effect=[[self.refusal("west")], [self.refusal("east")]]) as run:
                session.exercise()
            session.finished.assert_called_once_with("fetch", "registry")
            self.assertEqual(run.call_args_list, [
                call(session.ae, session.site, "solve", name, "--component", "roadways",
                     "--solver", "road", "--registry", "registry", "--snapshot", "source", expect=1)
                for name in ("west", "east")
            ])
            session.build.assert_not_called()
            self.assertEqual(list(result["stops"]["solves"]), ["west", "east"])
            self.assertTrue(result["stops"]["unchanged_outputs"])
            self.assertEqual({p.name for p in (session.site / "roads").iterdir()}, {"west.ae", "east.ae"})
            self.assertEqual([], result["stops"]["comparison"]["differences"])
            self.assertEqual([], result["steps"])


class StaleTest(unittest.TestCase):
    def offer(self, site, name, job, prior):
        """Make a closed offer whose store guard includes the earlier road's proposal."""
        design = site / "roads" / (name + ".ae")
        design.parent.mkdir(exist_ok=True)
        design.write_text(name)
        stage = site / ".ae-world/jobs" / job
        store = stage / "store"
        store.mkdir(parents=True)
        changes = []
        for index, member in enumerate(ROAD_MEMBERS):
            source = stage / ("solution." + member if index else "solution")
            source.write_text(name + member)
            target = site / "roads" / "data/solved" / (name + "." + member)
            changes.append({"kind": "solvedFile", "version": None, "oldUri": source.as_uri(),
                            "newUri": target.as_uri(), "designUri": design.as_uri(),
                            "designFingerprint": fingerprint(design.read_bytes()),
                            "solutionFingerprint": fingerprint(source.read_bytes()),
                            "previousFingerprint": None})
        files = []
        for path in ROAD_STORE[1]:
            source = store / path
            source.write_text(name + path)
            target = site / "roads" / "data/stores/roadways" / path
            files.append({"path": path, "oldUri": source.as_uri(), "newUri": target.as_uri(),
                          "fingerprint": fingerprint(source.read_bytes())})
        changes.append({"kind": "solverStore", "directory": "roads/data/stores/roadways",
                        "designFingerprint": changes[0]["designFingerprint"],
                        "solutionFingerprint": changes[0]["solutionFingerprint"],
                        "fingerprint": store_digest(prior), "files": files})
        table = stage / "bindings.json"
        table.write_bytes(b"{}")
        changes.append({"kind": "solutionBindings", "oldUri": table.as_uri(),
                        "newUri": (site / ".ae-world/bindings/roads.json").as_uri(),
                        "previousFingerprint": None, "fingerprint": fingerprint(table.read_bytes())})
        changes.append({"kind": "solveGuard", "version": 1, "job": job, "fingerprint": fingerprint(b"review")})
        return {"job": job, "outcome": "done", "refused": None, "report": {"summary": name, "stops": []},
                "edit": {"documentChanges": changes}}

    def test_staged_store_chain_and_rollback(self):
        for problem in (None, "changed", "stopped", "store"):
            with self.subTest(problem=problem), tempfile.TemporaryDirectory() as folder:
                site = Path(folder).resolve()
                session = Mock(site=site)
                offers = []
                for first, second in (("1", "2"), ("3", "4")):
                    lane = self.offer(site, "lane", first * 64, site / "roads" / "data/stores/roadways")
                    prior = site / ".ae-world/jobs" / lane["job"] / "store"
                    west = self.offer(site, "west", second * 64, prior)
                    offers.append(Review(session.ae, site, (), ["lane", "west"], [lane, west]))
                if problem == "changed":
                    target = site / ".ae-world/jobs" / ("4" * 64) / "solution.formation"
                    target.write_bytes(b"changed")
                    west["edit"]["documentChanges"][1]["solutionFingerprint"] = fingerprint(b"changed")
                if problem == "stopped":
                    west["report"]["stops"] = ["stop"]
                if problem == "store":
                    west["edit"]["documentChanges"][-3]["fingerprint"] = fingerprint(b"wrong")
                with (patch("gate_meetings.solve_stale", side_effect=offers),
                      patch("ae.checked_review", return_value=True) as check):
                    if problem:
                        with self.assertRaises(ValueError):
                            prepare_meeting(session, Mock(), Meeting("tee"))
                        self.assertFalse(any(path.is_file() for path in (site / "roads" / "data").rglob("*")))
                    else:
                        results = prepare_meeting(session, Mock(), Meeting("tee"))
                        self.assertEqual(list(results), ["lane", "west"])
                        self.assertEqual(check.call_args_list, [
                            call(session.ae, site, (), list(review.values()), timeout=600) for review in offers])
                        self.assertEqual((site / "roads" / "data/stores/roadways/ground.aer").read_text(),
                                         "westground.aer")


class IndexTest(unittest.TestCase):
    def test_retired_records_are_counted_only_by_verify(self):
        with tempfile.TemporaryDirectory() as folder:
            site = Path(folder).resolve()
            index = site / ".ae-world/ownership"
            path = "minecraft/overworld/r.0.0/c.2.2.own"
            chunk = index / path
            chunk.parent.mkdir(parents=True)
            old = pack(">qqqiiqqi", 40, 67, 34, 1, 1, 1, 2, 0)
            live = pack(">qqqiiqqi", 40, 67, 34, 1, 2, 2, 0, 0)
            data = b"AEO1" + pack(">i", 2) + old + live
            chunk.write_bytes(data)
            manifest = {"receipt": "r", "files": {path: fingerprint(data)},
                        "elements": {"roads.west": 1, "roads.lane": 2},
                        "roles": {"roadways:surface": {"id": 1, "scoped": False}}}
            (index / "manifest.json").write_text(json.dumps(manifest))
            vote = {"at": (40, 34), "plan_writer": "lane"}
            record = {"receipt": "r", "index": {"receipt": "r", "files": 1, "records": 2},
                      "drift": {"verdict": "agrees", "read": 1},
                      "decisions": {"height": 67, "shared": [vote]}}
            check_index(site, record, ("lane", "west"))
            self.assertEqual("lane", vote["indexed_owner"])
            self.assertEqual(1, record["live_index"]["retired"])
            vote["plan_writer"] = "west"
            with self.assertRaisesRegex(ValueError, "Wrong indexed owner"):
                check_index(site, record, ("lane", "west"))
            chunk.write_bytes(data[:-1])
            with self.assertRaisesRegex(ValueError, "Invalid ownership chunk"):
                check_index(site, record, ("lane", "west"))


class WireTest(unittest.TestCase):
    def test_version_checksum_and_decisions(self):
        def words(*values):
            return pack(">" + "i" * len(values), *values)

        def token(text):
            return bytes([len(text)]) + text.encode()

        def seal(body):
            return body + pack(">I", crc32(body))

        body = b"AERD\x03" + words(REVISION) + token("road") + token("lane") + bytes(1)
        body += bytes(148) + words(4) + bytes(65)
        body += words(2)
        for x in (1, 2):
            body += words(x, 3, 65, 64) + bytes(2)
        body += words(2, 0, 1, 0, 2)
        for x in (1, 2):
            body += words(x, 3, x - 1, 65) + bytes(1) + token("lanes") + token("lane")
        body += words(2)
        for x in (1, 2):
            body += words(x, 3, 65) + bytes(1) + token("asphalt")
            body += token("minecraft:air") + words(0) + token(ASPHALT) + words(0)
        body += words(2)
        for x in (1, 2):
            body += words(x, 3, 65) + bytes(1) + token("minecraft:air") + words(0)
        body += words(0, 0)
        detail = Reader(seal(body)).detail("lane")
        self.assertEqual(detail.columns[1, 3], (65, 0, "lane"))
        self.assertEqual(detail.cells[2, 65, 3][3], state(ASPHALT))
        for payload in (seal(body)[:-1], seal(body + bytes(1)), seal(body[:-2]),
                        seal(body[:4] + b"\x01" + body[5:]), seal(body[:5] + words(999) + body[9:])):
            with self.subTest(size=len(payload)), self.assertRaises(ValueError):
                Reader(payload).detail("lane")
