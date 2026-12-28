<script lang="ts" setup>
import type { ECOption, EchartsUIType } from '@vben/plugins/echarts';

import type { TokenBucket, TokenModelSeries } from '../token-types';

import { computed, ref } from 'vue';

import { EchartsUI } from '@vben/plugins/echarts';

import {
  escapeHtml,
  formatCompact,
  formatCost,
  formatInteger,
  numericOrNull,
  paletteColor,
  tooltipItems,
  truncateLabel,
} from '../token-utils';
import { useTokenChartRenderer, useTokenChartTheme } from '../use-token-chart';

type MetricKind = 'cost' | 'count' | 'tokens';
type TrendMetric =
  | 'completionTokens'
  | 'estimatedCost'
  | 'promptTokens'
  | 'requests'
  | 'totalTokens';

interface MetricOption {
  key: TrendMetric;
  kind: MetricKind;
  label: string;
}

interface TrendSeries {
  color: string;
  name: string;
  values: Array<null | number>;
}

const props = defineProps<{
  buckets: TokenBucket[];
  currency: null | string;
  modelColors: Record<string, string>;
  models: TokenModelSeries[];
}>();

const METRICS: readonly MetricOption[] = [
  { key: 'totalTokens', kind: 'tokens', label: '总Token' },
  { key: 'promptTokens', kind: 'tokens', label: '输入' },
  { key: 'completionTokens', kind: 'tokens', label: '输出' },
  { key: 'requests', kind: 'count', label: '调用次数' },
  { key: 'estimatedCost', kind: 'cost', label: '估算成本' },
];

const metric = ref<TrendMetric>('totalTokens');
const activeMetric = computed<MetricOption>(
  () => METRICS.find((item) => item.key === metric.value) ?? METRICS[0]!,
);

const chartSeries = computed<TrendSeries[]>(() => {
  const bucketCount = props.buckets.length;
  const result: TrendSeries[] = [];
  props.models.forEach((model, modelIndex) => {
    const raw = model[metric.value];
    if (!Array.isArray(raw)) return;
    const values = Array.from({ length: bucketCount }, (_, bucketIndex) =>
      numericOrNull(raw[bucketIndex]),
    );
    // A model with no known value for the selected metric is not plotted.
    // Unknown stays unknown instead of turning into a synthetic zero.
    if (!values.some((value) => value !== null)) return;
    result.push({
      color: props.modelColors[model.key] ?? paletteColor(modelIndex),
      name: model.label || model.model || model.key,
      values,
    });
  });
  return result;
});

const hasSeries = computed(() => chartSeries.value.length > 0);

const chartNote = computed(() => {
  if (metric.value === 'estimatedCost') {
    return '按模型展示估算成本折线 · 未定价区间留空，不按 0 处理';
  }
  if (metric.value === 'requests') {
    return '按模型堆叠调用次数 · 悬停查看各模型明细';
  }
  const label =
    metric.value === 'totalTokens'
      ? '总 Token'
      : metric.value === 'promptTokens'
        ? '输入 Token'
        : '输出 Token';
  return `按模型堆叠${label} · 用量未知的系列不绘制，不按 0 处理`;
});

const emptyTitle = computed(() => {
  if (metric.value === 'estimatedCost') return '当前区间暂无已定价成本';
  if (metric.value === 'requests') return '当前区间暂无模型调用';
  return '当前区间暂无已知 Token 用量';
});

const emptyHint = computed(() => {
  if (metric.value === 'estimatedCost') return '调用尚未定价或缺少用量时不会按 0 绘制';
  if (metric.value === 'requests') return '调用模型后自动出现统计';
  return '用量未知的调用不会按 0 处理';
});

const theme = useTokenChartTheme();

function tooltipValue(value: null | number, kind: MetricKind): string {
  if (value === null) {
    if (kind === 'cost') return '未定价';
    if (kind === 'tokens') return '用量未知';
    return '--';
  }
  if (kind === 'cost') return formatCost(value, props.currency);
  if (kind === 'tokens') return `${formatInteger(value)} Token`;
  return `${formatInteger(value)} 次`;
}

