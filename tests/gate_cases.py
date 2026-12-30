"""A case chooses the captured area, its ordered design changes and its own assertions."""

from dataclasses import dataclass
from pathlib import Path

from ae import accept, checked_review, run, solved_payload
from gate_junctions import Junction
from gate_roads import EXAMPLES, verify_roads
from gate_meetings import Meeting
from runtime import ROOT

FILES = ROOT / "tests/gate_cases"


@dataclass(frozen=True)
class Step:
    name: str
    designs: dict
    verify: object = None
    solvers: tuple = ()
    unchanged: tuple = ()
    meeting: Meeting = None
    junction: Junction = None


@dataclass(frozen=True)
class Case:
    world: Path
    box: dict
    cameras: list
    steps: tuple
    settle_ticks: int = 20
    wrong: dict = None
    site: Path = None
    stop_designs: dict = None


def survey(session, capture):
    """Force individual solves on the post-apply capture and inspect the worker's answers."""
    answers = {}
    for name, neighbor in (("first", "second"), ("second", "first")):
        result = run(session.ae, session.site, "solve", name, "--component", "roadways_fixture",
                     "--solver", "survey", *session.inputs(capture))[-1]["result"]
        checked, = checked_review(session.ae, session.site, session.inputs(capture), [result])
        accept(session.site, checked, name, "survey")
        payload = solved_payload(session.site, name, "survey")
        if payload != b"\x01\x01" + neighbor.encode("ascii"):
            raise ValueError(f"Unexpected ownership survey for {name}")
        answers[name] = {"ownBlocks": True, "builders": neighbor, "survey": payload.hex()}
    return answers


def moved(session, capture):
    """The first marker moves to the far side of the second."""
    if capture.at((5, -59, 4))["block"] != "minecraft:stone":
        raise ValueError("The moved marker is missing")
    if capture.at((3, -59, 4))["block"] != "minecraft:air":
        raise ValueError("The old marker is still standing")
    return survey(session, capture)


def meeting_case(steps, cameras):
    return Case(world=FILES / "roads.json", site=FILES / "meetings.ae",
                box={"cx": 0, "cz": 0, "count_x": 6, "count_z": 6},
                cameras=cameras, steps=steps)


def crossing(kind, cameras, end=40):
    street = "cross" if kind in ("tee", "crossing") else kind
    lane = "cross" if kind == "crossing" else kind
    designs = {"west.ae": FILES / (street + "_west.ae"), "lane.ae": FILES / (lane + "_lane.ae")}
    return meeting_case((Step("build", designs, meeting=Meeting(kind, end=end)),), cameras)


STREETS = {"west.ae": FILES / "junction_west.ae", "lane.ae": FILES / "junction_lane.ae"}
SIGNALS = (
    Step("plain", STREETS, junction=Junction("plain")),
    Step("signals", {"meeting.ae": FILES / "signals.ae"}, junction=Junction("signals")),
)


