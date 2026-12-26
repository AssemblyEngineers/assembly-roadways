"""Plan the type examples and bind the midblock crossing with the installed Engine."""

import argparse
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
from threading import Timer


ROOT = Path(__file__).resolve().parents[2]


def check_library(site):
    """Check the installed library against the sources and the published type examples."""
    lock = json.loads((site / "ae.lock").read_text(encoding="utf-8"))
    digest = lock["libraries"]["roadways"].removeprefix("sha256:")
    installed = site / ".ae/libraries" / digest
    sources = ROOT / "library"
    for path in ("library.json", "roads.ae", "data/kits/plain.aekit"):
        if (installed / path).read_bytes() != (sources / path).read_bytes():
            raise AssertionError(f"The locked Roadways library differs at {path}")

    definitions = (installed / "roads.ae").read_text(encoding="utf-8")
    published = example("Type examples").split("road_type towpath", 1)[0]
    if definitions != "# Roadways road types, version 1.\n" + published.rstrip() + "\n":
        raise AssertionError("The installed road types differ from docs/types.md")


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
        "std_path", "std_lane", "std_street", "std_avenue", "std_freeway", "std_ramp",
        "towpath", "parade", "skywalk",
    })
    junctions = types("Junction type examples", "junction_type", {
        "std_crossing", "std_signals", "std_roundabout", "std_crosswalk",
        "fountain_square", "raised_crossing",
    })
    return roads + "\n" + junctions


def crossing(site):
    """Add the published road and junction to the same site for binding and a future solve."""
    design = example("Junction").replace("type = std_", "type = example_std_")
    (site / "meeting.ae").write_text(design, encoding="utf-8")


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


def inspect(ae, site):
    """Without world selectors the Engine binds the design and checks its reads."""
    with subprocess.Popen([ae, "serve"], cwd=site, stdin=subprocess.PIPE,
                          stdout=subprocess.PIPE) as server:
        timeout = Timer(60, server.kill)
        timeout.start()
        try:
            request(server, "initialize", {
                "processId": None, "rootUri": site.as_uri(), "capabilities": {},
            }, 1)
            request(server, "initialized", {})
            results = {}
            for number, (path, kind, name) in enumerate([
                ("meeting.ae", "road", "mill_lane"),
                ("meeting.ae", "junction", "mill_crossing"),
                ("types.ae", "junction_type", "example_std_crosswalk"),
            ], start=2):
                lines = (site / path).read_text(encoding="utf-8").splitlines()
                line = lines.index(f"{kind} {name} {{")
                result = request(server, "ae/workspace/members", {
                    "path": path, "start": {"line": line, "character": 0},
                }, number)
                if result["stale"] or result["element"] != {
                    "component": "roadways", "kind": kind, "name": name,
                }:
                    raise AssertionError(result)
                results[kind] = result
            request(server, "shutdown", {}, 5)
            request(server, "exit", {})
            if server.wait() != 0:
                raise AssertionError("ae serve failed")
        finally:
            timeout.cancel()
            if server.poll() is None:
                server.kill()

    values = {m["name"]: m["value"] for m in results["junction"]["members"]}
    if (values["roads"] != ["mill_lane"] or values["at"] != [7, -61, 7]
            or values["type"] != "example_std_crosswalk" or "solved" in values):
        raise AssertionError(values)
    print("The road, junction and junction type bound without diagnostics in ae serve.")
    return results


def plan(args, site, crossing_pending=False):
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
    expected = (1, "refused") if crossing_pending else (0, "finished")
    if not events or (result.returncode, events[-1].get("event")) != expected:
        raise AssertionError(f"{result.stdout}\n{result.stderr}")
    findings = events[-1]["findings"]
    if crossing_pending:
        expected = {("mill_lane", "AE3005", "absent"), ("mill_crossing", "AE3003", "dependency")}
        actual = {(f["name"], f["code"], f["cause"]) for f in findings}
        if (actual != expected or len(findings) != len(expected)
                or events[-1].get("reason") != "needs_solve"):
            raise AssertionError(result.stdout)
        print("The road needs a solve (AE3005) and its junction waits for it (AE3003).")
        return
    if findings or any(e.get("event") == "finding" for e in events):
        raise AssertionError(result.stdout)
    print("All road and junction type examples and Roadways settings planned without findings.")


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
        check_library(site)
        plan(args, site)
        crossing(site)
        inspect(args.ae, site)
        plan(args, site, crossing_pending=True)


if __name__ == "__main__":
    main()
