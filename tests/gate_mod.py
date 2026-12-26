"""Build the sync mod from tracked inputs in a disposable, private source tree."""

from pathlib import Path
import shutil
import subprocess
import tempfile

from runtime import PIN


def build_mod(source, destination):
    """Read only the pinned commit. Ignored products in the supplying checkout cannot enter."""
    def git(*args):
        return subprocess.check_output(["git", "-C", source, *args], text=True, timeout=60).strip()

    revision = PIN["revision"]
    if git("rev-parse", "HEAD") != revision or git("status", "--porcelain"):
        raise ValueError("Expected a clean checkout of the pinned Engine revision")
    with tempfile.TemporaryDirectory(dir=destination.parent) as folder:
        archive = Path(folder) / "engine.tar"
        git("archive", "--format=tar", "--output", archive, revision, "engine")
        subprocess.run(["tar", "-xf", archive, "-C", folder], check=True, timeout=120)
        root = Path(folder) / "engine"
        products = root / "sync-mod-1.20.1/build/libs"
        if products.exists():
            raise ValueError("The pinned sources contain prebuilt sync jars")
        subprocess.run([root / "gradlew", "--max-workers=4", "--no-build-cache",
                        ":sync-mod-1.20.1:remapJar"], cwd=root, timeout=3600, check=True)
        mod, = [p for p in products.glob("assembly-sync-mc1.20.1-*.jar")
                if not p.stem.endswith(("-sources", "-dev"))]
        if mod.is_symlink() or not mod.is_file():
            raise ValueError("Expected a newly built sync jar")
        shutil.copyfile(mod, destination)
    return destination
