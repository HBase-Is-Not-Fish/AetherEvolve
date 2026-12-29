#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Public 0.0.7.0 Auto complexity routing smoke (stdlib only).

Starts the packaged jar with a temporary workRoot and a local OpenAI-compatible stub, then verifies:
- default 5/5 stars keep the default target (no random rerouting);
- explicit model lock bypasses built-in and plugin routing;
- Auto mode routes simple -> cheapest costStars and complex -> strongest performanceStars within basalt-local;
- user-entered star preferences persist and can be cleared back to 5/5;
- /api/v1/routing thresholds/keywords hot-update and reject invalid values without overwriting;
- the official taiyan.official.complexity-router plugin replaces the built-in policy for Auto calls, falls back to
  the built-in decision when it throws, and disabling it restores the built-in policy;
- call records, O0 events and the token ledger attribute the actual target.
"""
import json
import os
import pathlib
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

REPO = pathlib.Path(__file__).resolve().parents[2]
JAR = REPO / 'target' / 'aether-0.0.7.0.jar'
PLUGIN = REPO / 'examples' / 'plugins' / 'complexity-router-sample' / 'build' / 'taiyan.official.complexity-router' / '1.0.0'
PLUGIN_ID = 'taiyan.official.complexity-router'
PLUGIN_SOURCE = f'plugin:{PLUGIN_ID}@1.0.0:complexity-router'
FLASH = 'Qwen3.8-Flash-Next'
SIMPLE = 'Qwen4-35B-A3B'
DEFAULT_KEYWORDS = ['分析', '设计', '证明', '推理', '规划', '比较', '对比', '架构', '重构', '优化', '排查', '调试', '实现', '详细说明', '一步一步',
                    'step by step', 'analyze', 'analyse', 'design', 'prove', 'reason', 'plan', 'architecture', 'refactor',
                    'optimize', 'debug', 'implement', 'compare', 'strategy', 'trade-off']

checks = []
failures = []


def check(name, condition, detail=''):
    if condition:
        checks.append(name)
        print(f'[PASS] {name}', flush=True)
    else:
        failures.append((name, detail))
        print(f'[FAIL] {name} - {detail}', flush=True)


def require(name, condition, detail=''):
    check(name, condition, detail)
    if not condition:
        raise AssertionError(f'{name}: {detail}')


def free_port():
    with socket.socket() as sock:
        sock.bind(('127.0.0.1', 0))
        return sock.getsockname()[1]


STUB_CALLS = []


class StubHandler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        pass

    def json(self, status, payload):
        body = json.dumps(payload, ensure_ascii=False).encode('utf-8')
        self.send_response(status)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path == '/basalt/v1/models':
            models = []
            for model in (FLASH, SIMPLE):
                models.append({'id': model, 'object': 'model', 'owned_by': 'basalt', 'context_length': 1048576,
                               'architecture': {'input_modalities': ['text', 'image']}})
            self.json(200, {'object': 'list', 'data': models})
            return
        self.json(404, {'error': 'not found'})

    def do_POST(self):
        length = int(self.headers.get('Content-Length', '0'))
        raw = self.rfile.read(length) if length else b'{}'
        try:
            body = json.loads(raw.decode('utf-8'))
        except Exception:
            self.json(400, {'error': 'bad json'})
            return
        if self.path == '/basalt/v1/chat/completions':
            model = body.get('model', '')
            STUB_CALLS.append({'path': self.path, 'model': model})
            total = 12 if model == FLASH else 6
            prompt = 7 if model == FLASH else 4
            completion = 5 if model == FLASH else 2
            self.json(200, {
                'id': 'chatcmpl-routing-smoke', 'model': model,
                'choices': [{'index': 0, 'message': {'role': 'assistant', 'content': f'basalt:{model}'}, 'finish_reason': 'stop'}],
                'usage': {'prompt_tokens': prompt, 'completion_tokens': completion, 'total_tokens': total},
            })
            return
        self.json(404, {'error': 'not found'})


class Client:
    def __init__(self, base):
        self.base = base
        self.token = ''

    def request(self, method, path, body=None):
        data = None if body is None else json.dumps(body, ensure_ascii=False).encode('utf-8')
        req = urllib.request.Request(self.base + path, data=data, method=method)
        if data is not None:
            req.add_header('Content-Type', 'application/json')
        if self.token:
            req.add_header('Authorization', 'Bearer ' + self.token)
        try:
            with urllib.request.urlopen(req, timeout=30) as response:
                text = response.read().decode('utf-8')
                return response.status, (json.loads(text) if text else {})
        except urllib.error.HTTPError as error:
            text = error.read().decode('utf-8', 'replace')
            try:
                return error.code, json.loads(text)
            except Exception:
                return error.code, {'text': text}

    def ok(self, method, path, body=None):
        status, payload = self.request(method, path, body)
        if status != 200:
            raise AssertionError(f'{method} {path} -> HTTP {status}: {payload}')
        return payload

    def get(self, path):
        return self.ok('GET', path)

    def post(self, path, body=None):
        return self.ok('POST', path, body)

    def put(self, path, body=None):
        return self.ok('PUT', path, body)


def question(text):
    return [{'role': 'user', 'content': text}]


def auto_chat(client, model, messages):
    return client.post('/api/v1/models/chat?provider=basalt-local', {'model': model, 'messages': messages, 'routing': 'auto'})


def locked_chat(client, model, messages):
    return client.post('/api/v1/models/chat?provider=basalt-local', {'model': model, 'messages': messages})


def token_summary(client, model):
    payload = client.get(f'/api/v1/observability/tokens?granularity=total&providerId=basalt-local&model={model}')
    return payload['summary']


def routing_config(client, **kwargs):
    body = {'enabled': True, 'maxSimpleChars': 2000, 'maxSimpleMessages': 6, 'complexIfTools': True, 'complexIfImages': True,
            'complexKeywords': DEFAULT_KEYWORDS}
    body.update(kwargs)
    return client.put('/api/v1/routing', body)


def set_stars(client, model, cost, performance):
    return client.put('/api/v1/models/providers/basalt-local/model-preferences',
                      {'modelId': model, 'costStars': cost, 'performanceStars': performance})


def main():
    if not JAR.is_file():
        print(f'JAR not found: {JAR}. Build with scripts\\build.ps1 or mvn package first.', file=sys.stderr)
        return 2
    if not (PLUGIN / 'taiyan-plugin.json').is_file() or not list((PLUGIN / 'lib').glob('*.jar')):
        print(f'Official example plugin package not found: {PLUGIN}. Build examples\\plugins\\complexity-router-sample\\build.ps1 first.', file=sys.stderr)
        return 2
    work_root = pathlib.Path(tempfile.mkdtemp(prefix='aether-routing-smoke-'))
    bundle = work_root / 'plugins' / PLUGIN_ID / '1.0.0'
    shutil.copytree(PLUGIN, bundle)
    java = shutil.which('java') or str(pathlib.Path(os.environ.get('JAVA_HOME', '')) / 'bin' / 'java')
    stub_port = free_port()
    stub = ThreadingHTTPServer(('127.0.0.1', stub_port), StubHandler)
    threading.Thread(target=stub.serve_forever, daemon=True).start()
    port = free_port()
    app_log = open(work_root / 'app.log', 'wb')
    proc = subprocess.Popen([java, '-jar', str(JAR), '--server.address=127.0.0.1', f'--server.port={port}',
                             '--aether.work-root=' + str(work_root)], stdout=app_log, stderr=subprocess.STDOUT)
    base = f'http://127.0.0.1:{port}'
    client = Client(base)
    try:
        ready = False
        for _ in range(120):
            if proc.poll() is not None:
                break
            try:
                status, payload = client.request('GET', '/api/v1/health')
                if status == 200 and payload.get('ok'):
                    ready = True
                    break
            except Exception:
                pass
            time.sleep(0.5)
        require('health: packaged jar starts on an isolated work root', ready, 'see ' + str(work_root / 'app.log'))
        login = client.post('/api/v1/auth/login', {'username': 'AetherEvolve', 'password': '123456'})
        client.token = login['accessToken']

        client.put('/api/v1/models/providers/basalt-local', {
            'id': 'basalt-local', 'displayName': 'Basalt Local', 'type': 'openai-compatible',
            'baseUrl': f'http://127.0.0.1:{stub_port}/basalt/v1', 'apiKey': 'basalt-local', 'fallbackBaseUrls': [],
            'timeoutMs': 5000, 'enabled': True})
        client.post('/api/v1/models/providers/basalt-local/discover?refresh=true')

        overview = client.get('/api/v1/models')
        models = {m['id']: m for m in overview['providers'][0]['models']}
        require('default stars: both Basalt models are 5/5 with source default',
                models[SIMPLE]['costStars'] == 5 and models[SIMPLE]['performanceStars'] == 5
                and models[SIMPLE]['costStarsSource'] == 'default'
                and models[FLASH]['costStars'] == 5 and models[FLASH]['performanceStars'] == 5
                and models[FLASH]['performanceStarsSource'] == 'default', json.dumps(models, ensure_ascii=False))
        routing = client.get('/api/v1/routing')
        require('routing overview: built-in complexity policy active, no plugin yet',
                routing['builtinRouter']['name'] == 'builtin:complexity' and routing['builtinRouter']['enabled'] is True
                and routing['activePluginRouter'] is None and routing['pluginTimeoutMs'] == 1000, routing)

        # All 5/5 -> ties keep the default target, never random.
        tied = auto_chat(client, FLASH, question('hello'))
        check('default 5/5 tie keeps the requested default target (Auto, simple)', tied['routing']['status'] == 'unchanged'
              and tied['routing']['selectedModel'] == FLASH and tied['routing']['complexity'] == 'simple'
              and tied['response']['choices'][0]['content'] == f'basalt:{FLASH}', tied.get('routing'))
        tied_complex = auto_chat(client, SIMPLE, question('请证明勾股定理'))
        check('default 5/5 tie keeps the requested default target (Auto, complex)', tied_complex['routing']['status'] == 'unchanged'
              and tied_complex['routing']['selectedModel'] == SIMPLE and tied_complex['routing']['complexity'] == 'complex',
              tied_complex.get('routing'))

        # Explicit model lock bypasses routing even if stars differ later.
        locked = locked_chat(client, FLASH, question('请证明勾股定理'))
        require('locked call bypasses routing and keeps explicit model',
                locked['routing']['status'] == 'locked' and locked['routing']['router'] == 'explicit:model-lock'
                and locked['routing']['selectedModel'] == FLASH
                and locked['response']['choices'][0]['content'] == f'basalt:{FLASH}', locked.get('routing'))

        simple_before = token_summary(client, SIMPLE)
        flash_before = token_summary(client, FLASH)
        saved = set_stars(client, SIMPLE, 2, 5)
        check('user registers cheapest star (Qwen4-35B-A3B costStars=2)', saved['model']['costStars'] == 2
              and saved['model']['costStarsSource'] == 'manual', saved.get('model'))
        saved = set_stars(client, FLASH, 8, 9)
        check('user registers strongest star (Qwen3.8-Flash-Next performanceStars=9)',
              saved['model']['performanceStars'] == 9 and saved['model']['performanceStarsSource'] == 'manual', saved.get('model'))

        simple = auto_chat(client, FLASH, question('你好'))
        require('Auto simple request routes to cheapest candidate Qwen4-35B-A3B',
                simple['routing']['status'] == 'routed' and simple['routing']['router'] == 'builtin:complexity'
                and simple['routing']['complexity'] == 'simple' and simple['routing']['selectedModel'] == SIMPLE
                and simple['response']['choices'][0]['content'] == f'basalt:{SIMPLE}'
                and 'costStars=2' in simple['routing']['reason'], simple.get('routing'))
        simple_call = client.get('/api/v1/model-calls/' + simple['callId'])['call']
        require('routed call record follows actual target Qwen4-35B-A3B',
                simple_call['providerId'] == 'basalt-local' and simple_call['model'] == SIMPLE
                and simple_call['request']['model'] == SIMPLE and simple_call['routing']['status'] == 'routed'
                and simple_call['routing']['requestedModel'] == FLASH, simple_call.get('routing'))
        simple_events = client.get('/api/v1/execution/events?callId=' + simple['callId'])['events']
        require('O0 events carry routed routing metadata and actual target',
                len(simple_events) == 2 and all(e['payload']['routing']['status'] == 'routed' for e in simple_events)
                and simple_events[1]['payload']['model'] == SIMPLE
                and simple_events[1]['payload']['tokenLedgerRecorded'] is True, simple_events)
        simple_after = token_summary(client, SIMPLE)
        check('token ledger attributes the simple call to actual Qwen4-35B-A3B (+6 tokens)',
              simple_after['requests'] == simple_before['requests'] + 1
              and simple_after['totalTokens'] == simple_before['totalTokens'] + 6, simple_after)

        complex_answer = auto_chat(client, SIMPLE, question('请证明勾股定理'))
        require('Auto complex request routes to strongest candidate Qwen3.8-Flash-Next',
                complex_answer['routing']['status'] == 'routed' and complex_answer['routing']['complexity'] == 'complex'
                and complex_answer['routing']['complexityReason'] == 'keyword: 证明'
                and complex_answer['routing']['selectedModel'] == FLASH
                and complex_answer['response']['choices'][0]['content'] == f'basalt:{FLASH}'
                and 'performanceStars=9' in complex_answer['routing']['reason'], complex_answer.get('routing'))
        flash_after = token_summary(client, FLASH)
        check('token ledger attributes the complex call to actual Qwen3.8-Flash-Next (+12 tokens)',
              flash_after['requests'] == flash_before['requests'] + 1
              and flash_after['totalTokens'] == flash_before['totalTokens'] + 12, flash_after)

        locked_strong = locked_chat(client, SIMPLE, question('请证明勾股定理'))
        check('locked call is not rerouted by built-in Auto policy',
                locked_strong['routing']['status'] == 'locked' and locked_strong['routing']['selectedModel'] == SIMPLE
                and locked_strong['response']['choices'][0]['content'] == f'basalt:{SIMPLE}', locked_strong.get('routing'))

        routing_config(client, maxSimpleChars=10, maxSimpleMessages=3, complexKeywords=[])
        short_answer = auto_chat(client, FLASH, question('请证明'))
        check('hot config: cleared keywords + short text -> simple -> Qwen4-35B-A3B',
              short_answer['routing']['status'] == 'routed' and short_answer['routing']['complexity'] == 'simple'
              and short_answer['routing']['selectedModel'] == SIMPLE, short_answer.get('routing'))
        eleven_answer = auto_chat(client, FLASH, question('hello world'))
        check('hot config: 11 chars > maxSimpleChars=10 -> complex -> keeps Qwen3.8-Flash-Next',
              eleven_answer['routing']['status'] == 'unchanged' and eleven_answer['routing']['complexity'] == 'complex'
              and eleven_answer['routing']['selectedModel'] == FLASH
              and eleven_answer['routing']['complexityReason'] == 'textChars 11 > maxSimpleChars 10', eleven_answer.get('routing'))
        bad = client.request('PUT', '/api/v1/routing', {'maxSimpleChars': 0})
        check('invalid routing config is rejected with ROUTING_CONFIG_INVALID', bad[0] == 400 and bad[1]['error']['code'] == 'ROUTING_CONFIG_INVALID', bad)
        bad = client.request('PUT', '/api/v1/routing', {'unknownKey': True})
        check('unknown routing config key is rejected without overwriting', bad[0] == 400 and bad[1]['error']['code'] == 'ROUTING_CONFIG_INVALID'
              and client.get('/api/v1/routing')['builtinRouter']['maxSimpleChars'] == 10, bad)

        routing_config(client)

        # Official ModelRouter sample plugin.
        plugins = client.post('/api/v1/plugins/refresh')
        entry = next((p for p in plugins['plugins'] if p['id'] == PLUGIN_ID), None)
        require('official complexity-router plugin is discovered but not auto-enabled',
                entry is not None and entry['activeVersion'] is None
                and entry['versions'][0]['state'] == 'validated', entry)
        enabled = client.post(f'/api/v1/plugins/{PLUGIN_ID}/versions/1.0.0/enable', {'config': {'mode': 'normal'}})
        plugin_entry = next(p for p in enabled['plugins'] if p['id'] == PLUGIN_ID)
        require('official complexity-router plugin enables and reports its router',
                plugin_entry['activeVersion'] == '1.0.0' and plugin_entry['versions'][0]['routers'] == ['complexity-router'], plugin_entry)
        active = client.get('/api/v1/routing')['activePluginRouter']
        require('active plugin router metadata is exposed', active is not None and active['source'] == PLUGIN_SOURCE
                and active['owner'] == PLUGIN_ID and active['pluginVersion'] == '1.0.0', active)

        plugin_simple = auto_chat(client, FLASH, question('你好'))
        require('plugin replaces built-in for Auto simple call -> Qwen4-35B-A3B',
                plugin_simple['routing']['status'] == 'routed' and plugin_simple['routing']['router'] == PLUGIN_SOURCE
                and plugin_simple['routing']['complexity'] == 'simple' and plugin_simple['routing']['selectedModel'] == SIMPLE
                and plugin_simple['routing']['reason'].startswith('complexity-router: simple -> basalt-local/' + SIMPLE),
                plugin_simple.get('routing'))
        plugin_call = client.get('/api/v1/model-calls/' + plugin_simple['callId'])['call']
        require('plugin-routed call record and O0 events carry plugin router and actual target',
                plugin_call['routing']['router'] == PLUGIN_SOURCE and plugin_call['model'] == SIMPLE
                and all(e['payload']['routing']['router'] == PLUGIN_SOURCE for e in client.get('/api/v1/execution/events?callId=' + plugin_simple['callId'])['events']),
                plugin_call.get('routing'))
        plugin_complex = auto_chat(client, SIMPLE, question('请证明勾股定理'))
        require('plugin replaces built-in for Auto complex call -> Qwen3.8-Flash-Next',
                plugin_complex['routing']['status'] == 'routed' and plugin_complex['routing']['router'] == PLUGIN_SOURCE
                and plugin_complex['routing']['complexity'] == 'complex' and plugin_complex['routing']['selectedModel'] == FLASH
                and plugin_complex['routing']['reason'].startswith('complexity-router: complex -> basalt-local/' + FLASH),
                plugin_complex.get('routing'))

        client.post(f'/api/v1/plugins/{PLUGIN_ID}/versions/1.0.0/enable', {'config': {'mode': 'throw'}})
        fallback = auto_chat(client, FLASH, question('你好'))
        require('plugin throw falls back to built-in complexity decision Qwen4-35B-A3B',
                fallback['routing']['status'] == 'fallback' and fallback['routing']['router'] == PLUGIN_SOURCE
                and fallback['routing']['selectedModel'] == SIMPLE
                and 'intentional router failure' in fallback['routing']['fallbackReason']
                and 'builtin-complexity: simple -> basalt-local/' + SIMPLE in fallback['routing']['reason']
                and fallback['response']['choices'][0]['content'] == f'basalt:{SIMPLE}', fallback.get('routing'))
        locked_with_plugin = locked_chat(client, FLASH, question('你好'))
        require('locked call still bypasses a plugin in throw mode',
                locked_with_plugin['routing']['status'] == 'locked' and locked_with_plugin['routing']['router'] == 'explicit:model-lock'
                and locked_with_plugin['response']['choices'][0]['content'] == f'basalt:{FLASH}', locked_with_plugin.get('routing'))

        disabled = client.post(f'/api/v1/plugins/{PLUGIN_ID}/disable')
        require('disabling plugin restores built-in Auto routing',
                client.get('/api/v1/routing')['activePluginRouter'] is None
                and next(p for p in disabled['plugins'] if p['id'] == PLUGIN_ID)['activeVersion'] is None)
        restored = auto_chat(client, FLASH, question('你好'))
        require('after plugin disable Auto uses builtin:complexity again',
                restored['routing']['status'] == 'routed' and restored['routing']['router'] == 'builtin:complexity'
                and restored['routing']['selectedModel'] == SIMPLE, restored.get('routing'))

        cleared = client.put('/api/v1/models/providers/basalt-local/model-preferences',
                             {'modelId': SIMPLE, 'costStars': None, 'performanceStars': None})
        check('clearing manual stars restores default 5/5', cleared['model']['costStars'] == 5
              and cleared['model']['performanceStars'] == 5 and cleared['model']['costStarsSource'] == 'default', cleared.get('model'))
    except Exception as error:
        failures.append(('harness', str(error)))
        print(f'[FAIL] harness - {error}', flush=True)
    finally:
        try:
            proc.terminate()
            proc.wait(timeout=10)
        except Exception:
            try:
                proc.kill()
            except Exception:
                pass
        try:
            app_log.close()
        except Exception:
            pass
        stub.shutdown()
        stub.server_close()
        shutil.rmtree(work_root, ignore_errors=True)

    print(f'ROUTING_SMOKE summary: PASS={len(checks)} FAIL={len(failures)}')
    if failures:
        for name, detail in failures:
            print(f'  FAILED: {name}: {detail}')
        return 1
    print('ROUTING_SMOKE_OK')
    return 0


if __name__ == '__main__':
    sys.exit(main())
