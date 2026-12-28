<script lang="ts" setup>
import type { ECOption, EchartsUIType } from '@vben/plugins/echarts';

import type { TokenModelItem, TokenSummary } from '../token-types';

import { computed, ref } from 'vue';

import { EchartsUI } from '@vben/plugins/echarts';

import {
  escapeHtml,
  formatCompact,
  formatCost,
  formatCostAmount,
  formatInteger,
  formatSharePercent,
  isFiniteNumber,
  numericOrNull,
  paletteColor,
  tooltipItems,
  truncateLabel,
} from '../token-utils';
import { useTokenChartRenderer, useTokenChartTheme } from '../use-token-chart';

type ShareMode = 'cost' | 'tokens';

interface ShareRow {
  color: string;
  name: string;
  value: number;
}

const props = defineProps<{
  currency: null | string;
  modelColors: Record<string, string>;
  models: TokenModelItem[];
  summary: TokenSummary;
}>();

const MODES: ReadonlyArray<{ key: ShareMode; label: string }> = [
  { key: 'tokens', label: 'Token 份额' },
  { key: 'cost', label: '成本份额' },
];

const mode = ref<ShareMode>('tokens');
const theme = useTokenChartTheme();

const rows = computed<ShareRow[]>(() => {
  const list: ShareRow[] = [];
  props.models.forEach((model, index) => {
    const raw = mode.value === 'cost' ? model.estimatedCost : model.totalTokens;
    // Unknown or zero values do not produce a slice, and never become a
    // fabricated zero slice with its own legend entry.
    if (!isFiniteNumber(raw) || raw <= 0) return;
    list.push({
      color: props.modelColors[model.key] ?? paletteColor(index),
      name: model.label || model.model || model.key,
      value: raw,
    });
  });
  return list.sort((a, b) => b.value - a.value);
});

const hasSlices = computed(() => rows.value.length > 0);

const centerValue = computed(() => {
  if (mode.value === 'tokens') {
    return formatCompact(props.summary.totalTokens, '用量未知');
  }
  return formatCostAmount(props.summary.estimatedCost, '未定价');
});

const centerCaption = computed(() => {
  if (mode.value === 'tokens') return '总 Token';
  return props.currency ? `估算成本 · ${props.currency}` : '估算成本';
});

const centerTitle = computed(() =>
  mode.value === 'cost'
    ? formatCost(props.summary.estimatedCost, props.currency)
    : formatInteger(props.summary.totalTokens, '用量未知'),
);

const emptyMessage = computed(() => {
  const summary = props.summary;
  if (mode.value === 'cost') {
    const unpriced = isFiniteNumber(summary.unpricedRequests)
      ? summary.unpricedRequests
      : 0;
    const priced = isFiniteNumber(summary.pricedRequests) ? summary.pricedRequests : 0;
    if (unpriced > 0 && priced === 0) return '当前区间的调用均未定价';
    return '当前区间暂无成本份额';
  }
  return '当前区间暂无已知 Token 用量';
});

const noteText = computed(() => {
  const summary = props.summary;
  if (mode.value === 'cost') {
    const unpriced = isFiniteNumber(summary.unpricedRequests)
      ? summary.unpricedRequests
      : 0;
    const priced = isFiniteNumber(summary.pricedRequests) ? summary.pricedRequests : 0;
    if (unpriced > 0) {
      return `${formatCompact(unpriced)} 次调用未定价，未计入成本份额`;
    }
    if (priced === 0) return '当前区间暂无已定价调用';
    return `已定价 ${formatCompact(priced)} / ${formatCompact(summary.requests)} 次调用`;
  }
  const unknown = isFiniteNumber(summary.usageUnknownRequests)
    ? summary.usageUnknownRequests
    : 0;
  if (unknown > 0) {
    return `${formatCompact(unknown)} 次调用用量未知，未计入 Token 份额`;
  }
  return summary.requests > 0 ? '份额按模型总 Token 计算' : '暂无调用';
});

function buildTooltip(params: unknown): string {
  const item = tooltipItems(params)[0];
  if (!item) return '';
  const isCost = mode.value === 'cost';
  const value = numericOrNull(item.value);
  const valueText = isCost
    ? formatCost(value, props.currency)
    : `${formatInteger(value, '用量未知')} Token`;
  const percentRow =
    item.percent === null
      ? ''
      : `<div style="display:flex;justify-content:space-between;gap:18px;line-height:19px;opacity:.75"><span>份额</span><span>${formatSharePercent(item.percent)}</span></div>`;
  return (
    '<div style="display:flex;align-items:center;gap:6px;margin-bottom:4px;font-weight:600;max-width:220px;white-space:normal">' +
    `<span>${item.marker}</span><span>${escapeHtml(item.name || item.seriesName)}</span></div>` +
    '<div style="display:flex;justify-content:space-between;gap:18px;line-height:19px">' +
    `<span style="opacity:.7">${isCost ? '估算成本' : 'Token 用量'}</span>` +
    `<span style="font-weight:600;font-variant-numeric:tabular-nums">${escapeHtml(valueText)}</span></div>` +
    percentRow
  );
}

