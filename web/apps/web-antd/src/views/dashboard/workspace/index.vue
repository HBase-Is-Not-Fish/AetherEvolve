<script lang="ts" setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue';

import { Page } from '@vben/common-ui';
import { useAccessStore } from '@vben/stores';

defineOptions({ name: 'AetherEvolveWorkspace' });

const accessStore = useAccessStore();
const status = ref('尚未检查');
const version = ref('');
const logs = ref('等待操作...');
const uploadPath = ref('aether-upload.bin');
const downloadPath = ref('aether-upload.bin');
const script = ref("echo 'hello from AetherEvolve'");
const timeoutMs = ref(300000);
const busy = ref(false);
const fileInput = ref<HTMLInputElement>();
const hostOs = ref('');
const appUptimeAtCheck = ref<null | number>(null);
const hostUptimeAtCheck = ref<null | number>(null);
const uptimeAnchorAt = ref(Date.now());
const now = ref(Date.now());
let clockHandle: ReturnType<typeof setInterval> | undefined;

const appElapsedMs = computed(() =>
  appUptimeAtCheck.value === null ? null : appUptimeAtCheck.value + Math.max(0, now.value - uptimeAnchorAt.value),
);
const hostElapsedMs = computed(() =>
  hostUptimeAtCheck.value === null ? null : hostUptimeAtCheck.value + Math.max(0, now.value - uptimeAnchorAt.value),
);
const hostLabel = computed(() => {
  const os = hostOs.value.toLowerCase();
  if (os.includes('linux')) return '服务器';
  if (os.includes('win')) return '本机';
  return '系统';
});

function formatDuration(ms: null | number) {
  if (ms === null || !Number.isFinite(ms)) return '未知';
  const total = Math.max(0, Math.floor(ms / 1000));
  const days = Math.floor(total / 86400);
  const hours = Math.floor((total % 86400) / 3600);
  const minutes = Math.floor((total % 3600) / 60);
  const seconds = total % 60;
  if (days > 0) return `${days}天 ${hours}小时 ${minutes}分`;
  if (hours > 0) return `${hours}小时 ${minutes}分 ${seconds}秒`;
  if (minutes > 0) return `${minutes}分 ${seconds}秒`;
  return `${seconds}秒`;
}

onMounted(() => {
  void health();
  clockHandle = setInterval(() => {
    now.value = Date.now();
  }, 1000);
});

onBeforeUnmount(() => {
  if (clockHandle) clearInterval(clockHandle);
});

function sha256Hex(input: ArrayBuffer) {
  const bytes = new Uint8Array(input);
  const constants = new Uint32Array([
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
    0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
    0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
  ]);
  const hash = new Uint32Array([0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19]);
  const bitLength = bytes.length * 8;
  const paddedLength = Math.ceil((bytes.length + 9) / 64) * 64;
  const padded = new Uint8Array(paddedLength);
  padded.set(bytes);
  padded[bytes.length] = 0x80;
  const view = new DataView(padded.buffer);
  view.setUint32(paddedLength - 8, Math.floor(bitLength / 0x100000000));
  view.setUint32(paddedLength - 4, bitLength >>> 0);
  const words = new Uint32Array(64);
  const rotr = (value: number, count: number) => (value >>> count) | (value << (32 - count));
  for (let offset = 0; offset < paddedLength; offset += 64) {
    for (let index = 0; index < 16; index += 1) {
      words[index] = view.getUint32(offset + index * 4);
    }
    for (let index = 16; index < 64; index += 1) {
      const s0 = rotr(words[index - 15]!, 7) ^ rotr(words[index - 15]!, 18) ^ (words[index - 15]! >>> 3);
      const s1 = rotr(words[index - 2]!, 17) ^ rotr(words[index - 2]!, 19) ^ (words[index - 2]! >>> 10);
      words[index] = (words[index - 16]! + s0 + words[index - 7]! + s1) >>> 0;
    }
    let [a, b, c, d, e, f, g, h] = hash;
    for (let index = 0; index < 64; index += 1) {
      const sum1 = rotr(e!, 6) ^ rotr(e!, 11) ^ rotr(e!, 25);
      const choice = (e! & f!) ^ (~e! & g!);
      const temp1 = (h! + sum1 + choice + constants[index]! + words[index]!) >>> 0;
      const sum0 = rotr(a!, 2) ^ rotr(a!, 13) ^ rotr(a!, 22);
      const majority = (a! & b!) ^ (a! & c!) ^ (b! & c!);
      const temp2 = (sum0 + majority) >>> 0;
      h = g; g = f; f = e; e = (d! + temp1) >>> 0; d = c; c = b; b = a; a = (temp1 + temp2) >>> 0;
    }
    hash[0] = (hash[0]! + a!) >>> 0; hash[1] = (hash[1]! + b!) >>> 0; hash[2] = (hash[2]! + c!) >>> 0; hash[3] = (hash[3]! + d!) >>> 0;
    hash[4] = (hash[4]! + e!) >>> 0; hash[5] = (hash[5]! + f!) >>> 0; hash[6] = (hash[6]! + g!) >>> 0; hash[7] = (hash[7]! + h!) >>> 0;
  }
  return [...hash].map((value) => value.toString(16).padStart(8, '0')).join('');
}

