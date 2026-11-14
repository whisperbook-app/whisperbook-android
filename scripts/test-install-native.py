#!/usr/bin/env python3
"""Check that optional runtime dependencies are fully verified before replacing any library."""
import hashlib
import importlib.util
import json
import tempfile
from pathlib import Path

spec = importlib.util.spec_from_file_location('install_native', Path(__file__).with_name('install-native.py'))
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
with tempfile.TemporaryDirectory() as tmp:
    root = Path(tmp)
    (root/'lib').mkdir()
    modules = []
    for owner in ['document', 'cast', 'voice', 'conductor']:
        name = f'libwhisperbook_{owner}.so'
        data = owner.encode()
        (root/'lib'/name).write_bytes(data)
        modules.append({'module_id': 'whisperbook-'+owner, 'files':[{'path':'lib/'+name,'byte_length':len(data),'sha256':hashlib.sha256(data).hexdigest()}]})
    data = b'pinned runtime'
    runtime = root/'lib/libonnxruntime.so'
    runtime.write_bytes(data)
    manifest = {'bundle_version':1,'target':'aarch64-linux-android','contract_version':'1.0.0','modules':modules,'native_dependencies':[{'path':'lib/libonnxruntime.so','byte_length':len(data),'sha256':hashlib.sha256(data).hexdigest()}]}
    path = root/'manifest.json'
    raw = json.dumps(manifest).encode(); path.write_bytes(raw)
    destination = root/'installed'; destination.mkdir()
    sentinel = destination/'libwhisperbook_voice.so'; sentinel.write_bytes(b'existing')
    runtime.write_bytes(b'tampered')
    try: module.install(path, hashlib.sha256(raw).hexdigest(), destination)
    except ValueError: pass
    else: raise AssertionError('Tampered dependency was accepted')
    assert sentinel.read_bytes() == b'existing', 'Partial installation happened before all bytes were verified'
    runtime.write_bytes(data)
    module.install(path, hashlib.sha256(raw).hexdigest(), destination)
    assert (destination/'libonnxruntime.so').read_bytes() == data
    assert sentinel.read_bytes() == b'voice'
    manifest['contract_version'] = '1.1.0'
    raw = json.dumps(manifest).encode(); path.write_bytes(raw)
    module.install(path, hashlib.sha256(raw).hexdigest(), destination)
    manifest['contract_version'] = '1.2.0'
    raw = json.dumps(manifest).encode(); path.write_bytes(raw)
    try: module.install(path, hashlib.sha256(raw).hexdigest(), destination)
    except ValueError: pass
    else: raise AssertionError('Unknown contract semantics were accepted')
print('Native bundle runtime verification and no-partial-mutation checks passed')
