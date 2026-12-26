"""One fresh, loopback-only Minecraft server. Only the Engine may edit its blocks."""

import http.client
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import subprocess
import time

from runtime import ROOT

IMAGE = "itzg/minecraft-server@sha256:619faaeff9b7b4b185926847525ef642bc5b0b37ba59917a1fe2c94fe5be00dd"
NAME = "roadways-gate"
LABEL = "org.assemblyengine.roadways.gate"
PRIVATE = ROOT / "build/gate/sandbox"
HOST = "127.0.0.1"
GAME, SYNC = 25610, 25611
PORTS = {"25565/tcp": GAME, "28742/tcp": SYNC}
SETTINGS = {
    "EULA": "TRUE", "TYPE": "FABRIC", "VERSION": "1.20.1", "FABRIC_LOADER_VERSION": "0.20.0",
    "LEVEL_TYPE": "minecraft:flat", "MEMORY": "2G", "DIFFICULTY": "peaceful",
    "MODE": "spectator", "FORCE_GAMEMODE": "true", "GENERATE_STRUCTURES": "false",
    "SPAWN_ANIMALS": "false", "SPAWN_MONSTERS": "false", "SPAWN_NPCS": "false",
    "SPAWN_PROTECTION": "0", "ALLOW_NETHER": "false", "ENABLE_AUTOPAUSE": "false",
    "MAX_TICK_TIME": "-1", "ENABLE_RCON": "true",
}


def local_socket():
    endpoint = os.environ.get("DOCKER_HOST")
    if not endpoint or os.environ.get("DOCKER_CONTEXT"):
        endpoint = subprocess.check_output(
            ["docker", "context", "inspect", "--format", "{{.Endpoints.docker.Host}}"],
            text=True, timeout=30).strip()
    if not re.fullmatch(r"unix:///[^\n]+", endpoint):
        raise ValueError("The gate requires a local Docker socket")
    return endpoint


def check_owner(info, identity, token, running):
    """Match this run's ID, name and label before starting, using or removing anything."""
    if (info["Id"] != identity or info["Name"] != "/" + NAME
            or info["Config"]["Labels"].get(LABEL) != token):
        raise ValueError("Refusing a container outside this run")
    if running:
        ports = {port: bindings for port, bindings in info["NetworkSettings"]["Ports"].items()
                 if bindings}
        expected = {port: [{"HostIp": HOST, "HostPort": str(number)}]
                    for port, number in PORTS.items()}
        if not info["State"]["Running"] or ports != expected:
            raise ValueError("Expected the gate running on its two loopback ports")


