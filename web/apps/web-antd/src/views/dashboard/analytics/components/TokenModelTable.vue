<script lang="ts" setup>
import type { TokenModelItem, TokenSummary } from '../token-types';

import { computed } from 'vue';

import {
  formatCompact,
  formatCost,
  formatDateTimeInZone,
  formatInteger,
  formatSharePercent,
  isFiniteNumber,
  paletteColor,
} from '../token-utils';

type PricingTone = 'full' | 'idle' | 'none' | 'partial';

interface PricingState {
  label: string;
  title: string;
  tone: PricingTone;
}

const props = defineProps<{
  currency: null | string;
  modelColors: Record<string, string>;
  models: TokenModelItem[];
  summary: TokenSummary;
  timeZone: string;
}>();

function providerLabel(row: TokenModelItem): string {
  const providerId = typeof row.providerId === 'string' ? row.providerId.trim() : '';
  const source =
    typeof row.providerSource === 'string' ? row.providerSource.trim() : '';
  if (providerId) return source ? `${providerId} · ${source}` : providerId;
  return source ? `未解析来源 · ${source}` : '未解析来源';
}

function pricingState(row: TokenModelItem): PricingState {
  const priced = isFiniteNumber(row.pricedRequests) ? row.pricedRequests : 0;
  const unpriced = isFiniteNumber(row.unpricedRequests) ? row.unpricedRequests : 0;
  const fallback = isFiniteNumber(row.pricingFallbackRequests)
    ? row.pricingFallbackRequests
    : 0;
  const parts = [
    `已定价 ${formatInteger(priced)} 次`,
    `未定价 ${formatInteger(unpriced)} 次`,
  ];
  if (fallback > 0) parts.push(`兜底定价 ${formatInteger(fallback)} 次`);
  const title = parts.join(' · ');
  if (priced === 0 && unpriced === 0) return { label: '—', title, tone: 'idle' };
  if (unpriced === 0) return { label: '已定价', title, tone: 'full' };
  if (priced > 0) return { label: '部分未定价', title, tone: 'partial' };
  return { label: '未定价', title, tone: 'none' };
}

function chipClass(tone: PricingTone): string {
  if (tone === 'full') {
    return 'border-emerald-500/30 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300';
  }
  if (tone === 'idle') {
    return 'border-border bg-background-deep text-muted-foreground';
  }
  return 'border-amber-500/30 bg-amber-500/10 text-amber-700 dark:text-amber-300';
}

function shareWidth(row: TokenModelItem): string {
  const value = isFiniteNumber(row.sharePercent)
    ? Math.max(0, Math.min(100, row.sharePercent))
    : 0;
  return `${value}%`;
}

const viewRows = computed(() =>
  props.models.map((row, index) => ({
    color: props.modelColors[row.key] ?? paletteColor(index),
    pricing: pricingState(row),
    row,
  })),
);

const callRangeText = computed(() => {
  const summary = props.summary;
  const first = formatDateTimeInZone(summary.firstCallAtMs, props.timeZone);
  const last = formatDateTimeInZone(summary.lastCallAtMs, props.timeZone);
  if (first === '--' && last === '--') return '';
  return `账本首末调用 ${first} → ${last}`;
});
</script>

