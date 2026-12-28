<script lang="ts" setup>
import type { TokenGroupItem } from '../token-types';

import { computed } from 'vue';

import {
  formatCompact,
  formatCost,
  formatInteger,
  isFiniteNumber,
} from '../token-utils';

interface BreakdownPanel {
  barClass: string;
  dotClass: string;
  emptyHint: string;
  hint: string;
  items: TokenGroupItem[];
  key: string;
  title: string;
  totalCount: number;
}

const props = defineProps<{
  byCaller: TokenGroupItem[];
  byFeature: TokenGroupItem[];
  bySession: TokenGroupItem[];
  byTask: TokenGroupItem[];
  currency: null | string;
}>();

const TOP_COUNT = 5;

const panels = computed<BreakdownPanel[]>(() => [
  {
    barClass: 'bg-primary',
    dotClass: 'bg-primary',
    emptyHint: '调用携带 taskId 后自动归因',
    hint: '按 taskId 归因',
    items: props.byTask.slice(0, TOP_COUNT),
    key: 'task',
    title: '任务分布',
    totalCount: props.byTask.length,
  },
  {
    barClass: 'bg-emerald-500',
    dotClass: 'bg-emerald-500',
    emptyHint: '调用携带 feature 后自动归因',
    hint: '按 feature 归因',
    items: props.byFeature.slice(0, TOP_COUNT),
    key: 'feature',
    title: '功能分布',
    totalCount: props.byFeature.length,
  },
  {
    barClass: 'bg-amber-500',
    dotClass: 'bg-amber-500',
    emptyHint: '调用携带 caller 后自动归因',
    hint: '按 caller 归因',
    items: props.byCaller.slice(0, TOP_COUNT),
    key: 'caller',
    title: '调用者分布',
    totalCount: props.byCaller.length,
  },
  {
    barClass: 'bg-violet-500',
    dotClass: 'bg-violet-500',
    emptyHint: '调用携带 sessionId 后自动归因',
    hint: '按 sessionId 归因',
    items: props.bySession.slice(0, TOP_COUNT),
    key: 'session',
    title: '会话分布',
    totalCount: props.bySession.length,
  },
]);

function tokenLabel(item: TokenGroupItem): string {
  return isFiniteNumber(item.totalTokens)
    ? `${formatCompact(item.totalTokens)} Token`
    : '用量未知';
}

function barWidth(item: TokenGroupItem, panel: BreakdownPanel): string {
  let max = 0;
  for (const entry of panel.items) {
    if (isFiniteNumber(entry.requests) && entry.requests > max) max = entry.requests;
  }
  const value = isFiniteNumber(item.requests) ? item.requests : 0;
  if (value <= 0 || max <= 0) return '0%';
  return `${Math.max(3, (value / max) * 100).toFixed(1)}%`;
}
</script>

<template>
  <div class="grid gap-4 md:grid-cols-2 xl:grid-cols-4">
    <div
      v-for="panel in panels"
      :key="panel.key"
      class="flex h-full flex-col rounded-xl border border-border bg-card"
    >
      <div
        class="flex items-start justify-between gap-2 border-b border-border px-4 py-3"
      >
        <div class="flex min-w-0 items-start gap-2">
          <span
            class="mt-1.5 size-2 shrink-0 rounded-full"
            :class="panel.dotClass"
            aria-hidden="true"
          ></span>
          <div class="min-w-0">
            <h3 class="text-sm font-semibold text-foreground">{{ panel.title }}</h3>
            <p class="mt-0.5 text-[11px] text-muted-foreground">{{ panel.hint }}</p>
          </div>
        </div>
        <div class="flex shrink-0 items-center gap-1.5">
          <span
            class="rounded-full bg-background-deep px-1.5 py-0.5 text-[10px] whitespace-nowrap text-muted-foreground"
          >
            {{ panel.totalCount }} 组
          </span>
          <span
            class="rounded-full border border-border px-1.5 py-0.5 text-[10px] whitespace-nowrap text-muted-foreground"
          >
            Top {{ TOP_COUNT }}
          </span>
        </div>
      </div>

      <div
        v-if="panel.items.length === 0"
        class="flex flex-1 flex-col items-center justify-center px-4 py-8 text-center"
      >
        <p class="text-xs text-muted-foreground">暂无归因数据</p>
        <p class="mt-1 text-[11px] leading-4 text-muted-foreground/80">
          {{ panel.emptyHint }}
        </p>
      </div>

      <div v-else class="divide-y divide-border">
        <div
          v-for="item in panel.items"
          :key="item.label"
          class="px-4 py-2.5"
        >
          <div class="flex items-start justify-between gap-3">
            <div class="min-w-0">
              <div
                class="truncate text-xs font-medium text-foreground"
                :title="item.label"
              >
                {{ item.label || '未命名' }}
              </div>
              <div
                class="mt-0.5 flex flex-wrap items-center gap-x-1.5 gap-y-0.5 text-[11px] leading-4 text-muted-foreground"
              >
                <span
                  :title="`${formatInteger(item.requests)} 次调用`"
                  class="whitespace-nowrap"
                >
                  {{ formatCompact(item.requests) }} 次
                </span>
                <span aria-hidden="true">·</span>
                <span
                  class="whitespace-nowrap"
                  :class="
                    isFiniteNumber(item.totalTokens)
                      ? ''
                      : 'text-amber-600 dark:text-amber-400'
                  "
                  :title="
                    isFiniteNumber(item.totalTokens)
                      ? `${formatInteger(item.totalTokens)} Token`
                      : '该分组存在用量未知的调用'
                  "
                >
                  {{ tokenLabel(item) }}
                </span>
              </div>
            </div>
            <div class="min-w-0 shrink-0 text-right">
              <div
                class="font-mono text-[11px] leading-4"
                :class="
                  isFiniteNumber(item.estimatedCost)
                    ? 'text-foreground'
                    : 'font-sans text-amber-600 dark:text-amber-400'
                "
                :title="
                  isFiniteNumber(item.estimatedCost)
                    ? `估算成本：${formatCost(item.estimatedCost, currency)}`
                    : '该分组没有已定价的调用'
                "
              >
                {{ formatCost(item.estimatedCost, currency) }}
              </div>
              <div
                v-if="
                  isFiniteNumber(item.estimatedCost) &&
                  (item.unpricedRequests ?? 0) > 0
                "
                class="mt-0.5 text-[10px] leading-4 whitespace-nowrap text-amber-600 dark:text-amber-400"
              >
                含 {{ formatCompact(item.unpricedRequests) }} 次未定价
              </div>
            </div>
          </div>
          <div
            class="mt-2 h-1 overflow-hidden rounded-full bg-background-deep"
            aria-hidden="true"
          >
            <div
              class="h-full rounded-full transition-all"
              :class="panel.barClass"
              :style="{ width: barWidth(item, panel) }"
            ></div>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>
