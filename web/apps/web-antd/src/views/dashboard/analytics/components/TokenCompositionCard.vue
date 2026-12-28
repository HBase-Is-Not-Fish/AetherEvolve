<script lang="ts" setup>
import type { ECOption, EchartsUIType } from '@vben/plugins/echarts';

import type { TokenModelItem, TokenSummary } from '../token-types';

import { computed, ref } from 'vue';

import { EchartsUI } from '@vben/plugins/echarts';

import {
  COMPOSITION_COLORS,
  escapeHtml,
  formatCompact,
  formatInteger,
  formatSharePercent,
  isFiniteNumber,
  sumKnown,
  tooltipItems,
} from '../token-utils';
import { useTokenChartRenderer, useTokenChartTheme } from '../use-token-chart';

const TOP_MODELS = 8;

interface CompositionRow {
  completion: null | number;
  label: string;
  prompt: null | number;
  provider: string;
  score: number;
  total: null | number;
}

const props = defineProps<{
  models: TokenModelItem[];
  summary: TokenSummary;
}>();

const theme = useTokenChartTheme();

function providerLabel(model: TokenModelItem): string {
  const providerId = typeof model.providerId === 'string' ? model.providerId.trim() : '';
  const source =
    typeof model.providerSource === 'string' ? model.providerSource.trim() : '';
  if (providerId) return source ? `${providerId} · ${source}` : providerId;
  return source ? `未解析来源 · ${source}` : '未解析来源';
}

function toCompositionRow(model: TokenModelItem): CompositionRow {
  const prompt = isFiniteNumber(model.promptTokens) ? model.promptTokens : null;
  const completion = isFiniteNumber(model.completionTokens)
    ? model.completionTokens
    : null;
  const total = isFiniteNumber(model.totalTokens) ? model.totalTokens : null;
  return {
    completion,
    label: model.label || model.model || model.key,
    prompt,
    provider: providerLabel(model),
    // Ordering only; the displayed totals below never synthesise a value.
    score: total ?? sumKnown([prompt, completion]) ?? -1,
    total,
  };
}

const rows = computed<CompositionRow[]>(() => {
  const result = props.models.slice(0, TOP_MODELS).map(toCompositionRow);
  const rest = props.models.slice(TOP_MODELS);
  if (rest.length > 0) {
    const prompt = sumKnown(
      rest.map((model) => (isFiniteNumber(model.promptTokens) ? model.promptTokens : null)),
    );
    const completion = sumKnown(
      rest.map((model) =>
        isFiniteNumber(model.completionTokens) ? model.completionTokens : null,
      ),
    );
    const total = sumKnown(
      rest.map((model) => (isFiniteNumber(model.totalTokens) ? model.totalTokens : null)),
    );
    result.push({
      completion,
      label: `其他 ${rest.length} 个模型`,
      prompt,
      provider: '合并展示',
      score: total ?? sumKnown([prompt, completion]) ?? -1,
      total,
    });
  }
  return result.sort((a, b) => b.score - a.score);
});

const hasComposition = computed(() =>
  rows.value.some((row) => row.prompt !== null || row.completion !== null),
);

const hasUnknown = computed(
  () =>
    isFiniteNumber(props.summary.usageUnknownRequests) &&
    props.summary.usageUnknownRequests > 0
      ? true
      : props.models.some(
          (model) => model.promptTokens === null || model.completionTokens === null,
        ),
);

const noteText = computed(() => {
  const count = props.models.length;
  const scope =
    count > TOP_MODELS
      ? `展示前 ${TOP_MODELS} 个模型，其余合并为「其他」`
      : `展示全部 ${count} 个模型`;
  const unknown = hasUnknown.value ? ' · 用量未知的分项不按 0 处理' : '';
  return `${scope}${unknown}`;
});

function tokenText(value: null | number): string {
  return isFiniteNumber(value) ? `${formatInteger(value)} Token` : '用量未知';
}

