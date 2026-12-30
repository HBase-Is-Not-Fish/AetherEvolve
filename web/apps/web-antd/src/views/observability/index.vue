<script lang="ts" setup>
import type {
  DagTaskSummary,
  ExecutionEvent,
  ExecutionHealth,
  ReActRunSummary,
  TokenTotalResponse,
  ToolCallRecord,
} from '#/api/aether/observability';

import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';

import { Page } from '@vben/common-ui';

import {
  getDagTask,
  getExecutionHealth,
  getReActRun,
  getTokenTotal,
  listDagTasks,
  listExecutionEvents,
  listReActRuns,
  listToolCalls,
} from '#/api/aether/observability';

import DagRunDetail from './components/DagRunDetail.vue';
import ObsEventList from './components/ObsEventList.vue';
import ReActRunDetail from './components/ReActRunDetail.vue';
import StatusPill from './components/StatusPill.vue';
import ToolCallDrawer from './components/ToolCallDrawer.vue';
import {
  formatCost,
  formatDateTime,
  formatDurationMs,
  formatInteger,
  prettyJson,
  shortText,
} from './observability-utils';

defineOptions({ name: 'AetherObservabilityPage' });

type AutoMode = '10s' | '30s' | '5s' | 'off';
type TabKey = 'events' | 'runs' | 'tools';
type ToolFeature = NonNullable<TokenTotalResponse['byFeature']>[number];

interface UnifiedRunRow {
  createdAt: string;
  goal: string;
  id: string;
  kind: 'dag' | 'react';
  modelLabel: string;
  progressLabel: string;
  reviewStatus?: string;
  reviewVerdict?: string;
  searchText: string;
  status: string;
  time: string;
  tokenLabel: string;
  tokenPartial: boolean;
}

const AUTO_INTERVALS: Record<AutoMode, number> = {
  '10s': 10_000,
  '30s': 30_000,
  '5s': 5_000,
  off: 0,
};
const AUTO_STORAGE_KEY = 'aether.execution-observability.auto';
const EVENTS_PAGE_SIZE = 50;
const EVENTS_MAX = 200;
const REACT_LIST_LIMIT = 200;
const TOOL_LIST_LIMIT = 200;

const STATUS_LABELS: Record<string, string> = {
  blocked: '阻塞',
  canceled: '已取消',
  canceling: '取消中',
  completed: '已完成',
  created: '已创建',
  failed: '失败',
  interrupted: '已中断',
  limited: '已限流',
  paused: '已暂停',
  pausing: '暂停中',
  running: '运行中',
  succeeded: '成功',
  timeout: '超时',
};

const route = useRoute();
const router = useRouter();

const activeTab = ref<TabKey>('runs');
const autoMode = ref<AutoMode>('off');
const refreshing = ref(false);
const initialLoaded = ref(false);
const lastRefreshed = ref<Date | null>(null);
const tick = ref(0);
const notice = ref('');
const sectionErrors = reactive<Record<string, string>>({});

const reactRuns = ref<ReActRunSummary[]>([]);
const reactTotal = ref<number | null>(null);
const reactCounts = ref<Record<string, number> | null>(null);
const dagTasks = ref<DagTaskSummary[]>([]);
const tokenResponse = ref<TokenTotalResponse | null>(null);
const health = ref<ExecutionHealth | null>(null);
const toolStats = ref<{ counts: Record<string, number> | null; total: number | null }>({
  counts: null,
  total: null,
});
const tools = ref<ToolCallRecord[]>([]);
const toolsTotalFiltered = ref<number | null>(null);
const toolsReturned = ref<number | null>(null);
const toolsSkipped = ref(0);
const events = ref<ExecutionEvent[]>([]);
const eventsCount = ref(EVENTS_PAGE_SIZE);
const eventsHasMore = ref(false);
const eventsLoading = ref(false);

const runKindFilter = ref<'all' | 'dag' | 'react'>('all');
const runStatusFilter = ref('all');
const runSearch = ref('');

const toolStatusFilter = ref('');
const toolNameFilter = ref('');
const toolTaskFilter = ref('');

const eventSearch = ref('');

const selectedRun = ref<null | { id: string; kind: 'dag' | 'react' }>(null);
const selectedToolId = ref('');

let autoTimer: ReturnType<typeof setInterval> | undefined;

function errorMessage(error: unknown) {
  return error instanceof Error ? error.message : String(error);
}

function queryValue(value: unknown) {
  const raw = Array.isArray(value) ? value[0] : value;
  return typeof raw === 'string' ? raw : '';
}

function statusText(status: string) {
  return STATUS_LABELS[status] ?? status;
}

// ---------- read-only loaders. Each section keeps its own error so one failed API never blanks the page. ----------

async function loadReActRuns() {
  try {
    const response = await listReActRuns(REACT_LIST_LIMIT);
    reactRuns.value = response.runs ?? [];
    reactTotal.value = response.total ?? reactRuns.value.length;
    reactCounts.value = response.counts ?? null;
    delete sectionErrors['ReAct 运行'];
  } catch (error) {
    sectionErrors['ReAct 运行'] = errorMessage(error);
  }
}

async function loadDagTasks() {
  try {
    const response = await listDagTasks();
    dagTasks.value = response.tasks ?? [];
    delete sectionErrors['DAG 任务'];
  } catch (error) {
    sectionErrors['DAG 任务'] = errorMessage(error);
  }
}

async function loadTokens() {
  try {
    const response = await getTokenTotal();
    tokenResponse.value = response;
    delete sectionErrors['Token 账本'];
  } catch (error) {
    sectionErrors['Token 账本'] = errorMessage(error);
  }
}

async function loadToolStats() {
  try {
    const response = await listToolCalls({ limit: 1 });
    toolStats.value = {
      counts: response.counts ?? {},
      total: response.total ?? null,
    };
    delete sectionErrors['工具调用统计'];
  } catch (error) {
    sectionErrors['工具调用统计'] = errorMessage(error);
  }
}

