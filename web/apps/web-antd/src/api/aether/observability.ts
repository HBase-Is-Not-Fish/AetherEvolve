import { useAccessStore } from '@vben/stores';

/**
 * Read-only observability API used by the execution observability page.
 *
 * Every value is a fact read from the server. Optional or null token fields
 * mean "not reported"; the UI must never turn them into an invented zero.
 */
export interface ReActLimits {
  maxRounds: number;
  maxReviewRounds?: number;
  maxReviewToolCalls?: number;
  maxToolCalls: number;
  requireReviewRecheck?: boolean;
  timeoutMs: number;
}

export interface ReActUsage {
  completionTokens?: null | number;
  cachedPromptTokens?: null | number;
  promptTokens?: null | number;
  reasoningTokens?: null | number;
  totalTokens?: null | number;
}

export interface ReActUsageAggregate {
  cachedPromptTokens?: null | number;
  calls: number;
  completionTokens?: null | number;
  knownUsageCalls: number;
  promptTokens?: null | number;
  reasoningTokens?: null | number;
  totalTokens?: null | number;
  unknownUsageCalls: number;
}

export interface ReActRouting {
  changed?: boolean;
  reason?: null | string;
  requestedModel?: null | string;
  requestedProviderId?: null | string;
  router?: null | string;
  selectedModel?: null | string;
  selectedProviderId?: null | string;
  status?: string;
  [key: string]: unknown;
}

export interface ReActAssistantToolCall {
  argumentsJson?: string;
  id: string;
  name?: string;
  type?: string;
}

export interface ReActRound {
  actualModel?: null | string;
  actualProviderId?: null | string;
  assistant?: {
    content?: null | string;
    finishReason?: null | string;
    reasoning?: null | string;
    toolCalls?: ReActAssistantToolCall[];
  } | null;
  callId?: null | string;
  durationMs?: null | number;
  endedAt?: null | string;
  error?: unknown;
  model?: null | string;
  phase?: string;
  providerId?: null | string;
  round?: number;
  routing?: null | ReActRouting;
  startedAt?: null | string;
  status?: string;
  usage?: null | ReActUsage;
}

export interface ReActToolCallEntry {
  arguments?: Record<string, unknown>;
  argumentsJson?: string;
  durationMs?: null | number;
  entryId?: string;
  error?: unknown;
  executionEventId?: null | string;
  finishedAt?: null | string;
  functionName?: string;
  idempotencyKey?: null | string;
  invoked?: boolean;
  logRef?: null | string;
  modelToolCallId?: string;
  observation?: null | string;
  ok?: boolean;
  output?: unknown;
  outputBytes?: number | null;
  phase?: string;
  requestedTimeoutMs?: null | number;
  round?: number;
  startedAt?: null | string;
  status?: string;
  toolCallId?: null | string;
  toolName?: string;
  truncated?: boolean;
}

export interface ReActMessage {
  content?: null | string;
  name?: null | string;
  role?: string;
  tool_call_id?: null | string;
  tool_calls?: Array<{
    function?: {
      arguments?: string;
      name?: string;
    };
    id?: string;
    type?: string;
  }>;
  [key: string]: unknown;
}

export interface ReActReview {
  availableTools?: string[];
  messages?: ReActMessage[];
  reason?: null | string;
  recheckPossible?: boolean;
  roundCount?: number;
  rounds?: ReActRound[];
  status?: string;
  toolCallCount?: number;
  toolCalls?: ReActToolCallEntry[];
  verdict?: null | string;
}

export interface ReActRunSummary {
  createdAt?: string;
  elapsedMs?: null | number;
  endedAt?: null | string;
  finalAnswer?: null | string;
  goal?: string;
  model?: null | string;
  phase?: string;
  providerId?: null | string;
  resumable?: boolean;
  reviewStatus?: null | string;
  reviewVerdict?: null | string;
  roundCount?: number;
  runId: string;
  startedAt?: null | string;
  status?: string;
  stopReason?: null | string;
  toolCallCount?: number;
  updatedAt?: null | string;
  usage?: null | ReActUsageAggregate;
}

export interface ReActRunListResponse {
  counts?: Record<string, number>;
  limit?: number;
  ok: boolean;
  returned?: number;
  runs: ReActRunSummary[];
  total?: number;
}

