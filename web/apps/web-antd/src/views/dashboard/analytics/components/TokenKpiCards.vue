<script lang="ts" setup>
import type { TokenSummary } from '../token-types';

import { computed } from 'vue';

import {
  formatCompact,
  formatCost,
  formatCostAmount,
  formatDurationMs,
  formatInteger,
  formatSharePercent,
  isFiniteNumber,
} from '../token-utils';

const props = defineProps<{
  currency: null | string;
  summary: TokenSummary;
}>();

type IconKey =
  | 'cost'
  | 'input'
  | 'latency'
  | 'models'
  | 'output'
  | 'requests'
  | 'total';
type SubTone = 'danger' | 'muted' | 'success' | 'warning';
type ValueTone = 'muted' | 'normal' | 'warning';

interface KpiSegment {
  color: string;
  width: string;
}

interface KpiSub {
  dot?: string;
  text: string;
  tone?: SubTone;
}

interface KpiCard {
  accent: string;
  accentSoft: string;
  icon: IconKey;
  key: string;
  label: string;
  segments: KpiSegment[];
  subs: KpiSub[];
  unit?: string;
  value: string;
  valueTitle: string;
  valueTone: ValueTone;
}

const ICON_PATHS: Record<IconKey, readonly string[]> = {
  cost: ['M3 6h18v12H3z', 'M3 10h18', 'M7 15h3'],
  input: ['M12 3v12', 'm8 11 4 4 4-4', 'M4 17v2a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-2'],
  latency: ['M12 2a10 10 0 1 0 0 20 10 10 0 0 0 0-20Z', 'M12 7v5l3 2'],
  models: ['M4 4h7v7H4z', 'M13 4h7v7h-7z', 'M4 13h7v7H4z', 'M13 13h7v7h-7z'],
  output: ['M12 15V3', 'm8 7 4-4 4 4', 'M4 17v2a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-2'],
  requests: ['M22 12h-4l-3 9L9 3l-3 9H2'],
  total: [
    'M12 2 22 7l-10 5L2 7l10-5Z',
    'm2 12 10 5 10-5',
    'm2 17 10 5 10-5',
  ],
};

function buildSegments(
  total: number,
  parts: Array<{ color: string; value: null | number | undefined }>,
): KpiSegment[] {
  if (!isFiniteNumber(total) || total <= 0) return [];
  const segments: KpiSegment[] = [];
  let counted = 0;
  for (const part of parts) {
    if (!isFiniteNumber(part.value) || part.value <= 0) continue;
    counted += part.value;
    segments.push({
      color: part.color,
      width: `${((part.value / total) * 100).toFixed(2)}%`,
    });
  }
  if (counted < total) {
    segments.push({
      color: 'hsl(var(--primary))',
      width: `${(((total - counted) / total) * 100).toFixed(2)}%`,
    });
  }
  return segments;
}

function shareOf(part: null | number, total: null | number): null | string {
  if (!isFiniteNumber(part) || !isFiniteNumber(total) || total <= 0) return null;
  return formatSharePercent((part / total) * 100);
}