function buildTooltip(params: unknown): string {
  const items = tooltipItems(params);
  const first = items[0];
  if (!first) return '';
  const info = activeMetric.value;
  const bucket =
    first.dataIndex >= 0 ? props.buckets[first.dataIndex] : undefined;
  const header = bucket?.fullLabel || first.axisValueLabel || '';
  const rows = items
    .map((item) => ({
      marker: item.marker,
      name: item.seriesName,
      value: numericOrNull(item.value),
    }))
    .sort(
      (a, b) =>
        (b.value ?? Number.NEGATIVE_INFINITY) -
        (a.value ?? Number.NEGATIVE_INFINITY),
    );
  const knownValues = rows
    .map((row) => row.value)
    .filter((value): value is number => value !== null);
  const hasUnknown = knownValues.length !== rows.length;
  const total =
    knownValues.length > 0
      ? knownValues.reduce((sum, value) => sum + value, 0)
      : null;

  let rowsHtml = '';
  for (const row of rows) {
    const unknown = row.value === null;
    rowsHtml +=
      '<div style="display:flex;align-items:center;justify-content:space-between;gap:16px;line-height:20px">' +
      `<span style="display:inline-flex;align-items:center;gap:4px;min-width:0"><span>${row.marker}</span>` +
      `<span style="max-width:190px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap">${escapeHtml(row.name)}</span></span>` +
      `<span style="font-weight:${unknown ? 500 : 600};font-variant-numeric:tabular-nums;${unknown ? 'opacity:.65' : ''}">${escapeHtml(tooltipValue(row.value, info.kind))}</span>` +
      '</div>';
  }
  let html = `<div style="margin-bottom:2px;font-weight:600;max-width:260px;white-space:normal">${escapeHtml(header)}</div>`;
  html += `<div style="margin-bottom:6px;font-size:11px;opacity:.65">${escapeHtml(info.label)}</div>`;
  // With many models the list scrolls inside the tooltip instead of growing
  // past the bottom of the chart.
  const listStyle =
    rows.length > 10 ? 'max-height:260px;overflow-y:auto;padding-right:2px;' : '';
  html += `<div style="${listStyle}">${rowsHtml}</div>`;
  if (rows.length > 1) {
    const totalLabel = hasUnknown
      ? info.kind === 'cost'
        ? '已定价合计'
        : info.kind === 'tokens'
          ? '已知用量合计'
          : '合计'
      : '合计';
    html +=
      '<div style="margin-top:6px;padding-top:6px;border-top:1px solid rgba(128,128,128,.28);display:flex;justify-content:space-between;gap:16px;font-weight:600">' +
      `<span>${totalLabel}</span><span style="font-variant-numeric:tabular-nums">${escapeHtml(tooltipValue(total, info.kind))}</span></div>`;
  }
  return html;
}

