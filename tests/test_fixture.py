"""Exercise the offline harness without a runtime or network."""

import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from ae import accept_surveys, checked_review, fingerprint, publish, store_digest
from capture import flat_ground, replay, replay_with_tick, save
from runtime import (MODULES, PACK, PIN, candidate_inventory, infrastructure_version, sha, validate_components, validate_pin,
                     validate_runtime, validate_sources)


RELEASE = {**PIN, "earthworks": "0.1.8", "urbanInfrastructure": "0.1.0"}
RELEASE_020 = {**PIN, "earthworks": "0.1.8", "urbanInfrastructure": "0.2.0"}
RELEASE_021 = {**PIN, "earthworks": "0.1.9", "urbanInfrastructure": "0.2.1"}
STAGED = {**PIN, "earthworks": "0.1.8", "urbanInfrastructure": "a33ab70f40b4c2c8a5487b1ba52af910494ab22f"}
PREVIOUS = {**PIN, "earthworks": "0.1.8", "urbanInfrastructure": "77213ddba158668f3658fadb4893cc91a4b01f43"}
CURRENT = {**PIN, "earthworks": "0.1.8", "urbanInfrastructure": "be5c63bad7e73dcf5521964288f9406cd7e67a46"}
EARTHWORKS_REVIEWED = {
    "0.1.8": ("0.1.8", "0.5.26", "0.2.12", "2.0.0"),
    "0.1.9": ("0.1.9", "0.5.28", "0.2.19", "2.0.0"),
}
REVIEWED = {
    "0.2.0": ("0.2.0", "0.5.28", "0.2.19", "2.2.1"),
    "0.2.1": ("0.2.1", "0.5.28", "0.2.19", "2.2.1"),
    RELEASE["urbanInfrastructure"]: ("0.1.0", "0.5.27", "0.2.12", "2.2.1"),
    STAGED["urbanInfrastructure"]: ("0.0.0-a33ab70f", "0.5.27", "0.2.12", "2.2.1"),
    CURRENT["urbanInfrastructure"]: ("0.0.0-be5c63ba", "0.5.28", "0.2.19", "2.2.1"),
    PREVIOUS["urbanInfrastructure"]: ("0.0.0-77213ddb", "0.5.28", "0.2.19", "2.2.1"),
}