const option = computed<ECOption>(() => {
  const t = theme.value;
  const slices = rows.value;
  const isCost = mode.value === 'cost';
  return {
    tooltip: {
      trigger: 'item',
      confine: true,
      backgroundColor: t.tooltipBg,
      borderColor: t.tooltipBorder,
      borderWidth: 1,
      padding: [10, 12],
      textStyle: { color: t.tooltipText, fontSize: 12 },
      extraCssText:
        'border-radius: 10px; box-shadow: 0 8px 24px rgba(0, 0, 0, 0.16);',
      formatter: (params: unknown) => buildTooltip(params),
    },
    legend: {
      type: 'scroll',
      bottom: 0,
      left: 8,
      right: 8,
      icon: 'circle',
      itemWidth: 8,
      itemHeight: 8,
      itemGap: 12,
      textStyle: { color: t.legendText, fontSize: 11 },
      pageTextStyle: { color: t.axisText, fontSize: 11 },
      pageIconColor: t.axisText,
      pageIconInactiveColor: t.splitLine,
      pageIconSize: 10,
      formatter: (name: string) => truncateLabel(name, 18),
    },
    series: [
      {
        name: isCost ? '估算成本' : '总 Token',
        type: 'pie',
        radius: ['52%', '76%'],
        center: ['50%', '44%'],
        padAngle: 1.5,
        minAngle: 2,
        avoidLabelOverlap: true,
        itemStyle: { borderRadius: 4 },
        label: { show: false },
        labelLine: { show: false },
        emphasis: {
          scale: true,
          scaleSize: 4,
          label: { show: false },
        },
        data: slices.map((row) => ({
          name: row.name,
          value: row.value,
          itemStyle: { color: row.color },
        })),
      },
    ],
  };
});

const chartRef = ref<EchartsUIType>();
// Mode switches the metric; a changed slice set changes the legend entries.
const chartSignature = computed(
  () => `${mode.value}|${rows.value.map((row) => row.name).join('\u0001')}`,
);
useTokenChartRenderer(chartRef, option, chartSignature);
</script>

<template>
  <div class="flex h-full flex-col rounded-xl border border-border bg-card p-5">
    <div class="flex flex-col gap-3 sm:flex-row sm:items-start sm:justify-between">
      <div class="min-w-0">
        <div class="flex flex-wrap items-center gap-2">
          <h3 class="text-sm font-semibold text-foreground">模型份额</h3>
          <span
            class="rounded-full bg-background-deep px-2 py-0.5 text-[11px] text-muted-foreground"
          >
            环形图
          </span>
        </div>
        <p class="mt-1 text-xs text-muted-foreground">
          按模型查看当前区间的 Token 或估算成本占比
        </p>
      </div>

      <div
        class="inline-flex w-fit max-w-full shrink-0 items-center gap-0.5 rounded-lg border border-border bg-background-deep p-0.5"
        role="tablist"
        aria-label="份额指标"
      >
        <button
          v-for="item in MODES"
          :key="item.key"
          type="button"
          role="tab"
          :aria-selected="mode === item.key"
          class="h-7 rounded-md px-2.5 text-xs font-medium whitespace-nowrap transition-colors"
          :class="
            mode === item.key
              ? 'bg-primary text-primary-foreground shadow-sm'
              : 'text-muted-foreground hover:text-foreground'
          "
          @click="mode = item.key"
        >
          {{ item.label }}
        </button>
      </div>
    </div>

    <!-- Keep the wrapper at the chart's fixed height so the centre overlay
         stays aligned with the pie even when the grid row stretches. -->
    <div class="relative mt-1">
      <EchartsUI ref="chartRef" height="320px" />
      <div
        class="pointer-events-none absolute top-[44%] left-1/2 z-10 w-[150px] max-w-[48%] -translate-x-1/2 -translate-y-1/2 text-center"
      >
        <template v-if="hasSlices">
          <div
            class="truncate font-mono font-semibold text-foreground"
            :class="
              mode === 'cost'
                ? 'text-base leading-6'
                : 'text-xl leading-7'
            "
            :title="centerTitle"
          >
            {{ centerValue }}
          </div>
          <div class="mt-0.5 truncate text-[11px] leading-4 text-muted-foreground">
            {{ centerCaption }}
          </div>
        </template>
        <div v-else class="text-[11px] leading-4 text-muted-foreground">
          {{ emptyMessage }}
        </div>
      </div>
    </div>

    <p class="mt-2 text-[11px] leading-4 text-muted-foreground">
      {{ noteText }}
    </p>
  </div>
</template>
