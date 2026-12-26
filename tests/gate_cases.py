"""A case chooses the captured area, its ordered design changes and its own assertions."""

from dataclasses import dataclass
from pathlib import Path

from ae import accept, run, solved_payload
from gate_roads import EXAMPLES, verify_roads
from runtime import ROOT

FILES = ROOT / "tests/gate_cases"


@dataclass(frozen=True)
class Step:
    name: str
    designs: dict
    verify: object = None
    solvers: tuple = ()
    unchanged: tuple = ()


@dataclass(frozen=True)
class Case:
    world: Path
    box: dict
    cameras: list
    steps: tuple
    settle_ticks: int = 20
    wrong: dict = None
    site: Path = None


def survey(session, capture):
    """Force individual solves on the post-apply capture and inspect the worker's answers."""
    answers = {}
    for name, neighbor in (("first", "second"), ("second", "first")):
        result = run(session.ae, session.site, "solve", name, "--component", "roadways_fixture",
                     "--solver", "survey", *session.inputs(capture))[-1]["result"]
        accept(session.site, result, name, "survey")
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


CASES = {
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