CASES = {
    "signals-walk": meeting_case(SIGNALS, [
        "Above 48 80 48, facing south and down over all four arrivals",
        "Walk east from 24 66 49 through the stop line and stripes to 72 66 49",
        "Walk south from 48 66 24 to 48 66 72, looking up at the four signal faces",
    ]),
    "signals": meeting_case(SIGNALS + (
        Step("withdraw", {"meeting.ae": FILES / "withdraw_signals.ae"}, junction=Junction("withdraw")),
    ), ["Above 48 80 48, facing south and down over the restored meeting",
        "Walk east from 24 66 49 to 72 66 49 across the former stop lines"]),
    "roundabout": meeting_case((
        Step("roundabout", {**STREETS, "meeting.ae": FILES / "roundabout.ae"},
             junction=Junction("roundabout")),
    ), ["Above 48 88 48, facing south and down over the island",
        "Walk south from 46 66 20 to the splitter, then follow the ring past the raised walk",
        "Look west from 72 66 48 across the sign, stripes and island"]),
    "crosswalk": meeting_case((
        Step("crosswalk", {"lane.ae": FILES / "bend.ae", "meeting.ae": FILES / "crosswalk.ae"},
             junction=Junction("crosswalk")),
    ), ["Above 38 76 42, facing south and down over the bend",
        "Walk east from 24 66 40 through the stripes and turn south toward 40 66 62"]),
    "crossing": crossing("crossing", [
        "Above 40 78 40, facing south and down toward both mouths",
        "Walk south from 40 66 20 through both curbs to 40 66 60",
        "Walk east from 24 66 40 across the broken center line to 56 66 40",
    ], end=72),
    "tee": crossing("tee", [
        "Above the T at 40 74 24, facing south and down",
        "Walk from 40 66 20 through the open curb to 40 66 40 and turn east",
        "Follow the uninterrupted south sidewalk from 32 67 46 to 48 67 46",
    ]),
    "slant": crossing("slant", [
        "Above 39 79 40, facing southeast and down",
        "Walk southeast from 24 66 26 through the crossing to 56 66 58",
        "Walk northeast from 24 66 54 to 54 66 24, checking the diagonal edges",
    ]),
    "ramp": crossing("ramp", [
        "Above the split at 30 76 32, facing southeast and down",
        "Walk east from 18 66 40, then southeast from 24 66 40 to 72 66 72",
        "Look back along the branch from 48 66 56 toward the freeway shoulder",
    ]),
    "taper": crossing("taper", [
        "Above 36 74 29, facing south and down over the narrowing",
        "Walk east along the center from 20 66 40 to 60 66 40",
        "Follow the raised walk at 32 67 34 to the low curb at 40 66 37",
    ]),
    "wrong-height": Case(
        world=FILES / "roads.json", site=FILES / "meetings.ae",
        box={"cx": 0, "cz": 0, "count_x": 6, "count_z": 6}, steps=(), cameras=[],
        stop_designs={"west.ae": FILES / "lower_west.ae", "east.ae": FILES / "higher_east.ae"},
    ),
    "handover-cut": meeting_case((
        Step("build", {"west.ae": FILES / "cut_west.ae", "lane.ae": FILES / "cut_lane.ae",
                       "grade.ae": FILES / "fill_grade.ae"}, meeting=Meeting("handover", 63, 40)),
        Step("move", {"lane.ae": FILES / "cut_moved.ae"}, meeting=Meeting("handover", 63, 46)),
        Step("withdraw", {"lane.ae": FILES / "cut_short.ae"}, meeting=Meeting("handover", 63, 46, 22)),
    ), ["Above the cut at 43 75 27, facing south and down",
        "Walk east from 34 65 34 along both restored sidewalks",
        "Face south from 46 64 22 toward the restored grass at 46 64 26"]),
    "handover": meeting_case((
        Step("build", {"west.ae": FILES / "fill_west.ae", "lane.ae": FILES / "fill_lane.ae",
                       "grade.ae": FILES / "fill_grade.ae"}, meeting=Meeting("handover", 67, 40)),
        Step("move", {"lane.ae": FILES / "moved_lane.ae"}, meeting=Meeting("handover", 67, 46)),
        Step("withdraw", {"lane.ae": FILES / "short_lane.ae"}, meeting=Meeting("handover", 67, 46, 22)),
    ), ["Above the former mouths at 43 77 27, facing south and down",
        "Walk east along the restored sidewalk from 34 69 34 to 52 69 34",
        "Face south from the lane end at 46 68 22 toward the returned ground at 46 64 26"]),
    "markers": Case(
        world=FILES / "markers.json",
        box={"cx": 0, "cz": 0, "count_x": 1, "count_z": 1},
        cameras=["Above the pair at 4 -56 9, facing north and down",
                 "Along the row at 9 -58 4, facing west and down"],
        wrong={(15, -59, 15): {"block": "minecraft:water", "properties": {"level": "0"}}},
        steps=(
            Step("build", {"first.ae": FILES / "first.ae",
                           "second.ae": FILES / "initial_second.ae"}, survey),
            Step("move", {"first.ae": FILES / "moved.ae", "second.ae": FILES / "second.ae"},
                 moved, unchanged=("second",)),
        ),
    ),
    "roads": Case(
        world=FILES / "roads.json",
        site=FILES / "roads.ae",
        box={"cx": 0, "cz": 0, "count_x": 9, "count_z": 4},
        cameras=[
            "Street entrance at 49 64 13, facing east along the cut",
            "Bend at 71 78 24, facing northeast and down",
            "High end at 82 70 47, facing north down the climb",
            "Old ground at 36 74 43, facing east toward the new embankment",
            "Path and lane at 102 71 8, facing east and down",
            "Freeway and ramp at 102 74 30, facing east and down",
            "Avenue at 102 73 52, facing east along the median",
        ],
        wrong={(143, 65, 63): {"block": "minecraft:water", "properties": {"level": "0"}}},
        steps=(
            Step("build", {"street.ae": FILES / "street.ae", "examples.ae": FILES / "examples.ae",
                           "grade.ae": FILES / "grade.ae"}, verify_roads,
                 solvers=("hill", *EXAMPLES, "grade")),
            Step("move", {"street.ae": FILES / "shifted.ae"}, verify_roads,
                 solvers=("hill", *EXAMPLES, "grade"), unchanged=tuple(EXAMPLES)),
        ),
    )
}
