<script lang="ts" setup>
import type {
  ExecutionEvent,
  ToolCallRecord,
} from '#/api/aether/observability';

import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';

import {
  getToolCall,
  listExecutionEvents,
} from '#/api/aether/observability';

import {
  formatDateTime,
  formatDurationMs,
  formatInteger,
  prettyJson,
} from '../observability-utils';
import ObsEventList from './ObsEventList.vue';
import StatusPill from './StatusPill.vue';

const props = withDefaults(
  defineProps<{
    tick?: number;
    toolCallId: string;
  }>(),
  { tick: 0 },
);
const emit = defineEmits<{
  close: [];
  'open-task': [taskId: string];
}>();

const call = ref<null | ToolCallRecord>(null);
const events = ref<ExecutionEvent[]>([]);
const loading = ref(false);
const eventsLoading = ref(false);
const errorText = ref('');
const eventsError = ref('');

const metaItems = computed(() => {
  const value = call.value;
  if (!value) return [];
  return [
    { label: '所属 / 版本', value: `${value.owner ?? '—'} · ${value.providerVersion ?? '—'}` },
    { label: '关联任务', value: value.taskId || '未关联任务' },
    { label: '尝试 ID', value: value.attemptId || '—' },
    { label: '会话 ID', value: value.sessionId || '—' },
    { label: '开始时间', value: formatDateTime(value.startedAt) },
    { label: '结束时间', value: formatDateTime(value.finishedAt) },
    { label: '耗时', value: formatDurationMs(value.durationMs) },
    { label: '幂等键', value: value.idempotencyKey || '—' },
    {
      label: '输出字节',
      value: typeof value.outputBytes === 'number' ? `${formatInteger(value.outputBytes)} 字节` : '—',
    },
    { label: '是否截断', value: value.truncated === true ? '是' : value.truncated === false ? '否' : '—' },
    { label: 'O0 事件 ID', value: value.executionEventId || '—' },
    { label: '日志引用', value: value.logRef || '—' },
  ];
});

async function loadDetail() {
  const id = props.toolCallId;
  loading.value = true;
  errorText.value = '';
  try {
    const response = await getToolCall(id);
    if (props.toolCallId !== id) return;
    call.value = response;
  } catch (error) {
    if (props.toolCallId === id) {
      errorText.value = error instanceof Error ? error.message : String(error);
    }
  } finally {
    if (props.toolCallId === id) loading.value = false;
  }
}

async function loadEvents() {
  const id = props.toolCallId;
  eventsLoading.value = true;
  eventsError.value = '';
  try {
    const response = await listExecutionEvents({
      limit: 100,
      order: 'desc',
      toolCallId: id,
    });
    if (props.toolCallId !== id) return;
    events.value = response.events ?? [];
  } catch (error) {
    if (props.toolCallId === id) {
      eventsError.value = error instanceof Error ? error.message : String(error);
    }
  } finally {
    if (props.toolCallId === id) eventsLoading.value = false;
  }
}

function reload() {
  void loadDetail();
  void loadEvents();
}

function onKeydown(event: KeyboardEvent) {
  if (event.key === 'Escape') emit('close');
}

