#!/usr/bin/env python3
"""Install QAIRT 2.44.0.260225's four runtime libraries into app/src/main/jniLibs/arm64-v8a/.

    python3 scripts/install-qairt.py --from DIR [--check]

Cast's English speaker ranker runs its NPU path (profile en-speaker-ranker-v1-htp) on these libraries only: its
context binaries were built for them, and Cast re-hashes each library against the same pins before loading it. The
libraries are Qualcomm's (QAIRT, Qualcomm AI Stack License): they ship inside the APK and are never committed
(`app/src/main/jniLibs/**/*.so` is ignored). DIR must hold the four exact files; any other bytes are refused.
--check only verifies DIR and the installed copies, and writes nothing.
"""
import argparse
import hashlib
import pathlib
import shutil
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]
DEST = ROOT / "app/src/main/jniLibs/arm64-v8a"
# name: (sha256, bytes). The same pins as whisperbook-cast's src/ranker/npu.rs and ModelPacks.QAIRT_LIBRARIES.
PINS = {
    "libQnnHtp.so": ("090e993822564851eab1405aff171643b21e644e3f696c95c96f2732aaed813a", 2778176),
    "libQnnSystem.so": ("7e69258e1278cc9b2bb62dbc6e2a52c227a100d6505a13fd6324a87993d0bba8", 2983560),
    "libQnnHtpV73Stub.so": ("ef0d0cbbdd423a81c19fb0f60d1451b602bcd60c08b3564f1c82e632fb59f157", 679168),
    "libQnnHtpV73Skel.so": ("11c76e1d9bcc8a3168e47f73e48baba0da8e1ca03b7c429e4a5777eab5d20c5a", 10761464),
}


def digest(path: pathlib.Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def pinned(path: pathlib.Path, name: str) -> bool:
    sha, size = PINS[name]
    return path.is_file() and not path.is_symlink() and path.stat().st_size == size and digest(path) == sha


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--from", dest="source", type=pathlib.Path, required=True)
    ap.add_argument("--check", action="store_true")
    a = ap.parse_args()
    bad = [n for n in PINS if not pinned(a.source / n, n)]
    if bad:
        print(f"{a.source}: not QAIRT 2.44.0.260225's {', '.join(bad)}", file=sys.stderr)
        return 1
    if a.check:
        installed = [n for n in PINS if pinned(DEST / n, n)]
        print(f"source verified; installed and pinned: {len(installed)} of {len(PINS)}")
        return 0 if len(installed) == len(PINS) else 1
    DEST.mkdir(parents=True, exist_ok=True)
    for name in PINS:
        part = DEST / f".{name}.part"
        shutil.copyfile(a.source / name, part)
        if not pinned(part, name):
            part.unlink()
            print(f"{name}: changed while copying", file=sys.stderr)
            return 1
        part.replace(DEST / name)
        print(f"installed {name}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
