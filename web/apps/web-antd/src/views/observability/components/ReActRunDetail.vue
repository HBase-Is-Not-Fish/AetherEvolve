<script lang="ts" setup>
import type {
  ExecutionEvent,
  ReActMessage,
  ReActRound,
  ReActRun,
} from '#/api/aether/observability';

import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';

import {
  cancelReActRun,
  getReActRun,
  listExecutionEvents,
  pauseReActRun,
  resumeReActRun,
} from '#/api/aether/observability';
import ChatMessageContent from '#/views/chat/components/ChatMessageContent.vue';

import {
  formatCompact,
  formatDurationMs,
  formatInteger,
  isFiniteNumber,
  prettyJson,
  ratio,
  shortText,
  textLength,
} from '../observability-utils';
import ObsEventList from './ObsEventList.vue';
import RoundBlock from './RoundBlock.vue';
import StatusPill from './StatusPill.vue';

const props = withDefaults(
  defineProps<{
    runId: string;
    tick?: number;
  }>(),
  { tick: 0 },
);
const emit = defineEmits<{
  changed: [];
  close: [];
  'open-tool': [toolCallId: string];
}>();

type TabKey = 'context' | 'events' | 'overview';
type UsageKey =
  | 'cachedPromptTokens'
  | 'completionTokens'
  | 'promptTokens'
  | 'reasoningTokens'
  | 'totalTokens';

interface UsageAggregate {
  cachedPromptTokens: null | number;
  calls: number;
  completionTokens: null | number;
  knownUsageCalls: number;
  promptTokens: null | number;
  reasoningTokens: null | number;
  totalTokens: null | number;
  unknownUsageCalls: number;
}

interface BudgetItem {
  hint: string;
  key: string;
  label: string;
  percent: number;
  value: string;
}

const roleMeta: Record<string, { bar: string; label: string; pill: string }> = {
  assistant: {
    bar: 'bg-violet-500',
    label: 'assistant',
    pill: 'bg-violet-500/15 text-violet-700 dark:text-violet-300',
  },
  other: {
    bar: 'bg-zinc-400',
    label: '其他',
    pill: 'bg-muted text-muted-foreground',
  },
  system: {
    bar: 'bg-slate-500',
    label: 'system',
    pill: 'bg-slate-500/15 text-slate-700 dark:text-slate-300',
  },
  tool: {
    bar: 'bg-emerald-500',
    label: 'tool',
    pill: 'bg-emerald-500/15 text-emerald-700 dark:text-emerald-300',
  },
  user: {
    bar: 'bg-sky-500',
    label: 'user',
    pill: 'bg-sky-500/15 text-sky-700 dark:text-sky-300',
  },
};

const run = ref<null | ReActRun>(null);
const loading = ref(false);
const errorText = ref('');
const events = ref<ExecutionEvent[]>([]);
const eventsLoading = ref(false);
const eventsError = ref('');
const activeTab = ref<TabKey>('overview');
const contextPhase = ref<'act' | 'review'>('act');
const contextRole = ref('all');
const action = ref<'' | 'cancel' | 'pause' | 'resume'>('');
const actionError = ref('');
const actionNotice = ref('');

let loadSeq = 0;
let transitionTimer: ReturnType<typeof setTimeout> | undefined;
const followUpTimers: Array<ReturnType<typeof setTimeout>> = [];

const actRounds = computed(() => run.value?.rounds ?? []);
const reviewRounds = computed(() => run.value?.review?.rounds ?? []);
const review = computed(() => run.value?.review ?? null);
const tabs = computed(() => [
  { badge: '', key: 'overview' as const, label: '执行详情' },
  {
    badge: `${(run.value?.messages?.length ?? 0) + (run.value?.review?.messages?.length ?? 0)} 条消息`,
    key: 'context' as const,
    label: '上下文',
  },
  { badge: events.value.length > 0 ? `${events.value.length} 条` : '', key: 'events' as const, label: 'O0 事件' },
]);

const canPause = computed(() => run.value?.status === 'running');
const canResume = computed(
  () => run.value?.status === 'paused' || run.value?.status === 'interrupted' || run.value?.resumable === true,
);
const canCancel = computed(() => {
  const status = run.value?.status ?? '';
  return Boolean(status) && !['canceled', 'completed', 'failed', 'limited', 'timeout'].includes(status) && run.value?.terminal !== true;
});
const transitionHint = computed(() => {
  if (run.value?.status === 'pausing') return '暂停请求已记录，等待在途模型/工具调用完成后的安全点；暂停期间不计活动超时。';
  if (run.value?.status === 'canceling') return '取消请求已记录，不会开始后续步骤。';
  return '';
});

const totalUsage = computed(() => usageOf([...actRounds.value, ...reviewRounds.value]));
const contextRounds = computed(() => (contextPhase.value === 'act' ? actRounds.value : reviewRounds.value));
const contextUsage = computed(() => usageOf(contextRounds.value));
const contextMessages = computed<ReActMessage[]>(() =>
  contextPhase.value === 'act' ? run.value?.messages ?? [] : run.value?.review?.messages ?? [],
);
const phaseOptions = computed(() => [
  { count: run.value?.messages?.length ?? 0, key: 'act' as const, label: 'Act 上下文' },
  { count: run.value?.review?.messages?.length ?? 0, key: 'review' as const, label: 'Review 上下文' },
]);

