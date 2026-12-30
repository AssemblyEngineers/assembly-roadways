"""Install a private offline site and exercise the worker, planner and ownership index."""

import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

from ae import ReviewRefused, accept, checked_review, plan, run, solve_stale, solved_payload
from capture import flat_ground, planned_cells, replay_with_tick, save
from fixture_java import fixture_runtime, java_environment, offline_host
from runtime import ROOT, sha, validate_components, validate_runtime

FIXTURE = ROOT / "fixture"
MARKER = ".roadways-fixture"


def add(ae, site, jars, expect=0):
    files = [part for jar in jars for part in ("--file", jar)]
    return run(ae, site, "component", "add", *files, expect=expect)[-1]


def install(runtime, target, earthworks, infrastructure, roadways, marker):
    validate_components(earthworks, infrastructure)
    jars = {"vanilla_1_20_1": validate_runtime(runtime), "earthworks": earthworks,
            "urban_infrastructure": infrastructure, "roadways": roadways,
            "roadways_fixture": marker}
    target.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=target.parent) as folder, fixture_runtime(runtime) as private:
        site = Path(folder) / "site"
        site.mkdir()
        shutil.copyfile(FIXTURE / "site.ae", site / "site.ae")
        event = add(private / "ae", site, jars.values())
        lock = json.loads((site / "ae.lock").read_bytes())
        expected = {name: "sha256:" + sha(jar) for name, jar in jars.items()}
        if event["event"] != "finished" or lock["components"] != expected:
            raise AssertionError(event)
        if "urban_infrastructure" not in lock["libraries"]:
            raise AssertionError("Missing Urban Infrastructure type library")
        registry, snapshot = flat_ground(site)
        empty = plan(private / "ae", site, ("--registry", registry, "--snapshot", snapshot))
        if planned_cells(empty):
            raise AssertionError("The empty fixture wrote cells")
        design = site / "site.ae"
        design.write_text(design.read_text().replace('"roadways"]', '"roadways", "roadways_fixture"]'))
        for name in ("first.ae", "second.ae"):
            shutil.copyfile(FIXTURE / name, site / name)
        (site / MARKER).touch()
        if (target.is_symlink() or (target / MARKER).is_symlink()
                or (target.exists() and not (target / MARKER).is_file())):
            raise ValueError(f"Refusing to replace {target}")
        previous = Path(folder) / "previous"
        if target.exists():
            target.rename(previous)
        try:
            site.rename(target)
        except OSError:
            if previous.exists():
                previous.rename(target)
            raise
    print("Installed fixture", target)


def verify_allow_list(runtime, site, forbidden):
    lock = json.loads((site / "ae.lock").read_bytes())
    jars = [site / ".ae/components" / (fingerprint[7:] + ".jar")
            for name, fingerprint in lock["components"].items() if name != "roadways_fixture"]
    with tempfile.TemporaryDirectory() as folder:
        trial = Path(folder)
        shutil.copyfile(site / "site.ae", trial / "site.ae")
        event = add(runtime / "ae", trial, [*jars, forbidden], expect=1)
        finding, = event["findings"]
        if (finding["code"] != "AE8006" or finding["cause"] != "unlisted_class"
                or finding["name"] != "roadways_fixture" or "java.lang.System" not in finding["message"]
                or (trial / "ae.lock").exists()):
            raise AssertionError(event)
    print("Loader refused the forbidden marker", finding["message"])


def verify(runtime, target, forbidden):
    validate_runtime(runtime)
    with fixture_runtime(runtime) as private:
        verify_site(private, target, forbidden)


