"""Plan the contract's type examples with an installed offline fixture and its captures."""

import argparse
import json
from pathlib import Path
import shutil
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[2]


def examples():
    """Use the published examples themselves, even after the library supplies the same names."""
    page = (ROOT / "docs/types.md").read_text(encoding="utf-8")
    section = page.split("## Type examples", 1)[1]
    design = section.split("```ae\n", 1)[1].split("```", 1)[0]
    names = [line.split()[1] for line in design.splitlines() if line.startswith("road_type ")]
    required = {
        "std_path", "std_lane", "std_street", "std_avenue", "std_freeway", "std_ramp",
        "towpath", "parade", "skywalk",
    }
    if not required.issubset(names) or len(set(names)) != len(names):
        raise AssertionError(f"Expected all nine distinct example types, got {names}")
    return design.replace("road_type ", "road_type example_")


def prepare(source, site):
    """Keep the fixture's lock and captures, with no other design elements or saved plans."""
    for name in ("site.ae", "ae.lock"):
        shutil.copyfile(source / name, site / name)
    for name in ("components", "libraries", "registry", "snapshots"):
        directory = source / ".ae" / name
        if directory.is_dir():
            shutil.copytree(directory, site / ".ae" / name)
    (site / "settings.ae").write_text(
        "settings roadways { drive_on = left max_fill = 0 max_cut = 8 }\n", encoding="utf-8"
    )
    (site / "types.ae").write_text(examples(), encoding="utf-8")


def plan(args, site):
    """The Engine can finish a plan with blocking findings, so check the events too."""
    result = subprocess.run(
        [
            args.ae, "--json", "plan", "--registry", args.registry, "--snapshot", args.snapshot,
        ],
        cwd=site,
        capture_output=True,
        text=True,
        timeout=120,
        check=False,
    )
    events = [json.loads(line) for line in result.stdout.splitlines()]
    if result.returncode or not events or events[-1].get("event") != "finished":
        raise AssertionError(f"{result.stdout}\n{result.stderr}")
    if events[-1].get("findings") != [] or any(e.get("event") == "finding" for e in events):
        raise AssertionError(result.stdout)
    print("The road type examples and Roadways settings planned without findings.")


def capture_id(site, subdirectory, selected):
    """The fresh fixture has one capture of each kind. A larger site can name its own."""
    if selected is not None:
        return selected
    files = list((site / ".ae" / subdirectory).glob("*.json"))
    if len(files) != 1:
        raise ValueError(f"Expected one capture in {subdirectory}, got {len(files)}")
    return files[0].stem


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ae", type=Path, required=True, help="Engine launcher")
    parser.add_argument("--site", type=Path, required=True, help="Installed offline site")
    parser.add_argument("--registry", help="Stored registry id if the site has several")
    parser.add_argument("--snapshot", help="Stored snapshot id if the site has several")
    args = parser.parse_args()
    args.ae = args.ae.resolve()
    args.registry = capture_id(args.site, "registry", args.registry)
    args.snapshot = capture_id(args.site, "snapshots", args.snapshot)
    with tempfile.TemporaryDirectory(prefix="roadways-types-") as directory:
        site = Path(directory)
        prepare(args.site, site)
        plan(args, site)


if __name__ == "__main__":
    main()
