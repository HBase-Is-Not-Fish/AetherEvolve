/**
 * Response shapes for GET /api/v1/observability/tokens.
 *
 * Null never means zero here: null usage/cost means the ledger does not know
 * the value for at least one call (usage unknown / unpriced).
 */

export type TokenGranularity =
  | 'day'
  | 'hour'
  | 'minute'
  | 'month'
  | 'total'
  | 'week'
  | 'year';

export interface TokenUsageTotals {
  requests: number;
  succeeded: number;
  failed: number;
  canceled: number;
  promptTokens: number | null;
  completionTokens: number | null;
  totalTokens: number | null;
  cachedPromptTokens: number | null;
  reasoningTokens: number | null;
  usageUnknownRequests: number;
  knownUsageRequests: number;
  pricedRequests: number;
  unpricedRequests: number;
  pricingFallbackRequests: number;
  estimatedCost: number | null;
  currency: string | null;
}

export interface TokenSummary extends TokenUsageTotals {
  averageDurationMs: number | null;
  p95DurationMs: number | null;
  firstCallAtMs: number | null;
  lastCallAtMs: number | null;
  modelCount: number;
}

export interface TokenBucket extends TokenUsageTotals {
  startMs: number;
  endMs: number;
  label: string;
  fullLabel: string;
}

export interface TokenModelSeries {
  key: string;
  providerId: string;
  providerSource: string | null;
  model: string;
  label: string;
  requests: Array<number | null>;
  promptTokens: Array<number | null>;
  completionTokens: Array<number | null>;
  totalTokens: Array<number | null>;
  estimatedCost: Array<number | null>;
}

export interface TokenModelItem extends TokenUsageTotals {
  key: string;
  providerId: string;
  providerSource: string | null;
  model: string;
  label: string;
  sharePercent: number | null;
}

export interface TokenGroupItem extends TokenUsageTotals {
  label: string;
  taskId?: string | null;
  sessionId?: string | null;
  feature?: string | null;
  caller?: string | null;
}

export interface TokenPricingPolicy {
  name?: string | null;
  displayName?: string | null;
  description?: string | null;
  currency?: string | null;
  rulesCount?: number | null;
  owner?: string | null;
  pluginVersion?: string | null;
  source?: string | null;
}

export interface TokenPricingInfo {
  currency?: string | null;
  tablePolicy?: TokenPricingPolicy | null;
  activePluginPolicy?: TokenPricingPolicy | null;
  fallbackRequests?: number;
  unpricedRequests?: number;
  pricedRequests?: number;
}

export interface TokenAnalyticsResponse {
  ok: boolean;
  available: boolean;
  generatedAt?: string;
  granularity: TokenGranularity;
  granularityLabel: string;
  rangeLabel: string;
  timeZone: string;
  fromMs: number;
  toMs: number;
  bucketCount: number;
  hasData: boolean;
  currency: string | null;
  filters?: Record<string, unknown>;
  summary: TokenSummary;
  pricing: TokenPricingInfo;
  buckets: TokenBucket[];
  models: TokenModelSeries[];
  byModel: TokenModelItem[];
  byTask: TokenGroupItem[];
  bySession: TokenGroupItem[];
  byFeature: TokenGroupItem[];
  byCaller: TokenGroupItem[];
}

export interface TokenErrorPayload {
  ok?: boolean;
  available?: boolean;
  error?: {
    code?: string;
    message?: string;
  } | null;
  reason?: string | null;
}
