import { useAccessStore } from '@vben/stores';

export type ChatMessageStatus = 'done' | 'error' | 'stopped' | 'streaming';

export interface ChatAttachment {
  name: string;
  mimeType: string;
  dataUrl: string;
}

export interface ChatUsage {
  promptTokens?: null | number;
  completionTokens?: null | number;
  totalTokens?: null | number;
  [key: string]: unknown;
}

export interface ServerChatMessage {
  id: string;
  conversationId: string;
  userId: string;
  role: 'assistant' | 'user';
  content: string;
  reasoning?: null | string;
  status: ChatMessageStatus;
  createdAt: string;
  model?: null | string;
  providerId?: null | string;
  callId?: null | string;
  durationMs?: null | number;
  usage?: ChatUsage | null;
  error?: null | string;
  errorCode?: null | string;
  attachments?: ChatAttachment[];
  sortOrder: number;
}

export interface ChatConversationSummary {
  id: string;
  userId: string;
  title: string;
  createdAt: string;
  updatedAt: string;
  messageCount: number;
  lastMessagePreview: string;
}

export interface ChatConversationDetail {
  id: string;
  userId: string;
  title: string;
  createdAt: string;
  updatedAt: string;
  messageCount: number;
  messages: ServerChatMessage[];
}

export interface ChatTurnResponse {
  ok: boolean;
  userMessage: ServerChatMessage;
  assistantMessage: ServerChatMessage;
  conversation: ChatConversationSummary;
}

export interface ChatMessagePatch {
  callId?: null | string;
  content?: string;
  durationMs?: null | number;
  error?: null | string;
  errorCode?: null | string;
  model?: string;
  providerId?: string;
  reasoning?: null | string;
  status?: ChatMessageStatus;
  usage?: ChatUsage | null;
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

export function listChatConversations() {
  return requestJson<{ conversations: ChatConversationSummary[]; ok: boolean }>(
    '/api/v1/chat/conversations',
    { headers: authHeaders() },
  );
}

export function createChatConversation(title = '新对话') {
  return requestJson<{ conversation: ChatConversationDetail; ok: boolean }>(
    '/api/v1/chat/conversations',
    {
      method: 'POST',
      headers: authHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ title }),
    },
  );
}

export function getChatConversation(id: string) {
  return requestJson<{ conversation: ChatConversationDetail; ok: boolean }>(
    `/api/v1/chat/conversations/${encodeURIComponent(id)}`,
    { headers: authHeaders() },
  );
}

export function deleteChatConversation(id: string) {
  return requestJson<any>(
    `/api/v1/chat/conversations/${encodeURIComponent(id)}`,
    { method: 'DELETE', headers: authHeaders() },
  );
}

export function appendChatTurn(
  conversationId: string,
  input: {
    attachments: ChatAttachment[];
    content: string;
    model: string;
    providerId: string;
  },
) {
  return requestJson<ChatTurnResponse>(
    `/api/v1/chat/conversations/${encodeURIComponent(conversationId)}/turns`,
    {
      method: 'POST',
      headers: authHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify(input),
    },
  );
}

export function patchChatMessage(
  conversationId: string,
  messageId: string,
  patch: ChatMessagePatch,
  keepalive = false,
) {
  return requestJson<any>(
    `/api/v1/chat/conversations/${encodeURIComponent(conversationId)}/messages/${encodeURIComponent(messageId)}`,
    {
      method: 'PATCH',
      headers: authHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify(patch),
      keepalive,
    },
  );
}
