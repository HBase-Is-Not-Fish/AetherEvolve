import type { TokenGranularity } from './token-types';

export const GRANULARITY_OPTIONS: ReadonlyArray<{
  key: TokenGranularity;
  label: string;
}> = [
  { key: 'minute', label: '分钟' },
  { key: 'hour', label: '小时' },
  { key: 'day', label: '日' },
  { key: 'week', label: '周' },
  { key: 'month', label: '月' },
  { key: 'year', label: '年' },
  { key: 'total', label: '总计' },
];

/** Defaults mirror TokenAnalyticsService.Grain.defaultLimit on the backend. */
export const DEFAULT_LIMITS: Record<TokenGranularity, number> = {
  minute: 60,
  hour: 24,
  day: 30,
  week: 12,
  month: 12,
  year: 5,
  total: 1,
};

/** Every preset stays inside TokenAnalyticsService.Grain.maxLimit. */
export const LIMIT_PRESETS: Record<TokenGranularity, readonly number[]> = {
  minute: [15, 30, 60, 120, 360],
  hour: [12, 24, 48, 72, 168],
  day: [7, 14, 30, 90, 180, 366],
  week: [4, 8, 12, 26, 52],
  month: [3, 6, 12, 24, 60],
  year: [2, 3, 5, 10, 20],
  total: [1],
};

const WINDOW_UNITS: Record<Exclude<TokenGranularity, 'total'>, string> = {
  day: '天',
  hour: '小时',
  minute: '分钟',
  month: '个月',
  week: '周',
  year: '年',
};

/**
 * Model colours are assigned by API order. No model name is ever mapped to a
 * colour here, and the palette repeats only after it is exhausted.
 */
const MODEL_PALETTE: readonly string[] = [
  '#5B8FF9',
  '#5AD8A6',
  '#F6BD16',
  '#7262FD',
  '#FF9845',
  '#3CC7C7',
  '#E8684A',
  '#9270CA',
  '#6DC8EC',
  '#F08BB4',
  '#7FD1B9',
  '#B6A2DE',
];

export const COMPOSITION_COLORS = {
  input: '#5B8FF9',
  output: '#5AD8A6',
} as const;

export function paletteColor(index: number): string {
  const safeIndex = Math.max(0, Math.trunc(index));
  const fixed = MODEL_PALETTE[safeIndex];
  if (fixed) return fixed;
  const hue = (safeIndex * 137.508 + 24) % 360;
  return `hsl(${hue.toFixed(0)}, 62%, 60%)`;
}

export function granularityLabel(key: TokenGranularity): string {
  return GRANULARITY_OPTIONS.find((option) => option.key === key)?.label ?? key;
}

export function windowOptionLabel(key: TokenGranularity, limit: number): string {
  if (key === 'total') return '全部历史';
  return `${limit} ${WINDOW_UNITS[key]}`;
}

export function isFiniteNumber(value: unknown): value is number {
  return typeof value === 'number' && Number.isFinite(value);
}

/** Normalises ECharts tooltip payload values; null / '-' / garbage stay unknown. */
export function numericOrNull(value: unknown): number | null {
  if (isFiniteNumber(value)) return value;
  if (Array.isArray(value)) {
    for (const entry of value) {
      if (isFiniteNumber(entry)) return entry;
    }
  }
  return null;
}

export function sumKnown(values: ReadonlyArray<null | number | undefined>): number | null {
  let sum = 0;
  let known = 0;
  for (const value of values) {
    if (isFiniteNumber(value)) {
      sum += value;
      known += 1;
    }
  }
  return known > 0 ? sum : null;
}

