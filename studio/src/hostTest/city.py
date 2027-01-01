"""Prepare the shared city for offscreen profile checks in a private site."""

from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "tests"))
from city_check import start
from fixture_java import fixture_runtime
from proof import terrain


if __name__ == "__main__":
    runtime, fixture, site = map(Path, sys.argv[1:])
    with fixture_runtime(runtime) as private:
        inputs, _ = start(private, fixture, site, terrain.capture("city", (192, 128)))
    # Studio chooses a local capture from the site. Leave only the city's registry and snapshot.
    for folder, selected in (("registry", inputs[1]), ("snapshots", inputs[3])):
        for file in (site / ".ae-world" / folder).glob("*.json"):
            if file.stem != selected:
                file.unlink()
    (site / "roads/roads.ae").write_text("# Roads\n")
