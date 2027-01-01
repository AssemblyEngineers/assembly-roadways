"""Prepare one accepted route for the Studio Inspector on its isolated flat fixture."""

from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "tests"))

from ae import accept, run


def prepare(ae, site):
    registry, = (site / ".ae-world/registry").glob("*.json")
    snapshot, = (site / ".ae-world/snapshots").glob("*.json")
    inputs = ("--registry", registry.stem, "--snapshot", snapshot.stem)
    event = run(ae, site, "solve", "ridge", "--component", "roadways", "--solver", "route", *inputs)[-1]
    accept(site, event["result"], "ridge", "solved", store=("roadways", ()), guard=(ae, inputs))


if __name__ == "__main__":
    prepare(Path(sys.argv[1]), Path(sys.argv[2]))
