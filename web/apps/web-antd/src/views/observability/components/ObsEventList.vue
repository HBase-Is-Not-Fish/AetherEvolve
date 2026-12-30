<script lang="ts" setup>
import type { ExecutionEvent } from '#/api/aether/observability';

import { computed, ref, watch } from 'vue';

import StatusPill from './StatusPill.vue';

const props = withDefaults(
  defineProps<{
    emptyText?: string;
    events?: ExecutionEvent[];
    loading?: boolean;
  }>(),
  {
    emptyText: '暂无事件。O0 只记录产生后的事实，不回填历史执行。',
    events: () => [],
    loading: false,
  },
);

const expandedKey = ref('');

const heading = computed(() =>
  props.loading && props.events.length === 0 ? '读取事件中…' : '',
);

function eventTime(event: ExecutionEvent) {
  const date = event.occurredAt
    ? new Date(event.occurredAt)
    : new Date(event.occurredAtMs ?? 0);
  if (Number.isNaN(date.getTime()) || date.getTime() <= 0) return '--';
  return date.toLocaleString('zh-CN', { hour12: false });
}

function shortId(value: unknown, max = 28) {
  const text = String(value ?? '');
  if (!text) return '';
  return text.length > max ? `${text.slice(0, max - 1)}…` : text;
}

function associations(event: ExecutionEvent) {
  const values: string[] = [];
  if (event.taskId) values.push(`task ${shortId(event.taskId)}`);
  if (event.toolCallId) values.push(`tool ${shortId(event.toolCallId)}`);
  if (event.callId) values.push(`call ${shortId(event.callId)}`);
  if (event.nodeId) values.push(`node ${shortId(event.nodeId)}`);
  return values;
}

function payloadText(event: ExecutionEvent) {
  if (event.payload === undefined || event.payload === null) return '';
  try {
    const text = JSON.stringify(event.payload);
    return text.length > 140 ? `${text.slice(0, 139)}…` : text;
  } catch {
    return String(event.payload);
  }
}

function pretty(value: unknown) {
  if (value === undefined || value === null) return '—';
  try {
    return JSON.stringify(value, null, 2);
  } catch {
    return String(value);
  }
}

function toggle(event: ExecutionEvent) {
  const key = String(event.localSeq);
  expandedKey.value = expandedKey.value === key ? '' : key;
}

watch(
  () => props.events.map((event) => String(event.localSeq)).join(','),
  () => {
    if (
      expandedKey.value &&
      !props.events.some((event) => String(event.localSeq) === expandedKey.value)
    ) {
      expandedKey.value = '';
    }
  },
);
</script>

<template>
  <div>
    <div
      v-if="heading"
      class="rounded-md border border-border bg-background-deep px-3 py-4 text-sm text-muted-foreground"
    >
      {{ heading }}
    </div>
    <div
      v-else-if="events.length === 0"
      class="rounded-md border border-dashed border-border px-3 py-5 text-sm text-muted-foreground"
    >
      {{ emptyText }}
    </div>
    <div v-else class="max-h-[520px] overflow-auto rounded-md border border-border">
      <table class="w-full min-w-[980px] table-fixed border-collapse text-left text-xs">
        <thead class="sticky top-0 z-10 bg-background-deep text-muted-foreground">
          <tr>
            <th class="w-[52px] whitespace-nowrap px-3 py-2 font-medium">#</th>
            <th class="w-[150px] whitespace-nowrap px-3 py-2 font-medium">时间</th>
            <th class="w-[210px] whitespace-nowrap px-3 py-2 font-medium">事件</th>
            <th class="w-[82px] whitespace-nowrap px-3 py-2 font-medium">状态</th>
            <th class="w-[170px] whitespace-nowrap px-3 py-2 font-medium">关联</th>
            <th class="px-3 py-2 font-medium">payload 摘要</th>
            <th class="w-[62px] px-3 py-2 font-medium"></th>
          </tr>
        </thead>
        <tbody>
          <template v-for="event in events" :key="`${event.localSeq}-${event.eventId}`">
            <tr
              class="cursor-pointer border-t border-border align-top transition-colors hover:bg-background-deep/60"
              :class="expandedKey === String(event.localSeq) ? 'bg-background-deep/50' : ''"
              @click="toggle(event)"
            >
              <td class="whitespace-nowrap px-3 py-2 font-mono text-muted-foreground">{{ event.localSeq }}</td>
              <td class="whitespace-nowrap px-3 py-2 text-muted-foreground">{{ eventTime(event) }}</td>
              <td class="px-3 py-2">
                <div class="break-all font-mono text-foreground">{{ event.type }}</div>
                <div v-if="event.unlinkedFields?.length" class="mt-1 text-amber-600 dark:text-amber-400">
                  未关联：{{ event.unlinkedFields.join('、') }}
                </div>
              </td>
              <td class="whitespace-nowrap px-3 py-2">
                <StatusPill :status="event.status" />
              </td>
              <td class="px-3 py-2 text-muted-foreground">
                <div
                  v-for="value in associations(event)"
                  :key="value"
                  class="truncate whitespace-nowrap font-mono"
                  :title="value"
                >
                  {{ value }}
                </div>
                <span v-if="associations(event).length === 0">—</span>
              </td>
              <td class="px-3 py-2 break-all font-mono text-muted-foreground">
                {{ payloadText(event) || '—' }}
              </td>
              <td class="whitespace-nowrap px-3 py-2 text-right">
                <button
                  type="button"
                  class="rounded border border-border bg-background px-2 py-1 text-xs text-foreground transition-colors hover:border-primary/50 hover:text-primary"
                  @click.stop="toggle(event)"
                >
                  {{ expandedKey === String(event.localSeq) ? '收起' : '展开' }}
                </button>
              </td>
            </tr>
            <tr v-if="expandedKey === String(event.localSeq)" class="border-t border-border bg-background-deep/30">
              <td colspan="7" class="px-3 py-3">
                <div class="mb-2 flex flex-wrap gap-x-4 gap-y-1 text-xs text-muted-foreground">
                  <span>eventId：<code class="font-mono">{{ event.eventId }}</code></span>
                  <span>source：{{ event.source || '—' }}</span>
                  <span>schema v{{ event.schemaVersion ?? '—' }}</span>
                </div>
                <pre class="max-h-[360px] overflow-auto rounded-md border border-border bg-background p-3 font-mono text-xs leading-5 text-foreground">{{ pretty(event.payload) }}</pre>
              </td>
            </tr>
          </template>
        </tbody>
      </table>
    </div>
  </div>
</template>
