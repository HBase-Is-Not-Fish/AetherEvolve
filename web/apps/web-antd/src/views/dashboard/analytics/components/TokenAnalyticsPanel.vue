<script lang="ts" setup>
import type {
  TokenAnalyticsResponse,
  TokenErrorPayload,
  TokenGranularity,
} from '../token-types';

import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';

import { useAccessStore } from '@vben/stores';

import {
  DEFAULT_LIMITS,
  GRANULARITY_OPTIONS,
  LIMIT_PRESETS,
  formatClock,
  formatDateTimeInZone,
  granularityLabel,
  paletteColor,
  windowOptionLabel,
} from '../token-utils';
import TokenBreakdownPanels from './TokenBreakdownPanels.vue';
import TokenCompositionCard from './TokenCompositionCard.vue';
import TokenKpiCards from './TokenKpiCards.vue';
import TokenModelTable from './TokenModelTable.vue';
import TokenShareCard from './TokenShareCard.vue';
import TokenTrendCard from './TokenTrendCard.vue';

defineOptions({ name: 'TokenAnalyticsPanel' });

interface PricingChip {
  label: string;
  plugin: boolean;
  title: string;
}

const props = defineProps<{
  mode: 'light' | 'pro';
  tick: number;
}>();

const accessStore = useAccessStore();
const analytics = ref<TokenAnalyticsResponse | null>(null);
const granularity = ref<TokenGranularity>('hour');
const limit = ref<number>(DEFAULT_LIMITS.hour);
const loading = ref(true);
const errorText = ref('');
const lastUpdated = ref<Date | null>(null);

const limitOptions = computed(() => LIMIT_PRESETS[granularity.value]);
const intervalSeconds = computed(() => (props.mode === 'pro' ? 1 : 5));

const displayCurrency = computed(() => {
  const snapshot = analytics.value;
  return (
    snapshot?.currency ||
    snapshot?.summary?.currency ||
    snapshot?.pricing?.currency ||
    null
  );
});

/** One colour per model key, assigned strictly by API order. */
const modelColors = computed<Record<string, string>>(() => {
  const colors: Record<string, string> = {};
  analytics.value?.models.forEach((model, index) => {
    if (model.key) colors[model.key] = paletteColor(index);
  });
  return colors;
});

const rangeTitle = computed(() => {
  const snapshot = analytics.value;
  if (!snapshot) return '';
  const first = formatDateTimeInZone(
    snapshot.summary.firstCallAtMs,
    snapshot.timeZone,
  );
  const last = formatDateTimeInZone(
    snapshot.summary.lastCallAtMs,
    snapshot.timeZone,
  );
  return `统计时区 ${snapshot.timeZone || '未知'} · 首次调用 ${first} · 最近调用 ${last}`;
});

const pricingChip = computed<PricingChip | null>(() => {
  const pricing = analytics.value?.pricing;
  if (!pricing) return null;
  const plugin = pricing.activePluginPolicy;
  if (plugin) {
    const parts: string[] = [];
    if (plugin.description) parts.push(plugin.description);
    if (plugin.owner) parts.push(`提供方 ${plugin.owner}`);
    if (plugin.pluginVersion) parts.push(`版本 ${plugin.pluginVersion}`);
    if (plugin.source) parts.push(`来源 ${plugin.source}`);
    const fallback = pricing.fallbackRequests ?? 0;
    if (fallback > 0) parts.push(`${fallback} 次调用使用兜底定价`);
    return {
      label: `插件定价 · ${plugin.displayName || plugin.name || '活动策略'}`,
      plugin: true,
      title: parts.join(' · ') || '当前使用插件提供的定价策略',
    };
  }
  const table = pricing.tablePolicy;
  const rules =
    typeof table?.rulesCount === 'number' ? ` · ${table.rulesCount} 条规则` : '';
  const parts = [
    table?.displayName,
    table?.currency ? `币种 ${table.currency}` : '',
    '未启用插件定价，使用内置价目表',
  ];
  return {
    label: `内置价目表${rules}`,
    plugin: false,
    title: parts.filter(Boolean).join(' · '),
  };
});

const indicatorClass = computed(() => {
  if (loading.value) return 'bg-amber-400';
  if (errorText.value) return 'bg-red-500';
  return 'bg-emerald-500';
});

let requestSeq = 0;
let controller: AbortController | null = null;
let inflightKey = '';

