<script lang="ts" setup>
import type {
  DagCheckpoint,
  DagNodeView,
  DagTaskDetail,
  ExecutionEvent,
  ToolCallRecord,
} from '#/api/aether/observability';

import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';

import {
  cancelDagTask,
  getDagTask,
  listDagCheckpoints,
  listExecutionEvents,
  listToolCalls,
  ObservabilityApiError,
  retryDagNode,
  retryDagTask,
} from '#/api/aether/observability';

import {
  formatCompact,
  formatDateTime,
  formatDurationMs,
  formatInteger,
  prettyJson,
  shortText,
} from '../observability-utils';
import DagGraph from './DagGraph.vue';
import ObsEventList from './ObsEventList.vue';
import StatusPill from './StatusPill.vue';

const props = withDefaults(
  defineProps<{
    taskId: string;
    tick?: number;
  }>(),
  { tick: 0 },
);
const emit = defineEmits<{
  close: [];
  'open-tool': [toolCallId: string];
}>();

type TabKey = 'events' | 'nodes' | 'tools';

const task = ref<DagTaskDetail | null>(null);
const events = ref<ExecutionEvent[]>([]);
const tools = ref<ToolCallRecord[]>([]);
const toolsTotal = ref(0);
const toolsReturned = ref(0);
const loading = ref(false);
const eventsLoading = ref(false);
const toolsLoading = ref(false);
const errorText = ref('');
const eventsError = ref('');
const toolsError = ref('');
const activeTab = ref<TabKey>('nodes');
const selectedNodeId = ref('');
const checkpoint = ref<DagCheckpoint | null>(null);
const actionBusy = ref(false);
const actionError = ref('');
const actionNotice = ref('');

type ConfirmKind = 'cancel' | 'retry-node' | 'retry-task';

interface ConfirmRequest {
  confirmUnsafe: boolean;
  kind: ConfirmKind;
  nodeId?: string;
  submitLabel: string;
  text: string;
  title: string;
}

const confirmRequest = ref<ConfirmRequest | null>(null);

let detailSeq = 0;

const nodes = computed(() => task.value?.nodes ?? []);
const attempts = computed(() => task.value?.attempts ?? []);
const nodeCounts = computed(() => {
  const counts: Record<string, number> = {};
  for (const node of nodes.value) {
    const key = node.status || 'unknown';
    counts[key] = (counts[key] ?? 0) + 1;
  }
  return counts;
});
const attemptDurations = computed(() => {
  const durations = new Map<string, number>();
  for (const attempt of attempts.value) {
    if (!attempt.nodeId || !attempt.startedAt || !attempt.endedAt) continue;
    const started = Date.parse(attempt.startedAt);
    const ended = Date.parse(attempt.endedAt);
    if (Number.isFinite(started) && Number.isFinite(ended) && ended >= started) {
      durations.set(attempt.nodeId, ended - started);
    }
  }
  return durations;
});
const nodeTotal = computed(() => nodes.value.length);
const nodeSucceeded = computed(() => nodeCounts.value.succeeded ?? 0);
const taskStatus = computed(() => (task.value?.status ?? '').toLowerCase());
const taskTerminal = computed(() => ['blocked', 'canceled', 'failed'].includes(taskStatus.value));
const canCancelTask = computed(() => ['created', 'running', 'canceling'].includes(taskStatus.value));
const tabs = computed(() => [
  { badge: `${nodeTotal.value} 节点`, key: 'nodes' as const, label: 'DAG Graph' },
  { badge: toolsTotal.value > 0 ? `${toolsTotal.value} 次` : '', key: 'tools' as const, label: '工具调用' },
  { badge: events.value.length > 0 ? `${events.value.length} 条` : '', key: 'events' as const, label: 'O0 事件' },
]);
const overviewItems = computed(() => {
  const value = task.value;
  if (!value) return [];
  return [
    { label: '计划版本', value: `v${value.revision ?? '—'}` },
    { label: '并行上限', value: formatInteger(value.maxParallelism) },
    { label: '节点成功', value: `${formatInteger(nodeSucceeded.value)} / ${formatInteger(nodeTotal.value)}` },
    { label: 'Attempts', value: formatInteger(attempts.value.length) },
    { label: '重试次数', value: formatInteger(value.retryCount) },
    {
      label: '当前运行',
      value: `${formatInteger(value.metrics?.runningNodes)} / ${formatInteger(value.maxParallelism)}`,
    },
    {
      label: '最新检查点',
      value: checkpoint.value
        ? `#${formatInteger(checkpoint.value.checkpointId)} · ${formatDateTime(checkpoint.value.createdAt)}`
        : '—',
    },
    { label: '创建时间', value: formatDateTime(value.createdAt) },
    { label: '完成时间', value: formatDateTime(value.completedAt) },
  ];
});

