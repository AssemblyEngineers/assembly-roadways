"""Check the type examples and bind both crossings with the installed Engine."""

import argparse
import json
from pathlib import Path
import sys
import shutil
import subprocess
import tempfile
from threading import Timer

from plans import check_plans


ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tests"))
from ae import local
from fixture import copy_headers
from fixture_java import engine_environment
TURN_COUNTS = {
    "std_diamond": 4, "std_half_diamond": 2, "std_trumpet": 4, "std_partial_clover": 6,
    "std_clover": 8, "std_stack": 8, "std_turbine": 8, "one_exit": 1, "five_turns": 5,
    "town_access": 3,
}


def check_library(site):
    """Check the installed library against the sources and the published type examples."""
    lock = json.loads((site / "world.lock").read_text(encoding="utf-8"))
    digest = lock["libraries"]["roadways"].removeprefix("sha256:")
    installed = site / ".ae-world/libraries" / digest
    sources = ROOT / "library"
    for path in ("library.json", "roads.ae", "junctions.ae", "interchanges.ae", "data/kits/plain.aekit"):
        if (installed / path).read_bytes() != (sources / path).read_bytes():
            raise AssertionError(f"The locked Roadways library differs at {path}")

    definitions = (installed / "roads.ae").read_text(encoding="utf-8")
    published = example("Type examples").split("road_type towpath", 1)[0]
    if definitions != "# Roadways road types, version 2.\n" + published.rstrip() + "\n":
        raise AssertionError("The installed road types differ from docs/types.md")

    definitions = (installed / "junctions.ae").read_text(encoding="utf-8")
    published = example("Junction type examples")
    shipped = [block for block in published.split("\n\n")
               if block.split()[1] in {"std_crossing", "std_signals", "std_roundabout", "std_crosswalk"}]
    if definitions != "# Roadways junction types, version 1.\n" + "\n\n".join(shipped) + "\n":
        raise AssertionError("The installed junction types differ from docs/types.md")

    definitions = (installed / "interchanges.ae").read_text(encoding="utf-8")
    published = example("Interchange type examples")
    shipped = [block for block in published.split("\n\n") if block.startswith("interchange_type std_")]
    if definitions != "# Roadways interchange types, version 2.\n" + "\n\n".join(shipped) + "\n":
        raise AssertionError("The installed interchange types differ from docs/types.md")


def example(heading):
    page = (ROOT / "docs/types.md").read_text(encoding="utf-8")
    section = page.split(f"## {heading}\n", 1)[1]
    return section.split("```ae\n", 1)[1].split("```", 1)[0]


def types(heading, kind, required):
    """Keep the published definitions even after the library supplies the same names."""
    design = example(heading)
    names = [line.split()[1] for line in design.splitlines() if line.startswith(kind + " ")]
    if not required.issubset(names) or len(set(names)) != len(names):
        raise AssertionError(f"Expected distinct {kind} examples including {required}, got {names}")
    return design.replace(kind + " ", kind + " example_")


def examples():
    roads = types("Type examples", "road_type", {
        "std_path", "std_lane", "std_street", "std_bridge_street", "std_avenue", "std_freeway", "std_ramp",
        "std_fixture_street", "std_fixture_bridge_street",
        "towpath", "parade", "skywalk", "broad_bend",
    })
    junctions = types("Junction type examples", "junction_type", {
        "std_crossing", "std_signals", "std_roundabout", "std_crosswalk",
        "fountain_square", "raised_crossing",
    })
    interchanges = types("Interchange type examples", "interchange_type", set(TURN_COUNTS) - {"town_access"})
    town = types("A partial interchange with three turns", "interchange_type", {"town_access"})
    interchanges += "\n" + town
    return roads + "\n" + junctions + "\n" + interchanges


def crossings(site):
    """Add both published crossings to the same site with their example types."""
    meeting = example("Junction").replace(" = std_", " = example_std_")
    (site / "roads" / "meeting.ae").write_text(meeting, encoding="utf-8")
    (site / "roads" / "interchange.ae").write_text(example("Interchange"), encoding="utf-8")


def prepare(source, site):
    """Keep the fixture's lock and captures, with no other design elements or saved plans."""
    copy_headers(source, site)
    shutil.copyfile(source / "world.lock", site / "world.lock")
    for name in ("components", "libraries", "registry", "snapshots"):
        directory = source / ".ae-world" / name
        if directory.is_dir():
            shutil.copytree(directory, site / ".ae-world" / name)
    (site / "roads" / "settings.ae").write_text(
        "settings roadways { drive_on = left max_fill = 0 max_cut = 8 }\n", encoding="utf-8"
    )
    (site / "roads" / "types.ae").write_text(examples(), encoding="utf-8")