const budgetItems = computed<BudgetItem[]>(() => {
  const value = run.value;
  const limits = value?.limits;
  if (!value || !limits) return [];
  const items: BudgetItem[] = [
    {
      hint: '达到上限且没有最终回答会进入 limited',
      key: 'rounds',
      label: 'Act 模型轮次',
      percent: ratio(value.roundCount, limits.maxRounds),
      value: `${formatInteger(value.roundCount ?? 0)} / ${formatInteger(limits.maxRounds)}`,
    },
    {
      hint: '预算不足时整轮不执行，记为 not_executed',
      key: 'tools',
      label: 'Act 工具尝试',
      percent: ratio(value.toolCallCount, limits.maxToolCalls),
      value: `${formatInteger(value.toolCallCount ?? 0)} / ${formatInteger(limits.maxToolCalls)}`,
    },
    {
      hint: '活动墙钟时间，暂停期间不计入',
      key: 'elapsed',
      label: '活动耗时',
      percent: ratio(value.elapsedMs, limits.timeoutMs),
      value: `${formatDurationMs(value.elapsedMs)} / ${formatDurationMs(limits.timeoutMs)}`,
    },
    {
      hint: '格式纠正和只读重检都消耗 review 轮次',
      key: 'review-rounds',
      label: 'Review 轮次',
      percent: ratio(review.value?.roundCount, limits.maxReviewRounds),
      value: `${formatInteger(review.value?.roundCount ?? 0)} / ${formatInteger(limits.maxReviewRounds ?? 0)}`,
    },
    {
      hint: '复核阶段只允许调用只读工具',
      key: 'review-tools',
      label: 'Review 工具尝试',
      percent: ratio(review.value?.toolCallCount, limits.maxReviewToolCalls),
      value: `${formatInteger(review.value?.toolCallCount ?? 0)} / ${formatInteger(limits.maxReviewToolCalls ?? 0)}`,
    },
  ];
  return items;
});

const roleStats = computed(() => {
  const stats = new Map<string, { chars: number; messages: number; role: string }>();
  for (const message of contextMessages.value) {
    const role = roleKey(message.role);
    const current = stats.get(role) ?? { chars: 0, messages: 0, role };
    current.messages += 1;
    current.chars += messageChars(message);
    stats.set(role, current);
  }
  return [...stats.values()].sort((left, right) => right.chars - left.chars);
});
const totalContextChars = computed(() => roleStats.value.reduce((sum, item) => sum + item.chars, 0));
const roleFilters = computed(() => {
  const filters = [
    {
      count: contextMessages.value.length,
      key: 'all',
      label: '全部',
    },
    ...roleStats.value.map((item) => ({
      count: item.messages,
      key: item.role,
      label: roleMeta[item.role]?.label ?? item.role,
    })),
  ];
  return filters;
});
const filteredMessages = computed(() => {
  const list = contextMessages.value.map((message, index) => ({ index, message }));
  return contextRole.value === 'all'
    ? list
    : list.filter((item) => roleKey(item.message.role) === contextRole.value);
});

function usageField(rounds: ReActRound[], key: UsageKey) {
  let sum = 0;
  let known = 0;
  for (const round of rounds) {
    const value = round.usage?.[key];
    if (isFiniteNumber(value)) {
      sum += value;
      known += 1;
    }
  }
  return known > 0 ? sum : null;
}

function usageOf(rounds: ReActRound[]): UsageAggregate {
  let known = 0;
  for (const round of rounds) {
    if (round.usage) known += 1;
  }
  return {
    cachedPromptTokens: usageField(rounds, 'cachedPromptTokens'),
    calls: rounds.length,
    completionTokens: usageField(rounds, 'completionTokens'),
    knownUsageCalls: known,
    promptTokens: usageField(rounds, 'promptTokens'),
    reasoningTokens: usageField(rounds, 'reasoningTokens'),
    totalTokens: usageField(rounds, 'totalTokens'),
    unknownUsageCalls: rounds.length - known,
  };
}

function roleKey(role: unknown) {
  const key = String(role ?? '').trim().toLowerCase();
  return key in roleMeta ? key : 'other';
}

function roleBar(role: string) {
  return roleMeta[role]?.bar ?? roleMeta.other!.bar;
}

function rolePill(role: string) {
  return roleMeta[role]?.pill ?? roleMeta.other!.pill;
}

function messageChars(message: ReActMessage) {
  return textLength(message.content) + (message.tool_calls ? textLength(message.tool_calls) : 0);
}

function messagePreview(message: ReActMessage) {
  if (message.content) return shortText(message.content, 180);
  if (message.tool_calls?.length) {
    const names = message.tool_calls
      .map((call) => call.function?.name || call.id || 'tool')
      .join('、');
    return `仅包含 tool_calls：${names}`;
  }
  return '（无文本内容）';
}

