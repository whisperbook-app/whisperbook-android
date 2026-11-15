#!/usr/bin/env python3
"""Exercise source-free bundle installation and validation before any mutation."""
import hashlib
import importlib.util
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("install_native", Path(__file__).with_name("install-native.py"))
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


class NativeBundleTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.destination = self.root / "installed"
        self.destination.mkdir()
        self.sentinel = self.destination / "libwhisperbook_voice.so"
        self.sentinel.write_bytes(b"existing")
        self.manifest = {"bundle_version": 1, "target": "aarch64-linux-android",
                         "contract_version": "1.1.0", "modules": [],
                         "native_dependencies": [], "runtime_notices": []}
        for owner in ("document", "cast", "voice", "conductor"):
            self.manifest["modules"].append({"module_id": "whisperbook-" + owner,
                "version": "1.1.0" if owner == "voice" else "1.0.0",
                "files": [self.artifact("lib/libwhisperbook_" + owner + ".so", owner.encode())]})
        # Synthetic fixture bytes replace pins only inside this test process. The
        # consumer still uses its real independent hash allowlist in production.
        self.runtime = {name: ("pinned " + name).encode() for name in module.RUNTIME_SHA256}
        self.addCleanup(patch.stopall)
        patch.dict(module.RUNTIME_SHA256,
                   {name: self.digest(data) for name, data in self.runtime.items()}).start()
        for name, data in self.runtime.items():
            self.manifest["native_dependencies"].append(self.artifact("lib/" + name, data))
        for name in ("SHERPA-ONNX-LICENSE", "SHERPA-ONNX-1.13.8-LICENSE",
                     "PIPER-PHONEMIZE-LICENSE", "ESPEAK-NG-COPYING", "piper-sources.json"):
            self.manifest["runtime_notices"].append(self.artifact("licenses/runtime/" + name, name.encode()))

    @staticmethod
    def digest(data):
        return hashlib.sha256(data).hexdigest()

    def artifact(self, name, data):
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
        return {"path": name, "byte_length": len(data), "sha256": self.digest(data)}

    def install(self, digest=None):
        raw = json.dumps(self.manifest).encode()
        path = self.root / "manifest.json"
        path.write_bytes(raw)
        module.install(path, digest or self.digest(raw), self.destination)

    def rejected_without_mutation(self):
        with self.assertRaises((ValueError, FileNotFoundError)):
            self.install()
        self.assertEqual({p.name: p.read_bytes() for p in self.destination.iterdir()},
                         {self.sentinel.name: b"existing"})

    def test_source_free_success(self):
        self.install()
        for name, data in self.runtime.items():
            self.assertEqual((self.destination / name).read_bytes(), data)
        self.assertEqual(self.sentinel.read_bytes(), b"voice")
        self.assertEqual(json.loads((self.destination / "release-manifest.json").read_bytes()), self.manifest)

    def test_legacy_contract_without_piper(self):
        self.manifest["contract_version"] = "1.0.0"
        self.manifest["modules"][2]["version"] = "1.0.0"
        self.manifest["native_dependencies"].pop()
        self.manifest["runtime_notices"] = []
        self.install()
        self.assertFalse((self.destination / "libsherpa-onnx-piper.so").exists())

    def test_script_windows_contract_bundle(self):
        self.manifest["contract_version"] = "1.2.0"
        self.install()
        self.assertEqual(self.sentinel.read_bytes(), b"voice")
        self.assertEqual(json.loads((self.destination / "release-manifest.json").read_bytes()), self.manifest)

    def test_script_windows_contract_still_checks_all_artifact_bytes(self):
        self.manifest["contract_version"] = "1.2.0"
        (self.root / "lib/libwhisperbook_conductor.so").write_bytes(b"tampered")
        self.rejected_without_mutation()

    def test_tampered_piper(self):
        (self.root / "lib/libsherpa-onnx-piper.so").write_bytes(b"tampered")
        self.rejected_without_mutation()

    def test_self_consistent_unpinned_piper(self):
        self.manifest["native_dependencies"][-1] = self.artifact("lib/libsherpa-onnx-piper.so", b"replacement")
        self.rejected_without_mutation()

    def test_missing_piper_manifest_entry(self):
        self.manifest["native_dependencies"].pop()
        self.rejected_without_mutation()

    def test_missing_piper_file(self):
        (self.root / "lib/libsherpa-onnx-piper.so").unlink()
        self.rejected_without_mutation()

    def test_missing_all_runtime_entries(self):
        self.manifest["native_dependencies"] = []
        self.rejected_without_mutation()

    def test_missing_shared_ort(self):
        self.manifest["native_dependencies"] = [entry for entry in self.manifest["native_dependencies"]
                                                if entry["path"] != "lib/libonnxruntime.so"]
        self.rejected_without_mutation()

    def test_missing_notice(self):
        self.manifest["runtime_notices"].pop()
        self.rejected_without_mutation()

    def test_tampered_notice(self):
        (self.root / "licenses/runtime/ESPEAK-NG-COPYING").write_bytes(b"tampered")
        self.rejected_without_mutation()

    def test_duplicate_runtime(self):
        self.manifest["native_dependencies"].append(self.manifest["native_dependencies"][-1])
        self.rejected_without_mutation()

    def test_unknown_runtime(self):
        self.manifest["native_dependencies"].append(self.artifact("lib/libunknown.so", b"unknown"))
        self.rejected_without_mutation()

    def test_late_module_tamper(self):
        (self.root / "lib/libwhisperbook_conductor.so").write_bytes(b"tampered")
        self.rejected_without_mutation()

    def test_symlink_runtime(self):
        path = self.root / "lib/libsherpa-onnx-piper.so"
        data = path.read_bytes()
        path.unlink()
        target = self.root / "other.so"
        target.write_bytes(data)
        path.symlink_to(target)
        self.rejected_without_mutation()

    def test_unsafe_path(self):
        entry = self.manifest["native_dependencies"][-1]
        entry["path"] = "lib/../lib/libsherpa-onnx-piper.so"
        self.rejected_without_mutation()

    def test_unknown_contract(self):
        self.manifest["contract_version"] = "1.3.0"
        self.rejected_without_mutation()

    def test_manifest_digest(self):
        with self.assertRaisesRegex(ValueError, "digest mismatch"):
            self.install("0" * 64)
        self.assertEqual(self.sentinel.read_bytes(), b"existing")


if __name__ == "__main__":
    unittest.main()