def request(server, method, params, number=None):
    """Check diagnostics sent before the editor's reply."""
    message = {"jsonrpc": "2.0", "method": method, "params": params}
    if number is not None:
        message["id"] = number
    body = json.dumps(message).encode()
    server.stdin.write(f"Content-Length: {len(body)}\r\n\r\n".encode() + body)
    server.stdin.flush()
    if number is None:
        return

    while True:
        header = server.stdout.readline()
        if not header.startswith(b"Content-Length: ") or server.stdout.readline() != b"\r\n":
            raise AssertionError(f"Invalid ae serve response to {method}: {header}")
        reply = json.loads(server.stdout.read(int(header.split(b":")[1])))
        if reply.get("method") == "textDocument/publishDiagnostics":
            if reply["params"]["diagnostics"]:
                raise AssertionError(reply)
        elif reply.get("id") == number and "result" in reply:
            return reply["result"]
        else:
            raise AssertionError(reply)


def inspect(ae, site, subjects):
    """Without world selectors the Engine binds the design and checks its reads."""
    with subprocess.Popen([ae, "serve"], cwd=site, env=engine_environment(),
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE) as server:
        timeout = Timer(60, server.kill)
        timeout.start()
        try:
            world = json.loads((site / ".ae-world/format.json").read_bytes())["world"]
            request(server, "initialize", {
                "processId": None, "rootUri": site.as_uri(), "capabilities": {},
                "initializationOptions": {"ae": {"worldFormat": 2, "assembly": "roads",
                                                 "world": world}},
            }, 1)
            request(server, "initialized", {})
            results = {}
            for number, (path, kind, name) in enumerate(subjects, start=2):
                lines = (site / "roads" / path).read_text(encoding="utf-8").splitlines()
                line = lines.index(f"{kind} {name} {{")
                result = request(server, "ae/workspace/members", {
                    "path": "roads/" + path, "start": {"line": line, "character": 0},
                }, number)
                if result["stale"] or result["element"] != {
                    "component": "roadways", "kind": kind, "name": "roads." + name,
                }:
                    raise AssertionError(result)
                results[name] = result
            request(server, "shutdown", {}, len(subjects) + 2)
            request(server, "exit", {})
            if server.wait() != 0:
                raise AssertionError("ae serve failed")
        finally:
            timeout.cancel()
            if server.poll() is None:
                server.kill()

    return results


def check_crossings(ae, site):
    subjects = [
        ("meeting.ae", "road", "mill_lane"),
        ("meeting.ae", "junction", "mill_crossing"),
        ("types.ae", "junction_type", "example_std_crosswalk"),
        ("interchange.ae", "road", "route_3"),
        ("interchange.ae", "road", "mill_road"),
        ("types.ae", "road_type", "example_std_street"),
        ("types.ae", "road_type", "example_std_lane"),
        ("types.ae", "road_type", "example_std_ramp"),
        ("interchange.ae", "interchange", "valley"),
    ]
    subjects.extend(("types.ae", "interchange_type", "example_" + name) for name in TURN_COUNTS)
    results = inspect(ae, site, subjects)
    values = {m["name"]: m["value"] for m in results["mill_crossing"]["members"]}
    if (values["roads"] != ["mill_lane"] or values["at"] != [7, -61, 7]
            or values["type"] != "example_std_crosswalk" or "solved" in values):
        raise AssertionError(values)
    values = {m["name"]: m["value"] for m in results["valley"]["members"]}
    if (values["roads"] != ["route_3", "mill_road"] or values["at"] != [7, -61, 7]
            or values["type"] != "std_diamond" or values["ramp"] != "std_ramp"
            or "solved" in values):
        raise AssertionError(values)
    for name, count in TURN_COUNTS.items():
        turns = results["example_" + name]["members"][0]["value"]
        directions = {(t["from"], t["depart"], t["to"], t["arrive"]) for t in turns}
        if (len(turns) != count or len(directions) != count
                or any(t["from"] == t["to"] for t in turns)):
            raise AssertionError(f"{name} needs {count} distinct directed turns: {turns}")
    print("The roads, crossings and referenced types bound without diagnostics in ae serve.")
    return results


