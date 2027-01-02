"""Select the offline launcher and own one reusable host per active Python worker."""

from contextlib import contextmanager
from contextvars import ContextVar
from functools import wraps
import os
from pathlib import Path
import signal
import socket
import struct
import subprocess
import tempfile
import threading
from time import monotonic


OPTIONS = ("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS", "CLASSPATH")
CLEAR = "unset " + " ".join(OPTIONS) + "\n"
LIGHT = "export JDK_JAVA_OPTIONS=-XX:TieredStopAtLevel=1\n"
CLI = "org.assemblyengine.cli"
MAIN = f"-m {CLI}/{CLI}.Main"
PLAN_HEAP = '"-Xmx${AE_PLAN_MAX_HEAP:-6g}"'
TESTS = Path(__file__).resolve().parent
MAX_REQUEST = 1 << 20
RUNTIMES = {}
SEPARATE_PROCESSES = ContextVar("separate_processes", default=False)


def engine_environment():
    """Keep test runs out of the log folder of whoever starts them."""
    return {**os.environ, "AE_LOG": "off"}


def java_environment():
    # javac reads an additional variable outside the installed launcher's reset.
    excluded = (*OPTIONS, "JDK_JAVAC_OPTIONS")
    return {name: value for name, value in engine_environment().items() if name not in excluded}


def reuse_host():
    """GitHub chooses by ref. Local comparisons must opt in explicitly."""
    ref = os.environ.get("GITHUB_REF", "")
    if ref == "refs/heads/main":
        return False
    if os.environ.get("GITHUB_ACTIONS") == "true":
        return ref.startswith("refs/heads/") and bool(ref.removeprefix("refs/heads/"))
    mode = os.environ.get("ROAD_JAVA_HOST", "cold")
    if mode not in ("warm", "cold"):
        raise ValueError("ROAD_JAVA_HOST must be warm or cold")
    return mode == "warm"


def prepare_host(private, launcher):
    """Patch only the private CLI process. The child solver uses the original modules."""
    if launcher.count(MAIN) != 1:
        raise ValueError("Expected one CLI entry point in the installed launcher")
    if launcher.count(PLAN_HEAP) != 1:
        raise ValueError("Expected one plan heap setting in the installed launcher")
    classes = private / "host"
    # Java source launch requires OfflineIndex.java at its original, unnamed package path.
    # Compile a private copy in the CLI module for the host.
    index = private / "OfflineIndex.java"
    index.write_text(f"package {CLI};\n\n" + (TESTS / index.name).read_text())
    subprocess.run(
        [private / "jdk/bin/javac", "-cp", str(private / "lib/*"), "-d", classes,
         TESTS / "OfflineHost.java", index],
        env=java_environment(), check=True, timeout=120
    )

    # OfflineIndex reads the same internal packages as the standalone source launcher.
    sync = "org.assemblyengine.sync.protocol"
    options = [f'--patch-module "{CLI}=$root/host"', f"--enable-native-access={CLI}",
               f"--add-modules {sync}", f"--add-reads {CLI}={sync}"]
    engine = "org.assemblyengine.engine"
    for package in ("apply.fidelity", "apply.server", "index", "ownership", "plan.directory",
                    "reader", "receipt", "registry"):
        options.append(f"--add-exports {engine}/{engine}.{package}={CLI}")
    # Override tier 1 on the host command line only. Solver children inherit JDK_JAVA_OPTIONS.
    options.extend(["-XX:TieredStopAtLevel=4", "-XX:+UseSerialGC"])
    options.append(f"-m {CLI}/{CLI}.OfflineHost")
    host = private / "offline"
    # Change only the fallback in the host's plan branch, retaining the caller's override.
    launcher = launcher.replace(PLAN_HEAP, '"-Xmx${AE_PLAN_MAX_HEAP:-256m}"')
    host.write_text(launcher.replace(MAIN, " ".join(options)))
    host.chmod(0o700)


@contextmanager
def fixture_runtime(runtime):
    """Give each fixture its own launcher and reap every host before deleting it."""
    if os.environ.get("GITHUB_REF") == "refs/heads/main":
        yield runtime
        return
    launcher = (runtime / "ae").read_text()
    if launcher.count(CLEAR) != 1:
        raise ValueError(f"Expected one Java options reset in {runtime / 'ae'}")
    with tempfile.TemporaryDirectory(prefix="roadways-runtime-") as directory:
        private = Path(directory).resolve()
        for name in ("jdk", "lib"):
            (private / name).symlink_to(runtime.resolve() / name)
        launcher = launcher.replace(CLEAR, CLEAR + LIGHT)
        (private / "ae").write_text(launcher)
        (private / "ae").chmod(0o700)
        if not reuse_host():
            yield private
            return

        prepare_host(private, launcher)
        workers = threading.local()
        hosts = []
        RUNTIMES[private / "ae"] = (workers, hosts)
        try:
            yield private
        finally:
            close_hosts(private / "ae")
            del RUNTIMES[private / "ae"]


