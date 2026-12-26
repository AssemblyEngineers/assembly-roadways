"""Run short-lived offline commands with the pinned Engine's first-tier compiler."""

from contextlib import contextmanager
import os
from pathlib import Path
import tempfile


OPTIONS = ("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS", "CLASSPATH")
CLEAR = "unset " + " ".join(OPTIONS) + "\n"
LIGHT = "export JDK_JAVA_OPTIONS=-XX:TieredStopAtLevel=1\n"


@contextmanager
def fixture_runtime(runtime):
    """Use a private launcher so the CLI and its child workers inherit the same setting."""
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
        (private / "ae").write_text(launcher.replace(CLEAR, CLEAR + LIGHT))
        (private / "ae").chmod(0o700)
        yield private
