"""Validate the three pinned source checkouts and install their Engine with Studio."""

import os
from pathlib import Path
import subprocess
import sys

from runtime import PIN, validate_runtime, validate_sources


def provision(engine, studio, infrastructure):
    validate_sources(engine, studio, infrastructure)
    default = Path.home() / PIN["path"]
    runtime = Path(os.environ.get("AE_RUNTIME") or default).resolve()
    if runtime.name != PIN["revision"]:
        raise ValueError("AE_RUNTIME must end with the pinned revision when provisioning")
    subprocess.run(
        ["./gradlew", "--max-workers=4", ":app:installEngine", f"-PengineCheckout={engine}",
         f"-PengineRuntimes={runtime.parent}"], cwd=studio, check=True
    )
    validate_runtime(runtime)


if __name__ == "__main__":
    provision(*(Path(arg).resolve(strict=True) for arg in sys.argv[1:]))