const cards = computed<KpiCard[]>(() => {
  const summary = props.summary;
  const currency =
    (typeof props.currency === 'string' && props.currency) ||
    (typeof summary.currency === 'string' ? summary.currency : '') ||
    '';
  const requests = isFiniteNumber(summary.requests) ? summary.requests : 0;
  const usageUnknown = isFiniteNumber(summary.usageUnknownRequests)
    ? summary.usageUnknownRequests
    : 0;
  const knownUsage = isFiniteNumber(summary.knownUsageRequests)
    ? summary.knownUsageRequests
    : Math.max(0, requests - usageUnknown);
  const priced = isFiniteNumber(summary.pricedRequests) ? summary.pricedRequests : 0;
  const unpriced = isFiniteNumber(summary.unpricedRequests)
    ? summary.unpricedRequests
    : 0;
  const fallback = isFiniteNumber(summary.pricingFallbackRequests)
    ? summary.pricingFallbackRequests
    : 0;
  const prompt = isFiniteNumber(summary.promptTokens) ? summary.promptTokens : null;
  const completion = isFiniteNumber(summary.completionTokens)
    ? summary.completionTokens
    : null;
  const totalTokens = isFiniteNumber(summary.totalTokens) ? summary.totalTokens : null;
  const cost = isFiniteNumber(summary.estimatedCost) ? summary.estimatedCost : null;
  const avgDuration = isFiniteNumber(summary.averageDurationMs)
    ? summary.averageDurationMs
    : null;
  const p95Duration = isFiniteNumber(summary.p95DurationMs)
    ? summary.p95DurationMs
    : null;
  const modelCount = isFiniteNumber(summary.modelCount) ? summary.modelCount : 0;

  // 输入 Token
  const inputSubs: KpiSub[] = [];
  if (requests === 0) {
    inputSubs.push({ text: '等待模型调用' });
  } else if (prompt === null) {
    inputSubs.push({
      text: `${formatInteger(usageUnknown)} 次调用用量未知`,
      tone: 'warning',
    });
  } else {
    inputSubs.push({
      text: isFiniteNumber(summary.cachedPromptTokens)
        ? `缓存 ${formatCompact(summary.cachedPromptTokens)}`
        : '缓存用量未知',
    });
    const share = shareOf(prompt, totalTokens);
    if (share) inputSubs.push({ text: `占总 Token ${share}` });
  }

  // 输出 Token
  const outputSubs: KpiSub[] = [];
  if (requests === 0) {
    outputSubs.push({ text: '等待模型调用' });
  } else if (completion === null) {
    outputSubs.push({
      text: `${formatInteger(usageUnknown)} 次调用用量未知`,
      tone: 'warning',
    });
  } else {
    outputSubs.push({
      text: isFiniteNumber(summary.reasoningTokens)
        ? `推理 ${formatCompact(summary.reasoningTokens)}`
        : '推理用量未知',
    });
    const share = shareOf(completion, totalTokens);
    if (share) outputSubs.push({ text: `占总 Token ${share}` });
  }

  // 总 Token
  const totalSubs: KpiSub[] = [];
  if (requests === 0) {
    totalSubs.push({ text: '等待模型调用' });
  } else if (totalTokens === null) {
    totalSubs.push({
      text: `${formatInteger(usageUnknown)} 次调用用量未知`,
      tone: 'warning',
    });
  } else {
    totalSubs.push({ text: `平均 ${formatCompact(totalTokens / requests)} / 次` });
    if (usageUnknown > 0) {
      totalSubs.push({
        text: `另有 ${formatInteger(usageUnknown)} 次用量未知`,
        tone: 'warning',
      });
    } else {
      totalSubs.push({ text: '全部调用均有用量记录' });
    }
  }

  // 估算成本
  const costSubs: KpiSub[] = [];
  if (requests === 0) {
    costSubs.push({ text: '暂无调用' });
  } else {
    costSubs.push({
      text: `已定价 ${formatInteger(priced)} · 未定价 ${formatInteger(unpriced)}`,
      tone: unpriced > 0 ? 'warning' : undefined,
    });
    if (fallback > 0) {
      costSubs.push({ text: `兜底定价 ${formatInteger(fallback)} 次`, tone: 'warning' });
    } else if (unpriced === 0 && priced > 0) {
      costSubs.push({ text: '全部调用已定价' });
    }
  }

  // 响应耗时
  const latencySubs: KpiSub[] =
    avgDuration === null && p95Duration === null
      ? [{ text: '暂无耗时样本' }]
      : [
          { text: `P95 ${formatDurationMs(p95Duration)}` },
          { text: `均值 ${formatDurationMs(avgDuration)}` },
        ];

  // 模型数
  const modelSubs: KpiSub[] = [];
  if (requests === 0) {
    modelSubs.push({ text: '等待模型调用' });
  } else {
    modelSubs.push({
      text: `已定价 ${formatInteger(priced)} / ${formatInteger(requests)} 次`,
      tone: unpriced > 0 ? 'warning' : undefined,
    });
    if (unpriced > 0) {
      modelSubs.push({ text: `未定价 ${formatInteger(unpriced)} 次`, tone: 'warning' });
    } else if (priced > 0) {
      modelSubs.push({ text: '全部已定价' });
    }
  }

  return [
    {
      accent: '#5B8FF9',
      accentSoft: 'rgba(91, 143, 249, 0.12)',
      icon: 'requests',
      key: 'requests',
      label: '调用次数',
      segments: buildSegments(requests, [
        { color: '#10B981', value: summary.succeeded },
        { color: '#EF4444', value: summary.failed },
        { color: '#94A3B8', value: summary.canceled },
      ]),
      subs: [
        { dot: '#10B981', text: `成功 ${formatCompact(summary.succeeded)}` },
        {
          dot: '#EF4444',
          text: `失败 ${formatCompact(summary.failed)}`,
          tone: summary.failed > 0 ? 'danger' : undefined,
        },
        { dot: '#94A3B8', text: `取消 ${formatCompact(summary.canceled)}` },
      ],
      value: formatCompact(requests),
      valueTitle: `${formatInteger(requests)} 次调用`,
      valueTone: 'normal',
    },
    {
      accent: '#3CC7C7',
      accentSoft: 'rgba(60, 199, 199, 0.12)',
      icon: 'input',
      key: 'input',
      label: '输入 Token',
      segments: [],
      subs: inputSubs,
      unit: prompt === null ? undefined : 'Token',
      value: prompt === null ? '用量未知' : formatCompact(prompt),
      valueTitle:
        prompt === null
          ? `${formatInteger(usageUnknown)} 次调用缺少输入用量`
          : `输入 Token：${formatInteger(prompt)}`,
      valueTone: prompt === null ? 'warning' : 'normal',
    },
    {
      accent: '#5AD8A6',
      accentSoft: 'rgba(90, 216, 166, 0.14)',
      icon: 'output',
      key: 'output',
      label: '输出 Token',
      segments: [],
      subs: outputSubs,
      unit: completion === null ? undefined : 'Token',
      value: completion === null ? '用量未知' : formatCompact(completion),
      valueTitle:
        completion === null
          ? `${formatInteger(usageUnknown)} 次调用缺少输出用量`
          : `输出 Token：${formatInteger(completion)}`,
      valueTone: completion === null ? 'warning' : 'normal',
    },
    {
      accent: '#7262FD',
      accentSoft: 'rgba(114, 98, 253, 0.12)',
      icon: 'total',
      key: 'total',
      label: '总 Token',
      segments: buildSegments(requests, [
        { color: 'hsl(var(--primary))', value: knownUsage },
        { color: '#F59E0B', value: usageUnknown },
      ]),
      subs: totalSubs,
      unit: totalTokens === null ? undefined : 'Token',
      value: totalTokens === null ? '用量未知' : formatCompact(totalTokens),
      valueTitle:
        totalTokens === null
          ? `${formatInteger(usageUnknown)} 次调用用量未知`
          : `总 Token：${formatInteger(totalTokens)}`,
      valueTone: totalTokens === null ? 'warning' : 'normal',
    },
    {
      accent: '#F6BD16',
      accentSoft: 'rgba(246, 189, 22, 0.16)',
      icon: 'cost',
      key: 'cost',
      label: '估算成本',
      segments: buildSegments(requests, [
        { color: 'hsl(var(--primary))', value: priced },
        { color: '#F59E0B', value: unpriced },
      ]),
      subs: costSubs,
      unit: cost === null ? undefined : currency || undefined,
      value: cost === null ? '未定价' : formatCostAmount(cost),
      valueTitle:
        cost === null
          ? '当前区间没有可估算的成本（调用未定价或缺少用量）'
          : `估算成本：${formatCost(cost, currency)}`,
      valueTone: cost === null ? 'warning' : 'normal',
    },
    {
      accent: '#9270CA',
      accentSoft: 'rgba(146, 112, 202, 0.14)',
      icon: 'latency',
      key: 'latency',
      label: '响应耗时',
      segments: [],
      subs: latencySubs,
      value: formatDurationMs(avgDuration),
      valueTitle: `平均耗时 ${avgDuration === null ? '--' : `${avgDuration} ms`} · P95 ${p95Duration === null ? '--' : `${p95Duration} ms`}`,
      valueTone: avgDuration === null ? 'muted' : 'normal',
    },
    {
      accent: '#F08BB4',
      accentSoft: 'rgba(240, 139, 180, 0.14)',
      icon: 'models',
      key: 'models',
      label: '模型数',
      segments: [],
      subs: modelSubs,
      unit: '个',
      value: formatInteger(modelCount),
      valueTitle: `${formatInteger(modelCount)} 个模型出现在当前统计区间`,
      valueTone: 'normal',
    },
  ];
});

