"""Validate the runtime and component pins before the fixture invokes the Engine."""

import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
PIN = json.loads((ROOT / "gradle/engine-runtime.json").read_text())
PACK = Path("packs/vanilla-1.20.1/vanilla-1.20.1.jar")
MODULES = {"cli", "engine", "extension-api", "authoring", "authoring-api", "world",
           "sync-protocol", "canonical-json", "lsp", "workspace", "serve", "logging"}

# Check the runtime each release was built with, separately from Roadways' runtime.
UPSTREAM_RUNTIME = {
    "revision": "3065746e057dc471004a91a263f7be1edbefc003",
    "studioInstaller": "432f16c983e017802e5fe69db145dae57859df51",
    "vanillaSha256": "c140e2966d51e5c839a7793946e91b021df1e9f60479a6660e48207b706a7160",
}
STAGED_RUNTIME = {
    "revision": "bea7cefe98e1d346822006459ff35d2e0f31daa5",
    "studioInstaller": "955228ff4b4622bcd0fbe687acabc3b75975df1e",
    "vanillaSha256": "a80982ac526205818f5a1d929ac1dec3c9989b12572639e6d25ddf4791e7068a",
}
INFRASTRUCTURE_020_RUNTIME = {
    "revision": "9fc6bcc4c27d2eb00dce095c9c89d367d05639c3",
    "studioInstaller": "5619299d5ec494436e0d146edff7afffd0b0ac14",
    "vanillaSha256": "a80982ac526205818f5a1d929ac1dec3c9989b12572639e6d25ddf4791e7068a",
}
INFRASTRUCTURE_021_RUNTIME = {
    "revision": "aff29fe0b7f03695c7cba5d930371386da4a4d7f",
    "studioInstaller": "4f32d4cf703a2e2b9cf94b9537d097405f6751ba",
    "vanillaSha256": "13cba815070d0e49ad291c589443926e22effddcc48fddb26148b53ec60a5ae2",
}
ROADWAYS_RUNTIME = {
    "revision": "f8d49c1d3e78d0ef5559b315f5ba276ad7aa51e2",
    "studioInstaller": "70cea4d737ca1450858ad6a9655bd3f93d9d8126",
    "vanillaSha256": "65e91612f7e385169cfa48fb2fcfd9f8131b1dcf76c4228b132e999ae33ffc48",
}
# Ordered module path, jar hashes and launcher hash from the pinned Studio candidate profile.
CANDIDATE_INVENTORY = "c0386f9b3345d637df8997caf51293305af4ce75244426b42731ad43f4681a3a"

# The published version selects the reviewed source, even if a local tag moves.
INFRASTRUCTURE_RELEASES = {
    "0.1.0": ("8ea78d4c19ad27d9d5f9a76cbfcbca053c876b83", "0.1.8"),
    "0.2.0": ("2f9892563c6e4d1a6a29624b3710e78030bf858c", "0.1.8"),
    "0.2.1": ("4d26b02e784a0b1f0198b6fc644fb9e36c49d8c2", "0.1.9"),
}

# The earlier staged build used Earthworks 0.1.6. Only this commit permits that pairing.
STAGED_INFRASTRUCTURE = "a33ab70f40b4c2c8a5487b1ba52af910494ab22f"
PREVIOUS_INFRASTRUCTURE = "77213ddba158668f3658fadb4893cc91a4b01f43"
CURRENT_INFRASTRUCTURE = "be5c63bad7e73dcf5521964288f9406cd7e67a46"
ROADWAYS_INFRASTRUCTURE = (PREVIOUS_INFRASTRUCTURE, CURRENT_INFRASTRUCTURE)

# These are the APIs declared by each pinned component's own manifest.
# A new dependency revision needs its own reviewed entry, even if its APIs stay the same.
COMPONENT_APIS = {
    ("earthworks", "0.1.8"): ("0.5.26", "0.2.12", "2.0.0"),
    ("earthworks", "0.1.9"): ("0.5.28", "0.2.19", "2.0.0"),
    ("urban_infrastructure", "0.1.0"): ("0.5.27", "0.2.12", "2.2.1"),
    ("urban_infrastructure", "0.2.0"): ("0.5.28", "0.2.19", "2.2.1"),
    ("urban_infrastructure", "0.2.1"): ("0.5.28", "0.2.19", "2.2.1"),
    ("urban_infrastructure", STAGED_INFRASTRUCTURE): ("0.5.27", "0.2.12", "2.2.1"),
    ("urban_infrastructure", PREVIOUS_INFRASTRUCTURE): ("0.5.28", "0.2.19", "2.2.1"),
    ("urban_infrastructure", CURRENT_INFRASTRUCTURE): ("0.5.28", "0.2.19", "2.2.1"),
}


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def infrastructure_version(pin):
    value = pin["urbanInfrastructure"]
    return "0.0.0-" + value[:8] if re.fullmatch("[0-9a-f]{40}", value) else value