function rolePercent(role: string) {
  const stat = roleStats.value.find((item) => item.role === role);
  if (!stat || totalContextChars.value <= 0) return 0;
  return (stat.chars / totalContextChars.value) * 100;
}

function selectPhase(phase: 'act' | 'review') {
  contextPhase.value = phase;
  contextRole.value = 'all';
}

function roundTools(phase: 'act' | 'review', roundNo: number | undefined) {
  const source = phase === 'act' ? run.value?.toolCalls ?? [] : run.value?.review?.toolCalls ?? [];
  return source.filter((entry) => entry.round === roundNo && (!entry.phase || entry.phase === phase));
}

async function loadRun() {
  const id = props.runId;
  const seq = ++loadSeq;
  loading.value = true;
  errorText.value = '';
  try {
    const response = await getReActRun(id);
    if (seq !== loadSeq || props.runId !== id) return;
    run.value = response.run;
    ensureTransitionPolling();
  } catch (error) {
    if (seq === loadSeq && props.runId === id) {
      errorText.value = error instanceof Error ? error.message : String(error);
    }
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

async function loadEvents() {
  const id = props.runId;
  eventsLoading.value = true;
  eventsError.value = '';
  try {
    const response = await listExecutionEvents({ limit: 200, order: 'desc', taskId: id });
    if (props.runId !== id) return;
    events.value = response.events ?? [];
  } catch (error) {
    if (props.runId === id) {
      eventsError.value = error instanceof Error ? error.message : String(error);
    }
  } finally {
    if (props.runId === id) eventsLoading.value = false;
  }
}

function ensureTransitionPolling() {
  if (transitionTimer || props.runId === '') return;
  const status = run.value?.status;
  if (status !== 'pausing' && status !== 'canceling') return;
  transitionTimer = setTimeout(() => {
    transitionTimer = undefined;
    if (props.runId && ['pausing', 'canceling'].includes(run.value?.status ?? '')) {
      void loadRun();
    }
  }, 700);
}

function clearFollowUps() {
  while (followUpTimers.length > 0) {
    const timer = followUpTimers.pop();
    if (timer) clearTimeout(timer);
  }
  if (transitionTimer) {
    clearTimeout(transitionTimer);
    transitionTimer = undefined;
  }
}

function scheduleFollowUp() {
  clearFollowUps();
  for (const delay of [350, 1000, 2500, 5000]) {
    followUpTimers.push(
      setTimeout(() => {
        if (props.runId) void loadRun();
      }, delay),
    );
  }
}

function reload() {
  void loadRun();
  void loadEvents();
}

async function control(kind: 'cancel' | 'pause' | 'resume') {
  if (!run.value || action.value) return;
  const id = props.runId;
  action.value = kind;
  actionError.value = '';
  actionNotice.value = '';
  try {
    const response =
      kind === 'pause'
        ? await pauseReActRun(id)
        : kind === 'resume'
          ? await resumeReActRun(id)
          : await cancelReActRun(id);
    if (props.runId !== id) return;
    run.value = response.run;
    actionNotice.value =
      kind === 'pause'
        ? '已请求暂停：会在当前模型/工具调用完成的安全点生效。'
        : kind === 'resume'
          ? '已恢复：继续使用剩余预算，已完成的模型轮和工具不会重放。'
          : '已请求取消：不会开始后续步骤；正在执行的调用可能仍会留下最后一个事实。';
    emit('changed');
    scheduleFollowUp();
  } catch (error) {
    if (props.runId === id) {
      actionError.value = error instanceof Error ? error.message : String(error);
    }
  } finally {
    if (props.runId === id) action.value = '';
  }
}

function onKeydown(event: KeyboardEvent) {
  if (event.key === 'Escape') emit('close');
}

function resetView() {
  run.value = null;
  events.value = [];
  activeTab.value = 'overview';
  contextPhase.value = 'act';
  contextRole.value = 'all';
  action.value = '';
  actionError.value = '';
  actionNotice.value = '';
  eventsError.value = '';
  errorText.value = '';
  clearFollowUps();
}

watch(
  () => props.runId,
  () => {
    resetView();
    reload();
  },
);
watch(
  () => props.tick,
  () => reload(),
);

onMounted(() => {
  window.addEventListener('keydown', onKeydown);
  reload();
});
onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown);
  clearFollowUps();
});
</script>