class Pins(unittest.TestCase):
    def test_each_installed_component_keeps_its_own_api_levels(self):
        with tempfile.TemporaryDirectory() as folder:
            earth = Path(folder) / "earthworks.jar"
            urban = Path(folder) / "urban-infrastructure.jar"
            library = Path(folder) / "urban-infrastructure-authoring.jar"

            def write_authoring(version):
                with ZipFile(library, "w") as jar:
                    jar.writestr("META-INF/MANIFEST.MF", f"Implementation-Version: {version}\n")

            def component(path, name, version, extension, authoring, studio):
                with ZipFile(path, "w") as jar:
                    if path == urban:
                        write_authoring(version)
                        jar.write(library, "META-INF/assembly/authoring.jar")
                    jar.writestr("META-INF/MANIFEST.MF", f"Implementation-Version: {version}\n")
                    jar.writestr("component.json", json.dumps({
                        "id": name, "api": extension, "authoring": {"api": authoring}, "studio": {"api": studio},
                    }))

            earth_pin = ("earthworks", *EARTHWORKS_REVIEWED[PIN["earthworks"]])
            urban_pin = ("urban_infrastructure", *REVIEWED[PIN["urbanInfrastructure"]])
            component(earth, *earth_pin)
            component(urban, *urban_pin)
            validate_components(earth, urban, library)
            write_authoring("0.0.0")
            with self.assertRaisesRegex(ValueError, "Expected urban-infrastructure-authoring.jar"):
                validate_components(earth, urban, library)
            write_authoring(urban_pin[1])
            with ZipFile(library, "a") as jar:
                jar.writestr("different.class", b"")
            with self.assertRaisesRegex(ValueError, "differs from the embedded jar"):
                validate_components(earth, urban, library)
            component(urban, *urban_pin)
            for path, pinned in ((earth, earth_pin), (urban, urban_pin)):
                for index, field in enumerate(("Expected component", "Expected", "Extension API",
                                               "authoring API", "studio API")):
                    with self.subTest(path=path, field=field):
                        wrong = list(pinned)
                        wrong[index] = ("other", "0.0.0", "0.5.25", "0.2.11", "2.2.0")[index]
                        component(path, *wrong)
                        with self.assertRaisesRegex(ValueError, field):
                            validate_components(earth, urban, library)
                component(path, *pinned)

            component(earth, "earthworks", *EARTHWORKS_REVIEWED[PREVIOUS["earthworks"]])
            component(urban, "urban_infrastructure", "0.0.0-77213ddb", "0.5.27", "0.2.12", "2.2.1")
            with self.assertRaisesRegex(ValueError, "Extension API mismatch"):
                validate_components(earth, urban, library, PREVIOUS)

            # A staged artifact uses eight characters, but its API entry requires the full commit.
            for pin in (RELEASE, STAGED, PREVIOUS, CURRENT, RELEASE_020, RELEASE_021):
                component(earth, "earthworks", *EARTHWORKS_REVIEWED[pin["earthworks"]])
                component(urban, "urban_infrastructure", *REVIEWED[pin["urbanInfrastructure"]])
                validate_components(earth, urban, library, pin)
            # The 0.2.1 release declares its own API levels, and its jar must agree with them.
            for index, field in ((2, "Extension API"), (3, "authoring API"), (4, "studio API")):
                with self.subTest(release="0.2.1", field=field):
                    wrong = ["urban_infrastructure", *REVIEWED["0.2.1"]]
                    wrong[index] = ("0.5.27", "0.2.12", "2.2.0")[index - 2]
                    component(urban, *wrong)
                    with self.assertRaisesRegex(ValueError, field):
                        validate_components(earth, urban, library, RELEASE_021)
            component(earth, *earth_pin)
            component(urban, *urban_pin)
            for other in ("0.1.1", "a33ab70f" + "0" * 32, "77213ddb" + "0" * 32, "be5c63ba" + "0" * 32):
                with self.assertRaisesRegex(ValueError, "Unknown API levels for urban_infrastructure"):
                    validate_components(earth, urban, library, {**PIN, "urbanInfrastructure": other})
            with self.assertRaisesRegex(ValueError, "Unknown API levels for earthworks"):
                validate_components(earth, urban, library, {**PIN, "earthworks": "0.1.5"})

    def test_installation_detects_changed_and_unlisted_jars(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / "lib").mkdir()
            jars = sorted(name + ".jar" for name in MODULES)
            for name in jars:
                (root / "lib" / name).write_bytes(name.encode())
            for name in ("ae", "jdk/bin/java", "jdk/bin/javac", PACK):
                file = root / name
                file.parent.mkdir(parents=True, exist_ok=True)
                file.write_bytes(b"fixture")
                file.chmod(0o700)
            pin = {**PIN, "vanillaSha256": sha(root / PACK)}
            record = {"revision": PIN["revision"], "jars": jars,
                      "runtime_sha256": {name: sha(root / "lib" / name) for name in jars},
                      "launcher_sha256": sha(root / "ae"), "vanilla_sha256": sha(root / PACK)}
            installed = root / ".installed"
            installed.write_text(json.dumps(record))
            self.assertEqual(validate_runtime(root, pin), root / PACK)
            installed.write_text(json.dumps({**record, "vanilla_sha256": None}))
            with self.assertRaisesRegex(ValueError, "physics pack"):
                validate_runtime(root, pin)
            installed.write_text(json.dumps(record))
            engine = root / "lib/engine.jar"
            engine.write_bytes(b"changed")
            with self.assertRaisesRegex(ValueError, "engine.jar"):
                validate_runtime(root, pin)
            engine.write_bytes(engine.name.encode())
            extra = root / "lib/unlisted.jar"
            extra.touch()
            with self.assertRaisesRegex(ValueError, "inventory"):
                validate_runtime(root, pin)
            extra.unlink()
            dependency = root / "lib/picocli-4.7.7.jar"
            dependency.write_bytes(b"dependency")
            modules = ["lib/" + name for name in jars] + ["lib/" + dependency.name]
            candidate = {
                "source_revision": record["revision"],
                "launch": {"module_path": modules},
                "runtime_sha256": {**record["runtime_sha256"], dependency.name: sha(dependency)},
                "launcher_sha256": record["launcher_sha256"],
            }
            path = root / "candidate.json"
            path.write_text(json.dumps(candidate))
            with self.assertRaisesRegex(ValueError, "reviewed Studio profile"):
                validate_runtime(root, pin)
            with patch("runtime.CANDIDATE_INVENTORY", candidate_inventory(candidate)):
                self.assertEqual(validate_runtime(root, pin), root / PACK)
                for finding, changed in (
                    ("revision", {"source_revision": "0" * 40}),
                    ("module path", {"launch": {"module_path": ["../" + name for name in jars]}}),
                    ("inventory", {"launch": {"module_path": list(reversed(modules))}}),
                    ("inventory", {"launch": {"module_path": modules[:-1]}, "runtime_sha256": record["runtime_sha256"]}),
                    ("inventory", {"launcher_sha256": "0" * 64}),
                    ("inventory", {"runtime_sha256": {**candidate["runtime_sha256"], "engine.jar": "0" * 64}}),
                    ("physics pack", {"vanilla_sha256": "0" * 64}),
                    ("physics pack", {"vanilla_sha256": None}),
                ):
                    path.write_text(json.dumps({**candidate, **changed}))
                    with self.subTest(finding=finding), self.assertRaisesRegex(ValueError, finding):
                        validate_runtime(root, pin)
                path.write_text(json.dumps(candidate))
                with self.assertRaisesRegex(ValueError, "physics pack"):
                    validate_runtime(root, {**pin, "vanillaSha256": "0" * 64})
                dependency.write_bytes(b"changed")
                with self.assertRaisesRegex(ValueError, dependency.name):
                    validate_runtime(root, pin)

    def test_mismatched_dependencies_and_revision_are_refused(self):
        version = REVIEWED[PIN["urbanInfrastructure"]][0]
        coordinates = [
            "org.assemblyengine:earthworks-authoring:" + PIN["earthworks"],
            "org.assemblyengine:urban-infrastructure:" + version,
            "org.assemblyengine:urban-infrastructure-authoring:" + version,
        ]
        validate_pin(PIN, coordinates)
        for key in ("revision", "earthworks", "urbanInfrastructure"):
            with self.subTest(key=key), self.assertRaises(ValueError):
                validate_pin({**PIN, key: "0" * 40}, coordinates)
        for key, value in (("studioInstaller", "a" * 40), ("vanillaSha256", "a" * 64),
                           ("path", str(Path(PIN["path"]).with_name("a" * 40)))):
            with self.subTest(key=key), self.assertRaises(ValueError):
                validate_pin({**PIN, key: value}, coordinates)
        for index in (1, 2):
            wrong = coordinates.copy()
            wrong[index] = wrong[index].replace(version, "0.0.0")
            with self.assertRaises(ValueError):
                validate_pin(PIN, wrong)
            with self.assertRaises(ValueError):
                validate_pin(PIN, coordinates[:index] + coordinates[index + 1:])

    def test_the_pin_refuses_an_earthworks_version_from_another_release(self):
        def coordinates(pin):
            version = infrastructure_version(pin)
            return [
                "org.assemblyengine:earthworks-authoring:" + pin["earthworks"],
                "org.assemblyengine:urban-infrastructure:" + version,
                "org.assemblyengine:urban-infrastructure-authoring:" + version,
            ]

        for pin in (RELEASE, STAGED, PREVIOUS, CURRENT, RELEASE_020, RELEASE_021):
            other = "0.1.9" if pin["earthworks"] == "0.1.8" else "0.1.8"
            wrong = {**pin, "earthworks": other}
            with self.subTest(infrastructure=pin["urbanInfrastructure"]):
                validate_pin(pin, coordinates(pin))
                with self.assertRaisesRegex(ValueError, "requires Earthworks " + pin["earthworks"]):
                    validate_pin(wrong, coordinates(wrong))

    def test_commit_and_release_pins_select_distinct_version_rules(self):
        self.assertIn(PIN["urbanInfrastructure"], REVIEWED)
        for pin in (RELEASE, STAGED, PREVIOUS, CURRENT, RELEASE_020, RELEASE_021):
            self.assertEqual(infrastructure_version(pin), REVIEWED[pin["urbanInfrastructure"]][0])

    def test_installer_and_upstream_must_match_their_exact_revisions(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            engine, studio, infrastructure = (root / name for name in ("engine", "studio", "ui"))
            installer = studio / "tools/engine-runtime/runtime-revision"
            installer.parent.mkdir(parents=True)
            installer.write_text(PIN["revision"] + "\n")
            upstream = infrastructure / "gradle/engine-runtime.json"
            upstream.parent.mkdir(parents=True)
            source = {
                "revision": "3065746e057dc471004a91a263f7be1edbefc003",
                "studioInstaller": "432f16c983e017802e5fe69db145dae57859df51",
                "vanillaSha256": "c140e2966d51e5c839a7793946e91b021df1e9f60479a6660e48207b706a7160",
                "path": ".config/assembly-studio/runtimes/3065746e057dc471004a91a263f7be1edbefc003",
                "earthworks": "0.1.8",
            }
            upstream.write_text(json.dumps(source))
            release = "8ea78d4c19ad27d9d5f9a76cbfcbca053c876b83"
            tag = "refs/tags/v0.1.0^{commit}"
            heads = {engine: PIN["revision"], studio: PIN["studioInstaller"], infrastructure: release}

            def resolve(args, **_):
                self.assertEqual(args[:2], ["git", "-C"])
                if args[3:] == ["rev-parse", "--verify", tag]:
                    self.assertEqual(args[2], infrastructure)
                    return tagged
                self.assertEqual(args[3:], ["rev-parse", "HEAD"])
                return heads[args[2]]

            tagged = release
            with patch("runtime.subprocess.check_output", side_effect=resolve):
                tag = "refs/tags/v0.2.1^{commit}"
                release_021 = "4d26b02e784a0b1f0198b6fc644fb9e36c49d8c2"
                tagged = heads[infrastructure] = release_021
                source_021 = {
                    "revision": "aff29fe0b7f03695c7cba5d930371386da4a4d7f",
                    "studioInstaller": "4f32d4cf703a2e2b9cf94b9537d097405f6751ba",
                    "vanillaSha256": "13cba815070d0e49ad291c589443926e22effddcc48fddb26148b53ec60a5ae2",
                    "path": ".config/assembly-studio/runtimes/aff29fe0b7f03695c7cba5d930371386da4a4d7f",
                    "earthworks": "0.1.9",
                }
                upstream.write_text(json.dumps(source_021))
                validate_sources(engine, studio, infrastructure, RELEASE_021)
                tagged = "a" * 40
                with self.assertRaisesRegex(ValueError, "tag v0.2.1"):
                    validate_sources(engine, studio, infrastructure, RELEASE_021)
                tagged = release_021
                with self.assertRaisesRegex(ValueError, "requires Earthworks 0.1.9"):
                    validate_sources(engine, studio, infrastructure, {**RELEASE_021, "earthworks": "0.1.8"})
                upstream.write_text(json.dumps({**source_021, "earthworks": "0.1.8"}))
                with self.assertRaisesRegex(ValueError, "Infrastructure disagrees on earthworks"):
                    validate_sources(engine, studio, infrastructure, RELEASE_021)
                # Infrastructure built 0.2.1 with its own Studio installer, not with Roadways' installer.
                upstream.write_text(json.dumps({**source_021, "studioInstaller": PIN["studioInstaller"]}))
                with self.assertRaisesRegex(ValueError, "Infrastructure disagrees on studioInstaller"):
                    validate_sources(engine, studio, infrastructure, RELEASE_021)
                tag = "refs/tags/v0.2.0^{commit}"
                tagged = heads[infrastructure] = "2f9892563c6e4d1a6a29624b3710e78030bf858c"
                source_020 = {
                    "revision": "9fc6bcc4c27d2eb00dce095c9c89d367d05639c3",
                    "studioInstaller": "5619299d5ec494436e0d146edff7afffd0b0ac14",
                    "vanillaSha256": "a80982ac526205818f5a1d929ac1dec3c9989b12572639e6d25ddf4791e7068a",
                    "path": ".config/assembly-studio/runtimes/9fc6bcc4c27d2eb00dce095c9c89d367d05639c3",
                    "earthworks": "0.1.8",
                }
                upstream.write_text(json.dumps(source_020))
                validate_sources(engine, studio, infrastructure, RELEASE_020)
                upstream.write_text(json.dumps({**source_020, "studioInstaller": "0" * 40}))
                with self.assertRaisesRegex(ValueError, "Infrastructure disagrees on studioInstaller"):
                    validate_sources(engine, studio, infrastructure, RELEASE_020)
                tag = "refs/tags/v0.1.0^{commit}"
                tagged = heads[infrastructure] = release
                upstream.write_text(json.dumps(source))
                validate_sources(engine, studio, infrastructure, RELEASE)
                tagged = "a" * 40
                with self.assertRaisesRegex(ValueError, "tag v0.1.0"):
                    validate_sources(engine, studio, infrastructure, RELEASE)
                tagged = release
                with self.assertRaisesRegex(ValueError, "Unknown Urban Infrastructure release"):
                    validate_sources(engine, studio, infrastructure, {**RELEASE, "urbanInfrastructure": "0.1.1"})
                upstream.write_text(json.dumps({**source, "earthworks": "0.1.6"}))
                with self.assertRaisesRegex(ValueError, "Infrastructure disagrees on earthworks"):
                    validate_sources(engine, studio, infrastructure, RELEASE)
                with self.assertRaisesRegex(ValueError, "requires Earthworks 0.1.8"):
                    validate_sources(engine, studio, infrastructure, {**RELEASE, "earthworks": "0.1.6"})
                for fields in ({**source, "extra": "0"}, {k: v for k, v in source.items() if k != "earthworks"}):
                    upstream.write_text(json.dumps(fields))
                    with self.assertRaisesRegex(ValueError, "runtime pin fields"):
                        validate_sources(engine, studio, infrastructure, RELEASE)
                upstream.write_text(json.dumps(source))

                heads[studio] = "a" * 40
                with self.assertRaisesRegex(ValueError, "studioInstaller"):
                    validate_sources(engine, studio, infrastructure, RELEASE)
                heads[studio] = PIN["studioInstaller"]
                with self.assertRaisesRegex(ValueError, "studioInstaller"):
                    validate_sources(engine, studio, infrastructure, {**RELEASE, "studioInstaller": "0" * 40})
                installer.write_text("b" * 40)
                with self.assertRaisesRegex(ValueError, "Studio installer"):
                    validate_sources(engine, studio, infrastructure, RELEASE)
                installer.write_text(PIN["revision"])
                for key in source:
                    with self.subTest(key=key):
                        upstream.write_text(json.dumps({**source, key: "0" * 40}))
                        with self.assertRaisesRegex(ValueError, "Infrastructure disagrees on " + key):
                            validate_sources(engine, studio, infrastructure, RELEASE)
                # Only the reviewed staged commit allows the earlier Earthworks pin.
                upstream.write_text(json.dumps(source))
                heads[infrastructure] = "a" * 40
                with self.assertRaisesRegex(ValueError, "urbanInfrastructure"):
                    validate_sources(engine, studio, infrastructure, RELEASE)
                with self.assertRaisesRegex(ValueError, "Unknown Urban Infrastructure commit"):
                    validate_sources(engine, studio, infrastructure, {**RELEASE, "urbanInfrastructure": "a" * 40})
                heads[infrastructure] = STAGED["urbanInfrastructure"]
                with self.assertRaisesRegex(ValueError, "Infrastructure disagrees on earthworks"):
                    validate_sources(engine, studio, infrastructure, STAGED)
                upstream.write_text(json.dumps({**source, "earthworks": "0.1.6"}))
                validate_sources(engine, studio, infrastructure, STAGED)
                with self.assertRaisesRegex(ValueError, "requires Earthworks 0.1.8"):
                    validate_sources(engine, studio, infrastructure, {**STAGED, "earthworks": "0.1.6"})
                current = {
                    "revision": "bea7cefe98e1d346822006459ff35d2e0f31daa5",
                    "studioInstaller": "955228ff4b4622bcd0fbe687acabc3b75975df1e",
                    "vanillaSha256": "a80982ac526205818f5a1d929ac1dec3c9989b12572639e6d25ddf4791e7068a",
                    "path": ".config/assembly-studio/runtimes/bea7cefe98e1d346822006459ff35d2e0f31daa5",
                    "earthworks": "0.1.8",
                }
                upstream.write_text(json.dumps(current))
                for pin in (PREVIOUS, CURRENT):
                    heads[infrastructure] = pin["urbanInfrastructure"]
                    validate_sources(engine, studio, infrastructure, pin)
                for key in current:
                    with self.subTest(current=key):
                        wrong = source[key] if key != "earthworks" else "0.1.6"
                        upstream.write_text(json.dumps({**current, key: wrong}))
                        with self.assertRaisesRegex(ValueError, "Infrastructure disagrees on " + key):
                            validate_sources(engine, studio, infrastructure, CURRENT)
                heads[infrastructure] = release
                upstream.write_text(json.dumps(source))
                for key in ("revision", "studioInstaller", "vanillaSha256"):
                    with self.subTest(roadways=key):
                        wrong = {**RELEASE, key: source[key]}
                        heads[engine] = wrong["revision"]
                        heads[studio] = wrong["studioInstaller"]
                        installer.write_text(wrong["revision"])
                        with self.assertRaisesRegex(ValueError, "Unreviewed Roadways runtime " + key):
                            validate_sources(engine, studio, infrastructure, wrong)


class GuardedReview(unittest.TestCase):
    def test_second_marker_failure_restores_the_whole_review(self):
        with tempfile.TemporaryDirectory() as folder:
            site = Path(folder).resolve()
            solved = site / "roads/data/solved"
            solved.mkdir(parents=True)
            answers = {}
            digest = fingerprint(b"review")
            for name, digit in (("first", "a"), ("second", "b")):
                job = digit * 64
                source = site / "roads" / (name + ".ae")
                staged = site / ".ae-world/jobs" / job / "solution"
                target = solved / (name + ".survey")
                staged.parent.mkdir(parents=True)
                source.write_bytes(b"design")
                staged.write_bytes(b"new " + name.encode())
                target.write_bytes(b"old " + name.encode())
                change = {"kind": "solvedFile", "version": None, "designUri": source.as_uri(),
                          "oldUri": staged.as_uri(), "newUri": target.as_uri(),
                          "designFingerprint": fingerprint(source.read_bytes()),
                          "solutionFingerprint": fingerprint(staged.read_bytes()),
                          "previousFingerprint": fingerprint(target.read_bytes())}
                table = staged.with_name("bindings.json")
                table.write_bytes(b"{}")
                bindings = {"kind": "solutionBindings", "oldUri": table.as_uri(),
                            "newUri": (site / ".ae-world/bindings/roads.json").as_uri(),
                            "previousFingerprint": None, "fingerprint": fingerprint(table.read_bytes())}
                guard = {"kind": "solveGuard", "version": 1, "job": job, "fingerprint": digest}
                answers[name] = {"job": job, "outcome": "done", "refused": None,
                                 "edit": {"documentChanges": [change, bindings, guard]}}

            first, second = solved / "first.survey", solved / "second.survey"
            replace = Path.replace

            def fail_second(source, target):
                if target == second:
                    self.assertEqual(first.read_bytes(), b"new first")
                    raise OSError("second replacement failed")
                return replace(source, target)

            verdict = json.dumps({"event": "approved", "fingerprint": digest})
            with patch("ae.subprocess.run", return_value=subprocess.CompletedProcess([], 0, verdict)):
                with patch.object(Path, "replace", fail_second):
                    with self.assertRaisesRegex(OSError, "second replacement failed"):
                        accept_surveys("ae", site, (), answers)
                self.assertEqual(first.read_bytes(), b"old first")
                self.assertEqual(second.read_bytes(), b"old second")
                self.assertFalse((site / ".ae-world/bindings/roads.json").exists())
                # Every copy must agree, even when an individual job's hash matches.
                second_table = answers["second"]["edit"]["documentChanges"][-2]
                table.write_bytes(b'{"changed":true}')
                second_table["fingerprint"] = fingerprint(table.read_bytes())
                with self.assertRaisesRegex(ValueError, "Inconsistent solution bindings"):
                    accept_surveys("ae", site, (), answers)
                self.assertEqual(first.read_bytes(), b"old first")
                table.write_bytes(b"{}")
                second_table["fingerprint"] = fingerprint(table.read_bytes())
                answers["second"]["edit"]["documentChanges"][0]["newUri"] = first.as_uri()
                with patch.object(Path, "replace") as changed:
                    with self.assertRaisesRegex(ValueError, "Expected local offer"):
                        accept_surveys("ae", site, (), answers)
                    changed.assert_not_called()

    def test_failed_binding_write_restores_store_directory_markers(self):
        with tempfile.TemporaryDirectory() as folder:
            site = Path(folder).resolve()
            store = site / "roads/data/stores/earthworks"
            store.mkdir(parents=True)
            previous = store_digest(store)
            target = store / "grade/ground.aeground"
            bindings = site / ".ae-world/bindings/roads.json"
            job = "1" * 64
            table = site / ".ae-world/jobs" / job / "bindings.json"
            table.parent.mkdir(parents=True)
            table.write_bytes(b"{}")
            operation = {"kind": "solutionBindings", "oldUri": table.as_uri(),
                         "newUri": bindings.as_uri(), "previousFingerprint": None,
                         "fingerprint": fingerprint(table.read_bytes())}
            offer = {"job": job, "edit": {"documentChanges": [
                {"kind": "solvedFile"}, operation, {"kind": "solveGuard"}]}}
            moves = [(b"ground", target)]
            replace = Path.replace

            def fail_binding(source, destination):
                if destination == bindings:
                    self.assertEqual(target.read_bytes(), b"ground")
                    raise OSError("binding failed")
                return replace(source, destination)

            with patch.object(Path, "replace", fail_binding):
                with self.assertRaisesRegex(OSError, "binding failed"):
                    publish(site, moves, [offer])
            self.assertEqual(store_digest(store), previous)
            self.assertFalse(target.parent.exists())
            self.assertFalse(bindings.parent.exists())
            publish(site, moves, [offer])
            self.assertEqual(target.read_bytes(), b"ground")
            self.assertEqual(bindings.read_bytes(), table.read_bytes())

    def test_rejects_missing_guards_and_wrong_approvals(self):
        digest = "sha256:" + "1" * 64
        guard = {"kind": "solveGuard", "version": 1, "job": "a" * 64, "fingerprint": digest}
        file = {"kind": "solvedFile"}
        offer = {"job": guard["job"], "files": [".ae-world/jobs/" + guard["job"] + "/evidence.json"],
                 "edit": {"documentChanges": [file, guard]}}
        with patch("ae.subprocess.run") as check:
            missing = {**offer, "edit": {"documentChanges": [file]}}
            with self.assertRaisesRegex(ValueError, "Missing solve guard"):
                checked_review("ae", ".", (), [missing])
            check.assert_not_called()
            for code, fingerprint in ((1, digest), (0, "sha256:" + "0" * 64)):
                with self.subTest(code=code, fingerprint=fingerprint):
                    verdict = {"event": "approved", "fingerprint": fingerprint}
                    check.return_value = subprocess.CompletedProcess([], code, json.dumps(verdict))
                    with self.assertRaisesRegex(ValueError, "Unapproved solve review"):
                        checked_review("ae", ".", (), [offer])


class Replay(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.site = Path(folder.name)
        _, self.snapshot = flat_ground(self.site)
        self.directory = self.site / ".ae-world/snapshots"
        self.plan = self.site / "plan"
        (self.plan / "cells").mkdir(parents=True)
        manifest = {"blocking": False, "info": {"snapshot": "sha256:" + self.snapshot}}
        (self.plan / "manifest.json").write_text(json.dumps(manifest))
        self.cell = {"at": [15, -60, 0], "kind": "write",
                     "from": {"block": "minecraft:air", "properties": {}},
                     "to": {"block": "minecraft:oak_log", "properties": {"axis": "z"}}}

    def test_replay_preserves_original_and_adds_palette_state(self):
        (self.plan / "cells/0.json").write_text(json.dumps([self.cell]))
        original = self.directory / (self.snapshot + ".json")
        before = original.read_bytes()
        later = replay(self.site, self.snapshot, self.plan)
        self.assertEqual(original.read_bytes(), before)
        after = json.loads((self.directory / (later + ".json")).read_bytes())
        chunk, = after["chunks"]
        self.assertEqual(chunk["palette"][-1], self.cell["to"])
        self.assertEqual(chunk["runs"], [0, 256, 1, 768, 2, 15, 3, 1, 2, 380 * 256 - 16])
        self.assertEqual(after["tick"], 1)
        self.assertEqual(save(self.directory, after), later)

    def test_unexpected_predecessor_does_not_publish_a_capture(self):
        wrong = {**self.cell, "at": [0, -64, 0]}
        (self.plan / "cells/0.json").write_text(json.dumps([self.cell, wrong]))
        with self.assertRaisesRegex(ValueError, "predecessor"):
            replay(self.site, self.snapshot, self.plan)
        self.assertEqual(len(list(self.directory.iterdir())), 1)

    def test_replay_without_cli_rejects_a_different_capture(self):
        data = json.loads((self.directory / (self.snapshot + ".json")).read_bytes())
        data["tick"] = 800
        newer = save(self.directory, data)
        (self.plan / "cells/0.json").write_text(json.dumps([self.cell]))
        with self.assertRaisesRegex(ValueError, "plan of this capture"):
            replay(self.site, newer, self.plan)
        self.assertEqual(len(list(self.directory.iterdir())), 2)

    def test_first_use_precedes_air_and_last_use_disappears(self):
        write = {**self.cell, "at": [0, -60, 0]}
        page = self.plan / "cells/0.json"
        page.write_text(json.dumps([write]))
        later = replay(self.site, self.snapshot, self.plan)
        chunk, = json.loads((self.directory / (later + ".json")).read_bytes())["chunks"]
        self.assertEqual(chunk["palette"][2:], [write["to"], write["from"]])
        self.assertEqual(chunk["runs"], [0, 256, 1, 768, 2, 1, 3, 380 * 256 - 1])

        manifest = {"blocking": False, "info": {"snapshot": "sha256:" + later}}
        (self.plan / "manifest.json").write_text(json.dumps(manifest))
        page.write_text(json.dumps([{"at": write["at"], "kind": "clear", "from": write["to"]}]))
        cleared = replay(self.site, later, self.plan)
        original = json.loads((self.directory / (self.snapshot + ".json")).read_bytes())
        self.assertEqual(json.loads((self.directory / (cleared + ".json")).read_bytes())["chunks"],
                         original["chunks"])

    def test_revalidation_rejects_a_different_or_blocked_plan(self):
        data = json.loads((self.directory / (self.snapshot + ".json")).read_bytes())
        data["tick"] = 800
        newer = save(self.directory, data)
        manifest = {"blocking": False, "info": {"snapshot": "sha256:" + self.snapshot},
                    "files": {"registry.json": "sha256:" + "a" * 64}}
        path = self.plan / "manifest.json"
        path.write_text(json.dumps(manifest))
        (self.plan / "cells/0.json").write_text(json.dumps([self.cell]))
        event = {"event": "finished", "plan_id": self.plan.name, "path": self.plan.name}
        with patch("capture.run", return_value=[{**event, "plan_id": "other"}]):
            with self.assertRaisesRegex(ValueError, "plan of this capture"):
                replay_with_tick(self.site, newer, self.plan, "ae")

        def blocked(*args):
            path.write_text(json.dumps({**manifest, "blocking": True}))
            return [event]

        with patch("capture.run", side_effect=blocked):
            with self.assertRaisesRegex(ValueError, "plan of this capture"):
                replay_with_tick(self.site, newer, self.plan, "ae")
        self.assertEqual(len(list(self.directory.iterdir())), 2)

    def test_cut_without_destination_uses_air_before_dirt(self):
        cut = {"at": [0, -63, 0], "kind": "clear",
               "from": {"block": "minecraft:dirt", "properties": {}}}
        (self.plan / "cells/0.json").write_text(json.dumps([cut]))
        later = replay(self.site, self.snapshot, self.plan)
        chunk, = json.loads((self.directory / (later + ".json")).read_bytes())["chunks"]
        self.assertEqual(chunk["palette"][1:], [self.cell["from"], cut["from"]])
        self.assertEqual(chunk["runs"], [0, 256, 1, 1, 2, 767, 1, 380 * 256])