def reviewed_infrastructure(version):
    """Return the reviewed source commit and the Earthworks version that belongs with it."""
    if re.fullmatch("[0-9a-f]{40}", version):
        if version not in (STAGED_INFRASTRUCTURE, *ROADWAYS_INFRASTRUCTURE):
            raise ValueError(f"Unknown Urban Infrastructure commit {version}")
        return version, "0.1.8"
    if version not in INFRASTRUCTURE_RELEASES:
        raise ValueError(f"Unknown Urban Infrastructure release {version}")
    return INFRASTRUCTURE_RELEASES[version]


def validate_pair(pin):
    version = pin["urbanInfrastructure"]
    _, earthworks = reviewed_infrastructure(version)
    if pin["earthworks"] != earthworks:
        raise ValueError(f"Urban Infrastructure {version} requires Earthworks {earthworks}")


def validate_roadways_runtime(pin):
    for key, value in ROADWAYS_RUNTIME.items():
        if pin[key] != value:
            raise ValueError(f"Unreviewed Roadways runtime {key}")
    if pin["path"] != ".config/assembly-studio/runtimes/" + pin["revision"]:
        raise ValueError("Runtime path and Engine revision disagree")


def validate_pin(pin, compiled):
    fields = {
        "revision": "[0-9a-f]{40}", "studioInstaller": "[0-9a-f]{40}",
        "urbanInfrastructure": r"[0-9a-f]{40}|[0-9]+\.[0-9]+\.[0-9]+",
        "vanillaSha256": "[0-9a-f]{64}",
        "earthworks": r"[0-9]+\.[0-9]+\.[0-9]+",
        "path": r"\.config/assembly-studio/runtimes/[0-9a-f]{40}",
    }
    if not isinstance(pin, dict) or pin.keys() != fields.keys():
        raise ValueError("Unexpected runtime pin fields")
    for key, pattern in fields.items():
        if not isinstance(pin[key], str) or not re.fullmatch(pattern, pin[key]):
            raise ValueError(f"Invalid runtime pin {key}")
    validate_roadways_runtime(pin)
    validate_pair(pin)
    infrastructure = infrastructure_version(pin)
    expected = [
        "org.assemblyengine:earthworks-authoring:" + pin["earthworks"],
        "org.assemblyengine:urban-infrastructure:" + infrastructure,
        "org.assemblyengine:urban-infrastructure-authoring:" + infrastructure,
    ]
    if sorted(compiled) != sorted(expected):
        raise ValueError(f"Expected the pinned dependencies {expected}, got {compiled}")