async function loadHealth() {
  try {
    health.value = await getExecutionHealth();
    delete sectionErrors['O0 健康'];
  } catch (error) {
    sectionErrors['O0 健康'] = errorMessage(error);
  }
}

async function loadEvents() {
  eventsLoading.value = true;
  try {
    const response = await listExecutionEvents({
      limit: eventsCount.value,
      order: 'desc',
    });
    events.value = response.events ?? [];
    eventsHasMore.value = response.hasMore === true;
    delete sectionErrors['O0 事件'];
  } catch (error) {
    sectionErrors['O0 事件'] = errorMessage(error);
  } finally {
    eventsLoading.value = false;
  }
}

async function loadToolsFiltered() {
  try {
    const response = await listToolCalls({
      limit: TOOL_LIST_LIMIT,
      status: toolStatusFilter.value || undefined,
      taskId: toolTaskFilter.value.trim() || undefined,
      toolName: toolNameFilter.value.trim() || undefined,
    });
    tools.value = response.calls ?? [];
    toolsTotalFiltered.value = response.total ?? tools.value.length;
    toolsReturned.value = response.returned ?? tools.value.length;
    toolsSkipped.value = response.skippedFiles ?? 0;
    delete sectionErrors['工具调用列表'];
  } catch (error) {
    sectionErrors['工具调用列表'] = errorMessage(error);
  }
}

async function refreshAll() {
  if (refreshing.value) return;
  refreshing.value = true;
  try {
    await Promise.allSettled([
      loadReActRuns(),
      loadDagTasks(),
      loadTokens(),
      loadToolStats(),
      loadHealth(),
      loadEvents(),
      loadToolsFiltered(),
    ]);
    lastRefreshed.value = new Date();
    tick.value += 1;
  } finally {
    refreshing.value = false;
    initialLoaded.value = true;
  }
}

function loadMoreEvents() {
  if (eventsCount.value >= EVENTS_MAX) return;
  eventsCount.value = Math.min(EVENTS_MAX, eventsCount.value + EVENTS_PAGE_SIZE);
  void loadEvents();
}

function resetToolFilters() {
  toolStatusFilter.value = '';
  toolNameFilter.value = '';
  toolTaskFilter.value = '';
  void loadToolsFiltered();
}

function armAutoRefresh() {
  if (autoTimer) {
    clearInterval(autoTimer);
    autoTimer = undefined;
  }
  const interval = AUTO_INTERVALS[autoMode.value];
  if (!interval) return;
  autoTimer = setInterval(() => {
    if (!document.hidden) void refreshAll();
  }, interval);
}

watch(autoMode, (mode) => {
  try {
    localStorage.setItem(AUTO_STORAGE_KEY, mode);
  } catch {
    // Browser storage can be unavailable in hardened contexts; refresh still works.
  }
  armAutoRefresh();
});

// ---------- unified runs table ----------

const reactActive = computed(() => {
  const counts = reactCounts.value;
  if (counts) {
    return ['canceling', 'pausing', 'paused', 'running'].reduce(
      (sum, key) => sum + (counts[key] ?? 0),
      0,
    );
  }
  return reactRuns.value.filter((run) =>
    ['canceling', 'pausing', 'paused', 'running'].includes(run.status ?? ''),
  ).length;
});

const reactAttention = computed(() => {
  const counts = reactCounts.value;
  if (counts) {
    return ['failed', 'interrupted', 'limited', 'timeout'].reduce(
      (sum, key) => sum + (counts[key] ?? 0),
      0,
    );
  }
  return reactRuns.value.filter((run) =>
    ['failed', 'interrupted', 'limited', 'timeout'].includes(run.status ?? ''),
  ).length;
});

const dagActive = computed(
  () => dagTasks.value.filter((task) => ['created', 'running'].includes(task.status ?? '')).length,
);
const dagAttention = computed(
  () => dagTasks.value.filter((task) => ['failed', 'blocked'].includes(task.status ?? '')).length,
);
const activeTotal = computed(() => reactActive.value + dagActive.value);
const attentionTotal = computed(() => reactAttention.value + dagAttention.value);
const runTotal = computed(
  () => (reactTotal.value ?? reactRuns.value.length) + dagTasks.value.length,
);

const allRunRows = computed<UnifiedRunRow[]>(() => {
  const reactRows: UnifiedRunRow[] = reactRuns.value.map((run) => {
    const goal = run.goal || '（未命名目标）';
    const usage = run.usage;
    const tokens = usage?.totalTokens;
    return {
      createdAt: run.createdAt || run.updatedAt || '',
      goal,
      id: run.runId,
      kind: 'react',
      modelLabel: `${run.providerId || '—'} / ${run.model || '—'}`,
      progressLabel: `Act ${formatInteger(run.roundCount ?? 0)} 轮 · 工具 ${formatInteger(run.toolCallCount ?? 0)} 次`,
      reviewStatus: run.reviewStatus ?? undefined,
      reviewVerdict: run.reviewVerdict ?? undefined,
      searchText: `${goal} ${run.runId} ${run.providerId ?? ''} ${run.model ?? ''} ${run.reviewVerdict ?? ''}`.toLowerCase(),
      status: run.status || 'unknown',
      time: run.updatedAt || run.createdAt || '',
      tokenLabel: formatInteger(tokens),
      tokenPartial: (usage?.unknownUsageCalls ?? 0) > 0,
    };
  });
  const dagRows: UnifiedRunRow[] = dagTasks.value.map((task) => {
    const goal = task.goal || '（未命名目标）';
    return {
      createdAt: task.createdAt || task.updatedAt || '',
      goal,
      id: task.taskId,
      kind: 'dag',
      modelLabel: `DAG · 计划 v${task.revision ?? '—'}`,
      progressLabel: `并行上限 ${formatInteger(task.maxParallelism)} · 任务 ${task.taskId}`,
      searchText: `${goal} ${task.taskId} ${task.planId ?? ''} DAG`.toLowerCase(),
      status: task.status || 'unknown',
      time: task.updatedAt || task.createdAt || '',
      tokenLabel: '—',
      tokenPartial: false,
    };
  });
  return [...reactRows, ...dagRows].sort((left, right) =>
    String(right.createdAt || right.time).localeCompare(String(left.createdAt || left.time)),
  );
});

