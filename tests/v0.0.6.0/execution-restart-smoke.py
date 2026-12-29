#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Public O0 smoke: real jar, real DAG/tool events, stop JVM, restart same workRoot, query again."""
import json
import pathlib
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

REPO = pathlib.Path(__file__).resolve().parents[2]
JAR = REPO / 'target' / 'aether-0.0.6.0.jar'
OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def free_port():
    with socket.socket() as sock:
        sock.bind(('127.0.0.1', 0))
        return sock.getsockname()[1]


def request(base, method, path, body=None, token=None):
    headers = {'Accept': 'application/json'}
    data = None
    if body is not None:
        headers['Content-Type'] = 'application/json'
        data = json.dumps(body, ensure_ascii=False).encode('utf-8')
    if token:
        headers['Authorization'] = 'Bearer ' + token
    req = urllib.request.Request(base + path, data=data, headers=headers, method=method)
    try:
        with OPENER.open(req, timeout=15) as response:
            raw = response.read().decode('utf-8')
            return response.status, json.loads(raw) if raw else {}
    except urllib.error.HTTPError as error:
        raw = error.read().decode('utf-8', errors='replace')
        raise AssertionError('%s %s -> %s %s' % (method, path, error.code, raw[:1000]))


def wait_ready(base):
    deadline = time.time() + 60
    while time.time() < deadline:
        try:
            status, body = request(base, 'GET', '/api/v1/health')
            if status == 200 and body.get('ok'):
                return
        except Exception:
            pass
        time.sleep(.3)
    raise AssertionError('application did not become healthy')


def login(base):
    _, body = request(base, 'POST', '/api/v1/auth/login', {'username': 'AetherEvolve', 'password': '123456'})
    assert body.get('ok') and body.get('accessToken'), body
    return body['accessToken']


def start_jar(workroot, port, log_path):
    log = open(log_path, 'w', encoding='utf-8')
    proc = subprocess.Popen(
        ['java', '-jar', str(JAR), '--server.address=127.0.0.1', '--server.port=' + str(port),
         '--aether.work-root=' + str(workroot)],
        stdout=log, stderr=subprocess.STDOUT,
        creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
    return proc, log


def stop_jar(proc, log):
    if proc is not None and proc.poll() is None:
        proc.terminate()
        try:
            proc.wait(timeout=10)
        except Exception:
            proc.kill()
            proc.wait(timeout=5)
    if log is not None:
        log.close()


def eventually_task(base, token, task_id):
    deadline = time.time() + 20
    task = None
    while time.time() < deadline:
        _, task = request(base, 'GET', '/api/v1/tasks/' + task_id, token=token)
        if task.get('status') in ('succeeded', 'failed', 'blocked'):
            return task
        time.sleep(.1)
    raise AssertionError('DAG task did not finish: %r' % (task,))


def event_ids(events):
    return [item['eventId'] for item in events['events']]


def main():
    if not JAR.is_file():
        raise RuntimeError('missing jar: ' + str(JAR) + ' (build first)')
    workroot = pathlib.Path(tempfile.mkdtemp(prefix='aether-o0-restart-'))
    temp_logs = pathlib.Path(tempfile.mkdtemp(prefix='aether-o0-restart-logs-'))
    port = free_port()
    base = 'http://127.0.0.1:' + str(port)
    proc = log = None
    first_log = temp_logs / 'first.log'
    second_log = temp_logs / 'second.log'
    try:
        proc, log = start_jar(workroot, port, first_log)
        wait_ready(base)
        token = login(base)
        node = {
            'id': 'write-file', 'title': 'write file', 'kind': 'tool', 'toolName': 'file-write',
            'arguments': {'path': 'o0/restart.txt', 'content': 'o0-restart-secret'},
            'dependsOn': [],
        }
        _, created = request(base, 'POST', '/api/v1/tasks', {
            'goal': 'public O0 restart smoke', 'autoStart': True, 'maxParallelism': 1, 'nodes': [node],
        }, token=token)
        task_id = created['taskId']
        task = eventually_task(base, token, task_id)
        assert task.get('status') == 'succeeded', task
        _, events_before = request(base, 'GET', '/api/v1/execution/events?taskId=' + task_id + '&limit=50', token=token)
        assert len(events_before['events']) == 4, events_before
        assert set(item['type'] for item in events_before['events']) == {
            'dag.attempt.started', 'dag.attempt.completed', 'tool.call.started', 'tool.call.completed'}, events_before
        assert 'o0-restart-secret' not in json.dumps(events_before, ensure_ascii=False), 'tool payload leaked into events'
        _, timeline_before = request(base, 'GET', '/api/v1/execution/timeline?taskId=' + task_id, token=token)
        assert timeline_before['groupCount'] == 1 and timeline_before['operations'][0]['status'] == 'succeeded', timeline_before
        tool_call_id = next(item['toolCallId'] for item in events_before['events'] if item['type'] == 'tool.call.started')
        _, direct = request(base, 'POST', '/api/v1/tools/system-info/invoke', {'arguments': {}}, token=token)
        direct_id = direct['toolCallId']
        _, direct_events = request(base, 'GET', '/api/v1/execution/events?toolCallId=' + direct_id, token=token)
        assert len(direct_events['events']) == 2 and direct_events['events'][0]['taskId'] is None, direct_events
        assert direct_events['events'][0]['linkage']['taskId'] == 'unlinked', direct_events

        stop_jar(proc, log)
        proc = log = None
        time.sleep(.5)
        proc, log = start_jar(workroot, port, second_log)
        wait_ready(base)
        token = login(base)
        _, events_after = request(base, 'GET', '/api/v1/execution/events?taskId=' + task_id + '&limit=50', token=token)
        assert event_ids(events_after) == event_ids(events_before), (event_ids(events_before), event_ids(events_after))
        assert [item['status'] for item in events_after['events']] == [item['status'] for item in events_before['events']]
        _, timeline_after = request(base, 'GET', '/api/v1/execution/timeline?taskId=' + task_id, token=token)
        assert timeline_after['operations'][0]['status'] == 'succeeded', timeline_after
        assert timeline_after['operations'][0]['toolCallIds'] == [tool_call_id], timeline_after
        _, direct_after = request(base, 'GET', '/api/v1/execution/events?toolCallId=' + direct_id, token=token)
        assert len(direct_after['events']) == 2, direct_after
        _, health = request(base, 'GET', '/api/v1/execution/health', token=token)
        assert 3 in health['eventStore']['schemaVersions'], health
        assert health['ingest']['available'] is True and health['ingest']['writeFailures'] == 0, health
        print(json.dumps({
            'ok': True, 'taskId': task_id, 'toolCallId': tool_call_id, 'eventIds': event_ids(events_after),
            'timelineStatus': timeline_after['operations'][0]['status'],
            'schemaVersions': health['eventStore']['schemaVersions'],
            'restartVerified': True,
        }, ensure_ascii=False))
        print('EXECUTION_RESTART_SMOKE_OK')
    except Exception:
        for path in (first_log, second_log):
            if path.is_file():
                print('--- ' + path.name + ' tail ---')
                print('\n'.join(path.read_text(encoding='utf-8', errors='replace').splitlines()[-25:]))
        raise
    finally:
        stop_jar(proc, log)
        shutil.rmtree(workroot, ignore_errors=True)
        shutil.rmtree(temp_logs, ignore_errors=True)


if __name__ == '__main__':
    try:
        main()
    except Exception as error:
        print('EXECUTION_RESTART_SMOKE_FAILED:', error)
        sys.exit(1)
