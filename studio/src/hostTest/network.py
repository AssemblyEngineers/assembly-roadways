"""Add 196 solved lanes on flat ground south of the shared city, in a private fixture."""

from pathlib import Path
import sys
from time import monotonic

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "tests"))
from ae import solve_stale
from city_check import PHASES, start
from fixture_java import fixture_runtime
from gate_engine import accept_review
from proof import terrain


def add_lanes(site):
    bounds = site / "roads/assembly.ae"
    bounds.write_text(bounds.read_text().replace("[191, 95, 127]", "[191, 95, 255]"))
    roads = []
    for index in range(196):
        x = 5 + index % 14 * 13
        z = 133 + index // 14 * 9
        roads.append(f"road lane_{index} {{ type = std_lane width = 7 "
                     f"line = [[{x}, 65, {z}], [{x + 5}, 65, {z}]] }}")
    (site / "roads/roads.ae").write_text("\n".join(roads) + "\n")


if __name__ == "__main__":
    begin = monotonic()
    runtime, fixture, site = map(Path, sys.argv[1:])
    with fixture_runtime(runtime) as private:
        inputs, _ = start(private, fixture, site, terrain.capture("city", (192, 256)))
        add_lanes(site)
        review = solve_stale(private / "ae", site, inputs)
        expected = set().union(*PHASES, {f"lane_{i}" for i in range(196)})
        if set(review) != expected:
            raise AssertionError(f"Unexpected network review: {list(review)}")
        accept_review(site, review)
        if solve_stale(private / "ae", site, inputs):
            raise AssertionError("Unsettled network")
    for folder, selected in (("registry", inputs[1]), ("snapshots", inputs[3])):
        for file in (site / ".ae-world" / folder).glob("*.json"):
            if file.stem != selected:
                file.unlink()
    print(f"200-road fixture in {monotonic() - begin:.2f} s", flush=True)