def candidate_inventory(record):
    fields = [record["launch"]["module_path"], record["runtime_sha256"], record["launcher_sha256"]]
    return hashlib.sha256(json.dumps(fields, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


def validate_runtime(runtime, pin=PIN):
    candidate = runtime / "candidate.json"
    is_candidate = candidate.exists()
    if is_candidate:
        record = json.loads(candidate.read_bytes())
        revision = record["source_revision"]
        modules = record["launch"]["module_path"]
        if not isinstance(modules, list) or any(path != "lib/" + Path(path).name for path in modules):
            raise ValueError("Invalid Engine module path")
        jars = [Path(path).name for path in modules]
    else:
        record = json.loads((runtime / ".installed").read_bytes())
        revision = record["revision"]
        jars = record["jars"]
    if revision != pin["revision"]:
        raise ValueError("Installed Engine revision differs from the pin")
    if is_candidate and candidate_inventory(record) != CANDIDATE_INVENTORY:
        raise ValueError("Engine candidate inventory differs from the reviewed Studio profile")
    hashes = record["runtime_sha256"]
    if (not isinstance(jars, list) or not isinstance(hashes, dict)
            or len(jars) != len(hashes) or set(jars) != hashes.keys()
            or not {name + ".jar" for name in MODULES} <= set(jars)):
        raise ValueError("Incomplete Engine jar inventory")
    if {p.name for p in (runtime / "lib").glob("*.jar")} != set(jars):
        raise ValueError("Unexpected Engine jar inventory")
    for name in jars:
        if (Path(name).name != name or not name.endswith(".jar")
                or sha(runtime / "lib" / name) != hashes[name]):
            raise ValueError(f"Invalid Engine jar {name}")
    for name in ("ae", "jdk/bin/java", "jdk/bin/javac"):
        if not (runtime / name).is_file() or not os.access(runtime / name, os.X_OK):
            raise ValueError(f"Missing executable {name}")
    if sha(runtime / "ae") != record["launcher_sha256"]:
        raise ValueError("Engine launcher differs from the installation record")
    pack = pin["vanillaSha256"]
    recorded_pack = record.get("vanilla_sha256", pack) if is_candidate else record["vanilla_sha256"]
    if sha(runtime / PACK) != pack or recorded_pack != pack:
        raise ValueError("Vanilla physics pack differs from the pin")
    return runtime / PACK


def validate_sources(engine, studio, infrastructure, pin=PIN):
    """Check the source revisions and their runtime agreement before provisioning."""
    version = pin["urbanInfrastructure"]
    source, earthworks = reviewed_infrastructure(version)
    upstream_earthworks = "0.1.6" if source == STAGED_INFRASTRUCTURE else earthworks
    if version != source:
        tag = f"refs/tags/v{version}^{{commit}}"
        tagged = subprocess.check_output(["git", "-C", infrastructure, "rev-parse", "--verify", tag], text=True)
        if tagged.strip() != source:
            raise ValueError(f"Urban Infrastructure tag v{version} differs from the reviewed commit")

    validate_pair(pin)

    for folder, key, expected in ((engine, "revision", pin["revision"]),
                                  (studio, "studioInstaller", pin["studioInstaller"]),
                                  (infrastructure, "urbanInfrastructure", source)):
        revision = subprocess.check_output(["git", "-C", folder, "rev-parse", "HEAD"], text=True)
        if revision.strip() != expected:
            raise ValueError(f"{folder} does not match {key}")
    installer = studio / "tools/engine-runtime/runtime-revision"
    if installer.read_text().strip() != pin["revision"]:
        raise ValueError("Studio installer points at a different Engine")
    upstream = json.loads((infrastructure / "gradle/engine-runtime.json").read_bytes())
    validate_roadways_runtime(pin)
    if version == "0.2.1":
        runtime = INFRASTRUCTURE_021_RUNTIME
    elif version == "0.2.0":
        runtime = INFRASTRUCTURE_020_RUNTIME
    elif source in ROADWAYS_INFRASTRUCTURE:
        runtime = STAGED_RUNTIME
    else:
        runtime = UPSTREAM_RUNTIME
    expected = {**runtime, "earthworks": upstream_earthworks,
                "path": str(Path(pin["path"]).with_name(runtime["revision"]))}
    if not isinstance(upstream, dict) or upstream.keys() != expected.keys():
        raise ValueError("Unexpected Urban Infrastructure runtime pin fields")
    for key, value in expected.items():
        if upstream[key] != value:
            raise ValueError(f"Urban Infrastructure disagrees on {key}")


def validate_version(archive, jar, version):
    manifest = archive.read("META-INF/MANIFEST.MF").decode().splitlines()
    versions = [line for line in manifest if line.startswith("Implementation-Version:")]
    if versions != ["Implementation-Version: " + version]:
        raise ValueError(f"Expected {jar.name} at {version}")


def validate_components(earthworks, infrastructure, authoring_jar, pin=PIN):
    """Check each installed component against the API levels of its pinned release."""
    components = [
        (earthworks, "earthworks", pin["earthworks"], pin["earthworks"]),
        (infrastructure, "urban_infrastructure", pin["urbanInfrastructure"], infrastructure_version(pin)),
    ]
    for jar, name, revision, version in components:
        if (name, revision) not in COMPONENT_APIS:
            raise ValueError(f"Unknown API levels for {name} at {revision}")
        extension, authoring, studio = COMPONENT_APIS[name, revision]
        with ZipFile(jar) as archive:
            validate_version(archive, jar, version)
            descriptor = json.loads(archive.read("component.json"))
            if descriptor["id"] != name:
                raise ValueError(f"Expected component {name} in {jar.name}")
            if descriptor["api"] != extension:
                raise ValueError(f"Extension API mismatch in {jar.name}")
            for part, api in (("authoring", authoring), ("studio", studio)):
                if descriptor[part]["api"] != api:
                    raise ValueError(f"{part} API mismatch in {jar.name}")

    with ZipFile(authoring_jar) as archive:
        validate_version(archive, authoring_jar, infrastructure_version(pin))
    with ZipFile(infrastructure) as archive:
        if archive.read("META-INF/assembly/authoring.jar") != authoring_jar.read_bytes():
            raise ValueError("Urban Infrastructure authoring jar differs from the embedded jar")


if __name__ == "__main__":
    try:
        validate_pin(PIN, sys.argv[2:])
        validate_runtime(Path(sys.argv[1]))
    except (OSError, ValueError, KeyError) as error:
        raise SystemExit(f"{error}. See Provision the Engine runtime in docs/reference.md.") from error
    print("Validated Engine", PIN["revision"])
