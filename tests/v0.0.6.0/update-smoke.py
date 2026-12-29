#!/usr/bin/env python3
"""Public 0.0.6.0 self-update smoke. Requires Python 3.9+, JDK25+ and the packaged 0.0.6.0 jars."""
from __future__ import annotations

import functools
import hashlib
import http.server as httpserver
import json
import os
import pathlib
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request
import uuid
import zipfile

REPO = pathlib.Path(__file__).resolve().parents[2]
JAR = REPO / 'target' / 'aether-0.0.6.0.jar'
SUPERVISOR = REPO / 'target' / 'aether-0.0.6.0-supervisor.jar'
BASE_VERSION = '0.0.6.0'
OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))
TMP = pathlib.Path(tempfile.mkdtemp(prefix='aether-update-smoke-'))
WORK = TMP / 'work'
UPDATES = TMP / 'updates'
FIX = TMP / 'fixtures'
LOG = TMP / 'supervisor.log'
PORT = 18133
BASE = f'http://127.0.0.1:{PORT}'
proc = None
log_handle = None
token = ''


def sha(data):
    return hashlib.sha256(data).hexdigest()


def http(method, path, body=None, auth=True, expect=None, headers=None):
    hdrs = dict(headers or {})
    if auth and token:
        hdrs['Authorization'] = 'Bearer ' + token
    data = None
    if isinstance(body, dict):
        data = json.dumps(body).encode('utf-8')
        hdrs['Content-Type'] = 'application/json'
    elif isinstance(body, bytes):
        data = body
    req = urllib.request.Request(BASE + path, data=data, method=method, headers=hdrs)
    try:
        with OPENER.open(req, timeout=120) as resp:
            status = resp.status
            raw = resp.read()
    except urllib.error.HTTPError as exc:
        status = exc.code
        raw = exc.read()
    try:
        payload = json.loads(raw.decode('utf-8'))
    except Exception:
        payload = {'raw': raw[:500].decode('utf-8', 'replace')}
    if expect is not None:
        assert status == expect, (method, path, status, payload)
    return status, payload


def login():
    global token
    _, body = http('POST', '/api/v1/auth/login', {'username': 'AetherEvolve', 'password': '123456'}, auth=False, expect=200)
    token = body['accessToken']


def start():
    global proc, log_handle
    log_handle = open(LOG, 'a', encoding='utf-8')
    java = shutil.which('java')
    if not java:
        java_home = os.environ.get('JAVA_HOME')
        if not java_home:
            raise RuntimeError('java is not on PATH and JAVA_HOME is not set')
        java = str(pathlib.Path(java_home) / 'bin' / ('java.exe' if os.name == 'nt' else 'java'))
    args = [java, f'-Daether.bundled.jar={JAR}', '-jar', str(SUPERVISOR), '--server.address=127.0.0.1',
            f'--server.port={PORT}', f'--aether.work-root={WORK}', f'--aether.update.root={UPDATES}']
    kwargs = {'stdout': log_handle, 'stderr': subprocess.STDOUT}
    if os.name == 'nt':
        kwargs['creationflags'] = getattr(subprocess, 'CREATE_NO_WINDOW', 0)
    else:
        kwargs['start_new_session'] = True
    proc = subprocess.Popen(args, **kwargs)