function valueClass(tone: ValueTone): string {
  if (tone === 'warning') return 'text-amber-600 dark:text-amber-400';
  if (tone === 'muted') return 'text-muted-foreground';
  return 'text-foreground';
}

function toneClass(tone: SubTone | undefined): string {
  if (tone === 'danger') return 'text-red-500';
  if (tone === 'warning') return 'text-amber-600 dark:text-amber-400';
  if (tone === 'success') return 'text-emerald-600 dark:text-emerald-400';
  return '';
}
</script>

<template>
  <div class="grid grid-cols-2 gap-3 md:grid-cols-3 xl:grid-cols-4 2xl:grid-cols-7">
    <div
      v-for="card in cards"
      :key="card.key"
      class="relative flex h-full flex-col overflow-hidden rounded-xl border border-border bg-card p-4"
    >
      <span
        aria-hidden="true"
        class="pointer-events-none absolute inset-x-0 top-0 h-[3px] opacity-80"
        :style="{
          background: `linear-gradient(90deg, ${card.accent}, transparent 88%)`,
        }"
      ></span>

      <div class="flex items-start justify-between gap-2">
        <div class="min-w-0 flex-1">
          <div class="truncate text-xs font-medium text-muted-foreground">
            {{ card.label }}
          </div>
          <div class="mt-1.5 flex min-w-0 flex-wrap items-baseline gap-x-1.5 gap-y-0.5">
            <span
              class="font-mono text-[22px] leading-7 font-semibold tracking-tight 2xl:text-2xl"
              :class="valueClass(card.valueTone)"
              :title="card.valueTitle"
            >
              {{ card.value }}
            </span>
            <span v-if="card.unit" class="text-[11px] text-muted-foreground">
              {{ card.unit }}
            </span>
          </div>
        </div>
        <span
          class="flex size-9 shrink-0 items-center justify-center rounded-lg"
          :style="{ backgroundColor: card.accentSoft, color: card.accent }"
          aria-hidden="true"
        >
          <svg
            viewBox="0 0 24 24"
            class="size-[18px]"
            fill="none"
            stroke="currentColor"
            stroke-width="1.8"
            stroke-linecap="round"
            stroke-linejoin="round"
          >
            <path
              v-for="(path, pathIndex) in ICON_PATHS[card.icon]"
              :key="pathIndex"
              :d="path"
            />
          </svg>
        </span>
      </div>

      <div
        v-if="card.segments.length > 0"
        class="mt-2.5 flex h-1.5 gap-px overflow-hidden rounded-full bg-background-deep"
        aria-hidden="true"
      >
        <span
          v-for="(segment, segmentIndex) in card.segments"
          :key="segmentIndex"
          class="h-full"
          :style="{ backgroundColor: segment.color, width: segment.width }"
        ></span>
      </div>

      <div
        class="mt-2.5 flex flex-wrap items-center gap-x-2.5 gap-y-1 text-[11px] leading-4 text-muted-foreground"
      >
        <span
          v-for="(sub, subIndex) in card.subs"
          :key="subIndex"
          class="inline-flex max-w-full min-w-0 items-center gap-1"
          :class="toneClass(sub.tone)"
          :title="sub.text"
        >
          <span
            v-if="sub.dot"
            class="size-1.5 shrink-0 rounded-full"
            :style="{ backgroundColor: sub.dot }"
          ></span>
          <span class="truncate">{{ sub.text }}</span>
        </span>
      </div>
    </div>
  </div>
</template>