const runStatusOptions = computed(() =>
  [...new Set(allRunRows.value.map((row) => row.status).filter(Boolean))].sort(),
);
const filteredRunRows = computed(() => {
  const term = runSearch.value.trim().toLowerCase();
  return allRunRows.value.filter((row) => {
    if (runKindFilter.value !== 'all' && row.kind !== runKindFilter.value) return false;
    if (runStatusFilter.value !== 'all' && row.status !== runStatusFilter.value) return false;
    return !term || row.searchText.includes(term);
  });
});
const runListHint = computed(() => {
  const loaded = reactRuns.value.length;
  const total = reactTotal.value ?? loaded;
  const notes: string[] = [];
  if (total > loaded) {
    notes.push(`ReAct 只载入最近 ${formatInteger(loaded)} 条（共 ${formatInteger(total)} 条），顶部统计为全量`);
  }
  notes.push('单击一行查看完整执行详情');
  return notes.join(' · ');
});

watch(runStatusOptions, (options) => {
  if (runStatusFilter.value !== 'all' && !options.includes(runStatusFilter.value)) {
    runStatusFilter.value = 'all';
  }
});

// ---------- tokens, tools and O0 health ----------

const tokenSummary = computed(() => tokenResponse.value?.summary ?? null);
const tokenByFeature = computed<ToolFeature[]>(() => tokenResponse.value?.byFeature ?? []);
const reactFeature = computed(
  () => tokenByFeature.value.find((item) => item.feature === 'react' || item.label === 'react') ?? null,
);
const tokenCurrency = computed(() => tokenResponse.value?.currency ?? tokenSummary.value?.currency ?? null);
const tokenCostText = computed(() =>
  formatCost(tokenSummary.value?.estimatedCost, tokenCurrency.value, '未定价'),
);
const tokenLedgerAvailable = computed(
  () => Boolean(tokenSummary.value) && tokenResponse.value?.available !== false,
);
const toolCounts = computed(() => toolStats.value.counts);
const toolAttention = computed(() => {
  const counts = toolCounts.value;
  if (!counts) return null;
  return ['failed', 'timedOut', 'unknown'].reduce((sum, key) => sum + (counts[key] ?? 0), 0);
});
const ingestAvailable = computed(() => {
  if (!health.value) return null;
  const available = health.value.ingest?.available;
  return available === true ? true : available === false ? false : null;
});
const ingestHint = computed(() => {
  if (!health.value) return 'O0 健康尚未读取';
  const ingest = health.value.ingest;
  if (ingest?.available === false) {
    return `摄取失败日志不可读${ingest.error ? `：${ingest.error}` : ''}`;
  }
  if (ingest?.available === true) {
    return `事件写入失败 ${formatInteger(ingest.writeFailures)} 次${ingest.lastFailureReadable === false ? '（最近失败详情不可读）' : ''}`;
  }
  return '摄取失败记录未提供';
});
const schemaText = computed(() =>
  (health.value?.eventStore?.schemaVersions ?? []).map((version) => `v${version}`).join(', ') || '—',
);

const kpiCards = computed(() => [
  {
    accent: 'bg-gradient-to-r from-sky-500/90 via-sky-400/40 to-transparent',
    hint: `活跃 ${formatInteger(activeTotal.value)} · 需关注 ${formatInteger(attentionTotal.value)}`,
    iconClass: 'bg-sky-500/10 text-sky-600 dark:text-sky-400',
    key: 'runs',
    label: '执行总数',
    sub: `ReAct ${formatInteger(reactTotal.value ?? reactRuns.value.length)} · DAG ${formatInteger(dagTasks.value.length)}`,
    value: formatInteger(runTotal.value),
  },
  {
    accent: 'bg-gradient-to-r from-violet-500/90 via-violet-400/40 to-transparent',
    hint: reactFeature.value
      ? `ReAct ${formatInteger(reactFeature.value.totalTokens)} tokens / ${formatInteger(reactFeature.value.requests)} 次请求`
      : 'ReAct 暂无 Token 账本记录',
    iconClass: 'bg-violet-500/10 text-violet-600 dark:text-violet-400',
    key: 'tokens',
    label: '模型 Token',
    sub: `${formatInteger(tokenSummary.value?.requests)} 次请求 · 估算成本 ${tokenCostText.value}`,
    value: formatInteger(tokenSummary.value?.totalTokens),
  },
  {
    accent: 'bg-gradient-to-r from-emerald-500/90 via-emerald-400/40 to-transparent',
    hint: '工具调用列表是只读摘要；未执行/预算拒绝不进入工具唯一记录',
    iconClass: 'bg-emerald-500/10 text-emerald-600 dark:text-emerald-400',
    key: 'tools',
    label: '工具调用',
    sub: `成功 ${formatInteger(toolCounts.value?.succeeded)} · 异常 ${formatInteger(toolAttention.value)}`,
    value: formatInteger(toolStats.value.total),
  },
  {
    accent: 'bg-gradient-to-r from-amber-500/90 via-amber-400/40 to-transparent',
    hint: ingestHint.value,
    iconClass: 'bg-amber-500/10 text-amber-600 dark:text-amber-400',
    key: 'events',
    label: 'O0 事件',
    sub: `latest localSeq ${formatInteger(health.value?.eventStore?.latestLocalSeq)} · schema ${schemaText.value}`,
    value: formatInteger(health.value?.eventStore?.eventCount),
  },
]);