export interface ReActRun extends Omit<ReActRunSummary, 'resumable' | 'usage'> {
  allowedTools?: string[];
  draftAnswer?: null | string;
  durationMs?: null | number;
  error?: null | string;
  finalAnswerSource?: null | string;
  limits?: null | ReActLimits;
  messages?: ReActMessage[];
  resumable?: boolean;
  review?: null | ReActReview;
  rounds?: ReActRound[];
  terminal?: boolean;
  toolCalls?: ReActToolCallEntry[];
  toolAliases?: Record<string, string>;
}

export interface DagTaskSummary {
  completedAt?: null | string;
  createdAt?: string;
  error?: unknown;
  goal?: string;
  maxParallelism?: number;
  planId?: string;
  revision?: number;
  status?: string;
  taskId: string;
  updatedAt?: null | string;
}

export interface DagNodeView {
  arguments?: Record<string, unknown>;
  attemptCount?: number;
  attemptId?: null | string;
  dependsOn?: string[];
  durationMs?: null | number;
  elapsedMs?: null | number;
  id: string;
  kind?: string;
  lastError?: unknown;
  maxAttempts?: number;
  nextAttemptAt?: null | string;
  result?: unknown;
  retryBackoffMaxMs?: number;
  retryBackoffMs?: number;
  retryCount?: number;
  retryUnsafe?: boolean;
  safeToRetry?: boolean;
  status?: string;
  timeoutMs?: number | null;
  title?: string;
  toolName?: null | string;
}

export interface DagAttemptView {
  attemptId: string;
  attemptNo?: number;
  durationMs?: null | number;
  endedAt?: null | string;
  error?: unknown;
  nodeId?: string;
  planId?: string;
  result?: unknown;
  startedAt?: null | string;
  status?: string;
}

export interface DagTaskDetail extends DagTaskSummary {
  attempts?: DagAttemptView[];
  metrics?: {
    attempts?: number;
    retries?: number;
    retryWaitingNodes?: number;
    runningNodes?: number;
  };
  nodes?: DagNodeView[];
  ok: boolean;
  retryCount?: number;
}

export interface DagCheckpoint {
  checkpointId: number;
  createdAt: string;
  eventSeq: number;
  state?: {
    maxParallelism?: number;
    nodes?: Array<{
      attemptId?: null | string;
      error?: null | string;
      nextAttemptAt?: null | string;
      nodeId?: string;
      status?: string;
    }>;
    planId?: string;
    revision?: number;
    status?: string;
    taskId?: string;
  };
}

export interface DagCheckpointListResponse {
  checkpoints: DagCheckpoint[];
  limit: number;
  ok: boolean;
  returned: number;
  taskId: string;
}

export interface ToolCallRecord {
  arguments?: Record<string, unknown>;
  artifacts?: unknown;
  attemptId?: null | string;
  correlationId?: null | string;
  durationMs?: null | number;
  error?: null | {
    code?: string;
    message?: string;
    retryable?: boolean;
  };
  executionEventId?: null | string;
  finishedAt?: null | string;
  generation?: string;
  idempotencyKey?: null | string;
  logRef?: null | string;
  ok?: boolean;
  output?: unknown;
  outputBytes?: number | null;
  owner?: string;
  providerVersion?: string;
  sessionId?: null | string;
  startedAt?: string;
  status?: string;
  taskId?: null | string;
  toolCallId: string;
  toolName: string;
  truncated?: boolean;
  usage?: unknown;
  [key: string]: unknown;
}

export interface ToolCallListResponse {
  calls: ToolCallRecord[];
  counts?: Record<string, number>;
  filters?: Record<string, string>;
  limit?: number;
  ok: boolean;
  returned?: number;
  skippedFiles?: number;
  total?: number;
}

export interface ExecutionEvent {
  actor?: null | string;
  attemptId?: null | string;
  callId?: null | string;
  causationId?: null | string;
  correlationId?: null | string;
  eventId: string;
  linkage?: Record<string, string>;
  localSeq: number;
  nodeId?: null | string;
  occurredAt?: string;
  occurredAtMs?: number;
  payload?: unknown;
  payloadRef?: null | string;
  planId?: null | string;
  planRevision?: number | null;
  recordedAt?: string;
  recordedAtMs?: number;
  schemaVersion?: number;
  sessionId?: null | string;
  source?: null | string;
  status?: null | string;
  taskId?: null | string;
  toolCallId?: null | string;
  type: string;
  unlinkedFields?: string[];
}