class Sandbox:
    def __init__(self):
        self.endpoint = local_socket()
        self.identity = None
        self.token = secrets.token_hex(32)
        self.key = secrets.token_urlsafe(32)
        self.claimed = False
        self.creating = False
        self.run_id = None
        self.mode = SETTINGS["MODE"]

    def docker(self, *args):
        env = os.environ.copy()
        env.pop("DOCKER_CONTEXT", None)
        result = subprocess.run(["docker", "--host", self.endpoint, "container", *args],
                                capture_output=True, text=True, timeout=180, env=env,
                                start_new_session=True)
        if result.returncode:
            # A daemon error or timeout is not evidence that the container is absent.
            if (args[0] == "inspect" and result.returncode == 1
                    and result.stderr.strip() == f"Error response from daemon: No such container: {args[1]}"):
                return None
            raise RuntimeError(f"Docker {args[0]} failed: {result.stderr.strip()}")
        return result.stdout.strip()

    def remember_owner(self):
        """Keep the run and its label even if Docker never returns the new ID."""
        path = PRIVATE / "owner.json"
        temporary = path.with_suffix(".tmp")
        with temporary.open("w") as output:
            json.dump([self.identity, self.token, self.run_id], output)
            output.flush()
            os.fsync(output.fileno())
        temporary.replace(path)

    def lookup(self, running=False):
        """Only a missing create reply permits a read-only lookup by name."""
        if self.identity is not None and not re.fullmatch("[0-9a-f]{64}", self.identity):
            raise ValueError("Invalid sandbox ID")
        response = self.docker("inspect", self.identity or NAME)
        if response is None:
            return None
        info, = json.loads(response)
        identity = info["Id"]
        if not re.fullmatch("[0-9a-f]{64}", identity):
            raise ValueError("Invalid sandbox ID")
        check_owner(info, self.identity or identity, self.token, running)
        if self.identity is None:
            self.identity = identity
            self.remember_owner()
        return info

    def inspect(self, running=True):
        if self.identity is None:
            raise ValueError("Missing sandbox ID")
        info = self.lookup(running)
        if info is None:
            raise ValueError("The gate container is absent")
        return info

    def server_config(self):
        return {"gate": {"key": self.key, "port": SYNC, "sandbox": True,
                         "sites": [str(PRIVATE / "site")]}}

    def create(self, runtime, mod, world, run_id, *, walk=False):
        """Docker reserves the fixed name atomically. A collision leaves the other server alone."""
        for port in PORTS.values():
            with socket.socket() as probe:
                probe.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
                probe.bind((HOST, port))
        PRIVATE.mkdir(mode=0o700)
        self.claimed = True
        for folder in ("mods", "config", "forward"):
            (PRIVATE / folder).mkdir()
        shutil.copyfile(mod, PRIVATE / "mods/assembly-sync.jar")
        (PRIVATE / "config/assembly-sync.properties").write_text(
            f"key={self.key}\nbackup_schedule=none\n")
        (PRIVATE / "rcon.env").write_text("RCON_PASSWORD=" + secrets.token_urlsafe(32) + "\n")
        self.servers = self.server_config()
        (PRIVATE / "servers.json").write_text(json.dumps(self.servers))
        subprocess.run([runtime / "jdk/bin/javac", "--release", "17", "-d", PRIVATE / "forward",
                        ROOT / "tests/GateForward.java"], check=True, timeout=120)
        args = ["create", "--name", NAME, "--label", LABEL + "=" + self.token,
                "--env-file", str(PRIVATE / "rcon.env")]
        generator = {"biome": world["biome"], "layers": [
            {"height": layer["height"], "block": layer["block"]} for layer in world["layers"]]}
        self.mode = "adventure" if walk else SETTINGS["MODE"]
        settings = {**SETTINGS, "MODE": self.mode, "SEED": str(world["seed"]),
                    "GENERATOR_SETTINGS": json.dumps(generator)}
        for key, value in settings.items():
            args.extend(["--env", f"{key}={value}"])
        for port, number in PORTS.items():
            args.extend(["--publish", f"{HOST}:{number}:{port}"])
        for folder in ("mods", "config", "forward"):
            args.extend(["--mount", f"type=bind,src={PRIVATE / folder},dst=/{folder},readonly"])
        self.run_id = run_id
        self.remember_owner()
        self.creating = True
        identity = self.docker(*args, IMAGE)
        if not re.fullmatch("[0-9a-f]{64}", identity):
            raise ValueError("Invalid sandbox ID")
        self.identity = identity
        self.remember_owner()
        self.creating = False
        info = self.inspect(False)
        if info["State"]["Status"] != "created":
            raise ValueError("Expected a fresh container")

    def start(self, box):
        self.docker("start", self.identity)
        self.inspect()
        self.docker("exec", "--detach", self.identity, "java", "-cp", "/forward", "GateForward")
        deadline = time.monotonic() + 900
        while True:
            try:
                self.info()
                break
            except InterruptedError:
                raise
            except (OSError, http.client.HTTPException):
                if time.monotonic() > deadline:
                    raise TimeoutError("The sync server did not start")
                time.sleep(2)
        self.inspect()
        for rule, value in (("randomTickSpeed", "0"), ("doFireTick", "false"),
                            ("mobGriefing", "false"), ("doMobSpawning", "false"),
                            ("doWeatherCycle", "false"), ("doDaylightCycle", "false")):
            self.docker("exec", self.identity, "rcon-cli", "--", "gamerule", rule, value)
        x, z = box["cx"], box["cz"]
        end_x, end_z = x + box["count_x"], z + box["count_z"]
        self.docker("exec", self.identity, "rcon-cli", "--", "forceload", "add",
                    *(str(n * 16) for n in (x, z, end_x - 1, end_z - 1)))
        settings = self.info()["settings"]
        forced = settings["forceloaded"].get("minecraft:overworld", [])
        if settings["random_tick_speed"] != 0 or any(
                [cx, cz] not in forced for cx in range(x, end_x) for cz in range(z, end_z)):
            raise ValueError("Server did not disable random ticks and load the capture")
        return settings

    def visitor_mode(self):
        """Read just the two visitor settings after the server has applied its configuration."""
        self.inspect()
        names = "^(gamemode|force-gamemode)="
        settings = self.docker("exec", self.identity, "grep", "-E", names, "/data/server.properties")
        if sorted(settings.splitlines()) != ["force-gamemode=true", "gamemode=" + self.mode]:
            raise ValueError("The sandbox did not enable the requested visitor mode")
        return self.mode

    def info(self):
        self.inspect()
        conn = http.client.HTTPConnection(HOST, SYNC, timeout=30)
        try:
            conn.request("GET", "/v1/info", headers={"Authorization": "Bearer " + self.key})
            answer = conn.getresponse()
            if answer.status != 200:
                raise ValueError("Sync server rejected the gate")
            return json.load(answer)
        finally:
            conn.close()

    def target(self):
        self.inspect()
        path = PRIVATE / "servers.json"
        if path.is_symlink() or json.loads(path.read_bytes()) != self.servers:
            raise ValueError("The sandbox target changed")
        return ("--servers", str(path), "--server", "gate")

    def stop(self):
        if self.identity is not None or self.run_id is not None:
            info = self.lookup()
            if self.creating and info is None:
                # A create request can still be in flight. Leave the reservation for down.
                return
            if info is not None:
                self.docker("rm", "--force", "--volumes", self.identity)
        if self.claimed:
            shutil.rmtree(PRIVATE)


def reopen():
    sandbox = Sandbox()
    if PRIVATE.is_symlink() or (PRIVATE / "owner.json").is_symlink():
        raise ValueError("Refusing a linked sandbox")
    sandbox.identity, sandbox.token, sandbox.run_id = json.loads((PRIVATE / "owner.json").read_bytes())
    if not re.fullmatch("[0-9a-f]{64}", sandbox.token):
        raise ValueError("Invalid sandbox label")
    sandbox.claimed = True
    if not re.fullmatch("[0-9a-f]{32}", sandbox.run_id):
        raise ValueError("Invalid run ID")
    sandbox.lookup()
    config = (PRIVATE / "config/assembly-sync.properties").read_text()
    sandbox.key = config.splitlines()[0].removeprefix("key=")
    sandbox.servers = sandbox.server_config()
    return sandbox, sandbox.run_id
