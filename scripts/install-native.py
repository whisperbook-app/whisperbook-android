#!/usr/bin/env python3
"""Consume a checksum-pinned native release bundle without sibling source trees."""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import tempfile
from pathlib import Path

RUNTIME_SHA256 = {
    "libsherpa-onnx-c-api.so": "0eadae93c4d595a26584d7eebde7b397b9a36d01eee3ebc7262e0d34df2fce10",
    "libonnxruntime.so": "33847ad43bffe204699fd4a27f7f3603452a8cdaf2f9a44983a0bc31ffcf2da1",
    "libsherpa-onnx-piper.so": "c85e2382e2ca12b0513826be926eaccfea896b4cbf568182e287671ba526f80d",
}


def install(manifest_path: Path, expected_digest: str, destination: Path) -> None:
    raw = manifest_path.read_bytes()
    if hashlib.sha256(raw).hexdigest() != expected_digest:
        raise ValueError("Native bundle manifest digest mismatch")
    manifest = json.loads(raw)
    if manifest["bundle_version"] != 1 or manifest["target"] != "aarch64-linux-android":
        raise ValueError("Unsupported bundle or target")
    if manifest["contract_version"] not in {"1.0.0", "1.1.0", "1.2.0"}:
        raise ValueError("Unsupported contract version")
    expected = {f"whisperbook-{owner}" for owner in ["document", "cast", "voice", "conductor"]}
    if {m["module_id"] for m in manifest["modules"]} != expected or len(manifest["modules"]) != 4:
        raise ValueError("Exactly four independently released modules are required")
    verified = []
    def verified_bytes(entry: dict) -> tuple[Path, bytes]:
        relative = Path(entry["path"])
        if relative.is_absolute() or ".." in relative.parts:
            raise ValueError("Unsafe path in native bundle")
        source = manifest_path.parent / relative
        if source.is_symlink() or not source.resolve().is_relative_to(manifest_path.parent.resolve()):
            raise ValueError("Bundle symlinks are not accepted")
        data = source.read_bytes()
        if len(data) != entry["byte_length"] or hashlib.sha256(data).hexdigest() != entry["sha256"]:
            raise ValueError(f"Native bundle artifact mismatch: {relative}")
        return relative, data

    for module in manifest["modules"]:
        owner = module["module_id"].removeprefix("whisperbook-")
        target_name = f"libwhisperbook_{owner}.so"
        library = None
        for entry in module["files"]:
            relative, data = verified_bytes(entry)
            if str(relative) == "lib/" + target_name:
                library = data
        if library is None:
            raise ValueError(f"Missing native artifact {target_name}")
        verified.append((target_name, library))
    dependency_names = set()
    for entry in manifest.get("native_dependencies", []):
        relative, data = verified_bytes(entry)
        if relative.parent != Path("lib") or relative.name not in RUNTIME_SHA256:
            raise ValueError("Unsupported native runtime dependency")
        if hashlib.sha256(data).hexdigest() != RUNTIME_SHA256[relative.name]:
            raise ValueError(f"Unpinned native runtime dependency: {relative.name}")
        if relative.name in dependency_names:
            raise ValueError("Duplicate native runtime dependency")
        dependency_names.add(relative.name)
        verified.append((relative.name, data))
    voice = next(m for m in manifest["modules"] if m["module_id"] == "whisperbook-voice")
    needs_piper = tuple(int(part) for part in voice.get("version", "0.0.0").split(".")[:2]) >= (1, 1)
    required = set(RUNTIME_SHA256) if needs_piper else set(RUNTIME_SHA256) - {"libsherpa-onnx-piper.so"}
    if (dependency_names or needs_piper) and not required.issubset(dependency_names):
        raise ValueError("Incomplete native runtime dependency set")
    notice_names = set()
    for entry in manifest.get("runtime_notices", []):
        relative, _ = verified_bytes(entry)
        if relative.parent != Path("licenses/runtime") or relative.name in notice_names:
            raise ValueError("Invalid or duplicate runtime notice")
        notice_names.add(relative.name)
    if "libsherpa-onnx-piper.so" in dependency_names:
        required_notices = {"SHERPA-ONNX-LICENSE", "SHERPA-ONNX-1.13.8-LICENSE",
                            "PIPER-PHONEMIZE-LICENSE", "ESPEAK-NG-COPYING", "piper-sources.json"}
        if not required_notices.issubset(notice_names):
            raise ValueError("Missing Piper runtime notices or source provenance")
    # Validate every byte before replacing any installed library.
    destination.mkdir(parents=True, exist_ok=True)
    for name, data in verified:
        fd, temporary = tempfile.mkstemp(dir=destination, prefix=".native-")
        try:
            with os.fdopen(fd, "wb") as output:
                output.write(data)
                output.flush()
                os.fsync(output.fileno())
            os.replace(temporary, destination / name)
        finally:
            if os.path.exists(temporary):
                os.unlink(temporary)
    (destination / "release-manifest.json").write_bytes(raw)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", type=Path)
    parser.add_argument("--sha256", required=True, help="Trusted manifest SHA-256 from release metadata")
    parser.add_argument("--destination", type=Path,
                        default=Path(__file__).resolve().parents[1] / "app/src/main/jniLibs/arm64-v8a")
    args = parser.parse_args()
    install(args.manifest.resolve(), args.sha256, args.destination)
    print("Installed four verified native modules")