const tabs = computed(() => [
  { badge: `${formatInteger(runTotal.value)} 条`, key: 'runs' as const, label: '运行总览' },
  { badge: formatInteger(toolStats.value.total), key: 'tools' as const, label: '工具调用' },
  { badge: formatInteger(health.value?.eventStore?.eventCount), key: 'events' as const, label: 'O0 事件与健康' },
]);

const toolStatusOptions = [
  { label: '全部状态', value: '' },
  { label: '成功', value: 'succeeded' },
  { label: '失败', value: 'failed' },
  { label: '超时', value: 'timedOut' },
  { label: '已取消', value: 'canceled' },
  { label: '运行中', value: 'running' },
  { label: '未知', value: 'unknown' },
];

const errorEntries = computed(() => Object.entries(sectionErrors));

const filteredEvents = computed(() => {
  const term = eventSearch.value.trim().toLowerCase();
  if (!term) return events.value;
  return events.value.filter((event) =>
    [event.type, event.taskId, event.toolCallId, event.callId, event.status, event.source]
      .some((value) => String(value ?? '').toLowerCase().includes(term)),
  );
});

// ---------- selection, URL query and drawers ----------

function syncQuery() {
  const query: Record<string, string> = {};
  // Always carry the current tab. If the route remounts, initFromQuery must
  // not reinterpret a tool opened from inside a run drawer as a request to
  // switch the underlying page to the Tools tab.
  query.tab = activeTab.value;
  if (selectedRun.value?.kind === 'react') query.react = selectedRun.value.id;
  else if (selectedRun.value?.kind === 'dag') query.dag = selectedRun.value.id;
  if (selectedToolId.value) query.tool = selectedToolId.value;
  void router.replace({ query }).catch(() => {});
}

function setTab(tab: TabKey) {
  activeTab.value = tab;
  syncQuery();
}

function openRun(kind: 'dag' | 'react', id: string) {
  selectedRun.value = { id, kind };
  selectedToolId.value = '';
  syncQuery();
}

function openTool(toolCallId: string) {
  selectedRun.value = null;
  selectedToolId.value = toolCallId;
  syncQuery();
}

function closeRun() {
  selectedRun.value = null;
  syncQuery();
}

function closeTool() {
  selectedToolId.value = '';
  syncQuery();
}

async function openRelated(taskId: string) {
  if (reactRuns.value.some((run) => run.runId === taskId)) {
    openRun('react', taskId);
    return;
  }
  if (dagTasks.value.some((task) => task.taskId === taskId)) {
    openRun('dag', taskId);
    return;
  }
  notice.value = '';
  try {
    if (taskId.startsWith('react-')) {
      await getReActRun(taskId);
      openRun('react', taskId);
    } else {
      await getDagTask(taskId);
      openRun('dag', taskId);
    }
  } catch (error) {
    notice.value = `无法打开关联执行 ${taskId}：${errorMessage(error)}`;
  }
}

function openToolFromRun(toolCallId: string) {
  openTool(toolCallId);
}

// ---------- lifecycle ----------

function initialiseFromQuery() {
  try {
    const stored = localStorage.getItem(AUTO_STORAGE_KEY);
    if (stored === '5s' || stored === '10s' || stored === '30s' || stored === 'off') {
      autoMode.value = stored;
    }
  } catch {
    // Keep auto refresh off when localStorage is unavailable.
  }
  const tab = queryValue(route.query.tab);
  const reactId = queryValue(route.query.react);
  const dagId = queryValue(route.query.dag);
  const toolId = queryValue(route.query.tool);
  if (reactId) {
    selectedRun.value = { id: reactId, kind: 'react' };
  } else if (dagId) {
    selectedRun.value = { id: dagId, kind: 'dag' };
  } else if (toolId) {
    selectedToolId.value = toolId;
  }
  if (tab === 'tools' || tab === 'events' || tab === 'runs') {
    activeTab.value = tab;
  } else if (toolId) {
    activeTab.value = 'tools';
  } else if (reactId || dagId) {
    activeTab.value = 'runs';
  }
}

onMounted(() => {
  initialiseFromQuery();
  armAutoRefresh();
  void refreshAll();
});

onBeforeUnmount(() => {
  if (autoTimer) {
    clearInterval(autoTimer);
    autoTimer = undefined;
  }
});
</script>