export interface ExecutionEventsResponse {
  count?: number;
  events: ExecutionEvent[];
  hasMore?: boolean;
  nextCursor?: null | string;
  ok: boolean;
  order?: 'asc' | 'desc';
  unknownEvents?: number;
  unlinkedEvents?: number;
}

export interface ExecutionHealth {
  contract?: Record<string, unknown>;
  eventStore?: {
    eventCount?: number;
    latestLocalSeq?: number;
    schemaVersions?: number[];
    state?: string;
  };
  ingest?: {
    available?: boolean;
    error?: string;
    lastFailure?: unknown;
    lastFailureReadable?: boolean;
    writeFailures?: null | number;
  };
  knownGaps?: string[];
  ok: boolean;
  version?: string;
}

export interface TokenSummary {
  canceled?: number;
  cachedPromptTokens?: null | number;
  completionTokens?: null | number;
  currency?: null | string;
  estimatedCost?: null | number;
  failed?: number;
  knownUsageRequests?: number;
  promptTokens?: null | number;
  pricedRequests?: number;
  reasoningTokens?: null | number;
  requests?: number;
  succeeded?: number;
  totalTokens?: null | number;
  unknownUsageRequests?: number;
  unpricedRequests?: number;
  [key: string]: unknown;
}

export interface TokenTotalResponse {
  available?: boolean;
  byFeature?: Array<{
    estimatedCost?: null | number;
    feature?: string;
    label?: string;
    requests?: number;
    totalTokens?: null | number;
    [key: string]: unknown;
  }>;
  currency?: null | string;
  error?: unknown;
  ok: boolean;
  summary?: TokenSummary;
}

function authHeaders(extra: Record<string, string> = {}) {
  const accessStore = useAccessStore();
  const headers: Record<string, string> = { ...extra };
  if (accessStore.accessToken) {
    headers.Authorization = `Bearer ${accessStore.accessToken}`;
  }
  return headers;
}

export class ObservabilityApiError extends Error {
  code?: string;
  status: number;

  constructor(message: string, status: number, code?: string) {
    super(message);
    this.code = code;
    this.name = 'ObservabilityApiError';
    this.status = status;
  }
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
    throw new ObservabilityApiError(
      body?.error?.message || body?.message || `HTTP ${response.status}`,
      response.status,
      body?.error?.code || body?.code,
    );
  }
  return body as T;
}

/**
 * Stored tool-call records use top-level "ok" for the tool result itself, so a
 * failed tool call is HTTP 200 with ok=false. Only the HTTP status (and any
 * API error envelope on a non-2xx response) decides whether the request
 * succeeded for this record endpoint.
 */
async function requestStoredRecord<T>(path: string, init: RequestInit = {}): Promise<T> {
  const response = await fetch(path, init);
  let body: any = null;
  try {
    body = await response.json();
  } catch {
    body = { ok: false, error: { message: `HTTP ${response.status}` } };
  }
  if (!response.ok) {
    throw new Error(
      body?.error?.message || body?.message || `HTTP ${response.status}`,
    );
  }
  return body as T;
}

export function listReActRuns(limit = 200) {
  return requestJson<ReActRunListResponse>(
    `/api/v1/react/runs?limit=${encodeURIComponent(String(limit))}`,
    { headers: authHeaders() },
  );
}

export function getReActRun(runId: string) {
  return requestJson<{ ok: boolean; run: ReActRun }>(
    `/api/v1/react/runs/${encodeURIComponent(runId)}`,
    { headers: authHeaders() },
  );
}

export function pauseReActRun(runId: string) {
  return requestJson<{ ok: boolean; run: ReActRun }>(
    `/api/v1/react/runs/${encodeURIComponent(runId)}/pause`,
    { method: 'POST', headers: authHeaders() },
  );
}

export function resumeReActRun(runId: string) {
  return requestJson<{ ok: boolean; run: ReActRun }>(
    `/api/v1/react/runs/${encodeURIComponent(runId)}/resume`,
    { method: 'POST', headers: authHeaders() },
  );
}