function queryKey(): string {
  const params = new URLSearchParams();
  params.set('granularity', granularity.value);
  if (granularity.value !== 'total') params.set('limit', String(limit.value));
  return params.toString();
}

async function fetchTokens(reason: 'auto' | 'manual' = 'auto') {
  // Background polling skips hidden tabs and never stacks duplicate requests.
  if (reason === 'auto') {
    if (document.hidden) return;
    if (loading.value && inflightKey === queryKey()) return;
  }

  const key = queryKey();
  controller?.abort();
  const myController = new AbortController();
  controller = myController;
  const seq = ++requestSeq;
  inflightKey = key;
  loading.value = true;

  try {
    const headers: Record<string, string> = { Accept: 'application/json' };
    if (accessStore.accessToken) {
      headers.Authorization = `Bearer ${accessStore.accessToken}`;
    }
    const response = await fetch(`/api/v1/observability/tokens?${key}`, {
      cache: 'no-store',
      headers,
      signal: myController.signal,
    });
    let body: (Partial<TokenAnalyticsResponse> & TokenErrorPayload) | null = null;
    try {
      body = (await response.json()) as Partial<TokenAnalyticsResponse> &
        TokenErrorPayload;
    } catch {
      body = null;
    }
    // A newer request (or unmount) superseded this one: drop its payload.
    if (seq !== requestSeq) return;
    if (!response.ok || !body || body.ok !== true || body.available === false) {
      errorText.value =
        body?.error?.message ||
        body?.reason ||
        `账本读取失败（HTTP ${response.status}）`;
      return;
    }
    analytics.value = body as TokenAnalyticsResponse;
    lastUpdated.value = new Date();
    errorText.value = '';
  } catch (error) {
    if (seq !== requestSeq) return;
    if (myController.signal.aborted) return;
    errorText.value = `无法读取 Token 账本：${error instanceof Error ? error.message : String(error)}`;
  } finally {
    if (seq === requestSeq) loading.value = false;
  }
}

function refreshNow() {
  void fetchTokens('manual');
}

function selectGranularity(next: TokenGranularity) {
  if (granularity.value === next) return;
  granularity.value = next;
  // Reset to the backend default for the new grain; the preset select can
  // then ask for an explicit limit on the next request.
  limit.value = DEFAULT_LIMITS[next];
}

watch([granularity, limit], () => {
  void fetchTokens('manual');
});

watch(
  () => props.tick,
  () => {
    void fetchTokens('auto');
  },
);

onMounted(() => {
  void fetchTokens('manual');
});

onBeforeUnmount(() => {
  requestSeq += 1;
  controller?.abort();
});
</script>