watch(
  () => props.toolCallId,
  () => {
    call.value = null;
    events.value = [];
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
      aria-label="工具调用详情"
      @click.self="emit('close')"
    >
      <section class="flex h-full w-full flex-col border-l border-border bg-background shadow-2xl sm:max-w-4xl">
        <header class="flex items-start justify-between gap-3 border-b border-border px-5 py-4">
          <div class="min-w-0">
            <div class="text-xs text-muted-foreground">工具调用</div>
            <div class="mt-1 flex flex-wrap items-center gap-2">
              <h2 class="text-lg font-semibold text-foreground">{{ call?.toolName || '读取中…' }}</h2>
              <StatusPill v-if="call" :status="call.status" />
              <span v-if="call && call.ok === false" class="text-xs text-red-600 dark:text-red-400">ok=false</span>
            </div>
            <div class="mt-1 break-all font-mono text-xs text-muted-foreground">{{ toolCallId }}</div>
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

        <div class="min-h-0 flex-1 overflow-y-auto px-5 py-5">
          <div
            v-if="errorText"
            class="mb-4 rounded-md border border-red-500/40 bg-red-500/10 px-4 py-3 text-sm text-red-600 dark:text-red-400"
            role="alert"
          >
            {{ errorText }}
          </div>

          <div v-if="loading && !call" class="text-sm text-muted-foreground">正在读取工具调用记录…</div>

          <div v-if="call" class="space-y-5">
            <div class="flex flex-wrap items-center gap-2">
              <button
                v-if="call.taskId"
                type="button"
                class="h-8 rounded-md border border-sky-500/40 bg-sky-500/10 px-3 text-xs font-medium text-sky-700 transition-colors hover:bg-sky-500/20 dark:text-sky-300"
                @click="emit('open-task', String(call.taskId))"
              >
                查看关联执行 →
              </button>
              <span v-else class="text-xs text-muted-foreground">这是未带任务归因的直接调用；只能看到工具本身的事实。</span>
            </div>

            <dl class="grid gap-x-5 gap-y-3 text-xs sm:grid-cols-2 lg:grid-cols-3">
              <div v-for="item in metaItems" :key="item.label" class="min-w-0">
                <dt class="text-[11px] text-muted-foreground">{{ item.label }}</dt>
                <dd class="mt-0.5 break-all font-mono text-foreground">{{ item.value }}</dd>
              </div>
            </dl>

            <div v-if="call.error" class="rounded-md border border-red-500/40 bg-red-500/10 px-4 py-3 text-sm">
              <div class="font-medium text-red-700 dark:text-red-300">
                工具错误：{{ call.error.code || '未知错误码' }}
              </div>
              <div class="mt-1 break-words text-foreground">{{ call.error.message || '未提供错误说明' }}</div>
              <div class="mt-1 text-xs text-muted-foreground">
                retryable：{{ call.error.retryable === true ? '是' : call.error.retryable === false ? '否' : '未说明' }}
              </div>
            </div>

            <details open class="rounded-md border border-border">
              <summary class="cursor-pointer px-4 py-3 text-sm font-medium text-foreground">参数</summary>
              <pre class="max-h-[320px] overflow-auto border-t border-border bg-background-deep/40 p-3 font-mono text-xs leading-5 text-foreground">{{ prettyJson(call.arguments) }}</pre>
            </details>

            <details open class="rounded-md border border-border">
              <summary class="cursor-pointer px-4 py-3 text-sm font-medium text-foreground">输出</summary>
              <pre class="max-h-[420px] overflow-auto border-t border-border bg-background-deep/40 p-3 font-mono text-xs leading-5 text-foreground">{{ prettyJson(call.output) }}</pre>
              <div v-if="call.output === undefined || call.output === null" class="border-t border-border px-4 py-3 text-xs text-muted-foreground">
                记录中没有输出字段；状态为 {{ call.status || '未知' }}。
              </div>
            </details>

            <details
              v-if="call.artifacts !== undefined || call.usage !== undefined"
              class="rounded-md border border-border"
            >
              <summary class="cursor-pointer px-4 py-3 text-sm font-medium text-foreground">artifact / usage 记录</summary>
              <pre class="max-h-[320px] overflow-auto border-t border-border bg-background-deep/40 p-3 font-mono text-xs leading-5 text-foreground">{{ prettyJson({ artifacts: call.artifacts, usage: call.usage }) }}</pre>
            </details>

            <section aria-labelledby="tool-events-title">
              <div class="mb-2 flex items-center justify-between gap-2">
                <h3 id="tool-events-title" class="text-sm font-semibold text-foreground">O0 事件</h3>
                <span class="text-xs text-muted-foreground">最新优先 · 最多 100 条</span>
              </div>
              <div
                v-if="eventsError"
                class="mb-2 rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-xs text-red-600 dark:text-red-400"
                role="alert"
              >
                {{ eventsError }}
              </div>
              <ObsEventList
                :events="events"
                :loading="eventsLoading"
                empty-text="这个工具调用还没有 O0 事件，或事件写入失败。"
              />
            </section>
          </div>
        </div>
      </section>
    </div>
  </Teleport>
</template>
