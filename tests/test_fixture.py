"""Exercise the offline harness without a runtime or network."""

import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from capture import flat_ground, replay, replay_with_tick, save
from runtime import (MODULES, PACK, PIN, infrastructure_version, sha, validate_components, validate_pin,
                     validate_runtime, validate_sources)


class Pins(unittest.TestCase):
    def test_each_installed_component_keeps_its_own_api_levels(self):
        with tempfile.TemporaryDirectory() as folder:
            earth = Path(folder) / "earthworks.jar"
            urban = Path(folder) / "urban-infrastructure.jar"

            def component(path, name, version, extension, authoring, studio):
                with ZipFile(path, "w") as jar:
                    jar.writestr("META-INF/MANIFEST.MF", f"Implementation-Version: {version}\n")
                    jar.writestr("component.json", json.dumps({
                        "id": name, "api": extension, "authoring": {"api": authoring}, "studio": {"api": studio},
                    }))

            earth_pin = ("earthworks", PIN["earthworks"], "0.5.26", "0.2.12", "2.0.0")
            urban_pin = ("urban_infrastructure", infrastructure_version(PIN), "0.5.27", "0.2.12", "2.2.1")
            component(earth, *earth_pin)
            component(urban, *urban_pin)
            validate_components(earth, urban)
            for path, pinned in ((earth, earth_pin), (urban, urban_pin)):
                for index, field in enumerate(("Expected component", "Expected", "Extension API",
                                               "authoring API", "studio API")):
                    with self.subTest(path=path, field=field):
                        wrong = list(pinned)
                        wrong[index] = ("other", "0.0.0", "0.5.25", "0.2.11", "2.2.0")[index]
                        component(path, *wrong)
                        with self.assertRaisesRegex(ValueError, field):
                            validate_components(earth, urban)
                component(path, *pinned)

            # The staged artifact name uses only eight characters. Require the full source pin.
            other = PIN["urbanInfrastructure"][:8] + "0" * 32
            with self.assertRaisesRegex(ValueError, "Unknown API levels for urban_infrastructure"):
                validate_components(earth, urban, {**PIN, "urbanInfrastructure": other})
            with self.assertRaisesRegex(ValueError, "Unknown API levels for earthworks"):
                validate_components(earth, urban, {**PIN, "earthworks": "0.1.5"})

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
            (root / ".installed").write_text(json.dumps(record))
            self.assertEqual(validate_runtime(root, pin), root / PACK)
            (root / "lib/engine.jar").write_bytes(b"changed")
            with self.assertRaisesRegex(ValueError, "engine.jar"):
                validate_runtime(root, pin)
            (root / "lib/unlisted.jar").touch()
            with self.assertRaisesRegex(ValueError, "inventory"):
                validate_runtime(root, pin)

    def test_mismatched_dependencies_and_revision_are_refused(self):
        version = infrastructure_version(PIN)
        coordinates = [
            "org.assemblyengine:earthworks-authoring:" + PIN["earthworks"],
            "org.assemblyengine:urban-infrastructure:" + version,
            "org.assemblyengine:urban-infrastructure-authoring:" + version,
        ]
        validate_pin(PIN, coordinates)
        for key in ("revision", "earthworks", "urbanInfrastructure"):
            with self.subTest(key=key), self.assertRaises(ValueError):
                validate_pin({**PIN, key: "0" * 40}, coordinates)
        with self.assertRaises(ValueError):
            validate_pin(PIN, coordinates[:-1])

    def test_commit_and_release_pins_select_distinct_version_rules(self):
        commit = "a" * 40
        self.assertEqual(infrastructure_version({"urbanInfrastructure": commit}), "0.0.0-aaaaaaaa")
        # Exercise the version rule with an existing version string without resolving a package.
        version = PIN["earthworks"]
        self.assertEqual(infrastructure_version({"urbanInfrastructure": version}), version)

    def test_installer_and_upstream_must_match_their_exact_revisions(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            engine, studio, infrastructure = (root / name for name in ("engine", "studio", "ui"))
            installer = studio / "tools/engine-runtime/runtime-revision"
            installer.parent.mkdir(parents=True)
            installer.write_text(PIN["revision"] + "\n")
            upstream = infrastructure / "gradle/engine-runtime.json"
            upstream.parent.mkdir(parents=True)
            source = {key: value for key, value in PIN.items() if key != "urbanInfrastructure"}
            source["earthworks"] = "0.1.6"
            upstream.write_text(json.dumps(source))
            heads = {engine: PIN["revision"], studio: PIN["studioInstaller"],
                     infrastructure: PIN["urbanInfrastructure"]}
            with patch("runtime.subprocess.check_output", side_effect=lambda args, **_: heads[args[2]]):
                validate_sources(engine, studio, infrastructure)
                for roadways, urban in (("0.1.8", "0.1.7"), ("0.1.8", "0.1.8"),
                                        ("0.1.7", "0.1.6"), ("0.1.6", "0.1.8")):
                    with self.subTest(roadways=roadways, urban=urban):
                        upstream.write_text(json.dumps({**source, "earthworks": urban}))
                        with self.assertRaisesRegex(ValueError, "Infrastructure disagrees on earthworks"):
                            validate_sources(engine, studio, infrastructure, {**PIN, "earthworks": roadways})
                upstream.write_text(json.dumps(source))
                other = PIN["urbanInfrastructure"][:8] + "0" * 32
                heads[infrastructure] = other
                with self.assertRaisesRegex(ValueError, "Infrastructure disagrees on earthworks"):
                    validate_sources(engine, studio, infrastructure, {**PIN, "urbanInfrastructure": other})
                heads[infrastructure] = PIN["urbanInfrastructure"]

                heads[studio] = "a" * 40
                with self.assertRaisesRegex(ValueError, "studioInstaller"):
                    validate_sources(engine, studio, infrastructure)
                heads[studio] = PIN["studioInstaller"]
                with self.assertRaisesRegex(ValueError, "studioInstaller"):
                    validate_sources(engine, studio, infrastructure, {**PIN, "studioInstaller": "0" * 40})
                installer.write_text("b" * 40)
                with self.assertRaisesRegex(ValueError, "Studio installer"):
                    validate_sources(engine, studio, infrastructure)
                installer.write_text(PIN["revision"])
                for key in source:
                    with self.subTest(key=key):
                        upstream.write_text(json.dumps({**source, key: "0" * 40}))
                        with self.assertRaisesRegex(ValueError, "Infrastructure disagrees on " + key):
                            validate_sources(engine, studio, infrastructure)
                # Reject an earlier runtime even when the Infrastructure checkout matches.
                upstream.write_text(json.dumps(source))
                heads[infrastructure] = "a" * 40
                with self.assertRaisesRegex(ValueError, "urbanInfrastructure"):
                    validate_sources(engine, studio, infrastructure)
                upstream.write_text(json.dumps({**source, "revision": "a" * 40}))
                with self.assertRaisesRegex(ValueError, "Infrastructure disagrees on revision"):
                    validate_sources(engine, studio, infrastructure, {**PIN, "urbanInfrastructure": "a" * 40})
                upstream.write_text(json.dumps(source))
                heads[infrastructure] = PIN["urbanInfrastructure"]
                heads[engine] = "b" * 40
                installer.write_text(heads[engine])
                with self.assertRaisesRegex(ValueError, "Infrastructure disagrees on revision"):
                    validate_sources(engine, studio, infrastructure, {**PIN, "revision": heads[engine]})


class Replay(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.site = Path(folder.name)
        _, self.snapshot = flat_ground(self.site)
        self.directory = self.site / ".ae/snapshots"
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