async function loadTask() {
  const id = props.taskId;
  const seq = ++detailSeq;
  loading.value = true;
  errorText.value = '';
  try {
    const response = await getDagTask(id);
    if (seq !== detailSeq || props.taskId !== id) return;
    task.value = response;
    if (selectedNodeId.value && !(response.nodes ?? []).some((node) => node.id === selectedNodeId.value)) {
      selectedNodeId.value = '';
    }
  } catch (error) {
    if (seq === detailSeq && props.taskId === id) {
      errorText.value = error instanceof Error ? error.message : String(error);
    }
  } finally {
    if (seq === detailSeq) loading.value = false;
  }
}

async function loadEvents() {
  const id = props.taskId;
  eventsLoading.value = true;
  eventsError.value = '';
  try {
    const response = await listExecutionEvents({ limit: 200, order: 'desc', taskId: id });
    if (props.taskId !== id) return;
    events.value = response.events ?? [];
  } catch (error) {
    if (props.taskId === id) {
      eventsError.value = error instanceof Error ? error.message : String(error);
    }
  } finally {
    if (props.taskId === id) eventsLoading.value = false;
  }
}

async function loadTools() {
  const id = props.taskId;
  toolsLoading.value = true;
  toolsError.value = '';
  try {
    const response = await listToolCalls({ limit: 100, taskId: id });
    if (props.taskId !== id) return;
    tools.value = response.calls ?? [];
    toolsTotal.value = response.total ?? tools.value.length;
    toolsReturned.value = response.returned ?? tools.value.length;
  } catch (error) {
    if (props.taskId === id) {
      toolsError.value = error instanceof Error ? error.message : String(error);
    }
  } finally {
    if (props.taskId === id) toolsLoading.value = false;
  }
}

async function loadCheckpoint() {
  const id = props.taskId;
  try {
    const response = await listDagCheckpoints(id, 1);
    if (props.taskId !== id) return;
    checkpoint.value = response.checkpoints?.[0] ?? null;
  } catch {
    if (props.taskId === id) checkpoint.value = null;
  }
}

function reload() {
  void loadTask();
  void loadEvents();
  void loadTools();
  void loadCheckpoint();
}

function onKeydown(event: KeyboardEvent) {
  if (event.key === 'Escape') emit('close');
}

function toggleNodeSelection(id: string) {
  selectedNodeId.value = selectedNodeId.value === id ? '' : id;
}

function dependenciesSucceeded(node: DagNodeView) {
  return (node.dependsOn ?? []).every(
    (dependency) => nodes.value.find((item) => item.id === dependency)?.status === 'succeeded',
  );
}

function canRetryNode(node: DagNodeView) {
  return taskTerminal.value
    && ['canceled', 'failed', 'unknown'].includes((node.status ?? '').toLowerCase())
    && dependenciesSucceeded(node);
}

function askCancel() {
  actionError.value = '';
  confirmRequest.value = {
    confirmUnsafe: false,
    kind: 'cancel',
    submitLabel: '确认取消任务',
    text: '会中断正在运行的节点；有副作用且被中断的工具结果会记为 unknown，不会自动重跑。已完成节点和 Attempts 历史会保留。',
    title: '取消 DAG 任务？',
  };
}