function buildTooltip(params: unknown): string {
  const items = tooltipItems(params);
  const first = items[0];
  if (!first) return '';
  const row = first.dataIndex >= 0 ? rows.value[first.dataIndex] : undefined;
  if (!row) return '';
  const dot = (color: string) =>
    `<span style="display:inline-block;width:8px;height:8px;border-radius:9999px;background:${color}"></span>`;
  const line = (label: string, value: string, color?: string) =>
    '<div style="display:flex;align-items:center;justify-content:space-between;gap:18px;line-height:20px">' +
    `<span style="display:inline-flex;align-items:center;gap:6px;opacity:.8">${color ? dot(color) : ''}${escapeHtml(label)}</span>` +
    `<span style="font-weight:600;font-variant-numeric:tabular-nums">${escapeHtml(value)}</span></div>`;

  const totalTokens = props.summary.totalTokens;
  const share =
    isFiniteNumber(row.total) &&
    isFiniteNumber(totalTokens) &&
    totalTokens > 0 &&
    row.total > 0
      ? formatSharePercent((row.total / totalTokens) * 100)
      : null;
  const totalText = tokenText(row.total);

  return (
    '<div style="margin-bottom:2px;font-weight:600;max-width:230px;white-space:normal">' +
    `${escapeHtml(row.label)}</div>` +
    `<div style="margin-bottom:6px;font-size:11px;opacity:.65">${escapeHtml(row.provider)}</div>` +
    line('输入 Token', tokenText(row.prompt), COMPOSITION_COLORS.input) +
    line('输出 Token', tokenText(row.completion), COMPOSITION_COLORS.output) +
    '<div style="margin-top:6px;padding-top:6px;border-top:1px solid rgba(128,128,128,.28);display:flex;justify-content:space-between;gap:18px;line-height:20px;font-weight:600">' +
    `<span>合计</span><span style="font-variant-numeric:tabular-nums">${escapeHtml(totalText)}${share ? ` · ${share}` : ''}</span></div>`
  );
}

const option = computed<ECOption>(() => {
  const t = theme.value;
  const data = rows.value;
  return {
    tooltip: {
      trigger: 'axis',
      confine: true,
      backgroundColor: t.tooltipBg,
      borderColor: t.tooltipBorder,
      borderWidth: 1,
      padding: [10, 12],
      textStyle: { color: t.tooltipText, fontSize: 12 },
      extraCssText:
        'border-radius: 10px; box-shadow: 0 8px 24px rgba(0, 0, 0, 0.16);',
      axisPointer: { type: 'shadow' },
      formatter: (params: unknown) => buildTooltip(params),
    },
    legend: {
      top: 0,
      right: 4,
      icon: 'roundRect',
      itemWidth: 10,
      itemHeight: 10,
      itemGap: 14,
      textStyle: { color: t.legendText, fontSize: 11 },
    },
    grid: { top: 32, right: 28, bottom: 4, left: 8, containLabel: true },
    xAxis: {
      type: 'value',
      axisLine: { show: false },
      axisTick: { show: false },
      axisLabel: {
        color: t.axisText,
        fontSize: 11,
        formatter: (value: number) => formatCompact(value),
      },
      splitLine: { lineStyle: { color: t.splitLine, type: 'dashed' } },
    },
    yAxis: {
      type: 'category',
      inverse: true,
      data: data.map((row) => row.label),
      axisTick: { show: false },
      axisLine: { show: false },
      axisLabel: {
        color: t.axisText,
        fontSize: 11,
        width: 136,
        overflow: 'truncate',
        interval: 0,
        margin: 10,
      },
    },
    series: [
      {
        name: '输入 Token',
        type: 'bar',
        stack: 'io',
        barMaxWidth: 18,
        data: data.map((row) => row.prompt),
        itemStyle: { color: COMPOSITION_COLORS.input, borderRadius: [3, 0, 0, 3] },
        emphasis: { focus: 'series' },
      },
      {
        name: '输出 Token',
        type: 'bar',
        stack: 'io',
        barMaxWidth: 18,
        data: data.map((row) => row.completion),
        itemStyle: { color: COMPOSITION_COLORS.output, borderRadius: [0, 3, 3, 0] },
        emphasis: { focus: 'series' },
      },
    ],
  };
});

const chartRef = ref<EchartsUIType>();
const chartSignature = computed(() =>
  rows.value.map((row) => row.label).join('\u0001'),
);
useTokenChartRenderer(chartRef, option, chartSignature);
</script>

<template>
  <div class="flex h-full flex-col rounded-xl border border-border bg-card p-5">
    <div class="min-w-0">
      <div class="flex flex-wrap items-center gap-2">
        <h3 class="text-sm font-semibold text-foreground">输入 / 输出构成</h3>
        <span
          class="rounded-full bg-background-deep px-2 py-0.5 text-[11px] text-muted-foreground"
        >
          水平堆叠
        </span>
      </div>
      <p class="mt-1 text-xs text-muted-foreground">
        各模型的输入与输出 Token 对比
      </p>
    </div>

    <div class="relative mt-1">
      <EchartsUI ref="chartRef" height="320px" />
      <div
        v-if="!hasComposition"
        class="absolute inset-0 flex flex-col items-center justify-center gap-1 rounded-lg bg-card/80 px-6 text-center backdrop-blur-[2px]"
      >
        <span class="text-sm font-medium text-foreground">
          暂无已知的输入 / 输出用量
        </span>
        <span class="text-xs text-muted-foreground">
          用量未知的分项不绘制，也不按 0 处理
        </span>
      </div>
    </div>

    <p class="mt-2 text-[11px] leading-4 text-muted-foreground">
      {{ noteText }}
    </p>
  </div>
</template>
