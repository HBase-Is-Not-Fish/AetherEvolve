import { useAccessStore } from '@vben/stores';

export type ModelSourceKind = 'manual' | 'provider' | 'unknown' | string;

export interface ModelCapabilityView {
  id: string;
  ownedBy?: string;
  selected?: boolean;
  costStars?: number;
  performanceStars?: number;
  costStarsSource?: ModelSourceKind;
  performanceStarsSource?: ModelSourceKind;
  contextLength: null | number;
  autoContextLength?: null | number;
  contextLengthSource?: ModelSourceKind;
  inputModalities: string[];
  autoInputModalities?: string[];
  multimodal: boolean;
  autoMultimodal?: boolean;
  multimodalSource?: ModelSourceKind;
  reasoningEfforts?: string[];
  defaultReasoningEffort?: null | string;
  status?: null | string;
  metadata?: Record<string, unknown>;
}

export interface ModelProviderView {
  id: string;
  displayName: string;
  type: string;
  baseUrl: string;
  fallbackBaseUrls: string[];
  apiKey: string;
  apiKeyPlaintextNotice?: string;
  timeoutMs: number;
  builtIn: boolean;
  enabled: boolean;
  models: ModelCapabilityView[];
  discoveredAt?: null | string;
  resolvedBaseUrl?: null | string;
  sourceKind?: string;
}

export interface ModelsOverview {
  ok: boolean;
  providers: ModelProviderView[];
  pluginProviders?: unknown[];
  protocols?: string[];
  notes?: string[];
}

export interface ModelProviderInput {
  id: string;
  displayName: string;
  type?: string;
  baseUrl: string;
  apiKey?: string;
  fallbackBaseUrls?: string[];
  timeoutMs?: number;
  enabled?: boolean;
}

function authHeaders(extra: Record<string, string> = {}) {
  const accessStore = useAccessStore();
  const headers: Record<string, string> = { ...extra };
  if (accessStore.accessToken) {
    headers.Authorization = `Bearer ${accessStore.accessToken}`;
  }
  return headers;
}

async function requestJson<T>(path: string, init: RequestInit = {}): Promise<T> {
  const response = await fetch(path, init);
  let body: any = null;
  try {
    body = await response.json();
  } catch {
    body = { ok: false, error: { message: `HTTP ${response.status}` } };
  }
  if (!response.ok || body?.ok === false) {
    throw new Error(
      body?.error?.message || body?.message || `HTTP ${response.status}`,
    );
  }
  return body as T;
}

export function getModelsOverview() {
  return requestJson<ModelsOverview>('/api/v1/models', {
    headers: authHeaders(),
  });
}

export function discoverProvider(id: string, refresh = true) {
  return requestJson<any>(
    `/api/v1/models/providers/${encodeURIComponent(id)}/discover?refresh=${refresh ? 'true' : 'false'}`,
    { method: 'POST', headers: authHeaders() },
  );
}

export function createModelProvider(input: ModelProviderInput) {
  return requestJson<any>('/api/v1/models/providers', {
    method: 'POST',
    headers: authHeaders({ 'Content-Type': 'application/json' }),
    body: JSON.stringify(input),
  });
}

export function updateModelProvider(id: string, input: ModelProviderInput) {
  return requestJson<any>(
    `/api/v1/models/providers/${encodeURIComponent(id)}`,
    {
      method: 'PUT',
      headers: authHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify(input),
    },
  );
}

export function deleteModelProvider(id: string) {
  return requestJson<any>(
    `/api/v1/models/providers/${encodeURIComponent(id)}`,
    { method: 'DELETE', headers: authHeaders() },
  );
}

export function saveModelPreference(
  providerId: string,
  modelId: string,
  patch: {
    costStars?: null | number;
    contextLength?: null | number;
    multimodal?: boolean | null;
    performanceStars?: null | number;
    selected?: boolean;
  },
) {
  return requestJson<any>(
    `/api/v1/models/providers/${encodeURIComponent(providerId)}/model-preferences`,
    {
      method: 'PUT',
      headers: authHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ modelId, ...patch }),
    },
  );
}

export function cancelModelCall(callId: string) {
  return requestJson<any>(`/api/v1/model-calls/${encodeURIComponent(callId)}/cancel`, {
    method: 'POST',
    headers: authHeaders(),
  });
}

export function formatContextLength(value: null | number | undefined) {
  if (typeof value !== 'number' || !Number.isFinite(value)) return '未识别';
  if (value % (1024 * 1024) === 0) return `${value / (1024 * 1024)}M`;
  if (value % 1024 === 0) return `${value / 1024}K`;
  return String(value);
}