function askRetryTask() {
  actionError.value = '';
  confirmRequest.value = {
    confirmUnsafe: false,
    kind: 'retry-task',
    submitLabel: '确认重试未成功节点',
    text: '会把当前计划中所有未成功（failed / unknown / canceled / pending）节点重置为 pending，并重新打开任务。Attempts 历史保留；若节点有副作用或结果未知，服务端会要求再次确认。',
    title: '重试当前任务？',
  };
}

function askRetryNode(node: DagNodeView) {
  actionError.value = '';
  confirmRequest.value = {
    confirmUnsafe: false,
    kind: 'retry-node',
    nodeId: node.id,
    submitLabel: '确认重试该节点',
    text: `会重置节点 ${node.title || node.id} 及其所有未成功的下游节点并重新打开任务。已成功节点不会重跑，Attempts 历史保留；有副作用或结果未知的节点会由服务端要求再次确认。`,
    title: '重试节点及其下游？',
  };
}

async function runConfirmed() {
  const request = confirmRequest.value;
  if (!request || actionBusy.value) return;
  actionBusy.value = true;
  actionError.value = '';
  try {
    if (request.kind === 'cancel') {
      await cancelDagTask(props.taskId, 'ui operator cancel');
      actionNotice.value = '取消请求已提交：运行中的节点结束后，任务会进入 canceled。';
    } else if (request.kind === 'retry-task') {
      await retryDagTask(props.taskId, request.confirmUnsafe, 'ui operator retry');
      actionNotice.value = '已重新打开任务并重试未成功节点；Attempts 与事件继续保留。';
    } else if (request.nodeId) {
      await retryDagNode(props.taskId, request.nodeId, request.confirmUnsafe, 'ui operator retry node');
      actionNotice.value = `已提交节点 ${request.nodeId} 的重试，下游未成功节点会随之重新运行。`;
    }
    confirmRequest.value = null;
    await reload();
  } catch (error) {
    if (error instanceof ObservabilityApiError && error.code === 'RETRY_UNSAFE_CONFIRMATION_REQUIRED') {
      confirmRequest.value = {
        ...request,
        confirmUnsafe: true,
        submitLabel: '我已了解风险，确认重试',
        text: `${request.text}\n\n服务端检测到有副作用或结果未知的节点：${error.message}。重试可能重复执行工具，请确认。`,
        title: '需要确认副作用风险',
      };
    } else {
      actionError.value = error instanceof Error ? error.message : String(error);
      confirmRequest.value = null;
    }
  } finally {
    actionBusy.value = false;
  }
}

function nodeDuration(node: (typeof nodes.value)[number]) {
  return attemptDurations.value.get(node.id) ?? null;
}

function resetView() {
  task.value = null;
  events.value = [];
  tools.value = [];
  toolsTotal.value = 0;
  toolsReturned.value = 0;
  activeTab.value = 'nodes';
  selectedNodeId.value = '';
  checkpoint.value = null;
  actionBusy.value = false;
  actionError.value = '';
  actionNotice.value = '';
  confirmRequest.value = null;
  errorText.value = '';
  eventsError.value = '';
  toolsError.value = '';
}

