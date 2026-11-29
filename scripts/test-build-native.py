#!/usr/bin/env python3
"""Run build-native.sh against a stand-in cargo. Cast must be built with its NPU and GPU paths, against the
QNN headers the script's own variable names, and a Cast library without one of them is never installed.

The stand-in writes what a real build gives: a Cast library compiled without a feature carries Cast's
refusal text for that path ("this build of Cast has no NPU path", "... no GPU path").
"""
import os
import subprocess
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).with_name("build-native.sh")
MODULES = ("document", "cast", "voice", "conductor")

FAKE_CARGO = r"""#!/bin/sh
manifest=""; features=""; prev=""
for a in "$@"; do
  [ "$prev" = "--manifest-path" ] && manifest=$a
  [ "$prev" = "--features" ] && features=$a
  prev=$a
done
module=$(basename "$(dirname "$manifest")"); module=${module#whisperbook-}
echo "$module|$features|${QNN_SDK_ROOT:-}" >> "$CALLS"
out="$CARGO_TARGET_DIR/aarch64-linux-android/release"; mkdir -p "$out"
text="built $module"
if [ "$module" = cast ]; then
  case ",$features," in *,htp,*) [ "${FAKE_DROP_FEATURE:-}" = htp ] && text="$text; this build of Cast has no NPU path" ;;
    *) text="$text; this build of Cast has no NPU path" ;; esac
  case ",$features," in *,gpu,*) [ "${FAKE_DROP_FEATURE:-}" = gpu ] && text="$text; this build of Cast has no GPU path" ;;
    *) text="$text; this build of Cast has no GPU path" ;; esac
fi
printf '%s' "$text" > "$out/libwhisperbook_$module.so"
"""


class BuildNativeTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        base = Path(temp.name)
        self.root = base / "app-repo"
        (self.root / "scripts").mkdir(parents=True)
        (self.root / "scripts" / "build-native.sh").write_bytes(SCRIPT.read_bytes())
        cargo = self.root / ".toolchain" / "cargo" / "bin" / "cargo"
        cargo.parent.mkdir(parents=True)
        cargo.write_text(FAKE_CARGO)
        cargo.chmod(0o755)
        self.releases = base / "releases"
        for module in MODULES:
            (self.releases / f"whisperbook-{module}").mkdir(parents=True)
            (self.releases / f"whisperbook-{module}" / "Cargo.toml").write_text("")
        self.headers = base / "qairt-2.52"
        (self.headers / "include" / "QNN").mkdir(parents=True)
        (self.headers / "include" / "QNN" / "QnnInterface.h").write_text("")
        self.libs = self.root / "app" / "src" / "main" / "jniLibs" / "arm64-v8a"
        self.libs.mkdir(parents=True)
        self.previous_cast = self.libs / "libwhisperbook_cast.so"
        self.previous_cast.write_bytes(b"the Cast library already bundled")
        self.calls = base / "calls.txt"

    def run_script(self, **env):
        environment = dict(os.environ, WHISPERBOOK_RELEASE_ROOT=str(self.releases), CALLS=str(self.calls),
                           WHISPERBOOK_QNN_SDK=str(self.headers),
                           # A shell's own QNN_SDK_ROOT may name another SDK (2.44); the script must not use it.
                           QNN_SDK_ROOT="/nonexistent/qairt-2.44")
        environment.update(env)
        return subprocess.run(["sh", str(self.root / "scripts" / "build-native.sh")], env=environment,
                              capture_output=True, text=True)

    def builds(self):
        if not self.calls.exists():
            return {}
        return {module: (features, sdk) for module, features, sdk in
                (line.split("|") for line in self.calls.read_text().splitlines())}

    def test_cast_is_built_with_its_npu_and_gpu_paths_against_the_named_headers(self):
        result = self.run_script()
        self.assertEqual(result.returncode, 0, result.stderr)
        builds = self.builds()
        self.assertEqual(set(builds), set(MODULES))
        features, sdk = builds["cast"]
        self.assertEqual(sorted(features.split(",")), ["gpu", "htp"])
        self.assertEqual(sdk, str(self.headers))
        for module in ("document", "voice", "conductor"):
            self.assertEqual(builds[module][0], "", module)
        installed = self.previous_cast.read_text()
        self.assertEqual(installed, "built cast")
        for module in MODULES:
            self.assertTrue((self.libs / f"libwhisperbook_{module}.so").is_file(), module)

    def test_missing_headers_stop_the_script_before_any_build(self):
        result = self.run_script(WHISPERBOOK_QNN_SDK=str(self.headers.parent / "no-such-sdk"))
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("WHISPERBOOK_QNN_SDK", result.stderr)
        self.assertEqual(self.builds(), {})
        self.assertEqual(self.previous_cast.read_bytes(), b"the Cast library already bundled")

    def test_a_cast_library_without_its_gpu_path_is_not_installed(self):
        result = self.run_script(FAKE_DROP_FEATURE="gpu")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("GPU", result.stderr)
        self.assertEqual(self.previous_cast.read_bytes(), b"the Cast library already bundled")

    def test_a_cast_library_without_its_npu_path_is_not_installed(self):
        result = self.run_script(FAKE_DROP_FEATURE="htp")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("NPU", result.stderr)
        self.assertEqual(self.previous_cast.read_bytes(), b"the Cast library already bundled")


if __name__ == "__main__":
    unittest.main()