<template>
  <section aria-labelledby="token-analytics-title">
    <!-- Header: title, live indicator, refresh, grain / window controls, chips -->
    <div class="overflow-hidden rounded-xl border border-border bg-card">
      <div class="flex flex-col gap-4 p-5">
        <div class="flex flex-wrap items-start justify-between gap-3">
          <div class="flex min-w-0 items-start gap-3">
            <span
              class="flex size-10 shrink-0 items-center justify-center rounded-xl bg-primary/10 text-primary"
              aria-hidden="true"
            >
              <svg
                viewBox="0 0 24 24"
                class="size-5"
                fill="none"
                stroke="currentColor"
                stroke-width="1.8"
                stroke-linecap="round"
                stroke-linejoin="round"
              >
                <path d="M3 3v18h18" />
                <path d="M8 17v-5" />
                <path d="M13 17V8" />
                <path d="M18 17v-8" />
              </svg>
            </span>
            <div class="min-w-0">
              <div class="flex flex-wrap items-center gap-2">
                <h2
                  id="token-analytics-title"
                  class="text-base font-semibold text-foreground"
                >
                  Token 用量与估算成本
                </h2>
                <span
                  class="rounded-full border border-border bg-background-deep px-2 py-0.5 text-[11px] text-muted-foreground"
                >
                  持久化账本 · SQLite
                </span>
              </div>
              <p class="mt-1 max-w-3xl text-xs leading-5 text-muted-foreground">
                按模型、时间、任务、会话、功能与调用者归因；用量与成本自动写入本地
                SQLite 账本，重启服务后仍会保留。
              </p>
            </div>
          </div>

          <div class="flex flex-wrap items-center gap-2">
            <span
              class="inline-flex h-8 items-center gap-2 rounded-full border border-border bg-background-deep px-3 text-[11px] text-muted-foreground"
              :title="`与主机采样同频：${props.mode === 'pro' ? 'Pro · 1 秒' : '轻量 · 5 秒'}`"
            >
              <span class="relative inline-flex size-2" aria-hidden="true">
                <span
                  class="absolute inline-flex size-full animate-ping rounded-full opacity-60"
                  :class="indicatorClass"
                ></span>
                <span
                  class="relative inline-flex size-2 rounded-full"
                  :class="indicatorClass"
                ></span>
              </span>
              <span class="whitespace-nowrap">
                自动刷新 · 每 {{ intervalSeconds }} 秒
              </span>
              <svg
                v-show="loading"
                class="size-3 animate-spin"
                viewBox="0 0 24 24"
                fill="none"
                aria-hidden="true"
              >
                <circle
                  cx="12"
                  cy="12"
                  r="9"
                  stroke="currentColor"
                  stroke-width="2.5"
                  opacity="0.25"
                />
                <path
                  d="M21 12a9 9 0 0 0-9-9"
                  stroke="currentColor"
                  stroke-width="2.5"
                  stroke-linecap="round"
                />
              </svg>
            </span>
            <button
              type="button"
              class="inline-flex h-8 items-center gap-1.5 rounded-lg border border-border bg-background-deep px-3 text-xs font-medium text-foreground transition-colors hover:border-primary/50 hover:text-primary"
              title="立即刷新 Token 账本"
              @click="refreshNow"
            >
              <svg
                class="size-3.5"
                :class="loading ? 'animate-spin' : ''"
                viewBox="0 0 24 24"
                fill="none"
                stroke="currentColor"
                stroke-width="1.9"
                stroke-linecap="round"
                stroke-linejoin="round"
                aria-hidden="true"
              >
                <path d="M21 12a9 9 0 1 1-2.64-6.36" />
                <path d="M21 3v6h-6" />
              </svg>
              刷新
            </button>
          </div>
        </div>

        <div
          class="flex flex-col gap-3 xl:flex-row xl:items-center xl:justify-between"
        >
          <div class="flex flex-wrap items-center gap-2">
            <div
              class="inline-flex max-w-full flex-wrap items-center gap-0.5 rounded-lg border border-border bg-background-deep p-0.5"
              role="tablist"
              aria-label="统计粒度"
            >
              <button
                v-for="option in GRANULARITY_OPTIONS"
                :key="option.key"
                type="button"
                role="tab"
                :aria-selected="granularity === option.key"
                class="h-7 rounded-md px-2.5 text-xs font-medium transition-colors"
                :class="
                  granularity === option.key
                    ? 'bg-primary text-primary-foreground shadow-sm'
                    : 'text-muted-foreground hover:text-foreground'
                "
                @click="selectGranularity(option.key)"
              >
                {{ option.label }}
              </button>
            </div>

            <label
              v-if="granularity !== 'total'"
              class="inline-flex items-center gap-1.5 text-xs text-muted-foreground"
            >
              <span class="whitespace-nowrap">统计区间</span>
              <select
                v-model.number="limit"
                class="h-8 rounded-lg border border-border bg-background-deep px-2 text-xs text-foreground outline-none transition-colors focus:border-primary"
                :aria-label="`${granularityLabel(granularity)}窗口大小`"
              >
                <option
                  v-for="preset in limitOptions"
                  :key="preset"
                  :value="preset"
                >
                  {{ windowOptionLabel(granularity, preset) }}
                </option>
              </select>
            </label>
            <span v-else class="text-[11px] text-muted-foreground">全部历史</span>
          </div>

          <div
            v-if="analytics"
            class="flex flex-wrap items-center gap-2 text-[11px] text-muted-foreground"
          >
            <span
              class="inline-flex items-center gap-1.5 rounded-full border border-border bg-background-deep px-2.5 py-1"
              :title="rangeTitle"
            >
              <svg
                viewBox="0 0 24 24"
                class="size-3"
                fill="none"
                stroke="currentColor"
                stroke-width="1.8"
                stroke-linecap="round"
                stroke-linejoin="round"
                aria-hidden="true"
              >
                <path d="M8 2v4M16 2v4M3 10h18" />
                <path
                  d="M5 4h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2Z"
                />
              </svg>
              {{ analytics.rangeLabel }}
            </span>
            <span
              class="inline-flex items-center gap-1.5 rounded-full border border-border bg-background-deep px-2.5 py-1"
              :title="`统计时区：${analytics.timeZone || '未知'}`"
            >
              <svg
                viewBox="0 0 24 24"
                class="size-3"
                fill="none"
                stroke="currentColor"
                stroke-width="1.8"
                stroke-linecap="round"
                stroke-linejoin="round"
                aria-hidden="true"
              >
                <circle cx="12" cy="12" r="9" />
                <path d="M3 12h18" />
                <path d="M12 3a15 15 0 0 1 0 18M12 3a15 15 0 0 0 0 18" />
              </svg>
              {{ analytics.timeZone || '--' }} ·
              {{ granularityLabel(granularity) }}
            </span>
            <span
              v-if="pricingChip"
              class="inline-flex max-w-full items-center gap-1.5 rounded-full border px-2.5 py-1"
              :class="
                pricingChip.plugin
                  ? 'border-violet-500/30 bg-violet-500/10 text-violet-700 dark:text-violet-300'
                  : 'border-border bg-background-deep text-muted-foreground'
              "
              :title="pricingChip.title"
            >
              <span
                class="size-1.5 shrink-0 rounded-full"
                :class="pricingChip.plugin ? 'bg-violet-500' : 'bg-slate-400'"
              ></span>
              <span class="truncate">{{ pricingChip.label }}</span>
            </span>
            <span class="inline-flex items-center gap-1 whitespace-nowrap">
              更新于 {{ formatClock(lastUpdated) }}
            </span>
          </div>
        </div>
      </div>
    </div>

    <!-- Stale-data warning (data already loaded) -->
    <div
      v-if="errorText && analytics && !loading"
      class="mt-3 flex flex-wrap items-center justify-between gap-2 rounded-lg border border-destructive/40 bg-destructive/5 px-4 py-2.5 text-xs text-destructive"
      role="alert"
    >
      <span class="inline-flex min-w-0 items-start gap-2">
        <svg
          viewBox="0 0 24 24"
          class="mt-0.5 size-3.5 shrink-0"
          fill="none"
          stroke="currentColor"
          stroke-width="1.8"
          stroke-linecap="round"
          stroke-linejoin="round"
          aria-hidden="true"
        >
          <circle cx="12" cy="12" r="9" />
          <path d="M12 8v5M12 16h.01" />
        </svg>
        <span class="break-all">
          {{ errorText }}（当前显示上次成功获取的数据）
        </span>
      </span>
      <button
        type="button"
        class="shrink-0 rounded-md border border-destructive/40 px-2.5 py-1 font-medium transition-colors hover:bg-destructive/10"
        @click="refreshNow"
      >
        重试
      </button>
    </div>

    <!-- Initial loading / unrecoverable error -->
    <div v-if="!analytics">
      <div v-if="loading" class="mt-4 space-y-4" aria-hidden="true">
        <div
          class="grid grid-cols-2 gap-3 md:grid-cols-3 xl:grid-cols-4 2xl:grid-cols-7"
        >
          <div
            v-for="index in 7"
            :key="index"
            class="h-[112px] animate-pulse rounded-xl border border-border bg-card"
          ></div>
        </div>
        <div
          class="h-[430px] animate-pulse rounded-xl border border-border bg-card"
        ></div>
        <div class="grid gap-4 xl:grid-cols-12">
          <div
            class="h-[420px] animate-pulse rounded-xl border border-border bg-card xl:col-span-5"
          ></div>
          <div
            class="h-[420px] animate-pulse rounded-xl border border-border bg-card xl:col-span-7"
          ></div>
        </div>
        <span class="sr-only">正在读取 Token 账本…</span>
      </div>

      <div
        v-else
        class="mt-4 flex flex-col items-center justify-center rounded-xl border border-dashed border-destructive/40 bg-card px-6 py-12 text-center"
      >
        <span
          class="flex size-12 items-center justify-center rounded-full bg-destructive/10 text-destructive"
          aria-hidden="true"
        >
          <svg
            viewBox="0 0 24 24"
            class="size-5"
            fill="none"
            stroke="currentColor"
            stroke-width="1.8"
            stroke-linecap="round"
            stroke-linejoin="round"
          >
            <circle cx="12" cy="12" r="9" />
            <path d="M12 8v5M12 16h.01" />
          </svg>
        </span>
        <h3 class="mt-4 text-base font-semibold text-foreground">
          Token 账本暂不可用
        </h3>
        <p class="mt-2 max-w-lg text-xs leading-5 break-words text-muted-foreground">
          {{ errorText || '请确认服务已启动，或稍后重试。' }}
        </p>
        <button
          type="button"
          class="mt-5 inline-flex h-8 items-center gap-1.5 rounded-lg border border-border bg-background-deep px-3 text-xs font-medium text-foreground transition-colors hover:border-primary/50 hover:text-primary"
          @click="refreshNow"
        >
          重新加载
        </button>
      </div>
    </div>

    <template v-else>
      <!-- Empty ledger / empty window -->
      <div
        v-if="!analytics.hasData"
        class="mt-4 flex flex-col items-center justify-center rounded-xl border border-dashed border-border bg-card px-6 py-12 text-center"
      >
        <span
          class="flex size-12 items-center justify-center rounded-full bg-primary/10 text-primary"
          aria-hidden="true"
        >
          <svg
            viewBox="0 0 24 24"
            class="size-6"
            fill="none"
            stroke="currentColor"
            stroke-width="1.8"
            stroke-linecap="round"
            stroke-linejoin="round"
          >
            <path d="M3 3v18h18" />
            <path d="M8 17v-5" />
            <path d="M13 17V8" />
            <path d="M18 17v-8" />
          </svg>
        </span>
        <h3 class="mt-4 text-base font-semibold text-foreground">
          调用模型后自动出现统计
        </h3>
        <p class="mt-2 max-w-xl text-xs leading-5 text-muted-foreground">
          当前区间（{{ analytics.rangeLabel }} ·
          {{ analytics.timeZone || '本地时区' }}）暂无调用。Token
          用量、模型占比、调用耗时与估算成本会自动写入本地 SQLite
          账本，重启服务后仍会保留，无需额外配置。
        </p>
        <div
          class="mt-5 flex flex-wrap items-center justify-center gap-2 text-[11px] text-muted-foreground"
        >
          <span
            class="rounded-full border border-border bg-background-deep px-2.5 py-1"
          >
            调用次数与成功率
          </span>
          <span
            class="rounded-full border border-border bg-background-deep px-2.5 py-1"
          >
            输入 / 输出 Token
          </span>
          <span
            class="rounded-full border border-border bg-background-deep px-2.5 py-1"
          >
            模型份额与趋势
          </span>
          <span
            class="rounded-full border border-border bg-background-deep px-2.5 py-1"
          >
            平均 / P95 耗时
          </span>
          <span
            class="rounded-full border border-border bg-background-deep px-2.5 py-1"
          >
            估算成本与定价覆盖率
          </span>
          <span
            class="rounded-full border border-border bg-background-deep px-2.5 py-1"
          >
            任务 / 会话归因
          </span>
        </div>
      </div>

      <template v-else>
        <TokenKpiCards
          class="mt-4"
          :currency="displayCurrency"
          :summary="analytics.summary"
        />

        <TokenTrendCard
          class="mt-4"
          :buckets="analytics.buckets"
          :currency="displayCurrency"
          :model-colors="modelColors"
          :models="analytics.models"
        />

        <div class="mt-4 grid gap-4 xl:grid-cols-12">
          <div class="min-w-0 xl:col-span-5">
            <TokenShareCard
              class="h-full"
              :currency="displayCurrency"
              :model-colors="modelColors"
              :models="analytics.byModel"
              :summary="analytics.summary"
            />
          </div>
          <div class="min-w-0 xl:col-span-7">
            <TokenCompositionCard
              class="h-full"
              :models="analytics.byModel"
              :summary="analytics.summary"
            />
          </div>
        </div>

        <TokenModelTable
          class="mt-4"
          :currency="displayCurrency"
          :model-colors="modelColors"
          :models="analytics.byModel"
          :summary="analytics.summary"
          :time-zone="analytics.timeZone"
        />

        <TokenBreakdownPanels
          class="mt-4"
          :by-caller="analytics.byCaller"
          :by-feature="analytics.byFeature"
          :by-session="analytics.bySession"
          :by-task="analytics.byTask"
          :currency="displayCurrency"
        />
      </template>
    </template>
  </section>
</template>