const option = computed<ECOption>(() => {
  const t = theme.value;
  const info = activeMetric.value;
  const isCost = info.kind === 'cost';
  const series = chartSeries.value;
  const labels = props.buckets.map((bucket) => bucket.label);

  const legend = {
    type: 'scroll' as const,
    bottom: 0,
    left: 4,
    right: 4,
    icon: 'roundRect',
    itemWidth: 10,
    itemHeight: 10,
    itemGap: 12,
    textStyle: { color: t.legendText, fontSize: 11 },
    pageTextStyle: { color: t.axisText, fontSize: 11 },
    pageIconColor: t.axisText,
    pageIconInactiveColor: t.splitLine,
    pageIconSize: 10,
    formatter: (name: string) => truncateLabel(name, 18),
  };
  const tooltip = {
    trigger: 'axis' as const,
    confine: true,
    enterable: true,
    backgroundColor: t.tooltipBg,
    borderColor: t.tooltipBorder,
    borderWidth: 1,
    padding: [10, 12] as [number, number],
    textStyle: { color: t.tooltipText, fontSize: 12 },
    extraCssText:
      'border-radius: 10px; box-shadow: 0 8px 24px rgba(0, 0, 0, 0.16);',
    axisPointer: {
      type: isCost ? ('line' as const) : ('shadow' as const),
      lineStyle: { color: t.axisLine, width: 1, type: 'dashed' as const },
    },
    formatter: (params: unknown) => buildTooltip(params),
  };
  const xAxis = {
    type: 'category' as const,
    data: labels,
    boundaryGap: !isCost,
    axisTick: { show: false },
    axisLine: { lineStyle: { color: t.axisLine } },
    axisLabel: { color: t.axisText, fontSize: 11, hideOverlap: true, margin: 10 },
  };
  const yAxis = {
    type: 'value' as const,
    splitNumber: 4,
    axisLine: { show: false },
    axisTick: { show: false },
    axisLabel: {
      color: t.axisText,
      fontSize: 11,
      formatter: (value: number) => formatCompact(value),
    },
    splitLine: { lineStyle: { color: t.splitLine, type: 'dashed' as const } },
  };
  const grid = {
    top: 18,
    right: 16,
    bottom: 42,
    left: 6,
    containLabel: true,
  };

  if (isCost) {
    return {
      animationDuration: 450,
      animationDurationUpdate: 350,
      grid,
      legend,
      tooltip,
      xAxis,
      yAxis,
      series: series.map((item) => ({
        name: item.name,
        type: 'line' as const,
        data: item.values,
        smooth: 0.3,
        symbol: 'circle' as const,
        symbolSize: 5,
        showSymbol: series.length <= 8,
        connectNulls: false,
        lineStyle: { color: item.color, width: 2 },
        itemStyle: { color: item.color },
        areaStyle: { color: item.color, opacity: 0.06 },
        emphasis: { focus: 'series' as const },
      })),
    };
  }

  return {
    animationDuration: 450,
    animationDurationUpdate: 350,
    grid,
    legend,
    tooltip,
    xAxis,
    yAxis,
    series: series.map((item, index) => ({
      name: item.name,
      type: 'bar' as const,
      stack: 'total',
      data: item.values,
      barMaxWidth: 28,
      itemStyle: {
        color: item.color,
        borderRadius: index === series.length - 1 ? [4, 4, 0, 0] : 0,
      },
      emphasis: { focus: 'series' as const },
    })),
  };
});

const chartRef = ref<EchartsUIType>();
// Changing the metric can turn bars into lines, and a data refresh can add or
// remove a model series. Legend names plus the metric key fully describe that
// structure; bucket labels / values alone are a merge-safe data update.
const chartSignature = computed(
  () => `${metric.value}|${chartSeries.value.map((item) => item.name).join('\u0001')}`,
);
useTokenChartRenderer(chartRef, option, chartSignature);
</script>

<template>
  <div class="rounded-xl border border-border bg-card p-5">
    <div class="flex flex-col gap-3 lg:flex-row lg:items-start lg:justify-between">
      <div class="min-w-0">
        <div class="flex flex-wrap items-center gap-2">
          <h3 class="text-sm font-semibold text-foreground">用量趋势</h3>
          <span
            class="rounded-full bg-background-deep px-2 py-0.5 text-[11px] text-muted-foreground"
          >
            按模型
          </span>
        </div>
        <p class="mt-1 text-xs text-muted-foreground">
          {{ chartNote }}
        </p>
      </div>

      <div
        class="inline-flex w-fit max-w-full flex-wrap items-center gap-0.5 rounded-lg border border-border bg-background-deep p-0.5"
        role="tablist"
        aria-label="趋势指标"
      >
        <button
          v-for="item in METRICS"
          :key="item.key"
          type="button"
          role="tab"
          :aria-selected="metric === item.key"
          class="h-7 rounded-md px-2.5 text-xs font-medium whitespace-nowrap transition-colors"
          :class="
            metric === item.key
              ? 'bg-primary text-primary-foreground shadow-sm'
              : 'text-muted-foreground hover:text-foreground'
          "
          @click="metric = item.key"
        >
          {{ item.label }}
        </button>
      </div>
    </div>

    <div class="relative mt-1">
      <EchartsUI ref="chartRef" height="330px" />
      <div
        v-if="!hasSeries"
        class="absolute inset-0 flex flex-col items-center justify-center gap-1 rounded-lg bg-card/80 px-6 text-center backdrop-blur-[2px]"
      >
        <span class="text-sm font-medium text-foreground">{{ emptyTitle }}</span>
        <span class="text-xs text-muted-foreground">{{ emptyHint }}</span>
      </div>
    </div>
  </div>
</template>