function newIdempotencyKey() {
  return globalThis.crypto?.randomUUID?.() ?? `ui-${Date.now()}-${Math.random().toString(16).slice(2)}`;
}

function authHeaders(extra: Record<string, string> = {}) {
  const headers: Record<string, string> = { ...extra };
  if (accessStore.accessToken) {
    headers.Authorization = `Bearer ${accessStore.accessToken}`;
  }
  return headers;
}

async function health() {
  const response = await fetch('/api/v1/health');
  const body = await response.json();
  status.value = `${response.status} · ${body.status ?? body.error?.code ?? 'unknown'}`;
  if (response.ok && typeof body.uptimeMs === 'number') {
    uptimeAnchorAt.value = Date.now();
    now.value = uptimeAnchorAt.value;
    appUptimeAtCheck.value = body.uptimeMs;
    hostUptimeAtCheck.value = typeof body.serverUptimeMs === 'number' ? body.serverUptimeMs : null;
    hostOs.value = typeof body.os === 'string' ? body.os : '';
  } else {
    appUptimeAtCheck.value = null;
    hostUptimeAtCheck.value = null;
  }
}

async function loadVersion() {
  const response = await fetch('/api/v1/version');
  version.value = JSON.stringify(await response.json(), null, 2);
}

async function upload() {
  const file = fileInput.value?.files?.[0];
  if (!file) {
    logs.value = '请先选择文件';
    return;
  }
  busy.value = true;
  try {
    const bytes = await file.arrayBuffer();
    const sha256 = sha256Hex(bytes);
    const url = `/api/v1/files?path=${encodeURIComponent(uploadPath.value)}`;
    const response = await fetch(url, {
      body: bytes,
      headers: authHeaders({
        'Content-Type': 'application/octet-stream',
        'X-Aether-SIZE': String(bytes.byteLength),
        'X-Aether-SHA256': sha256,
      }),
      method: 'PUT',
    });
    logs.value = `上传 ${response.status}\n${JSON.stringify(await response.json(), null, 2)}`;
  } finally {
    busy.value = false;
  }
}

async function download() {
  busy.value = true;
  try {
    const url = `/api/v1/files?path=${encodeURIComponent(downloadPath.value)}`;
    const response = await fetch(url, { headers: authHeaders() });
    if (!response.ok) {
      logs.value = `下载 ${response.status}\n${await response.text()}`;
      return;
    }
    const blob = await response.blob();
    const anchor = document.createElement('a');
    anchor.href = URL.createObjectURL(blob);
    anchor.download = downloadPath.value.split('/').pop() || 'download.bin';
    anchor.click();
    URL.revokeObjectURL(anchor.href);
    logs.value = `下载 ${response.status} · ${blob.size} bytes · SHA-256 ${response.headers.get('X-Aether-SHA256')}`;
  } finally {
    busy.value = false;
  }
}