export function escapeHtml(value: unknown): string {
  return String(value ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

export function truncateLabel(value: string, maxLength: number): string {
  const text = String(value ?? '');
  if (text.length <= maxLength) return text;
  return `${text.slice(0, Math.max(1, maxLength - 1))}…`;
}

function trimFloat(value: number, digits: number): string {
  if (!Number.isFinite(value)) return '--';
  let text = value.toFixed(digits);
  if (text.includes('.')) text = text.replace(/\.?0+$/, '');
  if (text === '-0') text = '0';
  return text;
}

/** 12.3K / 1.2M style compact numbers. Unknown values are never rendered as 0. */
export function formatCompact(value: null | number | undefined, fallback = '--'): string {
  if (!isFiniteNumber(value)) return fallback;
  const abs = Math.abs(value);
  if (abs >= 1e12) return `${trimFloat(value / 1e12, 2)}T`;
  if (abs >= 999_950_000) return `${trimFloat(value / 1e9, 2)}B`;
  if (abs >= 999_950) return `${trimFloat(value / 1e6, 2)}M`;
  if (abs >= 1000) return `${trimFloat(value / 1000, 1)}K`;
  if (Number.isInteger(value)) return value.toLocaleString('zh-CN');
  return trimFloat(value, 2);
}

export function formatInteger(value: null | number | undefined, fallback = '--'): string {
  if (!isFiniteNumber(value)) return fallback;
  return Math.round(value).toLocaleString('zh-CN');
}

/** Cost amount without a currency code; more precision for small estimates. */
export function formatCostAmount(value: null | number | undefined, fallback = '未定价'): string {
  if (!isFiniteNumber(value)) return fallback;
  const abs = Math.abs(value);
  let digits = 2;
  if (abs > 0 && abs < 0.000001) digits = 8;
  else if (abs > 0 && abs < 0.01) digits = 6;
  else if (abs > 0 && abs < 1) digits = 4;
  return value.toLocaleString('zh-CN', {
    maximumFractionDigits: digits,
    minimumFractionDigits: digits,
  });
}

/** Cost with the API-provided currency code. Null means unpriced, never 0. */
export function formatCost(
  value: null | number | undefined,
  currency: null | string | undefined,
  fallback = '未定价',
): string {
  if (!isFiniteNumber(value)) return fallback;
  const amount = formatCostAmount(value, fallback);
  const code = typeof currency === 'string' ? currency.trim() : '';
  return code ? `${amount} ${code}` : amount;
}

export function formatSharePercent(
  value: null | number | undefined,
  fallback = '--',
): string {
  if (!isFiniteNumber(value)) return fallback;
  const abs = Math.abs(value);
  const digits = abs > 0 && abs < 1 ? 2 : 1;
  return `${trimFloat(value, digits)}%`;
}

export function formatDurationMs(value: null | number | undefined): string {
  if (!isFiniteNumber(value)) return '--';
  if (value < 1000) {
    const digits = value < 10 ? 2 : value < 100 ? 1 : 0;
    return `${trimFloat(value, digits)} ms`;
  }
  if (value < 60_000) return `${trimFloat(value / 1000, 2)} s`;
  return `${trimFloat(value / 60_000, 2)} min`;
}

export function formatClock(date: Date | null | undefined): string {
  if (!date) return '--';
  return date.toLocaleTimeString('zh-CN', { hour12: false });
}

/** Formats an epoch-ms instant in the ledger timezone (falls back to local time). */
export function formatDateTimeInZone(
  value: null | number | undefined,
  timeZone: null | string | undefined,
): string {
  if (!isFiniteNumber(value) || value <= 0) return '--';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return '--';
  try {
    const text = new Intl.DateTimeFormat('zh-CN', {
      day: '2-digit',
      hour: '2-digit',
      hour12: false,
      minute: '2-digit',
      month: '2-digit',
      second: '2-digit',
      timeZone: timeZone || undefined,
      year: 'numeric',
    }).format(date);
    return text.replace(/\//g, '-');
  } catch {
    return date.toLocaleString('zh-CN', { hour12: false });
  }
}

export interface TooltipItem {
  marker: string;
  name: string;
  seriesName: string;
  axisValueLabel: string;
  dataIndex: number;
  value: unknown;
  percent: number | null;
}

/** Safe, typed view over ECharts' loosely-typed tooltip formatter params. */
export function tooltipItems(params: unknown): TooltipItem[] {
  const list: unknown[] = Array.isArray(params)
    ? params
    : params === null || params === undefined
      ? []
      : [params];
  const result: TooltipItem[] = [];
  for (const raw of list) {
    if (typeof raw !== 'object' || raw === null) continue;
    const item = raw as Record<string, unknown>;
    result.push({
      axisValueLabel: typeof item.axisValueLabel === 'string' ? item.axisValueLabel : '',
      dataIndex: typeof item.dataIndex === 'number' ? item.dataIndex : -1,
      marker: typeof item.marker === 'string' ? item.marker : '',
      name: typeof item.name === 'string' ? item.name : '',
      percent: isFiniteNumber(item.percent) ? item.percent : null,
      seriesName: typeof item.seriesName === 'string' ? item.seriesName : '',
      value: item.value,
    });
  }
  return result;
}
