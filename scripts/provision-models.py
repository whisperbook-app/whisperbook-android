#!/usr/bin/env python3
"""Provision developer test weights through the same exact-byte verifier as the app's Models import."""
import argparse
import hashlib
import json
import subprocess
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
p = argparse.ArgumentParser(description=__doc__)
p.add_argument('--serial', required=True)
p.add_argument('--voice-directory', type=Path)
p.add_argument('--cast-file', type=Path)
p.add_argument('--adb', default='/opt/homebrew/share/android-commandlinetools/platform-tools/adb')
p.add_argument('--package', default='com.whisperbook.modular.debug')
a = p.parse_args()
adb = [a.adb, '-s', a.serial]

def verify(file, ref):
    hash = hashlib.sha256()
    with file.open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024*1024), b''): hash.update(chunk)
    digest = hash.hexdigest()
    if file.stat().st_size != ref['byte_length'] or digest != ref['sha256']: raise ValueError(f'Pinned model mismatch: {file.name}')

def push(file, name):
    subprocess.run(adb + ['shell', 'run-as', a.package, 'mkdir', '-p', 'files/model-provision'], check=True)
    with file.open('rb') as stream:
        subprocess.run(adb + ['shell', '-T', 'run-as', a.package, 'sh', '-c', f'"cat > files/model-provision/{name}"'], stdin=stream, check=True)

with tempfile.TemporaryDirectory(prefix='whisperbook-models-') as tmp:
    if a.voice_directory:
        catalog = json.loads((ROOT/'app/src/main/assets/models/voice.json').read_text())
        archive = Path(tmp)/'voice.zip'
        with zipfile.ZipFile(archive, 'w', compression=zipfile.ZIP_STORED) as output:
            for entry in catalog['files']:
                file = a.voice_directory/entry['filename']; verify(file, entry['artifact']); output.write(file, entry['filename'])
        push(archive, 'voice.zip')
    if a.cast_file:
        catalog = json.loads((ROOT/'app/src/main/assets/models/cast.json').read_text())
        verify(a.cast_file, catalog['files'][0]['artifact']); push(a.cast_file, 'cast.gguf')
result = subprocess.run(adb + ['shell', 'am', 'instrument', '-w', '-e', 'class', 'com.whisperbook.modular.NeuralIntegrationTest#installPinnedPacks', a.package+'.test/androidx.test.runner.AndroidJUnitRunner'], check=True, capture_output=True, text=True)
print(result.stdout)
if 'OK (' not in result.stdout: raise SystemExit('Model pack verification did not pass')
