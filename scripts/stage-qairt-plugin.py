#!/usr/bin/env python3
"""Stage QAIRT runtime libraries, QAIRT-enabled libwhisperbook_cast.so, libonnxruntime.so,
and Qualcomm licence notices into the standalone :plugin-qairt module (ADR 0024).

Usage:
    python3 scripts/stage-qairt-plugin.py \
        --qairt-244 ~/qairt/2.44.0.260225 \
        --qairt-252 ~/qairt/2.52.0.261104

Core :app jniLibs and assets are never modified.
"""
import argparse
import hashlib
import pathlib
import shutil
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]
JNI_DEST = ROOT / "plugin-qairt/src/main/jniLibs/arm64-v8a"
LIC_DEST = ROOT / "plugin-qairt/src/main/assets/licences"
CAST_QAIRT_SO = ROOT / "build/native/cast-qairt/aarch64-linux-android/release/libwhisperbook_cast.so"
CORE_ORT_SO = ROOT / "app/src/main/jniLibs/arm64-v8a/libonnxruntime.so"

QAIRT_PINS = {
    "libQnnHtp.so": ("090e993822564851eab1405aff171643b21e644e3f696c95c96f2732aaed813a", 2778176),
    "libQnnSystem.so": ("a727710c45e3c8d92e555475c2476a7d68c5470a06103a2a32971632c2b88dff", 4225544),
    "libQnnHtpV73Stub.so": ("ef0d0cbbdd423a81c19fb0f60d1451b602bcd60c08b3564f1c82e632fb59f157", 679168),
    "libQnnHtpV73Skel.so": ("11c76e1d9bcc8a3168e47f73e48baba0da8e1ca03b7c429e4a5777eab5d20c5a", 10761464),
    "libQnnGpu.so": ("9fa4e72580d73f5c4a46d8f021f68b752d784524c335832edcece6439e22903c", 13124424),
}
ORT_PIN = ("33847ad43bffe204699fd4a27f7f3603452a8cdaf2f9a44983a0bc31ffcf2da1", 22249560)


def sha256(path: pathlib.Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def verify(path: pathlib.Path, expected_sha: str, expected_size: int) -> bool:
    return (
        path.is_file()
        and not path.is_symlink()
        and path.stat().st_size == expected_size
        and sha256(path) == expected_sha
    )


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--qairt-244", type=pathlib.Path, default=pathlib.Path.home() / "qairt/2.44.0.260225")
    ap.add_argument("--qairt-252", type=pathlib.Path, default=pathlib.Path.home() / "qairt/2.52.0.261104")
    a = ap.parse_args()

    search_dirs = [
        a.qairt_244 / "lib/aarch64-android",
        a.qairt_244 / "lib/hexagon-v73/unsigned",
        a.qairt_252 / "lib/aarch64-android",
    ]
    JNI_DEST.mkdir(parents=True, exist_ok=True)
    LIC_DEST.mkdir(parents=True, exist_ok=True)

    for name, (expected_sha, expected_size) in QAIRT_PINS.items():
        found = next((d / name for d in search_dirs if verify(d / name, expected_sha, expected_size)), None)
        if found is None:
            print(f"ERROR: pinned {name} not found in {[str(d) for d in search_dirs]}", file=sys.stderr)
            return 1
        shutil.copyfile(found, JNI_DEST / name)
        assert verify(JNI_DEST / name, expected_sha, expected_size), f"{name} mismatch after copy"
        print(f"staged {name} ({expected_size} bytes, sha256 verified)")

    if not verify(CORE_ORT_SO, *ORT_PIN):
        print(f"ERROR: pinned libonnxruntime.so not found at {CORE_ORT_SO}", file=sys.stderr)
        return 1
    shutil.copyfile(CORE_ORT_SO, JNI_DEST / "libonnxruntime.so")
    print(f"staged libonnxruntime.so ({ORT_PIN[1]} bytes, sha256 verified)")

    if not CAST_QAIRT_SO.is_file():
        print(f"ERROR: QAIRT-enabled libwhisperbook_cast.so not built at {CAST_QAIRT_SO}", file=sys.stderr)
        return 1
    shutil.copyfile(CAST_QAIRT_SO, JNI_DEST / "libwhisperbook_cast.so")
    print(f"staged libwhisperbook_cast.so ({CAST_QAIRT_SO.stat().st_size} bytes)")

    for lic in ("LICENSE.pdf", "NOTICE.txt", "QNN_NOTICE.txt"):
        src = a.qairt_252 / lic
        if not src.is_file():
            print(f"ERROR: missing Qualcomm licence notice {src}", file=sys.stderr)
            return 1
        shutil.copyfile(src, LIC_DEST / lic)
        print(f"staged licences/{lic}")

    return 0


if __name__ == "__main__":
    sys.exit(main())
