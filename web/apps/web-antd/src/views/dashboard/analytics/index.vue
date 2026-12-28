<script lang="ts" setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue';

import { Page } from '@vben/common-ui';
import { useAccessStore } from '@vben/stores';

import TokenAnalyticsPanel from './components/TokenAnalyticsPanel.vue';

defineOptions({ name: 'AetherServerObservability' });

type RefreshMode = 'light' | 'pro';

const accessStore = useAccessStore();
const overview = ref<any>(null);
const errorText = ref('');
const loading = ref(false);
const lastSuccess = ref<Date | null>(null);
const mode = ref<RefreshMode>((localStorage.getItem('aether.observability.mode') as RefreshMode) || 'light');
/**
 * Incremented on every host tick and on manual refresh; the token panel
 * watches it so both dashboards share the current light/pro cadence without
 * duplicating timers or coupling their in-flight state.
 */
const tokenTick = ref(0);
let timer: ReturnType<typeof setInterval> | undefined;

const intervalMs = computed(() => (mode.value === 'pro' ? 1000 : 5000));

function formatBytes(value: unknown, digits = 1) {
  if (typeof value !== 'number' || !Number.isFinite(value)) return '--';
  const units = ['B', 'KiB', 'MiB', 'GiB', 'TiB'];
  let size = Math.max(0, value);
  let unit = 0;
  while (size >= 1024 && unit < units.length - 1) {
    size /= 1024;
    unit += 1;
  }
  return `${size.toFixed(unit === 0 ? 0 : digits)} ${units[unit]}`;
}

function formatRate(value: unknown) {
  if (typeof value !== 'number' || !Number.isFinite(value)) return '--';
  return `${formatBytes(value)}/s`;
}

function formatPercent(value: unknown) {
  if (typeof value !== 'number' || !Number.isFinite(value)) return '--';
  return `${value.toFixed(2)}%`;
}

function barStyle(value: unknown) {
  const percent = typeof value === 'number' && Number.isFinite(value) ? Math.max(0, Math.min(100, value)) : 0;
  return { width: `${percent}%` };
}

async function fetchOverview() {
  if (loading.value || document.hidden) return;
  loading.value = true;
  try {
    const headers: Record<string, string> = {};
    if (accessStore.accessToken) headers.Authorization = `Bearer ${accessStore.accessToken}`;
    const response = await fetch(`/api/v1/observability/overview?mode=${mode.value}`, { headers });
    const body = await response.json();
    if (!response.ok || !body.ok) {
      errorText.value = body?.error?.message || `采样失败 HTTP ${response.status}`;
      return;
    }
    overview.value = body;
    lastSuccess.value = new Date();
    errorText.value = '';
  } catch (error) {
    errorText.value = `无法连接节点：${error instanceof Error ? error.message : String(error)}`;
  } finally {
    loading.value = false;
  }
}

function refreshAll() {
  void fetchOverview();
  tokenTick.value += 1;
}

function setMode(next: RefreshMode) {
  if (mode.value === next) return;
  mode.value = next;
  localStorage.setItem('aether.observability.mode', next);
  armTimer();
  refreshAll();
}

function armTimer() {
  if (timer) clearInterval(timer);
  timer = setInterval(() => {
    void fetchOverview();
    tokenTick.value += 1;
  }, intervalMs.value);
}

onMounted(() => {
  void fetchOverview();
  armTimer();
});

onBeforeUnmount(() => {
  if (timer) clearInterval(timer);
});
</script>