<template>
  <div class="rounded-xl border border-border bg-card">
    <div
      class="flex flex-wrap items-start justify-between gap-3 border-b border-border px-5 py-4"
    >
      <div class="min-w-0">
        <div class="flex flex-wrap items-center gap-2">
          <h3 class="text-sm font-semibold text-foreground">模型明细</h3>
          <span
            class="rounded-full bg-background-deep px-2 py-0.5 text-[11px] text-muted-foreground"
          >
            {{ viewRows.length }} 个模型
          </span>
        </div>
        <p class="mt-1 max-w-3xl text-xs leading-5 text-muted-foreground">
          模型、供应商与序列颜色均由账本响应生成；成本为调用时的估算快照，切换价目表不会改写历史。
          <span v-if="callRangeText" class="whitespace-nowrap">
            · {{ callRangeText }}
          </span>
        </p>
      </div>
      <div
        class="flex shrink-0 flex-wrap items-center gap-x-3 gap-y-1 text-[11px] text-muted-foreground"
      >
        <span class="inline-flex items-center gap-1">
          <span class="size-2 rounded-full bg-emerald-500"></span>已定价
        </span>
        <span class="inline-flex items-center gap-1">
          <span class="size-2 rounded-full bg-amber-500"></span>未定价
        </span>
      </div>
    </div>

    <div
      v-if="viewRows.length === 0"
      class="px-5 py-10 text-center text-xs text-muted-foreground"
    >
      暂无模型统计数据
    </div>

    <template v-else>
      <!-- Desktop / tablet table -->
      <div class="hidden max-h-[430px] overflow-auto md:block">
        <table class="w-full border-collapse text-sm">
          <thead>
            <tr>
              <th
                class="sticky top-0 z-10 bg-card px-4 py-2.5 text-left text-xs font-medium whitespace-nowrap text-muted-foreground"
              >
                模型 / 供应商
              </th>
              <th
                class="sticky top-0 z-10 bg-card px-4 py-2.5 text-right text-xs font-medium whitespace-nowrap text-muted-foreground"
              >
                调用次数
              </th>
              <th
                class="sticky top-0 z-10 bg-card px-4 py-2.5 text-right text-xs font-medium whitespace-nowrap text-muted-foreground"
              >
                输入 Token
              </th>
              <th
                class="sticky top-0 z-10 bg-card px-4 py-2.5 text-right text-xs font-medium whitespace-nowrap text-muted-foreground"
              >
                输出 Token
              </th>
              <th
                class="sticky top-0 z-10 bg-card px-4 py-2.5 text-right text-xs font-medium whitespace-nowrap text-muted-foreground"
              >
                总 Token
              </th>
              <th
                class="sticky top-0 z-10 bg-card px-4 py-2.5 text-right text-xs font-medium whitespace-nowrap text-muted-foreground"
              >
                占比
              </th>
              <th
                class="sticky top-0 z-10 bg-card px-4 py-2.5 text-right text-xs font-medium whitespace-nowrap text-muted-foreground"
              >
                估算成本
              </th>
              <th
                class="sticky top-0 z-10 bg-card px-4 py-2.5 text-right text-xs font-medium whitespace-nowrap text-muted-foreground"
              >
                定价
              </th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="view in viewRows"
              :key="view.row.key"
              class="border-t border-border/60 transition-colors hover:bg-background-deep/40"
            >
              <td class="max-w-[300px] px-4 py-2.5 align-top">
                <div class="flex min-w-0 items-start gap-2.5">
                  <span
                    class="mt-1.5 size-2 shrink-0 rounded-full"
                    :style="{ backgroundColor: view.color }"
                  ></span>
                  <div class="min-w-0">
                    <div
                      class="max-w-[260px] truncate font-medium text-foreground"
                      :title="view.row.label"
                    >
                      {{ view.row.label }}
                    </div>
                    <div
                      class="mt-0.5 max-w-[260px] truncate text-[11px] text-muted-foreground"
                      :title="providerLabel(view.row)"
                    >
                      {{ providerLabel(view.row) }}
                    </div>
                  </div>
                </div>
              </td>

              <td class="px-4 py-2.5 text-right align-top whitespace-nowrap">
                <div
                  class="font-mono text-xs text-foreground"
                  :title="`${formatInteger(view.row.requests)} 次调用`"
                >
                  {{ formatInteger(view.row.requests) }}
                </div>
                <div
                  v-if="view.row.failed > 0 || view.row.canceled > 0"
                  class="mt-0.5 text-[10px] leading-4"
                >
                  <span v-if="view.row.failed > 0" class="text-red-500">
                    失败 {{ formatCompact(view.row.failed) }}
                  </span>
                  <span
                    v-if="view.row.failed > 0 && view.row.canceled > 0"
                    class="text-muted-foreground"
                  >
                    ·
                  </span>
                  <span v-if="view.row.canceled > 0" class="text-muted-foreground">
                    取消 {{ formatCompact(view.row.canceled) }}
                  </span>
                </div>
              </td>

              <td class="px-4 py-2.5 text-right align-top whitespace-nowrap">
                <span
                  v-if="isFiniteNumber(view.row.promptTokens)"
                  class="font-mono text-xs text-foreground"
                  :title="`${formatInteger(view.row.promptTokens)} Token`"
                >
                  {{ formatCompact(view.row.promptTokens) }}
                </span>
                <span
                  v-else
                  class="text-[11px] text-amber-600 dark:text-amber-400"
                  title="账本未记录该模型的输入用量"
                >
                  用量未知
                </span>
              </td>

              <td class="px-4 py-2.5 text-right align-top whitespace-nowrap">
                <span
                  v-if="isFiniteNumber(view.row.completionTokens)"
                  class="font-mono text-xs text-foreground"
                  :title="`${formatInteger(view.row.completionTokens)} Token`"
                >
                  {{ formatCompact(view.row.completionTokens) }}
                </span>
                <span
                  v-else
                  class="text-[11px] text-amber-600 dark:text-amber-400"
                  title="账本未记录该模型的输出用量"
                >
                  用量未知
                </span>
              </td>

              <td class="px-4 py-2.5 text-right align-top whitespace-nowrap">
                <span
                  v-if="isFiniteNumber(view.row.totalTokens)"
                  class="font-mono text-xs font-semibold text-foreground"
                  :title="`${formatInteger(view.row.totalTokens)} Token`"
                >
                  {{ formatCompact(view.row.totalTokens) }}
                </span>
                <span
                  v-else
                  class="text-[11px] text-amber-600 dark:text-amber-400"
                  title="账本未记录该模型的总用量"
                >
                  用量未知
                </span>
              </td>

              <td class="px-4 py-2.5 text-right align-top whitespace-nowrap">
                <template v-if="isFiniteNumber(view.row.sharePercent)">
                  <div class="font-mono text-xs text-foreground">
                    {{ formatSharePercent(view.row.sharePercent) }}
                  </div>
                  <div
                    class="mt-1 ml-auto h-1 w-14 overflow-hidden rounded-full bg-background-deep"
                  >
                    <div
                      class="h-full rounded-full bg-primary/70"
                      :style="{ width: shareWidth(view.row) }"
                    ></div>
                  </div>
                </template>
                <span v-else class="text-[11px] text-muted-foreground">--</span>
              </td>

              <td class="px-4 py-2.5 text-right align-top whitespace-nowrap">
                <template v-if="isFiniteNumber(view.row.estimatedCost)">
                  <div
                    class="font-mono text-xs text-foreground"
                    :title="`估算成本：${formatCost(view.row.estimatedCost, currency)}`"
                  >
                    {{ formatCost(view.row.estimatedCost, currency) }}
                  </div>
                  <div
                    v-if="view.row.unpricedRequests > 0"
                    class="mt-0.5 text-[10px] leading-4 text-amber-600 dark:text-amber-400"
                  >
                    含 {{ formatCompact(view.row.unpricedRequests) }} 次未定价
                  </div>
                </template>
                <span
                  v-else
                  class="inline-flex rounded-full border border-amber-500/30 bg-amber-500/10 px-2 py-0.5 text-[11px] text-amber-600 dark:text-amber-400"
                  title="当前模型没有已定价的调用"
                >
                  未定价
                </span>
              </td>

              <td class="px-4 py-2.5 text-right align-top whitespace-nowrap">
                <span
                  class="inline-flex rounded-full border px-2 py-0.5 text-[11px]"
                  :class="chipClass(view.pricing.tone)"
                  :title="view.pricing.title"
                >
                  {{ view.pricing.label }}
                </span>
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <!-- Mobile cards -->
      <div class="max-h-[480px] space-y-3 overflow-auto p-4 md:hidden">
        <div
          v-for="view in viewRows"
          :key="view.row.key"
          class="rounded-lg border border-border bg-background-deep/40 p-3"
        >
          <div class="flex items-start justify-between gap-2">
            <div class="flex min-w-0 items-start gap-2">
              <span
                class="mt-1.5 size-2 shrink-0 rounded-full"
                :style="{ backgroundColor: view.color }"
              ></span>
              <div class="min-w-0">
                <div
                  class="truncate text-sm font-medium text-foreground"
                  :title="view.row.label"
                >
                  {{ view.row.label }}
                </div>
                <div
                  class="mt-0.5 truncate text-[11px] text-muted-foreground"
                  :title="providerLabel(view.row)"
                >
                  {{ providerLabel(view.row) }}
                </div>
              </div>
            </div>
            <span
              class="inline-flex shrink-0 rounded-full border px-2 py-0.5 text-[10px]"
              :class="chipClass(view.pricing.tone)"
              :title="view.pricing.title"
            >
              {{ view.pricing.label }}
            </span>
          </div>

          <div class="mt-3 grid grid-cols-3 gap-x-2 gap-y-2.5">
            <div class="min-w-0">
              <div class="text-[10px] text-muted-foreground">调用次数</div>
              <div class="mt-0.5 font-mono text-xs text-foreground">
                {{ formatInteger(view.row.requests) }}
              </div>
            </div>
            <div class="min-w-0">
              <div class="text-[10px] text-muted-foreground">输入 Token</div>
              <div
                class="mt-0.5 font-mono text-xs"
                :class="
                  isFiniteNumber(view.row.promptTokens)
                    ? 'text-foreground'
                    : 'font-sans text-[11px] text-amber-600 dark:text-amber-400'
                "
              >
                {{
                  isFiniteNumber(view.row.promptTokens)
                    ? formatCompact(view.row.promptTokens)
                    : '用量未知'
                }}
              </div>
            </div>
            <div class="min-w-0">
              <div class="text-[10px] text-muted-foreground">输出 Token</div>
              <div
                class="mt-0.5 font-mono text-xs"
                :class="
                  isFiniteNumber(view.row.completionTokens)
                    ? 'text-foreground'
                    : 'font-sans text-[11px] text-amber-600 dark:text-amber-400'
                "
              >
                {{
                  isFiniteNumber(view.row.completionTokens)
                    ? formatCompact(view.row.completionTokens)
                    : '用量未知'
                }}
              </div>
            </div>
            <div class="min-w-0">
              <div class="text-[10px] text-muted-foreground">总 Token</div>
              <div
                class="mt-0.5 font-mono text-xs font-semibold"
                :class="
                  isFiniteNumber(view.row.totalTokens)
                    ? 'text-foreground'
                    : 'font-sans text-[11px] text-amber-600 dark:text-amber-400'
                "
              >
                {{
                  isFiniteNumber(view.row.totalTokens)
                    ? formatCompact(view.row.totalTokens)
                    : '用量未知'
                }}
              </div>
            </div>
            <div class="min-w-0">
              <div class="text-[10px] text-muted-foreground">占比</div>
              <div class="mt-0.5 font-mono text-xs text-foreground">
                {{ formatSharePercent(view.row.sharePercent) }}
              </div>
            </div>
            <div class="min-w-0">
              <div class="text-[10px] text-muted-foreground">估算成本</div>
              <div
                class="mt-0.5 font-mono text-[11px] leading-4 break-all"
                :class="
                  isFiniteNumber(view.row.estimatedCost)
                    ? 'text-foreground'
                    : 'font-sans text-amber-600 dark:text-amber-400'
                "
              >
                {{
                  isFiniteNumber(view.row.estimatedCost)
                    ? formatCost(view.row.estimatedCost, currency)
                    : '未定价'
                }}
              </div>
            </div>
          </div>

          <div
            v-if="
              isFiniteNumber(view.row.estimatedCost) &&
              (view.row.unpricedRequests ?? 0) > 0
            "
            class="mt-2 text-[10px] text-amber-600 dark:text-amber-400"
          >
            含 {{ formatCompact(view.row.unpricedRequests) }} 次未定价
          </div>
        </div>
      </div>
    </template>
  </div>
</template>