<template>
  <Page
    title="执行观测"
    description="从一次执行的入口看到最后一条事实：ReAct 运行、DAG 任务、工具调用、真实上下文与 Token，以及 O0 事件和数据健康；可在详情中暂停、恢复或取消 ReAct 运行。"
  >
    <template #extra>
      <div class="flex flex-wrap items-center gap-2">
        <label class="flex items-center gap-1.5 whitespace-nowrap text-xs text-muted-foreground">
          自动<span class="hidden sm:inline">刷新</span>
          <select
            v-model="autoMode"
            class="h-9 rounded-md border border-border bg-background-deep px-2 text-xs text-foreground outline-none focus:border-primary"
            aria-label="自动刷新间隔"
          >
            <option value="off">关闭</option>
            <option value="5s">每 5 秒</option>
            <option value="10s">每 10 秒</option>
            <option value="30s">每 30 秒</option>
          </select>
        </label>
        <button
          type="button"
          class="h-9 rounded-md border border-border bg-background-deep px-3 text-sm font-medium text-foreground transition-colors hover:border-primary/50 hover:text-primary disabled:opacity-50"
          :disabled="refreshing"
          @click="refreshAll"
        >
          {{ refreshing ? '刷新中…' : '立即刷新' }}
        </button>
      </div>
    </template>

    <div
      v-if="notice"
      class="mb-3 flex flex-wrap items-start justify-between gap-2 rounded-md border border-sky-500/40 bg-sky-500/10 px-4 py-2.5 text-sm text-foreground"
      role="status"
    >
      <span class="min-w-0 break-words">{{ notice }}</span>
      <button type="button" class="text-xs text-muted-foreground hover:text-foreground" @click="notice = ''">知道了</button>
    </div>

    <div
      v-if="errorEntries.length > 0"
      class="mb-3 rounded-md border border-red-500/40 bg-red-500/10 px-4 py-3 text-sm text-red-700 dark:text-red-400"
      role="alert"
    >
      <div class="font-medium">部分数据未能读取；下面只展示已成功读取的事实，失败部分不会用 0 或旧值伪装。</div>
      <ul class="mt-1 list-disc space-y-0.5 pl-5 text-xs">
        <li v-for="[key, message] in errorEntries" :key="key">
          <strong>{{ key }}：</strong>{{ message }}
        </li>
      </ul>
    </div>

    <div class="mb-4 rounded-md border border-border bg-background-deep/40 px-4 py-3 text-xs" role="note">
      <div class="flex flex-wrap items-center gap-x-4 gap-y-1">
        <span class="font-semibold text-foreground">数据水位</span>
        <span>
          O0：{{ health ? '就绪' : '未读取' }} · {{ formatInteger(health?.eventStore?.eventCount) }} 个事件 · latest seq {{ formatInteger(health?.eventStore?.latestLocalSeq) }}
        </span>
        <span>Token 账本：{{ tokenLedgerAvailable ? '可用' : tokenSummary ? '部分不可用' : '未读取' }}</span>
        <span>活跃 {{ formatInteger(activeTotal) }} · 需关注 {{ formatInteger(attentionTotal) }}</span>
        <span v-if="lastRefreshed" class="ml-auto text-muted-foreground">
          最后刷新 {{ lastRefreshed.toLocaleTimeString('zh-CN', { hour12: false }) }}
        </span>
      </div>
      <div class="mt-1 text-[11px] leading-4 text-muted-foreground">
        采集边界：逐消息 token <strong>未采集</strong>；O0 不回填历史执行；未关联/未知字段按事实显示。Token 来自 SQLite 账本聚合，成本只按已定价请求估算，未定价不显示为 0。
      </div>
    </div>

    <section class="grid gap-3 sm:grid-cols-2 xl:grid-cols-4" aria-label="执行概览指标">
      <div v-for="card in kpiCards" :key="card.key" class="card-box relative overflow-hidden p-4">
        <div class="absolute inset-x-0 top-0 h-0.5" :class="card.accent"></div>
        <div class="flex items-start justify-between gap-3">
          <div class="text-xs font-medium text-muted-foreground">{{ card.label }}</div>
          <span class="flex h-8 w-8 shrink-0 items-center justify-center rounded-lg" :class="card.iconClass">
            <svg v-if="card.key === 'runs'" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" class="h-4 w-4" aria-hidden="true">
              <path d="M3 12h4l2.5-7 5 14L17 12h4" />
            </svg>
            <svg v-else-if="card.key === 'tokens'" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" class="h-4 w-4" aria-hidden="true">
              <ellipse cx="12" cy="6" rx="7" ry="3" />
              <path d="M5 6v6c0 1.7 3.1 3 7 3s7-1.3 7-3V6" />
              <path d="M5 12v6c0 1.7 3.1 3 7 3s7-1.3 7-3v-6" />
            </svg>
            <svg v-else-if="card.key === 'tools'" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" class="h-4 w-4" aria-hidden="true">
              <path d="M14.7 6.3a4 4 0 0 0-5.3 5.3L3 18l3 3 6.4-6.4a4 4 0 0 0 5.3-5.3l-2.7 2.7-2-2 2.7-2.7z" />
            </svg>
            <svg v-else viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" class="h-4 w-4" aria-hidden="true">
              <circle cx="12" cy="12" r="3.5" />
              <path d="M12 3v3M12 18v3M3 12h3M18 12h3M5.6 5.6l2.1 2.1M16.3 16.3l2.1 2.1M18.4 5.6l-2.1 2.1M7.7 16.3l-2.1 2.1" />
            </svg>
          </span>
        </div>
        <div class="mt-2 text-3xl font-semibold tracking-tight tabular-nums text-foreground">{{ card.value }}</div>
        <div class="mt-1 text-xs text-muted-foreground">{{ card.sub }}</div>
        <div class="mt-1 text-[11px] leading-4 text-muted-foreground">{{ card.hint }}</div>
      </div>
    </section>

    <div v-if="refreshing && !initialLoaded" class="card-box mt-4 p-6 text-sm text-muted-foreground">
      正在读取执行、工具、Token 与 O0 数据…
    </div>

    <template v-else>
      <nav class="mt-5 flex flex-wrap gap-1 border-b border-border" aria-label="执行观测分组">
        <button
          v-for="tab in tabs"
          :key="tab.key"
          type="button"
          class="rounded-t-md border-b-2 px-3 py-2 text-sm font-medium transition-colors"
          :class="activeTab === tab.key ? 'border-primary text-foreground' : 'border-transparent text-muted-foreground hover:text-foreground'"
          @click="setTab(tab.key)"
        >
          {{ tab.label }}
          <span v-if="tab.badge" class="ml-1 text-[11px] opacity-70">{{ tab.badge }}</span>
        </button>
      </nav>

      <div class="mt-3">
        <!-- Runs tab -->
        <template v-if="activeTab === 'runs'">
          <div class="flex flex-wrap items-end gap-2">
            <label class="flex flex-col gap-1 text-[11px] text-muted-foreground">
              类型
              <select
                v-model="runKindFilter"
                class="h-9 rounded-md border border-border bg-background-deep px-2 text-sm text-foreground outline-none focus:border-primary"
              >
                <option value="all">全部类型</option>
                <option value="react">ReAct</option>
                <option value="dag">DAG</option>
              </select>
            </label>
            <label class="flex flex-col gap-1 text-[11px] text-muted-foreground">
              状态
              <select
                v-model="runStatusFilter"
                class="h-9 rounded-md border border-border bg-background-deep px-2 text-sm text-foreground outline-none focus:border-primary"
              >
                <option value="all">全部状态</option>
                <option v-for="status in runStatusOptions" :key="status" :value="status">
                  {{ statusText(status) }} · {{ status }}
                </option>
              </select>
            </label>
            <label class="flex min-w-[220px] flex-1 flex-col gap-1 text-[11px] text-muted-foreground">
              搜索
              <input
                v-model="runSearch"
                type="search"
                placeholder="目标 / 运行 ID / 模型 / 复核结论"
                class="h-9 w-full rounded-md border border-border bg-background-deep px-3 text-sm text-foreground outline-none focus:border-primary"
              />
            </label>
            <span class="ml-auto pb-2 text-xs text-muted-foreground">
              显示 {{ formatInteger(filteredRunRows.length) }} / {{ formatInteger(allRunRows.length) }} 条 · 总数 {{ formatInteger(runTotal) }}
            </span>
          </div>
          <div class="mt-2 text-[11px] text-muted-foreground">{{ runListHint }}</div>

          <div class="mt-3 overflow-hidden rounded-md border border-border">
            <div v-if="filteredRunRows.length === 0" class="px-4 py-8 text-sm text-muted-foreground">
              <template v-if="allRunRows.length === 0">
                还没有执行记录。通过 ReAct 或 DAG 入口创建运行后，这里会出现事实记录；本页只读取已有记录，不伪造历史。
              </template>
              <template v-else>
                没有符合当前筛选条件的执行。调整类型、状态或搜索词后再看。
              </template>
            </div>
            <div v-else class="max-h-[620px] overflow-auto">
              <table class="w-full min-w-[1060px] border-collapse text-left text-xs">
                <thead class="sticky top-0 z-10 bg-background-deep text-muted-foreground">
                  <tr>
                    <th class="whitespace-nowrap px-3 py-2 font-medium">类型</th>
                    <th class="px-3 py-2 font-medium">目标</th>
                    <th class="whitespace-nowrap px-3 py-2 font-medium">状态</th>
                    <th class="min-w-[200px] px-3 py-2 font-medium">模型 / 计划</th>
                    <th class="px-3 py-2 font-medium">进度 / 复核</th>
                    <th class="whitespace-nowrap px-3 py-2 font-medium">Token</th>
                    <th class="whitespace-nowrap px-3 py-2 font-medium">更新时间</th>
                    <th class="whitespace-nowrap px-3 py-2 font-medium"></th>
                  </tr>
                </thead>
                <tbody>
                  <tr
                    v-for="row in filteredRunRows"
                    :key="`${row.kind}-${row.id}`"
                    class="cursor-pointer border-t border-border align-top transition-colors hover:bg-background-deep/60"
                    @click="openRun(row.kind, row.id)"
                  >
                    <td class="whitespace-nowrap px-3 py-2.5">
                      <span
                        class="inline-flex rounded-full px-2 py-0.5 text-[11px] font-medium"
                        :class="row.kind === 'react' ? 'bg-violet-500/15 text-violet-700 dark:text-violet-300' : 'bg-sky-500/15 text-sky-700 dark:text-sky-300'"
                      >
                        {{ row.kind === 'react' ? 'ReAct' : 'DAG' }}
                      </span>
                    </td>
                    <td class="max-w-[360px] px-3 py-2.5">
                      <div class="break-words text-xs font-medium text-foreground">{{ row.goal }}</div>
                      <div class="mt-0.5 break-all font-mono text-[11px] text-muted-foreground">{{ row.id }}</div>
                    </td>
                    <td class="whitespace-nowrap px-3 py-2.5"><StatusPill :status="row.status" /></td>
                    <td class="min-w-[200px] px-3 py-2.5 break-words font-mono text-[11px] text-muted-foreground">{{ row.modelLabel }}</td>
                    <td class="px-3 py-2.5">
                      <div class="text-[11px] text-muted-foreground">{{ row.progressLabel }}</div>
                      <div v-if="row.reviewStatus || row.reviewVerdict" class="mt-1 flex flex-wrap items-center gap-1">
                        <span class="text-[10px] text-muted-foreground">复核</span>
                        <StatusPill :status="row.reviewVerdict || row.reviewStatus" />
                      </div>
                    </td>
                    <td class="whitespace-nowrap px-3 py-2.5">
                      <div class="font-mono text-xs text-foreground">{{ row.tokenLabel }}</div>
                      <div v-if="row.tokenPartial" class="mt-0.5 text-[10px] text-amber-600 dark:text-amber-400">部分轮次用量未上报</div>
                    </td>
                    <td class="whitespace-nowrap px-3 py-2.5 font-mono text-[11px] text-muted-foreground">{{ formatDateTime(row.time) }}</td>
                    <td class="whitespace-nowrap px-3 py-2.5 text-right">
                      <button
                        type="button"
                        class="rounded border border-border bg-background-deep px-2 py-1 text-xs text-foreground transition-colors hover:border-primary/50 hover:text-primary"
                        @click.stop="openRun(row.kind, row.id)"
                      >
                        查看
                      </button>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
          </div>
          <div class="mt-2 text-[11px] leading-5 text-muted-foreground">
            运行列表来自 <code class="font-mono">/api/v1/react/runs</code> 与 <code class="font-mono">/api/v1/tasks</code>。ReAct 详情展示预算、Act/Review 时间线、持久化上下文和 O0 事件；DAG 详情展示节点、依赖、Attempts、任务工具调用和 O0 事件。
          </div>
        </template>

        <!-- Tools tab -->
        <template v-else-if="activeTab === 'tools'">
          <form class="flex flex-wrap items-end gap-2" @submit.prevent="loadToolsFiltered">
            <label class="flex flex-col gap-1 text-[11px] text-muted-foreground">
              状态
              <select
                v-model="toolStatusFilter"
                class="h-9 rounded-md border border-border bg-background-deep px-2 text-sm text-foreground outline-none focus:border-primary"
              >
                <option v-for="option in toolStatusOptions" :key="option.value" :value="option.value">{{ option.label }}</option>
              </select>
            </label>
            <label class="flex flex-col gap-1 text-[11px] text-muted-foreground">
              工具名（精确）
              <input
                v-model="toolNameFilter"
                type="text"
                placeholder="如 system-info"
                class="h-9 w-44 rounded-md border border-border bg-background-deep px-3 font-mono text-sm text-foreground outline-none focus:border-primary"
              />
            </label>
            <label class="flex min-w-[240px] flex-1 flex-col gap-1 text-[11px] text-muted-foreground">
              关联任务 ID（精确）
              <input
                v-model="toolTaskFilter"
                type="text"
                placeholder="taskId 或 ReAct runId"
                class="h-9 w-full rounded-md border border-border bg-background-deep px-3 font-mono text-sm text-foreground outline-none focus:border-primary"
              />
            </label>
            <button
              type="submit"
              class="h-9 rounded-md bg-primary px-3 text-sm font-medium text-primary-foreground transition-opacity hover:opacity-90 disabled:opacity-50"
              :disabled="refreshing"
            >
              应用筛选
            </button>
            <button
              type="button"
              class="h-9 rounded-md border border-border bg-background-deep px-3 text-sm font-medium text-foreground transition-colors hover:border-primary/50 hover:text-primary"
              @click="resetToolFilters"
            >
              清空
            </button>
            <span class="ml-auto pb-2 text-xs text-muted-foreground">
              匹配 {{ formatInteger(toolsTotalFiltered) }} 条 · 显示 {{ formatInteger(toolsReturned) }} 条
            </span>
          </form>
          <div class="mt-2 text-[11px] leading-5 text-muted-foreground">
            服务端筛选：状态/工具名/任务 ID 均为精确条件。列表是摘要（不含完整输出），点“详情”查看参数、输出、错误与 O0 事件；单次最多显示 200 条。
          </div>
          <div v-if="toolsSkipped > 0" class="mt-2 rounded-md border border-amber-500/40 bg-amber-500/10 px-3 py-2 text-xs text-foreground" role="status">
            有 {{ formatInteger(toolsSkipped) }} 个工具调用文件无法解析，已跳过；不推断其内容。
          </div>
          <div
            v-if="sectionErrors['工具调用列表']"
            class="mt-2 rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-xs text-red-600 dark:text-red-400"
            role="alert"
          >
            {{ sectionErrors['工具调用列表'] }}
          </div>

          <div class="mt-3 overflow-hidden rounded-md border border-border">
            <div v-if="tools.length === 0" class="px-4 py-8 text-sm text-muted-foreground">
              没有符合当前条件的工具调用记录。未执行或被预算拒绝的尝试不会产生工具调用记录；它们会在 ReAct 详情的时间线里以 <code class="font-mono">not_executed</code> 显示。
            </div>
            <div v-else class="max-h-[620px] overflow-auto">
              <table class="w-full min-w-[900px] border-collapse text-left text-xs">
                <thead class="sticky top-0 z-10 bg-background-deep text-muted-foreground">
                  <tr>
                    <th class="px-3 py-2 font-medium">工具</th>
                    <th class="whitespace-nowrap px-3 py-2 font-medium">状态</th>
                    <th class="px-3 py-2 font-medium">关联任务</th>
                    <th class="whitespace-nowrap px-3 py-2 font-medium">耗时</th>
                    <th class="whitespace-nowrap px-3 py-2 font-medium">开始时间</th>
                    <th class="px-3 py-2 font-medium">幂等键</th>
                    <th class="whitespace-nowrap px-3 py-2 font-medium"></th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="call in tools" :key="call.toolCallId" class="border-t border-border align-top">
                    <td class="px-3 py-2.5">
                      <div class="break-all font-mono text-xs font-medium text-foreground">{{ call.toolName }}</div>
                      <div class="mt-0.5 break-all font-mono text-[10px] text-muted-foreground">{{ call.toolCallId }}</div>
                    </td>
                    <td class="whitespace-nowrap px-3 py-2.5"><StatusPill :status="call.status" /></td>
                    <td class="max-w-[260px] px-3 py-2.5 break-all font-mono text-[11px] text-muted-foreground" :title="call.taskId || ''">
                      {{ shortText(call.taskId, 44) || '未关联任务' }}
                    </td>
                    <td class="whitespace-nowrap px-3 py-2.5 font-mono text-[11px] text-muted-foreground">{{ formatDurationMs(call.durationMs) }}</td>
                    <td class="whitespace-nowrap px-3 py-2.5 font-mono text-[11px] text-muted-foreground">{{ formatDateTime(call.startedAt) }}</td>
                    <td class="max-w-[180px] px-3 py-2.5 break-all font-mono text-[11px] text-muted-foreground" :title="call.idempotencyKey || ''">
                      {{ shortText(call.idempotencyKey, 28) || '—' }}
                    </td>
                    <td class="whitespace-nowrap px-3 py-2.5 text-right">
                      <button
                        type="button"
                        class="rounded border border-border bg-background-deep px-2 py-1 text-xs text-foreground transition-colors hover:border-primary/50 hover:text-primary"
                        @click="openTool(call.toolCallId)"
                      >
                        详情
                      </button>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
          </div>
        </template>

        <!-- Events tab -->
        <template v-else>
          <section class="card-box p-4" aria-labelledby="o0-health-title">
            <div class="flex flex-wrap items-center justify-between gap-2">
              <h3 id="o0-health-title" class="text-sm font-semibold text-foreground">O0 数据健康与水位</h3>
              <span class="text-xs text-muted-foreground">来自 <code class="font-mono">/api/v1/execution/health</code></span>
            </div>
            <div class="mt-3 grid gap-3 text-xs sm:grid-cols-2 lg:grid-cols-4">
              <div>
                <div class="text-muted-foreground">事件总数</div>
                <div class="mt-0.5 text-lg font-semibold text-foreground">{{ formatInteger(health?.eventStore?.eventCount) }}</div>
              </div>
              <div>
                <div class="text-muted-foreground">最新 localSeq</div>
                <div class="mt-0.5 font-mono text-lg font-semibold text-foreground">{{ formatInteger(health?.eventStore?.latestLocalSeq) }}</div>
              </div>
              <div>
                <div class="text-muted-foreground">Schema 版本</div>
                <div class="mt-0.5 font-mono text-lg font-semibold text-foreground">{{ schemaText }}</div>
              </div>
              <div>
                <div class="text-muted-foreground">事件摄取</div>
                <div class="mt-0.5 flex flex-wrap items-center gap-2">
                  <StatusPill
                    :label="ingestAvailable === true ? '可读' : ingestAvailable === false ? '不可用' : '未读取'"
                    :status="ingestAvailable === true ? 'succeeded' : ingestAvailable === false ? 'failed' : 'unknown'"
                  />
                  <span class="text-muted-foreground">写入失败 {{ ingestAvailable === true ? formatInteger(health?.ingest?.writeFailures) : '--' }}</span>
                </div>
              </div>
            </div>
            <div class="mt-2 text-[11px] text-muted-foreground">
              {{ ingestHint }} · Token 账本{{ tokenLedgerAvailable ? '可用' : '不可用或未读取' }}（{{ formatInteger(tokenSummary?.requests) }} 次请求 / {{ formatInteger(tokenSummary?.totalTokens) }} tokens）
            </div>
            <div v-if="health?.ingest?.error" class="mt-2 rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-xs text-red-600 dark:text-red-400">
              {{ health.ingest.error }}
            </div>
            <details v-if="health?.ingest?.lastFailure" class="mt-2 rounded-md border border-border">
              <summary class="cursor-pointer px-3 py-2 text-xs font-medium text-foreground">
                最近一次事件摄取失败{{ health.ingest.lastFailureReadable === false ? '（详情不可读）' : '' }}
              </summary>
              <pre class="max-h-[260px] overflow-auto border-t border-border bg-background-deep/40 p-3 font-mono text-xs leading-5 text-foreground">{{ prettyJson(health.ingest.lastFailure) }}</pre>
            </details>
            <div v-if="health?.knownGaps?.length" class="mt-3">
              <div class="text-xs font-medium text-foreground">O0 已知缺口（来自 API，原样显示）</div>
              <ul class="mt-1 list-disc space-y-1 pl-5 text-xs leading-5 text-muted-foreground">
                <li v-for="gap in health.knownGaps" :key="gap">{{ gap }}</li>
              </ul>
            </div>
          </section>

          <div class="mt-4 flex flex-wrap items-end gap-2">
            <label class="flex min-w-[240px] flex-1 flex-col gap-1 text-[11px] text-muted-foreground">
              在已载入事件中搜索
              <input
                v-model="eventSearch"
                type="search"
                placeholder="事件类型 / taskId / toolCallId / status / source"
                class="h-9 w-full rounded-md border border-border bg-background-deep px-3 text-sm text-foreground outline-none focus:border-primary"
              />
            </label>
            <span class="ml-auto pb-2 text-xs text-muted-foreground">
              已载入 {{ formatInteger(events.length) }} 条 · 显示 {{ formatInteger(filteredEvents.length) }} 条 · 最新优先
            </span>
          </div>
          <div class="mt-2 text-[11px] leading-5 text-muted-foreground">
            全局事件按本机 <code class="font-mono">localSeq</code> 最新优先读取，最多载入最近 200 条；搜索只作用于已载入事件。事件中的 <code class="font-mono">payload</code> 可逐条展开，未关联字段与 unknown 状态原样标注。
          </div>
          <div
            v-if="sectionErrors['O0 事件']"
            class="mt-2 rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-xs text-red-600 dark:text-red-400"
            role="alert"
          >
            {{ sectionErrors['O0 事件'] }}
          </div>
          <div class="mt-3">
            <ObsEventList
              :events="filteredEvents"
              :loading="eventsLoading"
              empty-text="还没有载入 O0 事件。O0 只记录事件产生后的事实，不回填历史执行。"
            />
          </div>
          <div class="mt-2 flex flex-wrap items-center gap-2">
            <button
              v-if="eventsHasMore && eventsCount < 200"
              type="button"
              class="h-8 rounded-md border border-border bg-background-deep px-3 text-xs font-medium text-foreground transition-colors hover:border-primary/50 hover:text-primary disabled:opacity-50"
              :disabled="eventsLoading"
              @click="loadMoreEvents"
            >
              {{ eventsLoading ? '读取中…' : '加载更早 50 条' }}
            </button>
            <span v-else-if="eventsHasMore && eventsCount >= 200" class="text-xs text-muted-foreground">
              已达到单次 200 条上限；更早历史请使用事件 API 的 cursor 分页。
            </span>
            <span v-if="!eventsHasMore && events.length > 0" class="text-xs text-muted-foreground">已到当前可用事件末尾。</span>
          </div>
        </template>
      </div>
    </template>

    <ReActRunDetail
      v-if="selectedRun?.kind === 'react'"
      :run-id="selectedRun.id"
      :tick="tick"
      @changed="refreshAll"
      @close="closeRun"
      @open-tool="openToolFromRun"
    />
    <DagRunDetail
      v-else-if="selectedRun?.kind === 'dag'"
      :task-id="selectedRun.id"
      :tick="tick"
      @close="closeRun"
      @open-tool="openToolFromRun"
    />
    <ToolCallDrawer
      v-if="selectedToolId"
      :tick="tick"
      :tool-call-id="selectedToolId"
      @close="closeTool"
      @open-task="openRelated"
    />
  </Page>
</template>
