#!/usr/bin/env python3
"""Consume a checksum-pinned native release bundle without sibling source trees."""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import tempfile
from pathlib import Path


def install(manifest_path: Path, expected_digest: str, destination: Path) -> None:
    raw = manifest_path.read_bytes()
    if hashlib.sha256(raw).hexdigest() != expected_digest:
        raise ValueError("Native bundle manifest digest mismatch")
    manifest = json.loads(raw)
    if manifest["bundle_version"] != 1 or manifest["target"] != "aarch64-linux-android":
        raise ValueError("Unsupported bundle or target")
    if manifest["contract_version"] not in {"1.0.0", "1.1.0"}:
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
        allowed = {"libsherpa-onnx-c-api.so", "libonnxruntime.so", "libc++_shared.so"}
        if relative.parent != Path("lib") or relative.name not in allowed:
            raise ValueError("Unsupported native runtime dependency")
        if relative.name in dependency_names:
            raise ValueError("Duplicate native runtime dependency")
        dependency_names.add(relative.name)
        verified.append((relative.name, data))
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