export function cancelReActRun(runId: string) {
  return requestJson<{ ok: boolean; run: ReActRun }>(
    `/api/v1/react/runs/${encodeURIComponent(runId)}/cancel`,
    { method: 'POST', headers: authHeaders() },
  );
}

export function listDagTasks() {
  return requestJson<{ ok: boolean; tasks: DagTaskSummary[] }>(
    '/api/v1/tasks',
    { headers: authHeaders() },
  );
}

export function getDagTask(taskId: string) {
  return requestJson<DagTaskDetail>(
    `/api/v1/tasks/${encodeURIComponent(taskId)}`,
    { headers: authHeaders() },
  );
}

function jsonPostInit(body: Record<string, unknown>): RequestInit {
  return {
    body: JSON.stringify(body),
    headers: authHeaders({ 'Content-Type': 'application/json' }),
    method: 'POST',
  };
}

export function cancelDagTask(taskId: string, reason = '') {
  return requestJson<DagTaskDetail>(
    `/api/v1/tasks/${encodeURIComponent(taskId)}/cancel`,
    jsonPostInit({ reason }),
  );
}

export function retryDagTask(taskId: string, confirmUnsafe: boolean, reason = '') {
  return requestJson<DagTaskDetail>(
    `/api/v1/tasks/${encodeURIComponent(taskId)}/retry`,
    jsonPostInit({ confirmUnsafe, reason }),
  );
}

export function retryDagNode(taskId: string, nodeId: string, confirmUnsafe: boolean, reason = '') {
  return requestJson<DagTaskDetail>(
    `/api/v1/tasks/${encodeURIComponent(taskId)}/nodes/${encodeURIComponent(nodeId)}/retry`,
    jsonPostInit({ confirmUnsafe, reason }),
  );
}

export function listDagCheckpoints(taskId: string, limit = 10) {
  return requestJson<DagCheckpointListResponse>(
    `/api/v1/tasks/${encodeURIComponent(taskId)}/checkpoints?limit=${encodeURIComponent(String(limit))}`,
    { headers: authHeaders() },
  );
}

export function listToolCalls(filter: {
  limit?: number;
  status?: string;
  taskId?: string;
  toolName?: string;
} = {}) {
  const params = new URLSearchParams();
  params.set('limit', String(filter.limit ?? 50));
  if (filter.status) params.set('status', filter.status);
  if (filter.taskId) params.set('taskId', filter.taskId);
  if (filter.toolName) params.set('toolName', filter.toolName);
  return requestJson<ToolCallListResponse>(
    `/api/v1/tool-calls?${params.toString()}`,
    { headers: authHeaders() },
  );
}

export function getToolCall(toolCallId: string) {
  // The existing single-call endpoint returns the stored record directly
  // (unlike /model-calls/{id}, which wraps it in { call }).
  return requestStoredRecord<ToolCallRecord>(
    `/api/v1/tool-calls/${encodeURIComponent(toolCallId)}`,
    { headers: authHeaders() },
  );
}

export function listExecutionEvents(filter: {
  callId?: string;
  cursor?: string;
  limit?: number;
  order?: 'asc' | 'desc';
  sessionId?: string;
  taskId?: string;
  toolCallId?: string;
  type?: string;
} = {}) {
  const params = new URLSearchParams();
  if (filter.taskId) params.set('taskId', filter.taskId);
  if (filter.sessionId) params.set('sessionId', filter.sessionId);
  if (filter.callId) params.set('callId', filter.callId);
  if (filter.toolCallId) params.set('toolCallId', filter.toolCallId);
  if (filter.type) params.set('type', filter.type);
  if (filter.cursor) params.set('cursor', filter.cursor);
  if (filter.limit) params.set('limit', String(filter.limit));
  if (filter.order) params.set('order', filter.order);
  return requestJson<ExecutionEventsResponse>(
    `/api/v1/execution/events?${params.toString()}`,
    { headers: authHeaders() },
  );
}

export function getExecutionHealth() {
  return requestJson<ExecutionHealth>('/api/v1/execution/health', {
    headers: authHeaders(),
  });
}

export function getTokenTotal() {
  return requestJson<TokenTotalResponse>(
    '/api/v1/observability/tokens?granularity=total',
    { headers: authHeaders() },
  );
}