async function execute() {
  busy.value = true;
  try {
    const response = await fetch('/api/v1/exec', {
      body: JSON.stringify({ script: script.value, timeoutMs: Number(timeoutMs.value), workdir: '.' }),
      headers: authHeaders({
        'Content-Type': 'application/json',
        'Idempotency-Key': newIdempotencyKey(),
      }),
      method: 'POST',
    });
    const body = await response.json();
    logs.value = `命令 ${response.status}\nexitCode=${body.exitCode} timedOut=${body.timedOut} killed=${body.killed}\n--- stdout ---\n${body.stdout ?? ''}\n--- stderr ---\n${body.stderr ?? ''}\n--- raw ---\n${JSON.stringify(body, null, 2)}`;
  } finally {
    busy.value = false;
  }
}
</script>

<template>
      <Page title="太衍工作台" description="可被调用、可主动行动、可自我进化 · v0.0.8.0 · Windows / Ubuntu 平权节点">
    <template #extra>
      <div class="flex flex-wrap gap-2">
        <button class="h-9 rounded-md border border-border bg-background-deep px-4 text-sm font-medium text-foreground transition-colors hover:bg-accent disabled:opacity-50" @click="health">检查健康</button>
        <button class="h-9 rounded-md bg-primary px-4 text-sm font-medium text-primary-foreground transition-colors hover:bg-primary/90 disabled:opacity-50" @click="loadVersion">查看版本</button>
      </div>
    </template>

    <div class="flex flex-wrap items-center gap-x-3 gap-y-1 rounded-lg border border-border bg-card px-4 py-3 text-sm">
      <span class="size-2 rounded-full" :class="status.startsWith('200') ? 'bg-green-500' : 'bg-muted-foreground'"></span>
      <span class="text-muted-foreground">服务状态</span>
      <strong class="font-mono" :class="status.startsWith('200') ? 'text-primary' : 'text-foreground'">{{ status }}</strong>
      <span class="ml-auto text-xs text-muted-foreground">SPRING BOOT · HTTP API</span>
    </div>

    <div v-if="version" class="card-box mt-4 p-5">
      <div class="mb-3 flex items-start gap-3">
        <span class="font-mono text-xs font-semibold text-primary">INFO</span>
        <div>
          <h5 class="text-base font-semibold text-foreground">节点版本</h5>
          <p class="mt-1 text-xs text-muted-foreground">运行中的 Spring Boot 节点信息</p>
        </div>
      </div>
      <pre class="overflow-auto rounded-md border border-border bg-background-deep p-4 font-mono text-sm/6 text-foreground">{{ version }}</pre>
    </div>

    <div class="mt-4 grid gap-4 lg:grid-cols-2">
      <div class="card-box p-5">
        <div class="mb-4 flex items-start gap-3">
          <span class="font-mono text-xs font-semibold text-primary">01</span>
          <div>
            <h5 class="text-base font-semibold text-foreground">文件上传</h5>
            <p class="mt-1 text-xs text-muted-foreground">流式写入 · SHA-256 完整性校验 · 原子替换</p>
          </div>
        </div>
        <label class="block">
          <span class="mb-1.5 block text-sm text-muted-foreground">目标路径</span>
          <input v-model="uploadPath" class="h-9 w-full rounded-md border border-border bg-background-deep px-3 font-mono text-sm text-foreground outline-none transition-colors focus:border-primary" spellcheck="false" />
        </label>
        <label class="mt-4 block">
          <span class="mb-1.5 block text-sm text-muted-foreground">选择本地文件</span>
          <input ref="fileInput" class="block w-full text-sm text-muted-foreground file:mr-3 file:rounded-md file:border-0 file:bg-primary/15 file:px-3 file:py-1.5 file:text-sm file:font-medium file:text-primary" type="file" />
        </label>
        <button :disabled="busy" class="mt-4 h-9 w-full rounded-md bg-primary px-4 text-sm font-medium text-primary-foreground transition-colors hover:bg-primary/90 disabled:opacity-50" @click="upload">上传并校验</button>
      </div>

      <div class="card-box p-5">
        <div class="mb-4 flex items-start gap-3">
          <span class="font-mono text-xs font-semibold text-primary">02</span>
          <div>
            <h5 class="text-base font-semibold text-foreground">文件下载</h5>
            <p class="mt-1 text-xs text-muted-foreground">按节点路径取回文件，响应带 SHA-256</p>
          </div>
        </div>
        <label class="block">
          <span class="mb-1.5 block text-sm text-muted-foreground">服务器路径</span>
          <input v-model="downloadPath" class="h-9 w-full rounded-md border border-border bg-background-deep px-3 font-mono text-sm text-foreground outline-none transition-colors focus:border-primary" spellcheck="false" />
        </label>
        <button :disabled="busy" class="mt-4 h-9 w-full rounded-md border border-border bg-background-deep px-4 text-sm font-medium text-foreground transition-colors hover:bg-accent disabled:opacity-50" @click="download">下载</button>
      </div>
    </div>

    <div class="card-box mt-4 p-5">
      <div class="mb-4 flex items-start gap-3">
        <span class="font-mono text-xs font-semibold text-primary">03</span>
        <div>
          <h5 class="text-base font-semibold text-foreground">命令 / 脚本</h5>
          <p class="mt-1 text-xs text-muted-foreground">Linux 使用 /bin/sh · Windows 使用 PowerShell · 超时自动强杀</p>
        </div>
      </div>
      <textarea v-model="script" class="block min-h-32 w-full resize-y rounded-md border border-border bg-background-deep p-3 font-mono text-sm text-foreground outline-none transition-colors focus:border-primary" rows="5" spellcheck="false"></textarea>
      <div class="mt-4 flex flex-wrap items-end justify-between gap-4">
        <label class="flex items-center gap-3 text-sm text-muted-foreground">
          <span>超时（毫秒）</span>
          <input v-model.number="timeoutMs" class="h-9 w-36 rounded-md border border-border bg-background-deep px-3 font-mono text-sm text-foreground outline-none transition-colors focus:border-primary" min="1" type="number" />
        </label>
        <button :disabled="busy" class="h-9 rounded-md bg-primary px-5 text-sm font-medium text-primary-foreground transition-colors hover:bg-primary/90 disabled:opacity-50" @click="execute">执行</button>
      </div>
    </div>

    <div class="card-box mt-4 p-5">
      <div class="mb-4 flex items-start gap-3">
        <span class="font-mono text-xs font-semibold text-primary">OUT</span>
        <div>
          <h5 class="text-base font-semibold text-foreground">运行结果</h5>
          <p class="mt-1 text-xs text-muted-foreground">最近一次操作的响应</p>
        </div>
      </div>
      <pre class="max-h-96 min-h-28 overflow-auto whitespace-pre-wrap break-words rounded-md border border-border bg-background-deep p-4 font-mono text-sm/6 text-foreground">{{ logs }}</pre>
    </div>

    <div class="mt-3 flex flex-wrap justify-end gap-x-4 gap-y-1 px-1 text-xs text-muted-foreground">
      <span title="太衍进程本次启动至今">
        太衍已运行 <span class="font-mono tabular-nums text-foreground/80">{{ formatDuration(appElapsedMs) }}</span>
      </span>
      <span v-if="hostElapsedMs !== null" :title="`${hostLabel}开机至今`">
        {{ hostLabel }}已运行 <span class="font-mono tabular-nums text-foreground/80">{{ formatDuration(hostElapsedMs) }}</span>
      </span>
    </div>
  </Page>
</template>