def verify_site(runtime, target, forbidden):
    verify_allow_list(runtime, target, forbidden)
    with tempfile.TemporaryDirectory() as folder:
        site = Path(folder).resolve() / "site"
        shutil.copytree(target, site)
        registry, = (file.stem for file in (site / ".ae/registry").glob("*.json"))
        snapshot, = (file.stem for file in (site / ".ae/snapshots").glob("*.json"))
        verify_guarded_review(runtime, site, registry, snapshot)
        verify_partial_plan(runtime, site, registry, snapshot)
        inputs = ("--registry", registry, "--snapshot", snapshot)
        ae = runtime / "ae"
        pending = run(ae, site, "plan", *inputs, expect=1)[-1]
        findings = sorted((f["name"], f["code"], f["cause"]) for f in pending["findings"])
        if findings != [(name, "AE3005", "absent") for name in ("first", "second")]:
            raise AssertionError(pending)
        answers = solve_stale(ae, site, inputs)
        if answers.keys() != {"first", "second"}:
            raise AssertionError(answers)
        for name, answer in answers.items():
            accept(site, answer, name, "survey")
            if solved_payload(site, name, "survey") != b"\x01\x00":
                raise AssertionError("A fresh marker reported ownership")

        built = plan(ae, site, inputs)
        cells = planned_cells(built)
        expected = [
            {"at": [x, -60, 4], "kind": "write",
             "from": {"block": "minecraft:air", "properties": {}},
             "to": {"block": "minecraft:stone", "properties": {}},
             "owner": {"element": name, "role": "roadways_fixture:stone"}}
            for x, name in ((3, "first"), (4, "second"))
        ]
        if cells != expected:
            raise AssertionError(cells)
        verify_reused_plan(runtime, site, snapshot, built)
        later, receipt = build_snapshot(runtime, site, snapshot, built)
        verify_timing(site, receipt, later, 0)
        check = run(ae, site, "check", receipt, "--snapshot", later)[-1]
        if check["verdict"] != "landed":
            raise AssertionError(check)
        drift = run(ae, site, "index", "diff", "--snapshot", later)[-1]
        if drift["verdict"] != "agrees":
            raise AssertionError(drift)
        wrong = run(ae, site, "check", receipt, "--snapshot", snapshot)[-1]
        if wrong["verdict"] != "differs":
            raise AssertionError(wrong)

        inputs = ("--registry", registry, "--snapshot", later)
        for name, neighbor in (("second", "first"), ("first", "second")):
            result = run(ae, site, "solve", name, "--component", "roadways_fixture",
                         "--solver", "survey", *inputs)[-1]["result"]
            accept(site, result, name, "survey")
            payload = solved_payload(site, name, "survey")
            if payload != b"\x01\x01" + neighbor.encode("ascii"):
                raise AssertionError(f"Unexpected ownership answer for {name}: {payload}")
        settled = run(ae, site, "plan", *inputs)[-1]
        findings = sorted((f["name"], f["code"], f["cause"]) for f in settled["findings"])
        if findings != [(name, "AE5007", "nothing_written") for name in ("first", "second")]:
            raise AssertionError(settled)
        if any(c["kind"] == "write" for c in planned_cells(site / settled["path"])):
            raise AssertionError("The built markers wrote again")
        if solve_stale(ae, site, inputs):
            raise AssertionError("The built markers did not settle")
        print("Two markers built, checked and solved again with their builders and own blocks")


def verify_guarded_review(runtime, site, registry, snapshot):
    """Check a single survey and a stale review that also includes an ordinary marker."""
    with tempfile.TemporaryDirectory() as folder:
        copy = Path(folder).resolve() / "site"
        shutil.copytree(site, copy)
        (copy / "first.ae").write_text(
            "fixture_marker first { points = [[3, -60, 4], [4, -60, 4], [3, -61, 4]] }\n")
        inputs = ("--registry", registry, "--snapshot", snapshot)
        ae = runtime / "ae"
        single = run(ae, copy, "solve", "first", "--component", "roadways_fixture",
                     "--solver", "survey", *inputs)[-1]["result"]
        if single["edit"]["documentChanges"][-1]["kind"] != "solveGuard":
            raise AssertionError(single)
        checked_review(ae, copy, inputs, [single])

        offers = run(ae, copy, "solve", "--stale", *inputs)[-1]["review"]
        if len(offers) != 2 or any(o["edit"]["documentChanges"][-1]["kind"] != "solveGuard" for o in offers):
            raise AssertionError(offers)
        for incomplete in (offers[:1], offers[::-1]):
            try:
                checked_review(ae, copy, inputs, incomplete)
            except ReviewRefused:
                pass
            else:
                raise AssertionError("Accepted an incomplete or reordered stale review")

        answers = solve_stale(ae, copy, inputs)
        if list(answers) != ["first", "second"]:
            raise AssertionError(answers)
        for name, offer in answers.items():
            accept(copy, offer, name, "survey")
        cells = planned_cells(plan(ae, copy, inputs))
        if [(c["at"], c["kind"]) for c in cells] != [
                ([3, -61, 4], "clear"), ([3, -60, 4], "write"), ([4, -60, 4], "write")]:
            raise AssertionError(cells)
    print("Checked a guarded survey and the complete stale review, including the ordinary marker")