<template>
  <Teleport to="body">
    <div
      class="fixed inset-0 z-[1000] flex justify-end bg-black/40"
      role="dialog"
      aria-modal="true"
      aria-label="ReAct 运行详情"
      @click.self="emit('close')"
    >
      <section class="flex h-full w-full flex-col border-l border-border bg-background shadow-2xl lg:max-w-6xl">
        <header class="flex items-start justify-between gap-3 border-b border-border px-5 py-4">
          <div class="min-w-0">
            <div class="text-xs text-muted-foreground">ReAct 运行</div>
            <div class="mt-1 flex flex-wrap items-center gap-2">
              <h2 class="text-base font-semibold text-foreground">
                {{ shortText(run?.goal, 130) || '读取运行…' }}
              </h2>
              <StatusPill v-if="run" :status="run.status" />
              <StatusPill
                v-if="run?.review?.status && run.review.status !== 'not_started'"
                :label="`复核 · ${run.review.verdict || run.review.status}`"
                :status="run.review.verdict || run.review.status"
              />
              <span
                v-if="run?.phase"
                class="rounded-full border border-border bg-background-deep px-2 py-0.5 text-[11px] text-muted-foreground"
              >
                阶段 {{ run.phase }}
              </span>
            </div>
            <div class="mt-1 break-all font-mono text-xs text-muted-foreground">{{ runId }}</div>
          </div>
          <div class="flex shrink-0 flex-wrap justify-end gap-2">
            <button
              type="button"
              class="h-8 rounded-md border border-border bg-background-deep px-3 text-xs font-medium text-foreground transition-colors hover:border-primary/50 hover:text-primary disabled:opacity-50"
              :disabled="loading"
              @click="reload"
            >
              {{ loading ? '刷新中…' : '刷新' }}
            </button>
            <button
              type="button"
              class="h-8 rounded-md border border-border bg-background-deep px-3 text-xs font-medium text-foreground transition-colors hover:border-primary/50 hover:text-primary"
              @click="emit('close')"
            >
              关闭
            </button>
          </div>
        </header>

        <div v-if="run" class="flex flex-wrap items-center gap-2 border-b border-border px-5 py-3">
          <button
            v-if="canPause"
            type="button"
            class="h-8 rounded-md border border-amber-500/50 bg-amber-500/10 px-3 text-xs font-medium text-amber-700 transition-colors hover:bg-amber-500/20 disabled:opacity-50 dark:text-amber-300"
            :disabled="action !== ''"
            @click="control('pause')"
          >
            {{ action === 'pause' ? '请求暂停中…' : '暂停（安全点）' }}
          </button>
          <button
            v-if="canResume"
            type="button"
            class="h-8 rounded-md border border-emerald-500/50 bg-emerald-500/10 px-3 text-xs font-medium text-emerald-700 transition-colors hover:bg-emerald-500/20 disabled:opacity-50 dark:text-emerald-300"
            :disabled="action !== ''"
            @click="control('resume')"
          >
            {{ action === 'resume' ? '恢复中…' : '恢复' }}
          </button>
          <button
            v-if="canCancel"
            type="button"
            class="h-8 rounded-md border border-red-500/50 bg-red-500/10 px-3 text-xs font-medium text-red-700 transition-colors hover:bg-red-500/20 disabled:opacity-50 dark:text-red-300"
            :disabled="action !== ''"
            @click="control('cancel')"
          >
            {{ action === 'cancel' ? '取消中…' : '取消' }}
          </button>
          <span v-if="!canPause && !canResume && !canCancel" class="text-xs text-muted-foreground">
            运行已终止，只能查看持久化事实，不能再执行控制操作。
          </span>
          <span v-if="run.providerId || run.model" class="ml-auto break-all font-mono text-xs text-muted-foreground">
            {{ run.providerId || '—' }} / {{ run.model || '—' }}
          </span>
        </div>

        <div v-if="transitionHint" class="border-b border-border bg-amber-500/10 px-5 py-2 text-xs text-amber-700 dark:text-amber-300">
          {{ transitionHint }}
        </div>

        <div v-if="actionError" class="border-b border-red-500/40 bg-red-500/10 px-5 py-2 text-xs text-red-600 dark:text-red-400" role="alert">
          控制失败：{{ actionError }}
        </div>
        <div v-if="actionNotice" class="border-b border-emerald-500/40 bg-emerald-500/10 px-5 py-2 text-xs text-foreground" role="status">
          {{ actionNotice }}
        </div>

        <nav v-if="run" class="flex flex-wrap gap-1 border-b border-border px-5 py-2" aria-label="运行详情分组">
          <button
            v-for="tab in tabs"
            :key="tab.key"
            type="button"
            class="rounded-md px-3 py-1.5 text-sm font-medium transition-colors"
            :class="activeTab === tab.key ? 'bg-primary text-primary-foreground' : 'text-muted-foreground hover:bg-background-deep hover:text-foreground'"
            @click="activeTab = tab.key"
          >
            {{ tab.label }}
            <span v-if="tab.badge" class="ml-1 text-[11px] opacity-80">{{ tab.badge }}</span>
          </button>
        </nav>

        <div class="min-h-0 flex-1 overflow-y-auto px-5 py-5">
          <div
            v-if="errorText"
            class="mb-4 rounded-md border border-red-500/40 bg-red-500/10 px-4 py-3 text-sm text-red-600 dark:text-red-400"
            role="alert"
          >
            {{ errorText }}
          </div>
          <div v-if="loading && !run" class="text-sm text-muted-foreground">正在读取 ReAct 运行记录…</div>

          <div v-if="run" class="space-y-5">
            <template v-if="activeTab === 'overview'">
              <div v-if="run.stopReason || run.error" class="flex flex-wrap items-center gap-2 rounded-md border border-border bg-background-deep/40 px-3 py-2 text-xs">
                <span class="text-muted-foreground">停止原因：</span>
                <span class="font-mono text-foreground">{{ run.stopReason || '—' }}</span>
                <span v-if="run.error" class="break-words text-red-600 dark:text-red-400">错误：{{ run.error }}</span>
              </div>

              <section class="grid gap-4 lg:grid-cols-[minmax(0,1fr)_minmax(0,320px)]">
                <div class="card-box p-4">
                  <div class="flex flex-wrap items-center justify-between gap-2">
                    <h3 class="text-sm font-semibold text-foreground">最终回答</h3>
                    <span class="text-xs text-muted-foreground">
                      {{ run.finalAnswerSource === 'reviewer' ? '来自 Review 修订' : run.finalAnswerSource === 'assistant' ? '来自 Act 草稿（已复核）' : '来源未记录' }}
                    </span>
                  </div>
                  <div v-if="run.finalAnswer" class="mt-3 text-sm">
                    <ChatMessageContent :content="run.finalAnswer" />
                  </div>
                  <div v-else class="mt-3 rounded-md border border-dashed border-border px-3 py-4 text-sm text-muted-foreground">
                    最终回答尚未产生。状态为 {{ run.status || '未知' }}，停止原因 {{ run.stopReason || '未记录' }}。
                  </div>
                </div>

                <div class="card-box p-4">
                  <div class="flex flex-wrap items-center justify-between gap-2">
                    <h3 class="text-sm font-semibold text-foreground">终态复核</h3>
                    <StatusPill :status="run.review?.status || 'not_started'" />
                  </div>
                  <div class="mt-2 flex flex-wrap items-center gap-2 text-xs">
                    <span v-if="run.review?.verdict" class="rounded-full bg-muted px-2 py-0.5 font-mono text-muted-foreground">
                      verdict={{ run.review.verdict }}
                    </span>
                    <span v-if="run.review" class="text-muted-foreground">
                      重检：{{ run.review.recheckPossible === true ? '可用只读工具' : run.review.recheckPossible === false ? '没有只读工具，无法重检' : '未记录' }}
                    </span>
                  </div>
                  <p v-if="run.review?.reason" class="mt-2 text-xs leading-5 whitespace-pre-wrap text-foreground">{{ run.review.reason }}</p>
                  <p v-else class="mt-2 text-xs text-muted-foreground">复核尚未给出原因。</p>
                  <div v-if="run.review?.availableTools?.length" class="mt-2 flex flex-wrap items-center gap-1 text-[11px] text-muted-foreground">
                    <span>只读工具：</span>
                    <span
                      v-for="tool in run.review.availableTools"
                      :key="tool"
                      class="rounded border border-border bg-background-deep px-1.5 py-0.5 font-mono"
                    >
                      {{ tool }}
                    </span>
                  </div>
                  <div v-if="run.review" class="mt-2 text-[11px] text-muted-foreground">
                    {{ formatInteger(run.review.roundCount ?? 0) }} 轮 · {{ formatInteger(run.review.toolCallCount ?? 0) }} 次工具尝试
                  </div>
                </div>
              </section>

              <section aria-labelledby="react-budget-title">
                <div class="mb-2 flex flex-wrap items-baseline justify-between gap-2">
                  <h3 id="react-budget-title" class="text-sm font-semibold text-foreground">预算与真实用量</h3>
                  <span class="text-xs text-muted-foreground">硬预算来自运行创建时的 limits；用量来自模型/上游实际上报</span>
                </div>
                <div v-if="budgetItems.length > 0" class="grid gap-3 sm:grid-cols-2 xl:grid-cols-5">
                  <div v-for="item in budgetItems" :key="item.key" class="card-box p-3">
                    <div class="text-xs text-muted-foreground">{{ item.label }}</div>
                    <div class="mt-1 break-all text-lg font-semibold text-foreground">{{ item.value }}</div>
                    <div class="mt-2 h-1.5 overflow-hidden rounded-full bg-muted">
                      <div
                        class="h-full rounded-full transition-[width]"
                        :class="item.percent >= 100 ? 'bg-amber-500' : 'bg-primary'"
                        :style="{ width: `${item.percent}%` }"
                      ></div>
                    </div>
                    <div class="mt-1.5 text-[11px] leading-4 text-muted-foreground">{{ item.hint }}</div>
                  </div>
                </div>
                <div v-else class="rounded-md border border-dashed border-border px-3 py-3 text-xs text-muted-foreground">
                  该运行未记录 limits，无法显示预算比例。
                </div>
                <div class="mt-3 flex flex-wrap items-center gap-x-4 gap-y-1 rounded-md border border-border bg-background-deep/30 px-3 py-2 text-xs text-muted-foreground">
                  <span>模型调用：<strong class="text-foreground">{{ formatInteger(totalUsage.calls) }}</strong> 次</span>
                  <span>prompt <strong class="text-foreground">{{ formatInteger(totalUsage.promptTokens) }}</strong></span>
                  <span>completion <strong class="text-foreground">{{ formatInteger(totalUsage.completionTokens) }}</strong></span>
                  <span>total <strong class="text-foreground">{{ formatInteger(totalUsage.totalTokens) }}</strong></span>
                  <span>cached <strong class="text-foreground">{{ formatInteger(totalUsage.cachedPromptTokens) }}</strong></span>
                  <span>reasoning <strong class="text-foreground">{{ formatInteger(totalUsage.reasoningTokens) }}</strong></span>
                  <span v-if="totalUsage.unknownUsageCalls > 0" class="text-amber-600 dark:text-amber-400">
                    用量未上报 {{ totalUsage.unknownUsageCalls }} 次（不按 0 计）
                  </span>
                </div>
              </section>

              <details v-if="run.draftAnswer && run.draftAnswer !== run.finalAnswer" class="card-box p-4">
                <summary class="cursor-pointer text-sm font-semibold text-foreground">复核前草稿回答</summary>
                <div class="mt-3 text-sm">
                  <ChatMessageContent :content="run.draftAnswer" />
                </div>
              </details>

              <section aria-labelledby="react-act-timeline-title">
                <div class="mb-2 flex flex-wrap items-baseline justify-between gap-2">
                  <h3 id="react-act-timeline-title" class="text-sm font-semibold text-foreground">Act 时间线</h3>
                  <span class="text-xs text-muted-foreground">{{ actRounds.length }} 轮模型决策 · 模型、路由、usage、工具观察</span>
                </div>
                <div v-if="actRounds.length > 0" class="space-y-3">
                  <RoundBlock
                    v-for="round in actRounds"
                    :key="`act-${round.round}-${round.callId}`"
                    :entries="roundTools('act', round.round)"
                    :round="round"
                    phase-label="Act"
                  />
                </div>
                <div v-else class="rounded-md border border-dashed border-border px-3 py-4 text-xs text-muted-foreground">
                  还没有 Act 轮次。
                </div>
              </section>

              <section aria-labelledby="react-review-timeline-title">
                <div class="mb-2 flex flex-wrap items-baseline justify-between gap-2">
                  <h3 id="react-review-timeline-title" class="text-sm font-semibold text-foreground">Review 时间线</h3>
                  <span class="text-xs text-muted-foreground">同一锁定模型 · 只读工具重检 · 最后输出 JSON verdict</span>
                </div>
                <div v-if="reviewRounds.length > 0" class="space-y-3">
                  <RoundBlock
                    v-for="round in reviewRounds"
                    :key="`review-${round.round}-${round.callId}`"
                    :entries="roundTools('review', round.round)"
                    :round="round"
                    phase-label="Review"
                  />
                </div>
                <div v-else class="rounded-md border border-dashed border-border px-3 py-4 text-xs text-muted-foreground">
                  还没有 Review 轮次。运行未通过终态复核时不会标记为 completed。
                </div>
              </section>
            </template>

            <template v-else-if="activeTab === 'context'">
              <div class="flex flex-wrap items-center gap-2">
                <button
                  v-for="option in phaseOptions"
                  :key="option.key"
                  type="button"
                  class="rounded-md border px-3 py-1.5 text-sm font-medium transition-colors"
                  :class="contextPhase === option.key ? 'border-primary bg-primary text-primary-foreground' : 'border-border bg-background-deep text-foreground hover:border-primary/50 hover:text-primary'"
                  @click="selectPhase(option.key)"
                >
                  {{ option.label }} · {{ option.count }}
                </button>
              </div>

              <div class="rounded-md border border-amber-500/40 bg-amber-500/10 px-4 py-3 text-xs leading-5 text-foreground" role="note">
                <strong>采集边界：</strong>
                逐消息 token 数<strong>未采集</strong>；模型/上游只上报每轮 usage 合计，下面表格展示的是实际 usage。字符数是持久化 <code class="font-mono">content</code> / <code class="font-mono">tool_calls</code> 的文本长度（不含协议元数据），<strong>不是 token 数</strong>。消息列表是运行结束时的持久化记录，<strong>不是每一轮请求的完整 prompt 快照</strong>。
              </div>

              <div class="grid gap-4 lg:grid-cols-[minmax(0,280px)_minmax(0,1fr)]">
                <aside class="space-y-4">
                  <div class="card-box p-4">
                    <h3 class="text-sm font-semibold text-foreground">消息构成</h3>
                    <div class="mt-1 text-2xl font-semibold text-foreground">{{ formatInteger(contextMessages.length) }} <span class="text-sm font-normal text-muted-foreground">条消息</span></div>
                    <div class="mt-0.5 text-xs text-muted-foreground">{{ formatInteger(totalContextChars) }} 个字符（content + tool_calls）</div>
                    <div v-if="roleStats.length > 0" class="mt-3 space-y-3">
                      <div v-for="stat in roleStats" :key="stat.role">
                        <div class="flex items-center justify-between gap-2 text-xs">
                          <span class="font-medium text-foreground">{{ roleMeta[stat.role]?.label ?? stat.role }}</span>
                          <span class="text-muted-foreground">{{ stat.messages }} 条 · {{ formatInteger(stat.chars) }} 字符</span>
                        </div>
                        <div class="mt-1 h-1.5 overflow-hidden rounded-full bg-muted">
                          <div
                            class="h-full rounded-full"
                            :class="roleBar(stat.role)"
                            :style="{ width: `${rolePercent(stat.role)}%` }"
                          ></div>
                        </div>
                      </div>
                    </div>
                    <div v-else class="mt-3 text-xs text-muted-foreground">这个阶段没有持久化消息。</div>
                  </div>

                  <div class="card-box p-4">
                    <h3 class="text-sm font-semibold text-foreground">实际上报 usage</h3>
                    <div class="mt-1 text-xs text-muted-foreground">{{ contextPhase === 'act' ? 'Act' : 'Review' }} 阶段 · {{ contextUsage.calls }} 次模型调用</div>
                    <dl class="mt-2 space-y-1 text-xs">
                      <div class="flex justify-between gap-2"><dt class="text-muted-foreground">prompt</dt><dd class="font-mono text-foreground">{{ formatInteger(contextUsage.promptTokens) }}</dd></div>
                      <div class="flex justify-between gap-2"><dt class="text-muted-foreground">completion</dt><dd class="font-mono text-foreground">{{ formatInteger(contextUsage.completionTokens) }}</dd></div>
                      <div class="flex justify-between gap-2"><dt class="text-muted-foreground">total</dt><dd class="font-mono text-foreground">{{ formatInteger(contextUsage.totalTokens) }}</dd></div>
                      <div class="flex justify-between gap-2"><dt class="text-muted-foreground">cached</dt><dd class="font-mono text-foreground">{{ formatInteger(contextUsage.cachedPromptTokens) }}</dd></div>
                      <div class="flex justify-between gap-2"><dt class="text-muted-foreground">reasoning</dt><dd class="font-mono text-foreground">{{ formatInteger(contextUsage.reasoningTokens) }}</dd></div>
                      <div v-if="contextUsage.unknownUsageCalls > 0" class="pt-1 text-amber-600 dark:text-amber-400">
                        未上报用量 {{ contextUsage.unknownUsageCalls }} 次；这些轮次不按 0 计。
                      </div>
                    </dl>
                    <p class="mt-2 text-[11px] leading-4 text-muted-foreground">
                      只展示模型/上游实际回报的字段；缺失字段显示为 “--”，不补零。
                    </p>
                  </div>
                </aside>

                <section class="min-w-0" aria-labelledby="react-messages-title">
                  <div class="mb-2 flex flex-wrap items-center justify-between gap-2">
                    <h3 id="react-messages-title" class="text-sm font-semibold text-foreground">持久化消息</h3>
                    <div class="flex flex-wrap gap-1">
                      <button
                        v-for="filter in roleFilters"
                        :key="filter.key"
                        type="button"
                        class="rounded-md border px-2 py-1 text-[11px] transition-colors"
                        :class="contextRole === filter.key ? 'border-primary bg-primary/10 text-primary' : 'border-border bg-background-deep text-muted-foreground hover:text-foreground'"
                        @click="contextRole = filter.key"
                      >
                        {{ filter.label }} · {{ filter.count }}
                      </button>
                    </div>
                  </div>
                  <div v-if="filteredMessages.length === 0" class="rounded-md border border-dashed border-border px-3 py-4 text-xs text-muted-foreground">
                    没有匹配的消息。{{
                      contextPhase === 'review' && contextMessages.length === 0
                        ? 'Review 阶段尚未开始或尚未持久化消息。'
                        : ''
                    }}
                  </div>
                  <div v-else class="space-y-2">
                    <details
                      v-for="item in filteredMessages"
                      :key="item.index"
                      class="rounded-md border border-border bg-background-deep/20"
                    >
                      <summary class="cursor-pointer px-3 py-2.5">
                        <div class="flex flex-wrap items-center gap-2">
                          <span class="font-mono text-[11px] text-muted-foreground">#{{ item.index + 1 }}</span>
                          <span
                            class="rounded-full px-2 py-0.5 text-[11px] font-medium"
                            :class="rolePill(roleKey(item.message.role))"
                          >
                            {{ item.message.role || 'unknown' }}
                          </span>
                          <span v-if="item.message.name" class="font-mono text-[11px] text-muted-foreground">{{ item.message.name }}</span>
                          <span v-if="item.message.tool_call_id" class="break-all font-mono text-[11px] text-muted-foreground">{{ shortText(item.message.tool_call_id, 42) }}</span>
                          <span class="ml-auto text-[11px] text-muted-foreground">{{ formatInteger(messageChars(item.message)) }} 字符</span>
                        </div>
                        <div class="mt-1 break-words text-xs text-muted-foreground">{{ messagePreview(item.message) }}</div>
                      </summary>
                      <div class="space-y-2 border-t border-border px-3 py-3">
                        <div v-if="item.message.content" class="rounded-md bg-background p-3 text-sm">
                          <ChatMessageContent :content="item.message.content" />
                        </div>
                        <div v-if="item.message.tool_calls?.length" class="rounded-md border border-border bg-background">
                          <div class="border-b border-border px-3 py-2 text-xs font-medium text-foreground">tool_calls</div>
                          <pre class="max-h-[300px] overflow-auto p-3 font-mono text-xs leading-5 text-foreground">{{ prettyJson(item.message.tool_calls) }}</pre>
                        </div>
                        <div v-if="!item.message.content && !item.message.tool_calls?.length" class="text-xs text-muted-foreground">
                          （该消息没有文本内容或 tool_calls。）
                        </div>
                        <div class="flex flex-wrap gap-x-4 gap-y-1 text-[11px] text-muted-foreground">
                          <span>字符数（content + tool_calls）：{{ formatInteger(messageChars(item.message)) }}</span>
                          <span>name：{{ item.message.name || '—' }}</span>
                          <span>tool_call_id：{{ item.message.tool_call_id || '—' }}</span>
                        </div>
                      </div>
                    </details>
                  </div>
                </section>
              </div>

              <section class="card-box p-4" aria-labelledby="react-usage-table-title">
                <div class="mb-2 flex flex-wrap items-baseline justify-between gap-2">
                  <h3 id="react-usage-table-title" class="text-sm font-semibold text-foreground">逐轮实际上报 usage</h3>
                  <span class="text-xs text-muted-foreground">{{ contextPhase === 'act' ? 'Act' : 'Review' }} · 每轮一行</span>
                </div>
                <div v-if="contextRounds.length > 0" class="overflow-x-auto rounded-md border border-border">
                  <table class="w-full min-w-[720px] border-collapse text-left text-xs">
                    <thead class="bg-background-deep text-muted-foreground">
                      <tr>
                        <th class="px-3 py-2 font-medium">轮次</th>
                        <th class="px-3 py-2 font-medium">模型 / 路由</th>
                        <th class="px-3 py-2 font-medium">prompt</th>
                        <th class="px-3 py-2 font-medium">completion</th>
                        <th class="px-3 py-2 font-medium">total</th>
                        <th class="px-3 py-2 font-medium">cached</th>
                        <th class="px-3 py-2 font-medium">reasoning</th>
                      </tr>
                    </thead>
                    <tbody>
                      <tr v-for="round in contextRounds" :key="`usage-${contextPhase}-${round.round}-${round.callId}`" class="border-t border-border">
                        <td class="whitespace-nowrap px-3 py-2 font-mono text-foreground">#{{ round.round }}</td>
                        <td class="px-3 py-2">
                          <div class="break-all font-mono text-foreground">{{ round.providerId || '—' }} / {{ round.model || '—' }}</div>
                          <div class="mt-1 text-[11px] text-muted-foreground">
                            {{ round.routing?.status || '路由未记录' }}
                            <span v-if="round.usage === null" class="text-amber-600 dark:text-amber-400"> · 用量未上报</span>
                          </div>
                        </td>
                        <template v-if="round.usage">
                          <td class="px-3 py-2 font-mono text-foreground">{{ formatInteger(round.usage.promptTokens) }}</td>
                          <td class="px-3 py-2 font-mono text-foreground">{{ formatInteger(round.usage.completionTokens) }}</td>
                          <td class="px-3 py-2 font-mono text-foreground">{{ formatInteger(round.usage.totalTokens) }}</td>
                          <td class="px-3 py-2 font-mono text-foreground">{{ formatInteger(round.usage.cachedPromptTokens) }}</td>
                          <td class="px-3 py-2 font-mono text-foreground">{{ formatInteger(round.usage.reasoningTokens) }}</td>
                        </template>
                        <template v-else>
                          <td class="px-3 py-2 text-muted-foreground" colspan="5">用量未上报（不按 0 计）</td>
                        </template>
                      </tr>
                    </tbody>
                  </table>
                </div>
                <div v-else class="rounded-md border border-dashed border-border px-3 py-3 text-xs text-muted-foreground">
                  {{ contextPhase === 'act' ? 'Act' : 'Review' }} 阶段还没有模型轮次。
                </div>
              </section>
            </template>

            <template v-else>
              <div class="mb-2 flex flex-wrap items-baseline justify-between gap-2">
                <div>
                  <h3 class="text-sm font-semibold text-foreground">O0 执行事件</h3>
                  <p class="mt-1 text-xs text-muted-foreground">通过 taskId = runId 关联 · 最新优先 · 最多 200 条；payload 可展开核对。</p>
                </div>
                <span class="text-xs text-muted-foreground">{{ formatCompact(events.length) }} 条</span>
              </div>
              <div v-if="eventsError" class="mb-2 rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-xs text-red-600 dark:text-red-400" role="alert">
                {{ eventsError }}
              </div>
              <ObsEventList
                :events="events"
                :loading="eventsLoading"
                empty-text="这次运行还没有 O0 事件，或事件未写入。"
              />
            </template>
          </div>
        </div>
      </section>
    </div>
  </Teleport>
</template>