def stop():
    global proc
    if proc is not None and proc.poll() is None:
        if os.name == 'nt':
            subprocess.run(['taskkill', '/PID', str(proc.pid), '/T', '/F'], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        else:
            try:
                os.killpg(proc.pid, signal.SIGKILL)
            except Exception:
                proc.kill()
        try:
            proc.wait(timeout=8)
        except Exception:
            proc.kill()
    proc = None


def wait_version(version, timeout=50):
    deadline = time.time() + timeout
    last = None
    while time.time() < deadline:
        try:
            status, body = http('GET', '/api/v1/version', auth=False)
            if status == 200:
                last = body.get('coreVersion')
                if last == version:
                    time.sleep(0.8)
                    hstatus, health = http('GET', '/api/v1/health', auth=False)
                    if hstatus == 200 and health.get('status') == 'UP':
                        login()
                        return
        except Exception:
            pass
        time.sleep(0.3)
    raise AssertionError(f'version {version} not healthy in {timeout}s, last={last}')


def multipart(fields, file_field, file_path):
    boundary = '----aether-' + uuid.uuid4().hex
    chunks = []
    for key, value in fields.items():
        chunks.append(f'--{boundary}\r\nContent-Disposition: form-data; name="{key}"\r\n\r\n{value}\r\n'.encode())
    chunks.append(f'--{boundary}\r\nContent-Disposition: form-data; name="{file_field}"; filename="{pathlib.Path(file_path).name}"\r\nContent-Type: application/zip\r\n\r\n'.encode())
    chunks.append(pathlib.Path(file_path).read_bytes())
    chunks.append(f'\r\n--{boundary}--\r\n'.encode())
    return b''.join(chunks), {'Content-Type': 'multipart/form-data; boundary=' + boundary}


def upload(path, activate, sha_value=None, expect=200):
    fields = {'activate': 'true' if activate else 'false'}
    if sha_value:
        fields['sha256'] = sha_value
    body, headers = multipart(fields, 'file', path)
    return http('POST', '/api/v1/updates/upload', body, expect=expect, headers=headers)[1]


def status():
    return http('GET', '/api/v1/updates', expect=200)[1]


def synthetic_jar(base_bytes, version, target):
    old = BASE_VERSION.encode()
    new = version.encode()
    assert len(new) == len(old)
    with zipfile.ZipFile(BASE_JAR) as zin, zipfile.ZipFile(target, 'w') as zout:
        for info in zin.infolist():
            data = zin.read(info.filename)
            if info.filename.endswith('.class') or info.filename.endswith('MANIFEST.MF'):
                data = data.replace(old, new)
            zout.writestr(info, data)
    return target


def make_package(version, jar_path, kind='core', bad_sha=False, legacy=False, output=None):
    jar_bytes = pathlib.Path(jar_path).read_bytes()
    artifact_sha = '0' * 64 if bad_sha else sha(jar_bytes)
    top = f'aether-evolve-{version}'
    target = FIX / (output or f'aether-evolve-{version}.zip')
    with zipfile.ZipFile(target, 'w', compression=zipfile.ZIP_DEFLATED) as out:
        if legacy:
            out.writestr(f'{top}/lib/aether-{version}.jar', jar_bytes)
            out.writestr(f'{top}/RUNNING.md', 'legacy layout fixture\n')
        else:
            entry_path = f'lib/aether-{version}.jar'
            manifest = {
                'schemaVersion': 1, 'kind': kind, 'id': 'aether-evolve' if kind == 'core' else 'example.echo',
                'version': version, 'title': 'Synthetic update smoke fixture', 'minUpdaterVersion': '0.0.6.0',
                'source': {'tag': 'v' + version, 'commit': 'synthetic-test-fixture'},
                'entry': {'jar': entry_path, 'sha256': artifact_sha, 'size': len(jar_bytes)},
                'artifacts': [{'path': entry_path, 'role': 'executable-jar', 'sha256': artifact_sha, 'size': len(jar_bytes)}] if kind == 'core' else [],
                'plugins': [],
            }
            out.writestr(f'{top}/aether-release.json', json.dumps(manifest, indent=2))
            if kind == 'core':
                out.writestr(f'{top}/{entry_path}', jar_bytes)
    return target


def step(name, data):
    print('[PASS]', name, json.dumps(data, ensure_ascii=False))


def main():
    global BASE_JAR
    if not JAR.is_file() or not SUPERVISOR.is_file():
        raise RuntimeError(f'build target jars first: {JAR} and {SUPERVISOR}')
    FIX.mkdir(parents=True)
    WORK.mkdir(parents=True)
    UPDATES.mkdir(parents=True)
    BASE_JAR = JAR
    jar311 = synthetic_jar(JAR.read_bytes(), '0.0.6.1', FIX / 'aether-0.0.6.1.jar')
    jar_legacy = synthetic_jar(JAR.read_bytes(), '0.0.0.0', FIX / 'aether-0.0.0.0-legacy.jar')
    package311 = make_package('0.0.6.1', jar311)
    package310 = make_package('0.0.6.0', JAR)
    legacy = make_package('0.0.0.0', jar_legacy, legacy=True)
    bad_manifest = make_package('0.0.6.2', jar311, bad_sha=True)
    plugin = make_package('1.0.0.0', jar311, kind='plugin')
    truncated = FIX / 'truncated.zip'
    truncated.write_bytes(package311.read_bytes()[:package311.stat().st_size // 2])

    start()
    wait_version('0.0.6.0')
    st = status()
    assert st['supervisorMode'] is True and st['active']['version'] == '0.0.6.0'
    step('baseline supervisor + active pointer', {'active': st['active']['version']})

    body = upload(legacy, False)
    assert body['package']['legacy'] is True and body['package']['version'] == '0.0.0.0' and not body['activated']
    assert status()['active']['version'] == '0.0.6.0'
    step('legacy v0.0.0.0 zip layout accepted + preflight', {'legacy': True, 'activeUnchanged': True})

    assert upload(truncated, False, expect=400)['error']['code'] == 'PACKAGE_INVALID'
    assert upload(package311, False, sha_value='0' * 64, expect=422)['error']['code'] == 'UPDATE_SHA256_MISMATCH'
    assert upload(bad_manifest, False, expect=400)['error']['code'] == 'PACKAGE_INVALID'
    assert upload(plugin, False, expect=501)['error']['code'] == 'PLUGIN_UPDATE_PREWIRED_ONLY'
    assert status()['active']['version'] == '0.0.6.0'
    step('bad/truncated/SHA-mismatch/plugin-prewire rejected without replacing active', {'active': '0.0.6.0'})

    body = upload(package311, True)
    assert body['activated'] and body['restartRequested'] and body['mode'] == 'upgrade'
    wait_version('0.0.6.1')
    st = status()
    assert st['active']['version'] == '0.0.6.1' and st['previous']['version'] == '0.0.6.0'
    step('upgrade 0.0.6.0 -> 0.0.6.1 + auto-restart', {'active': st['active']['version']})

    rb = http('POST', '/api/v1/updates/rollback', {'autoRestart': True}, expect=200)[1]
    assert rb['restartRequested'] and rb['toVersion'] == '0.0.6.0'
    wait_version('0.0.6.0')
    step('manual rollback -> 0.0.6.0', {'active': status()['active']['version']})

    handler = functools.partial(httpserver.SimpleHTTPRequestHandler, directory=str(FIX))
    server = httpserver.ThreadingHTTPServer(('127.0.0.1', 0), handler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        url = f'http://127.0.0.1:{server.server_port}/{package311.name}'
        dl = http('POST', '/api/v1/updates/download', {'url': url, 'activate': True}, expect=200)[1]
        assert dl['activated'] and dl['package']['version'] == '0.0.6.1'
    finally:
        server.shutdown()
    wait_version('0.0.6.1')
    step('URL download + upgrade', {'url': True, 'active': '0.0.6.1'})

    body = upload(package310, True)
    assert body['mode'] == 'downgrade' and body['toVersion'] == '0.0.6.0' and body['restartRequested']
    wait_version('0.0.6.0')
    step('explicit downgrade by local upload -> 0.0.6.0', {'mode': body['mode']})

    baseline = status()['active']
    bad_dir = UPDATES / 'versions' / '0.0.6.99'
    bad_dir.mkdir(parents=True, exist_ok=True)
    bad_jar = bad_dir / 'aether-0.0.6.99.jar'
    bad_jar.write_bytes(b'not a runnable jar - boot failure simulation')
    stop()
    if log_handle:
        log_handle.close()
    props = '\n'.join([
        'schemaVersion=1',
        'active.version=0.0.6.99', 'active.path=' + bad_jar.as_posix(), 'active.sha256=' + sha(bad_jar.read_bytes()),
        'previous.version=' + baseline['version'], 'previous.path=' + pathlib.Path(baseline['path']).as_posix(),
        'previous.sha256=' + baseline['sha256'], '',
    ])
    (UPDATES / 'state.properties').write_text(props, encoding='utf-8')
    start()
    wait_version('0.0.6.0')
    st = status()
    assert st['active']['version'] == '0.0.6.0' and st['lastFailed']['version'] == '0.0.6.99'
    step('supervisor automatic rollback after boot failure', {'active': st['active']['version'], 'lastFailed': st['lastFailed']['version']})
    print('UPDATE_SMOKE_OK')


if __name__ == '__main__':
    try:
        main()
    except Exception as exc:
        print('UPDATE_SMOKE_FAILED:', repr(exc))
        if LOG.exists():
            print('--- supervisor log tail ---')
            print('\n'.join(LOG.read_text(encoding='utf-8', errors='replace').splitlines()[-25:]))
        raise
    finally:
        stop()
        if log_handle:
            try:
                log_handle.close()
            except Exception:
                pass
        shutil.rmtree(TMP, ignore_errors=True)
