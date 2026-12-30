<script lang="ts" setup>
import type {
  ReActRound,
  ReActToolCallEntry,
} from '#/api/aether/observability';

import { computed } from 'vue';

import ChatMessageContent from '#/views/chat/components/ChatMessageContent.vue';

import {
  formatDateTime,
  formatDurationMs,
  formatInteger,
  isFiniteNumber,
  prettyJson,
  shortText,
} from '../observability-utils';
import StatusPill from './StatusPill.vue';

const props = withDefaults(
  defineProps<{
    entries?: ReActToolCallEntry[];
    phaseLabel?: string;
    round: ReActRound;
  }>(),
  { entries: () => [], phaseLabel: 'Act' },
);

const routing = computed(() => props.round.routing ?? null);
const assistant = computed(() => props.round.assistant ?? null);
const usageBits = computed(() => {
  const usage = props.round.usage;
  if (!usage) return [];
  const bits: Array<{ label: string; value: string }> = [];
  if (isFiniteNumber(usage.promptTokens)) bits.push({ label: 'prompt', value: formatInteger(usage.promptTokens) });
  if (isFiniteNumber(usage.completionTokens)) bits.push({ label: 'completion', value: formatInteger(usage.completionTokens) });
  if (isFiniteNumber(usage.totalTokens)) bits.push({ label: 'total', value: formatInteger(usage.totalTokens) });
  if (isFiniteNumber(usage.cachedPromptTokens)) bits.push({ label: 'cached', value: formatInteger(usage.cachedPromptTokens) });
  if (isFiniteNumber(usage.reasoningTokens)) bits.push({ label: 'reasoning', value: formatInteger(usage.reasoningTokens) });
  return bits;
});

function entryTitle(entry: ReActToolCallEntry) {
  return entry.toolName || entry.functionName || '未知工具';
}

function observationPreview(entry: ReActToolCallEntry) {
  return shortText(entry.observation, 180);
}

function errorRecord(entry: ReActToolCallEntry): Record<string, unknown> | null {
  return entry.error && typeof entry.error === 'object'
    ? (entry.error as Record<string, unknown>)
    : null;
}

function errorCode(entry: ReActToolCallEntry) {
  const value = errorRecord(entry)?.code;
  return typeof value === 'string' ? value : '';
}

function errorMessage(entry: ReActToolCallEntry) {
  const value = errorRecord(entry)?.message;
  return typeof value === 'string' ? value : '';
}

function errorRetryable(entry: ReActToolCallEntry) {
  const value = errorRecord(entry)?.retryable;
  return typeof value === 'boolean' ? value : undefined;
}
</script>