<template>
  <Page
    title="分析页"
    description="服务器可观测 · Token 用量与估算成本账本 · 轻量模式 5 秒，Pro 模式 1 秒自动刷新"
  >
    <template #extra>
      <div class="flex flex-wrap items-center gap-2">
        <button
          type="button"
          class="h-9 rounded-md border px-3 text-sm font-medium transition-colors"
          :class="mode === 'light' ? 'border-primary bg-primary text-primary-foreground' : 'border-border bg-background-deep text-foreground'"
          title="轻量刷新档位：主机采样与 Token 账本均为 5 秒"
          @click="setMode('light')"
        >
          轻量 · 5秒
        </button>
        <button
          type="button"
          class="h-9 rounded-md border px-3 text-sm font-medium transition-colors"
          :class="mode === 'pro' ? 'border-primary bg-primary text-primary-foreground' : 'border-border bg-background-deep text-foreground'"
          title="Pro 刷新档位：主机采样与 Token 账本均为 1 秒"
          @click="setMode('pro')"
        >
          Pro · 1秒
        </button>
        <button
          type="button"
          class="h-9 rounded-md border border-border bg-background-deep px-3 text-sm font-medium text-foreground transition-colors hover:border-primary/50 hover:text-primary"
          title="立即刷新主机采样与 Token 账本"
          @click="refreshAll"
        >
          刷新全部
        </button>
      </div>
    </template>

    <!-- Token ledger dashboard -->
    <TokenAnalyticsPanel class="mt-1" :mode="mode" :tick="tokenTick" />

    <!-- Host observability (existing sections, same data and refresh behaviour) -->
    <section class="mt-6" aria-labelledby="host-observability-title">
      <div class="mb-3 flex flex-wrap items-baseline justify-between gap-2">
        <div class="flex flex-wrap items-center gap-2">
          <h2 id="host-observability-title" class="text-base font-semibold text-foreground">主机可观测</h2>
          <span class="rounded-full border border-border bg-background-deep px-2 py-0.5 text-[11px] text-muted-foreground">CPU / 内存 / 磁盘 / IO</span>
        </div>
        <span class="text-xs text-muted-foreground">
          {{ mode === 'pro' ? 'Pro · 每 1 秒采样' : '轻量 · 每 5 秒采样' }} · Token 账本同频刷新
        </span>
      </div>

      <div class="mb-4 flex flex-wrap items-center gap-x-4 gap-y-1 rounded-lg border border-border bg-card px-4 py-3 text-sm">
        <span class="font-medium text-foreground">节点采样</span>
        <span class="text-muted-foreground">核心 {{ overview?.coreVersion || '--' }} · {{ overview?.host?.os || '--' }} / {{ overview?.host?.arch || '--' }} · {{ overview?.host?.availableProcessors || '--' }} 核</span>
        <span class="text-muted-foreground">{{ lastSuccess ? `最近采样 ${lastSuccess.toLocaleTimeString()}` : '等待首次采样...' }} · 每 {{ intervalMs / 1000 }} 秒更新</span>
        <span v-if="errorText" class="text-red-500">{{ errorText }}</span>
      </div>

      <div class="grid gap-4 md:grid-cols-2 xl:grid-cols-4">
        <div class="rounded-xl border border-border bg-card p-5">
          <div class="flex items-baseline justify-between gap-2">
            <h3 class="font-medium text-foreground">CPU 使用率</h3>
            <span class="font-mono text-2xl text-foreground">{{ formatPercent(overview?.cpu?.usagePercent) }}</span>
          </div>
          <div class="mt-4 h-2 overflow-hidden rounded-full bg-background-deep"><div class="h-full rounded-full bg-primary transition-all" :style="barStyle(overview?.cpu?.usagePercent)"></div></div>
          <p class="mt-3 text-xs text-muted-foreground">本进程 {{ formatPercent(overview?.cpu?.processUsagePercent) }} · 1m 负载 {{ overview?.cpu?.loadAverage1m ?? '--' }}</p>
        </div>

        <div class="rounded-xl border border-border bg-card p-5">
          <div class="flex items-baseline justify-between gap-2">
            <h3 class="font-medium text-foreground">内存占用</h3>
            <span class="font-mono text-2xl text-foreground">{{ formatPercent(overview?.memory?.usedPercent) }}</span>
          </div>
          <div class="mt-4 h-2 overflow-hidden rounded-full bg-background-deep"><div class="h-full rounded-full bg-primary transition-all" :style="barStyle(overview?.memory?.usedPercent)"></div></div>
          <p class="mt-3 text-xs text-muted-foreground">已用 {{ formatBytes(overview?.memory?.usedBytes) }} / {{ formatBytes(overview?.memory?.totalBytes) }}</p>
        </div>

        <div class="rounded-xl border border-border bg-card p-5">
          <div class="flex items-baseline justify-between gap-2">
            <h3 class="font-medium text-foreground">磁盘占用</h3>
            <span class="font-mono text-2xl text-foreground">{{ formatPercent(overview?.disk?.usedPercent) }}</span>
          </div>
          <div class="mt-4 h-2 overflow-hidden rounded-full bg-background-deep"><div class="h-full rounded-full bg-primary transition-all" :style="barStyle(overview?.disk?.usedPercent)"></div></div>
          <p class="mt-3 text-xs text-muted-foreground">已用 {{ formatBytes(overview?.disk?.usedBytes) }} / {{ formatBytes(overview?.disk?.totalBytes) }} · {{ overview?.disk?.fileStore || overview?.disk?.path || '--' }}</p>
        </div>

        <div class="rounded-xl border border-border bg-card p-5">
          <h3 class="font-medium text-foreground">主机与采样策略</h3>
          <dl class="mt-3 space-y-2 text-sm">
            <div class="flex justify-between gap-3"><dt class="text-muted-foreground">工作根</dt><dd class="max-w-52 truncate font-mono text-xs text-foreground" :title="overview?.host?.workRoot">{{ overview?.host?.workRoot || '--' }}</dd></div>
            <div class="flex justify-between gap-3"><dt class="text-muted-foreground">刷新档位</dt><dd class="text-foreground">{{ mode === 'pro' ? 'Pro · 1秒' : '轻量 · 5秒' }}</dd></div>
            <div class="flex justify-between gap-3"><dt class="text-muted-foreground">生产档预留</dt><dd class="text-foreground">0.1.8 运行模式接入</dd></div>
          </dl>
        </div>
      </div>

      <div class="mt-4 grid gap-4 lg:grid-cols-2">
        <div class="rounded-xl border border-border bg-card p-5">
          <div class="flex items-center justify-between"><h3 class="font-medium text-foreground">磁盘 I/O</h3><span class="text-xs text-muted-foreground">{{ overview?.diskIo?.available ? '实时速率' : '首次采样中 / 不可用' }}</span></div>
          <div class="mt-4 grid grid-cols-2 gap-3">
            <div class="rounded-lg bg-background-deep p-4"><div class="text-xs text-muted-foreground">读取</div><div class="mt-1 font-mono text-xl text-foreground">{{ formatRate(overview?.diskIo?.readBytesPerSec) }}</div></div>
            <div class="rounded-lg bg-background-deep p-4"><div class="text-xs text-muted-foreground">写入</div><div class="mt-1 font-mono text-xl text-foreground">{{ formatRate(overview?.diskIo?.writeBytesPerSec) }}</div></div>
          </div>
        </div>
        <div class="rounded-xl border border-border bg-card p-5">
          <div class="flex items-center justify-between"><h3 class="font-medium text-foreground">网络 I/O</h3><span class="text-xs text-muted-foreground">{{ overview?.networkIo?.available ? '实时速率 · 不含loopback' : '首次采样中 / 不可用' }}</span></div>
          <div class="mt-4 grid grid-cols-2 gap-3">
            <div class="rounded-lg bg-background-deep p-4"><div class="text-xs text-muted-foreground">接收</div><div class="mt-1 font-mono text-xl text-foreground">{{ formatRate(overview?.networkIo?.receivedBytesPerSec) }}</div></div>
            <div class="rounded-lg bg-background-deep p-4"><div class="text-xs text-muted-foreground">发送</div><div class="mt-1 font-mono text-xl text-foreground">{{ formatRate(overview?.networkIo?.sentBytesPerSec) }}</div></div>
          </div>
        </div>
      </div>
    </section>
  </Page>
</template>