def close_hosts(launcher):
    """Reap this fixture's hosts once its workers have finished."""
    runtime = RUNTIMES.get(launcher)
    if runtime is not None:
        _, hosts = runtime
        for host in hosts:
            host.close()
        hosts.clear()


def separate_processes(case):
    """Use the normal launcher and receipt helper for one memory-intensive case."""
    @wraps(case)
    def run_case(*args, **kwargs):
        previous = SEPARATE_PROCESSES.set(True)
        try:
            return case(*args, **kwargs)
        finally:
            SEPARATE_PROCESSES.reset(previous)

    run_case.separate_processes = True
    return run_case


def offline_host(launcher):
    """Only an exact, active private launcher can use its fixture's hosts."""
    if SEPARATE_PROCESSES.get():
        return None
    runtime = RUNTIMES.get(Path(launcher))
    if runtime is None:
        return None
    workers, hosts = runtime
    if not hasattr(workers, "host"):
        workers.host = Host(Path(launcher).parent)
        hosts.append(workers.host)
    return workers.host


def request(number, fields):
    """Frame UTF-8 strings individually so even empty arguments have a boundary."""
    frame = bytearray(struct.pack(">I", number))
    for field in fields:
        value = os.fspath(field)
        if "\0" in value:
            raise ValueError("Embedded NUL in offline argument")
        encoded = value.encode("utf-8")
        if len(frame) + 4 + len(encoded) > MAX_REQUEST:
            raise ValueError("Offline request too large")
        frame.extend(struct.pack(">I", len(encoded)))
        frame.extend(encoded)
    return struct.pack(">I", len(frame)) + frame


class Host:
    """Keep a single duplex socket per worker, with a deadline covering both directions."""

    def __init__(self, private):
        self.private = private
        self.process = None
        self.number = 0

    def start(self):
        self.stream, child = socket.socketpair()
        self.diagnostics = tempfile.TemporaryFile()
        self.offset = 0
        try:
            with child:
                # The private plan branch supplies exactly one heap limit.
                self.process = subprocess.Popen(
                    [self.private / "offline", "plan"], stdin=child, stdout=child,
                    stderr=self.diagnostics, env=java_environment(), start_new_session=True
                )
        except BaseException:
            self.stream.close()
            self.diagnostics.close()
            raise

    def kill_group(self):
        # A solver may still be alive even when the JVM has already exited.
        try:
            os.killpg(self.process.pid, signal.SIGKILL)
        except ProcessLookupError:
            pass
        except PermissionError:
            # Darwin can report EPERM when the only group member is an unreaped zombie.
            self.process.kill()

    def close(self, failed=False):
        if self.process is None:
            return
        self.stream.close()
        try:
            if failed:
                self.kill_group()
            self.process.wait(timeout=3)
        except subprocess.TimeoutExpired:
            self.kill_group()
            self.process.wait()
        finally:
            self.diagnostics.close()
            self.process = None

    def read_diagnostics(self):
        """Read only the bytes written since the last reply, without moving the writer's offset."""
        fd = self.diagnostics.fileno()
        size = os.fstat(fd).st_size - self.offset
        data = os.pread(fd, size, self.offset)
        self.offset += len(data)
        return data

    def receive(self, size, deadline):
        data = bytearray()
        while len(data) < size:
            self.set_deadline(deadline)
            chunk = self.stream.recv(min(65536, size - len(data)))
            if not chunk:
                raise EOFError("Lost offline host response")
            data.extend(chunk)
        return data

    def set_deadline(self, deadline):
        remaining = deadline - monotonic()
        if remaining <= 0:
            raise TimeoutError()
        self.stream.settimeout(remaining)

    def run(self, command, site, args, timeout):
        """An uncertain operation fails its caller. Only a later call can start a replacement."""
        self.number += 1
        frame = request(self.number, (Path(site).resolve(strict=True), *args))
        deadline = monotonic() + timeout
        if self.process is not None and self.process.poll() is not None:
            self.close(failed=True)
        if self.process is None:
            self.start()
        try:
            self.set_deadline(deadline)
            self.stream.sendall(frame)
            header = self.receive(16, deadline)
            number, status, out_size, err_size = struct.unpack(">IIII", header)
            if number != self.number or status > 255:
                raise ValueError("Invalid offline host response")
            stdout = self.receive(out_size, deadline).decode()
            stderr = self.receive(err_size, deadline).decode()
            diagnostics = self.read_diagnostics()
            return subprocess.CompletedProcess(command, status, stdout, diagnostics.decode() + stderr)
        except BaseException as failure:
            process = self.process
            try:
                diagnostics = self.read_diagnostics()
            finally:
                self.close(failed=True)
            if isinstance(failure, TimeoutError):
                raise subprocess.TimeoutExpired(command, timeout, stderr=diagnostics) from failure
            if isinstance(failure, (EOFError, OSError)):
                raise RuntimeError(
                    f"Offline host failed during {command} (exit {process.returncode})\n"
                    f"{diagnostics.decode(errors='replace')}"
                ) from failure
            raise