<template>
  <article class="rounded-md border border-border bg-background-deep/20">
    <header class="flex flex-wrap items-start justify-between gap-2 border-b border-border px-3 py-3">
      <div class="min-w-0">
        <div class="flex flex-wrap items-center gap-2">
          <h4 class="text-sm font-semibold text-foreground">{{ phaseLabel }} · 第 {{ round.round ?? '?' }} 轮</h4>
          <StatusPill :status="round.status" />
          <span class="rounded-full bg-muted px-2 py-0.5 text-[11px] text-muted-foreground">
            {{ formatDurationMs(round.durationMs) }}
          </span>
        </div>
        <div class="mt-1 break-all font-mono text-[11px] text-muted-foreground">
          call {{ round.callId || '—' }}
        </div>
      </div>
      <div class="flex flex-wrap justify-end gap-1.5">
        <span
          v-if="routing?.status === 'locked'"
          class="inline-flex items-center rounded-full bg-emerald-500/15 px-2 py-0.5 text-[11px] font-medium text-emerald-700 dark:text-emerald-300"
          :title="routing?.reason || '显式锁定模型，不走路由'"
        >
          locked · 显式模型锁定
        </span>
        <span
          v-else-if="routing?.status"
          class="inline-flex items-center rounded-full bg-muted px-2 py-0.5 text-[11px] text-muted-foreground"
        >
          routing {{ routing.status }}
        </span>
        <span
          v-if="round.providerId || round.model"
          class="inline-flex max-w-full items-center rounded-full border border-border bg-background px-2 py-0.5 text-[11px] text-muted-foreground"
        >
          <span class="truncate font-mono">{{ round.providerId || '—' }} / {{ round.model || '—' }}</span>
        </span>
      </div>
    </header>

    <div class="space-y-3 px-3 py-3">
      <div v-if="usageBits.length > 0 || round.usage === null" class="flex flex-wrap items-center gap-1.5 text-[11px]">
        <template v-if="round.usage">
          <span
            v-for="bit in usageBits"
            :key="bit.label"
            class="rounded-md border border-border bg-background px-2 py-0.5 font-mono text-muted-foreground"
          >
            {{ bit.label }}={{ bit.value }}
          </span>
        </template>
        <span
          v-else
          class="rounded-md bg-amber-500/15 px-2 py-0.5 font-medium text-amber-700 dark:text-amber-300"
        >
          用量未上报（不按 0 计）
        </span>
        <span v-if="round.actualModel && round.actualModel !== round.model" class="text-amber-600 dark:text-amber-400">
          实际模型 {{ round.actualModel }}
        </span>
      </div>

      <details v-if="assistant?.reasoning" class="rounded-md border border-border bg-background">
        <summary class="cursor-pointer px-3 py-2 text-xs font-medium text-foreground">思考过程（reasoning）</summary>
        <pre class="max-h-[260px] overflow-auto border-t border-border px-3 py-2 font-mono text-xs leading-5 whitespace-pre-wrap text-muted-foreground">{{ assistant.reasoning }}</pre>
      </details>

      <div v-if="assistant?.content" class="rounded-md border border-border bg-background p-3 text-sm">
        <ChatMessageContent :content="assistant.content" />
      </div>

      <div v-if="round.error" class="rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-xs text-red-600 dark:text-red-400">
        本轮错误：{{ prettyJson(round.error) }}
      </div>

      <div v-if="entries.length > 0" class="space-y-2">
        <div class="text-xs font-medium text-muted-foreground">工具尝试</div>
        <div
          v-for="(entry, index) in entries"
          :key="entry.entryId || `${entry.toolCallId}-${index}`"
          class="rounded-md border border-border bg-background p-3"
        >
          <div class="flex flex-wrap items-start justify-between gap-2">
            <div class="flex min-w-0 flex-wrap items-center gap-2">
              <span class="text-xs text-muted-foreground">#{{ index + 1 }}</span>
              <span class="break-all text-sm font-medium text-foreground">{{ entryTitle(entry) }}</span>
              <StatusPill :status="entry.status" />
              <span
                v-if="entry.invoked === false"
                class="rounded-full bg-amber-500/15 px-2 py-0.5 text-[11px] text-amber-700 dark:text-amber-300"
              >
                未进入工具宿主
              </span>
              <span v-else-if="entry.invoked === true" class="rounded-full bg-emerald-500/15 px-2 py-0.5 text-[11px] text-emerald-700 dark:text-emerald-300">
                已进入宿主
              </span>
            </div>
            <span class="shrink-0 font-mono text-xs text-muted-foreground">{{ formatDurationMs(entry.durationMs) }}</span>
          </div>

          <div v-if="entry.observation" class="mt-1.5 break-words text-xs text-muted-foreground">
            {{ observationPreview(entry) }}
          </div>

          <div v-if="entry.error" class="mt-2 rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-xs">
            <span class="font-medium text-red-700 dark:text-red-300">{{ errorCode(entry) || '工具错误' }}：</span>
            <span class="break-words text-foreground">{{ errorMessage(entry) || prettyJson(entry.error) }}</span>
            <span v-if="errorRetryable(entry) !== undefined" class="ml-2 text-muted-foreground">
              retryable={{ errorRetryable(entry) }}
            </span>
          </div>

          <div class="mt-2 space-y-2">
            <details class="rounded-md border border-border">
              <summary class="cursor-pointer px-3 py-2 text-xs font-medium text-foreground">参数</summary>
              <pre class="max-h-[220px] overflow-auto border-t border-border bg-background-deep/40 px-3 py-2 font-mono text-xs leading-5 text-foreground">{{ prettyJson(entry.arguments ?? entry.argumentsJson) }}</pre>
            </details>
            <details v-if="entry.observation" class="rounded-md border border-border">
              <summary class="cursor-pointer px-3 py-2 text-xs font-medium text-foreground">
                观察（回写给模型）{{ entry.truncated ? ' · 已按观察上限截断' : '' }}
              </summary>
              <pre class="max-h-[320px] overflow-auto border-t border-border bg-background-deep/40 px-3 py-2 font-mono text-xs leading-5 whitespace-pre-wrap text-foreground">{{ entry.observation }}</pre>
            </details>
            <details v-if="entry.output !== undefined && entry.output !== null" class="rounded-md border border-border">
              <summary class="cursor-pointer px-3 py-2 text-xs font-medium text-foreground">工具原始输出</summary>
              <pre class="max-h-[320px] overflow-auto border-t border-border bg-background-deep/40 px-3 py-2 font-mono text-xs leading-5 text-foreground">{{ prettyJson(entry.output) }}</pre>
            </details>
          </div>

          <dl class="mt-2 grid gap-x-4 gap-y-1 text-[11px] text-muted-foreground sm:grid-cols-2">
            <div><dt class="inline">工具调用：</dt><dd class="inline break-all font-mono">{{ entry.toolCallId || '—' }}</dd></div>
            <div><dt class="inline">幂等键：</dt><dd class="inline break-all font-mono">{{ entry.idempotencyKey || '—' }}</dd></div>
            <div><dt class="inline">开始：</dt><dd class="inline font-mono">{{ formatDateTime(entry.startedAt) }}</dd></div>
            <div><dt class="inline">结束：</dt><dd class="inline font-mono">{{ formatDateTime(entry.finishedAt) }}</dd></div>
            <div><dt class="inline">输出字节：</dt><dd class="inline font-mono">{{ typeof entry.outputBytes === 'number' ? formatInteger(entry.outputBytes) : '—' }}</dd></div>
            <div><dt class="inline">O0 事件：</dt><dd class="inline break-all font-mono">{{ entry.executionEventId || '—' }}</dd></div>
          </dl>
        </div>
      </div>
      <div
        v-else-if="!assistant?.content"
        class="rounded-md border border-dashed border-border px-3 py-3 text-xs text-muted-foreground"
      >
        本轮没有文本回答，也没有记录到工具尝试。
      </div>
    </div>
  </article>
</template>
