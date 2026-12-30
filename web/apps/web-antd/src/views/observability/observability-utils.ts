/** Small display helpers shared by the execution observability UI. Unknown stays unknown. */

export function isFiniteNumber(value: unknown): value is number {
  return typeof value === 'number' && Number.isFinite(value);
}

function trimFloat(value: number, digits: number) {
  if (!Number.isFinite(value)) return '--';
  let text = value.toFixed(digits);
  if (text.includes('.')) text = text.replace(/\.?0+$/, '');
  if (text === '-0') text = '0';
  return text;
}

export function formatInteger(value: unknown, fallback = '--') {
  if (!isFiniteNumber(value)) return fallback;
  return Math.round(value).toLocaleString('zh-CN');
}

/** 1,234 / 12.3K / 1.2M style compact numbers. Null never renders as zero. */
export function formatCompact(value: unknown, fallback = '--') {
  if (!isFiniteNumber(value)) return fallback;
  const abs = Math.abs(value);
  if (abs >= 1e12) return `${trimFloat(value / 1e12, 2)}T`;
  if (abs >= 999_950_000) return `${trimFloat(value / 1e9, 2)}B`;
  if (abs >= 999_950) return `${trimFloat(value / 1e6, 2)}M`;
  if (abs >= 1000) return `${trimFloat(value / 1000, 1)}K`;
  if (Number.isInteger(value)) return value.toLocaleString('zh-CN');
  return trimFloat(value, 2);
}

export function formatCost(value: unknown, currency: unknown, fallback = '未定价') {
  if (!isFiniteNumber(value)) return fallback;
  const abs = Math.abs(value);
  let digits = 2;
  if (abs > 0 && abs < 0.000001) digits = 8;
  else if (abs > 0 && abs < 0.01) digits = 6;
  else if (abs > 0 && abs < 1) digits = 4;
  const amount = value.toLocaleString('zh-CN', {
    maximumFractionDigits: digits,
    minimumFractionDigits: digits,
  });
  const code = typeof currency === 'string' ? currency.trim() : '';
  return code ? `${amount} ${code}` : amount;
}

export function formatDurationMs(value: unknown) {
  if (!isFiniteNumber(value)) return '--';
  if (value < 1000) {
    const digits = value < 10 ? 2 : value < 100 ? 1 : 0;
    return `${trimFloat(value, digits)} ms`;
  }
  if (value < 60_000) return `${trimFloat(value / 1000, 2)} s`;
  if (value < 3_600_000) return `${trimFloat(value / 60_000, 2)} min`;
  return `${trimFloat(value / 3_600_000, 2)} h`;
}

export function formatDateTime(value: unknown) {
  if (value === null || value === undefined || value === '') return '--';
  const date = value instanceof Date ? value : new Date(value as string | number);
  if (Number.isNaN(date.getTime())) return '--';
  return date.toLocaleString('zh-CN', { hour12: false });
}

/** Pretty JSON for objects; strings stay readable plain text. */
export function prettyJson(value: unknown) {
  if (value === undefined || value === null) return '—';
  if (typeof value === 'string') {
    const trimmed = value.trim();
    if (!trimmed) return '（空）';
    if (
      (trimmed.startsWith('{') && trimmed.endsWith('}')) ||
      (trimmed.startsWith('[') && trimmed.endsWith(']'))
    ) {
      try {
        return JSON.stringify(JSON.parse(trimmed), null, 2);
      } catch {
        return value;
      }
    }
    return value;
  }
  try {
    return JSON.stringify(value, null, 2);
  } catch {
    return String(value);
  }
}

export function shortText(value: unknown, max = 90) {
  const text = value === null || value === undefined ? '' : String(value);
  if (!text) return '';
  return text.length > max ? `${text.slice(0, Math.max(1, max - 1))}…` : text;
}

export function textLength(value: unknown) {
  if (value === null || value === undefined) return 0;
  if (typeof value === 'string') return value.length;
  try {
    return JSON.stringify(value)?.length ?? 0;
  } catch {
    return String(value).length;
  }
}

export function ratio(value: unknown, max: unknown) {
  if (!isFiniteNumber(value) || !isFiniteNumber(max) || max <= 0) return 0;
  return Math.max(0, Math.min(100, (value / max) * 100));
}