watch(
  () => props.taskId,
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
onBeforeUnmount(() => window.removeEventListener('keydown', onKeydown));
</script>

<template>
  <Teleport to="body">
    <div
      class="fixed inset-0 z-[1000] flex justify-end bg-black/40"
      role="dialog"
      aria-modal="true"
      aria-label="DAG 任务详情"
      @click.self="emit('close')"
    >
      <section class="flex h-full w-full flex-col border-l border-border bg-background shadow-2xl lg:max-w-6xl">
        <header class="flex items-start justify-between gap-3 border-b border-border px-5 py-4">
          <div class="min-w-0">
            <div class="text-xs text-muted-foreground">DAG 任务</div>
            <div class="mt-1 flex flex-wrap items-center gap-2">
              <h2 class="text-base font-semibold text-foreground">{{ shortText(task?.goal, 130) || '读取任务…' }}</h2>
              <StatusPill v-if="task" :status="task.status" />
            </div>
            <div class="mt-1 break-all font-mono text-xs text-muted-foreground">{{ taskId }}</div>
          </div>
          <div class="flex shrink-0 flex-wrap justify-end gap-2">
            <button
              v-if="task && canCancelTask"
              type="button"
              class="h-8 rounded-md border border-red-500/40 bg-red-500/10 px-3 text-xs font-medium text-red-700 transition-colors hover:border-red-500/70 disabled:opacity-50 dark:text-red-300"
              :disabled="actionBusy || taskStatus === 'canceling'"
              data-dag-action="cancel"
              @click="askCancel"
            >
              {{ taskStatus === 'canceling' ? '取消中…' : '取消任务' }}
            </button>
            <button
              v-if="task && taskTerminal"
              type="button"
              class="h-8 rounded-md border border-amber-500/50 bg-amber-500/10 px-3 text-xs font-medium text-amber-700 transition-colors hover:border-amber-500/80 disabled:opacity-50 dark:text-amber-300"
              :disabled="actionBusy"
              data-dag-action="retry-task"
              @click="askRetryTask"
            >
              重试未成功节点
            </button>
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

        <nav class="flex flex-wrap gap-1 border-b border-border px-5 py-2" aria-label="DAG 详情分组">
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
          <div
            v-if="actionNotice"
            class="mb-4 rounded-md border border-emerald-500/40 bg-emerald-500/10 px-4 py-3 text-sm text-emerald-700 dark:text-emerald-300"
            role="status"
            data-dag-action-notice
          >
            {{ actionNotice }}
          </div>
          <div
            v-if="actionError"
            class="mb-4 rounded-md border border-red-500/40 bg-red-500/10 px-4 py-3 text-sm text-red-600 dark:text-red-400"
            role="alert"
            data-dag-action-error
          >
            {{ actionError }}
          </div>
          <div v-if="loading && !task" class="text-sm text-muted-foreground">正在读取 DAG 任务记录…</div>

          <div v-if="task" class="space-y-5">
            <template v-if="activeTab === 'nodes'">
              <section class="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
                <div v-for="item in overviewItems" :key="item.label" class="card-box p-3">
                  <div class="text-xs text-muted-foreground">{{ item.label }}</div>
                  <div class="mt-1 break-all text-sm font-semibold text-foreground">{{ item.value }}</div>
                </div>
              </section>

              <section v-if="checkpoint" class="card-box p-3 text-xs">
                <div class="flex flex-wrap items-center gap-x-3 gap-y-1">
                  <span class="font-semibold text-foreground">最新检查点</span>
                  <span class="font-mono text-muted-foreground">#{{ formatInteger(checkpoint.checkpointId) }} · eventSeq {{ formatInteger(checkpoint.eventSeq) }}</span>
                  <span class="text-muted-foreground">{{ formatDateTime(checkpoint.createdAt) }}</span>
                  <span class="text-muted-foreground">{{ checkpoint.state?.nodes?.length ?? 0 }} 节点快照 · v{{ checkpoint.state?.revision ?? '—' }}</span>
                </div>
                <p class="mt-1 leading-5 text-muted-foreground">
                  启动恢复时会读取该快照：校验计划 revision 与节点状态、修复缺失的 node_states 行；规范化 node_states/attempts 仍是主状态，旧快照不会覆盖较新的结果。检查点保留最近 50 个。
                </p>
              </section>

              <div v-if="task.error" class="rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-xs">
                <div class="font-medium text-red-700 dark:text-red-300">任务错误</div>
                <pre class="mt-1 max-h-[240px] overflow-auto whitespace-pre-wrap text-foreground">{{ prettyJson(task.error) }}</pre>
              </div>

              <DagGraph v-model="selectedNodeId" :attempts="attempts" :nodes="nodes" />

              <section aria-labelledby="dag-nodes-title">
                <div class="mb-2 flex flex-wrap items-baseline justify-between gap-2">
                  <h3 id="dag-nodes-title" class="text-sm font-semibold text-foreground">节点明细（Graph 下方的字段补充）</h3>
                  <span class="text-xs text-muted-foreground">
                    {{ nodeSucceeded }} / {{ nodeTotal }} 成功 · 点击表行可与 Graph 联动 · 无历史回填
                  </span>
                </div>
                <div v-if="nodes.length > 0" class="overflow-x-auto rounded-md border border-border">
                  <table class="w-full min-w-[980px] border-collapse text-left text-xs">
                    <thead class="bg-background-deep text-muted-foreground">
                      <tr>
                        <th class="px-3 py-2 font-medium">节点</th>
                        <th class="px-3 py-2 font-medium">类型</th>
                        <th class="px-3 py-2 font-medium">状态</th>
                        <th class="px-3 py-2 font-medium">依赖</th>
                        <th class="px-3 py-2 font-medium">工具</th>
                        <th class="px-3 py-2 font-medium">耗时</th>
                        <th class="px-3 py-2 font-medium">尝试 / 自动上限</th>
                        <th class="px-3 py-2 font-medium">Attempt</th>
                        <th class="px-3 py-2 font-medium">操作</th>
                      </tr>
                    </thead>
                    <tbody>
                      <template v-for="node in nodes" :key="node.id">
                        <tr
                          class="cursor-pointer border-t border-border align-top transition-colors hover:bg-background-deep/40"
                          :class="selectedNodeId === node.id ? 'bg-primary/5' : ''"
                          @click="toggleNodeSelection(node.id)"
                        >
                          <td class="px-3 py-2">
                            <div class="font-medium text-foreground">{{ node.title || node.id }}</div>
                            <div class="mt-0.5 break-all font-mono text-[11px] text-muted-foreground">{{ node.id }}</div>
                          </td>
                          <td class="whitespace-nowrap px-3 py-2 text-muted-foreground">{{ node.kind || '—' }}</td>
                          <td class="whitespace-nowrap px-3 py-2"><StatusPill :status="node.status" /></td>
                          <td class="px-3 py-2">
                            <div v-if="node.dependsOn?.length" class="flex flex-wrap gap-1">
                              <span
                                v-for="dep in node.dependsOn"
                                :key="dep"
                                class="rounded border border-border bg-background-deep px-1.5 py-0.5 font-mono text-[11px] text-muted-foreground"
                              >
                                {{ dep }}
                              </span>
                            </div>
                            <span v-else class="text-muted-foreground">无</span>
                          </td>
                          <td class="px-3 py-2 break-all font-mono text-muted-foreground">{{ node.toolName || '—' }}</td>
                          <td class="whitespace-nowrap px-3 py-2 font-mono text-muted-foreground">{{ formatDurationMs(nodeDuration(node)) }}</td>
                          <td class="whitespace-nowrap px-3 py-2 font-mono text-muted-foreground">{{ node.attemptCount ?? 0 }} / {{ node.maxAttempts ?? '—' }}</td>
                          <td class="px-3 py-2 break-all font-mono text-[11px] text-muted-foreground">{{ shortText(node.attemptId, 34) || '—' }}</td>
                          <td class="whitespace-nowrap px-3 py-2 text-right">
                            <button
                              v-if="canRetryNode(node)"
                              type="button"
                              class="rounded border border-amber-500/50 bg-amber-500/10 px-2 py-1 text-xs font-medium text-amber-700 transition-colors hover:border-amber-500/80 disabled:opacity-50 dark:text-amber-300"
                              :disabled="actionBusy"
                              data-dag-action="retry-node"
                              @click.stop="askRetryNode(node)"
                            >
                              重试
                            </button>
                            <span v-else class="text-muted-foreground">—</span>
                          </td>
                        </tr>
                        <tr v-if="node.result !== undefined && node.result !== null" class="border-t border-border bg-background-deep/20">
                          <td colspan="9" class="px-3 py-2">
                            <details>
                              <summary class="cursor-pointer text-xs font-medium text-foreground">节点结果</summary>
                              <pre class="mt-2 max-h-[280px] overflow-auto rounded-md border border-border bg-background p-3 font-mono text-xs leading-5 text-foreground">{{ prettyJson(node.result) }}</pre>
                            </details>
                          </td>
                        </tr>
                      </template>
                    </tbody>
                  </table>
                </div>
                <div v-else class="rounded-md border border-dashed border-border px-3 py-4 text-xs text-muted-foreground">该任务没有节点记录。</div>
              </section>

              <section aria-labelledby="dag-attempts-title">
                <div class="mb-2 flex flex-wrap items-baseline justify-between gap-2">
                  <h3 id="dag-attempts-title" class="text-sm font-semibold text-foreground">Attempts</h3>
                  <span class="text-xs text-muted-foreground">每次节点执行的事实；失败/取消/未知原样显示</span>
                </div>
                <div v-if="attempts.length > 0" class="overflow-x-auto rounded-md border border-border">
                  <table class="w-full min-w-[820px] border-collapse text-left text-xs">
                    <thead class="bg-background-deep text-muted-foreground">
                      <tr>
                        <th class="px-3 py-2 font-medium">#</th>
                        <th class="px-3 py-2 font-medium">节点</th>
                        <th class="px-3 py-2 font-medium">状态</th>
                        <th class="px-3 py-2 font-medium">开始</th>
                        <th class="px-3 py-2 font-medium">结束</th>
                        <th class="px-3 py-2 font-medium">错误</th>
                        <th class="px-3 py-2 font-medium">Attempt ID</th>
                      </tr>
                    </thead>
                    <tbody>
                      <tr v-for="attempt in attempts" :key="attempt.attemptId" class="border-t border-border align-top">
                        <td class="whitespace-nowrap px-3 py-2 font-mono text-muted-foreground">{{ attempt.attemptNo ?? '—' }}</td>
                        <td class="px-3 py-2 break-all font-mono text-foreground">{{ attempt.nodeId || '—' }}</td>
                        <td class="whitespace-nowrap px-3 py-2"><StatusPill :status="attempt.status" /></td>
                        <td class="whitespace-nowrap px-3 py-2 text-muted-foreground">{{ formatDateTime(attempt.startedAt) }}</td>
                        <td class="whitespace-nowrap px-3 py-2 text-muted-foreground">{{ formatDateTime(attempt.endedAt) }}</td>
                        <td class="max-w-[240px] px-3 py-2 break-words text-xs">
                          <span v-if="attempt.error" class="text-red-600 dark:text-red-400">{{ shortText(prettyJson(attempt.error), 180) }}</span>
                          <span v-else class="text-muted-foreground">—</span>
                        </td>
                        <td class="px-3 py-2 break-all font-mono text-[11px] text-muted-foreground">{{ attempt.attemptId }}</td>
                      </tr>
                    </tbody>
                  </table>
                </div>
                <div v-else class="rounded-md border border-dashed border-border px-3 py-4 text-xs text-muted-foreground">还没有 Attempt 记录。</div>
              </section>
            </template>

            <template v-else-if="activeTab === 'tools'">
              <div class="mb-2 flex flex-wrap items-baseline justify-between gap-2">
                <div>
                  <h3 class="text-sm font-semibold text-foreground">任务相关工具调用</h3>
                  <p class="mt-1 text-xs text-muted-foreground">按 taskId 过滤的只读摘要；点“详情”查看完整参数、输出与事件。</p>
                </div>
                <span class="text-xs text-muted-foreground">
                  共 {{ formatInteger(toolsTotal) }} 次 · 显示 {{ formatInteger(toolsReturned) }}
                </span>
              </div>
              <div v-if="toolsError" class="mb-2 rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-xs text-red-600 dark:text-red-400" role="alert">
                {{ toolsError }}
              </div>
              <div v-if="toolsLoading && tools.length === 0" class="rounded-md border border-border px-3 py-4 text-sm text-muted-foreground">读取工具调用…</div>
              <div v-else-if="tools.length === 0" class="rounded-md border border-dashed border-border px-3 py-4 text-xs text-muted-foreground">该任务还没有带 taskId 的工具调用。</div>
              <div v-else class="overflow-x-auto rounded-md border border-border">
                <table class="w-full min-w-[780px] border-collapse text-left text-xs">
                  <thead class="bg-background-deep text-muted-foreground">
                    <tr>
                      <th class="px-3 py-2 font-medium">工具</th>
                      <th class="px-3 py-2 font-medium">状态</th>
                      <th class="px-3 py-2 font-medium">耗时</th>
                      <th class="px-3 py-2 font-medium">开始</th>
                      <th class="px-3 py-2 font-medium">工具调用 ID</th>
                      <th class="px-3 py-2 font-medium"></th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr v-for="call in tools" :key="call.toolCallId" class="border-t border-border align-top">
                      <td class="px-3 py-2 break-all font-mono text-foreground">{{ call.toolName }}</td>
                      <td class="whitespace-nowrap px-3 py-2"><StatusPill :status="call.status" /></td>
                      <td class="whitespace-nowrap px-3 py-2 font-mono text-muted-foreground">{{ formatDurationMs(call.durationMs) }}</td>
                      <td class="whitespace-nowrap px-3 py-2 text-muted-foreground">{{ formatDateTime(call.startedAt) }}</td>
                      <td class="px-3 py-2 break-all font-mono text-[11px] text-muted-foreground">{{ call.toolCallId }}</td>
                      <td class="whitespace-nowrap px-3 py-2 text-right">
                        <button
                          type="button"
                          class="rounded border border-border bg-background-deep px-2 py-1 text-xs text-foreground transition-colors hover:border-primary/50 hover:text-primary"
                          @click="emit('open-tool', call.toolCallId)"
                        >
                          详情
                        </button>
                      </td>
                    </tr>
                  </tbody>
                </table>
              </div>
            </template>

            <template v-else>
              <div class="mb-2 flex flex-wrap items-baseline justify-between gap-2">
                <div>
                  <h3 class="text-sm font-semibold text-foreground">O0 执行事件</h3>
                  <p class="mt-1 text-xs text-muted-foreground">通过 taskId 关联 · 最新优先 · 最多 200 条；payload 可展开核对。</p>
                </div>
                <span class="text-xs text-muted-foreground">{{ formatCompact(events.length) }} 条</span>
              </div>
              <div v-if="eventsError" class="mb-2 rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-xs text-red-600 dark:text-red-400" role="alert">
                {{ eventsError }}
              </div>
              <ObsEventList
                :events="events"
                :loading="eventsLoading"
                empty-text="该任务还没有 O0 事件，或事件未写入。"
              />
            </template>
          </div>
        </div>
      </section>
    </div>
    <div
      v-if="confirmRequest"
      class="fixed inset-0 z-[1100] flex items-center justify-center bg-black/50 p-4"
      role="alertdialog"
      aria-modal="true"
      aria-labelledby="dag-confirm-title"
      data-dag-confirm
    >
      <div class="w-full max-w-lg rounded-lg border border-border bg-background p-5 shadow-2xl">
        <h3 id="dag-confirm-title" class="text-sm font-semibold text-foreground">{{ confirmRequest.title }}</h3>
        <p class="mt-2 whitespace-pre-line text-xs leading-5 text-muted-foreground">{{ confirmRequest.text }}</p>
        <div class="mt-4 flex flex-wrap justify-end gap-2">
          <button
            type="button"
            class="h-8 rounded-md border border-border bg-background-deep px-3 text-xs font-medium text-foreground transition-colors hover:border-primary/50 hover:text-primary disabled:opacity-50"
            :disabled="actionBusy"
            data-dag-confirm-cancel
            @click="confirmRequest = null"
          >
            返回
          </button>
          <button
            type="button"
            class="h-8 rounded-md bg-primary px-3 text-xs font-semibold text-primary-foreground transition-opacity disabled:opacity-50"
            :disabled="actionBusy"
            data-dag-confirm-submit
            @click="runConfirmed"
          >
            {{ actionBusy ? '提交中…' : confirmRequest.submitLabel }}
          </button>
        </div>
      </div>
    </div>
  </Teleport>
</template>