def verify_partial_plan(runtime, site, registry, snapshot):
    """Reuse a plan that warns about the first marker and writes only the second."""
    with tempfile.TemporaryDirectory() as folder:
        copy = Path(folder).resolve() / "site"
        shutil.copytree(site, copy)
        captures = copy / ".ae/snapshots"
        data = json.loads((captures / (snapshot + ".json")).read_bytes())
        # Put stone at the first marker, 3 cells into row 4 on the first air layer.
        runs = data["chunks"][0]["runs"]
        offset = 4 * 16 + 3
        runs[-2:] = [2, offset, 0, 1, 2, runs[-1] - offset - 1]
        partial = save(captures, data)
        inputs = ("--registry", registry, "--snapshot", partial)
        ae = runtime / "ae"
        for name, answer in solve_stale(ae, copy, inputs).items():
            accept(copy, answer, name, "survey")
        event = run(ae, copy, "plan", *inputs)[-1]
        findings = [(f["name"], f["code"], f["cause"]) for f in event["findings"]]
        if event["event"] != "finished" or findings != [("first", "AE5007", "nothing_written")]:
            raise AssertionError(event)
        built = copy / event["path"]
        writes = [cell["owner"]["element"] for cell in planned_cells(built) if cell["kind"] == "write"]
        if writes != ["second"]:
            raise AssertionError(writes)

        data["tick"] = 100
        newer = save(captures, data)
        later, receipt = build_snapshot(runtime, copy, newer, built)
        verify_timing(copy, receipt, later, 100)
        check = run(ae, copy, "check", receipt, "--snapshot", later)[-1]
        if check["verdict"] != "landed":
            raise AssertionError(check)
        print("Reused a partial marker plan with AE5007 and checked the second marker")


def verify_timing(site, receipt, later, tick):
    """The request expires 600 ticks after submission and the next capture follows completion."""
    directory = site / "receipts" / receipt
    request = json.loads((directory / "request.json").read_bytes())
    result = json.loads((directory / "receipt.json").read_bytes())["result"]
    snapshot = json.loads((site / ".ae/snapshots" / (later + ".json")).read_bytes())
    if (request["not_after_tick"], result["finished_tick"], snapshot["tick"]) != (
            tick + 600, tick, tick + 1):
        raise AssertionError("Receipt and snapshot ticks disagree")


def verify_reused_plan(runtime, site, snapshot, built):
    """Keep a later capture's tick and background when the Engine reuses an earlier plan."""
    with tempfile.TemporaryDirectory() as folder:
        copy = Path(folder).resolve() / "site"
        shutil.copytree(site, copy)
        captures = copy / ".ae/snapshots"
        data = json.loads((captures / (snapshot + ".json")).read_bytes())
        data["tick"] = 800
        # Raise stone by one block under a corner, away from both markers.
        data["chunks"][0]["runs"][:4] = [0, 257, 1, 767]
        newer = save(captures, data)
        later, receipt = build_snapshot(runtime, copy, newer, copy / built.relative_to(site))
        verify_timing(copy, receipt, later, 800)
        after = json.loads((captures / (later + ".json")).read_bytes())
        if after["chunks"][0]["runs"][:4] != [0, 257, 1, 767]:
            raise AssertionError("Replaying a reused plan lost the later background")
        check = run(runtime / "ae", copy, "check", receipt, "--snapshot", later)[-1]
        if check["verdict"] != "landed":
            raise AssertionError(check)
        print("Reused the same plan on a later capture and checked the new receipt")


def build_snapshot(runtime, site, snapshot, plan_path):
    """Reproduce an unstaged plan in the offline capture and merge its receipt."""
    if not (site / MARKER).is_file() or plan_path.parent != site / ".ae/plans":
        raise ValueError("Expected a plan of a private Roadways fixture")
    later, tick = replay_with_tick(site, snapshot, plan_path, runtime / "ae")
    command = [runtime / "jdk/bin/java", "--class-path", str(runtime / "lib/*"),
               ROOT / "tests/OfflineIndex.java", site, plan_path.name, str(tick)]
    host = offline_host(runtime / "ae")
    if host is None:
        result = subprocess.run(command, env=java_environment(), check=True,
                                capture_output=True, text=True, timeout=120)
    else:
        result = host.run(command, site, ("OfflineIndex", plan_path.name, str(tick)), timeout=120)
        result.check_returncode()
    return later, result.stdout.strip()


if __name__ == "__main__":
    command = {"install": install, "verify": verify}[sys.argv[1]]
    command(*map(Path, sys.argv[2:]))