def check_detachment(ae, site):
    """Removing follows alone leaves the turn name and the written line intact."""
    path = site / "roads" / "ramp.ae"
    design = """road valley_first_right {
  line = [[0, -53, 7], [7, -53, 7], [14, -53, 10]]
  radius = [16]
  width = 7
  type = std_ramp
  follows = valley
  move = first_right
}
"""
    subjects = [("ramp.ae", "road", "valley_first_right")]
    path.write_text(design, encoding="utf-8")
    attached = inspect(ae, site, subjects)["valley_first_right"]
    path.write_text(design.replace("  follows = valley\n", ""), encoding="utf-8")
    detached = inspect(ae, site, subjects)["valley_first_right"]

    values = {m["name"]: m["value"] for m in attached["members"]}
    if values["follows"] != "valley" or values["move"] != "first_right":
        raise AssertionError(values)
    values["follows"] = None
    if {m["name"]: m["value"] for m in detached["members"]} != values:
        raise AssertionError(detached)
    print("The ramp bound before and after deleting only follows in ae serve.")


def check_requests(ae, site):
    """Bind both the request and the empty list left by the reviewed member edit."""
    requested = example("Ramp requests and names")
    consumed = requested.replace("interchange valley", "interchange consumed").replace(
        "[{ move = first_right road = valley_1_right }]", "[]"
    )
    path = site / "roads" / "interchange.ae"
    roads = path.read_text(encoding="utf-8").split("interchange valley", 1)[0]
    path.write_text(roads + requested + "\n" + consumed, encoding="utf-8")
    subjects = [("interchange.ae", "interchange", name) for name in ("valley", "consumed")]
    results = inspect(ae, site, subjects)
    for name, expected in [("valley", [{"move": "first_right", "road": "valley_1_right"}]),
                           ("consumed", [])]:
        values = {m["name"]: m["value"] for m in results[name]["members"]}
        if values["requests"] != expected:
            raise AssertionError(values)
    print("The explicit ramp request and the empty record list bound in ae serve.")


def plan(args, site, crossings_pending=False):
    """The Engine can finish a plan with blocking findings, so check the events too."""
    result = subprocess.run(
        [
            args.ae, "--json", "plan", "--assembly", "roads", "--registry", args.registry, "--snapshot", args.snapshot,
        ],
        cwd=site,
        env=engine_environment(),
        capture_output=True,
        text=True,
        timeout=120,
        check=False,
    )
    events = [json.loads(line) for line in result.stdout.splitlines()]
    expected = (1, "refused") if crossings_pending else (0, "finished")
    if not events or (result.returncode, events[-1].get("event")) != expected:
        raise AssertionError(f"{result.stdout}\n{result.stderr}")
    findings = events[-1]["findings"]
    if crossings_pending:
        expected = {
            ("mill_lane", "AE3005", "absent"), ("mill_crossing", "AE3003", "dependency"),
            ("route_3", "AE3005", "absent"), ("mill_road", "AE3005", "absent"),
            ("valley", "AE3003", "dependency"),
        }
        actual = {(local(f["name"]), f["code"], f["cause"]) for f in findings}
        if (actual != expected or len(findings) != len(expected)
                or events[-1].get("reason") != "needs_solve"):
            raise AssertionError(result.stdout)
        print("The roads need solves (AE3005) and both crossings wait for them (AE3003).")
        return
    if findings or any(e.get("event") == "finding" for e in events):
        raise AssertionError(result.stdout)
    print("All road, junction and interchange types and Roadways settings planned without findings.")


def capture_id(site, subdirectory, selected):
    """The fresh fixture has one capture of each kind. A larger world can name its own."""
    if selected is not None:
        return selected
    files = list((site / ".ae-world" / subdirectory).glob("*.json"))
    if len(files) != 1:
        raise ValueError(f"Expected one capture in {subdirectory}, got {len(files)}")
    return files[0].stem


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ae", type=Path, required=True, help="Engine launcher")
    parser.add_argument("--world", "--site", type=Path, required=True, help="Installed offline world")
    parser.add_argument("--registry", help="Stored registry id if the world has several")
    parser.add_argument("--snapshot", help="Stored snapshot id if the world has several")
    args = parser.parse_args()
    check_plans(ROOT / "docs/fixtures/v1")
    args.ae = args.ae.resolve()
    args.registry = capture_id(args.world, "registry", args.registry)
    args.snapshot = capture_id(args.world, "snapshots", args.snapshot)
    with tempfile.TemporaryDirectory(prefix="roadways-types-") as directory:
        site = Path(directory).resolve()
        prepare(args.world, site)
        check_library(site)
        plan(args, site)
        crossings(site)
        check_crossings(args.ae, site)
        plan(args, site, crossings_pending=True)
        check_requests(args.ae, site)
        check_detachment(args.ae, site)


if __name__ == "__main__":
    main()
