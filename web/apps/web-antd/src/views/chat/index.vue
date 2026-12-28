<script lang="ts" setup>
import type { ModelCapabilityView, ModelsOverview } from '#/api/aether/models';

import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';

import { Page } from '@vben/common-ui';
import { useAccessStore } from '@vben/stores';

import {
  cancelModelCall,
  formatContextLength,
  getModelsOverview,
} from '#/api/aether/models';
import ChatMessageContent from './components/ChatMessageContent.vue';

defineOptions({ name: 'AetherChatPage' });

type MessageStatus = 'done' | 'error' | 'stopped' | 'streaming';

interface ChatUsage {
  promptTokens?: null | number;
  completionTokens?: null | number;
  totalTokens?: null | number;
  [key: string]: unknown;
}

interface ChatMessage {
  id: string;
  role: 'assistant' | 'user';
  content: string;
  reasoning?: string;
  status: MessageStatus;
  createdAt: number;
  callId?: string;
  error?: string;
  errorCode?: string;
  model?: string;
  providerId?: string;
  durationMs?: number;
  usage?: ChatUsage | null;
}

interface Conversation {
  id: string;
  title: string;
  createdAt: number;
  updatedAt: number;
  messages: ChatMessage[];
}

interface StoredChatState {
  version: 1;
  activeId: null | string;
  selectedKey: string;
  conversations: Conversation[];
}

interface ModelOption {
  key: string;
  providerId: string;
  providerName: string;
  modelId: string;
  model: ModelCapabilityView;
}

const STORAGE_KEY = 'aether.chat.v1';
const accessStore = useAccessStore();
const router = useRouter();

const overview = ref<ModelsOverview | null>(null);
const modelsLoading = ref(true);
const modelsError = ref('');
const selectedKey = ref('');
const conversations = ref<Conversation[]>([]);
const activeId = ref('');
const inputText = ref('');
const streaming = ref(false);
const streamingMessageId = ref<null | string>(null);
const messagesEl = ref<HTMLElement>();
const inputEl = ref<HTMLTextAreaElement>();
let abortController: AbortController | null = null;
let stopRequested = false;
let persistTimer: ReturnType<typeof setTimeout> | undefined;

function newId(prefix: string) {
  const random = globalThis.crypto?.randomUUID?.() ?? `${Date.now()}-${Math.random().toString(16).slice(2)}`;
  return `${prefix}-${random}`;
}

function newConversation(): Conversation {
  const now = Date.now();
  return { id: newId('chat'), title: '新对话', createdAt: now, updatedAt: now, messages: [] };
}

const activeConversation = computed(() => conversations.value.find((item) => item.id === activeId.value) ?? null);
const messages = computed(() => activeConversation.value?.messages ?? []);
const sortedConversations = computed(() => [...conversations.value].sort((left, right) => right.updatedAt - left.updatedAt));
const enabledProviders = computed(() => (overview.value?.providers ?? []).filter((provider) => provider.enabled));
const providersWithModels = computed(() => enabledProviders.value.filter((provider) => (provider.models?.length ?? 0) > 0));
const modelOptions = computed<ModelOption[]>(() => {
  const options: ModelOption[] = [];
  for (const provider of enabledProviders.value) {
    for (const model of provider.models ?? []) {
      options.push({
        key: `${provider.id}::${model.id}`,
        providerId: provider.id,
        providerName: provider.displayName,
        modelId: model.id,
        model,
      });
    }
  }
  return options;
});
const selectedOption = computed(() => modelOptions.value.find((option) => option.key === selectedKey.value) ?? null);
const selectedMeta = computed(() => {
  const option = selectedOption.value;
  if (!option) return '';
  return `上下文 ${formatContextLength(option.model.contextLength)} · ${option.model.multimodal ? '支持图片输入' : '文本输入'}`;
});

function persistState() {
  const state: StoredChatState = {
    version: 1,
    activeId: activeId.value || null,
    selectedKey: selectedKey.value,
    conversations: conversations.value,
  };
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(state));
  } catch {
    // Local history is best-effort; a full browser store must not break sending.
  }
}

function schedulePersist() {
  if (persistTimer) clearTimeout(persistTimer);
  persistTimer = setTimeout(() => {
    persistTimer = undefined;
    persistState();
  }, 250);
}

function restoreState() {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (raw) {
      const parsed = JSON.parse(raw) as Partial<StoredChatState>;
      if (Array.isArray(parsed.conversations)) {
        conversations.value = parsed.conversations.map((conversation) => ({
          ...conversation,
          messages: (conversation.messages ?? []).map((message) => {
            if (message.status === 'streaming') {
              return {
                ...message,
                status: message.content || message.reasoning ? 'stopped' : 'error',
                error: message.content || message.reasoning ? undefined : '上次生成在页面刷新时中断',
              } satisfies ChatMessage;
            }
            return message;
          }),
        }));
      }
      if (typeof parsed.selectedKey === 'string') selectedKey.value = parsed.selectedKey;
      if (typeof parsed.activeId === 'string') activeId.value = parsed.activeId;
    }
  } catch {
    conversations.value = [];
  }
  if (conversations.value.length === 0) {
    const conversation = newConversation();
    conversations.value = [conversation];
    activeId.value = conversation.id;
  }
  if (!conversations.value.some((conversation) => conversation.id === activeId.value)) {
    activeId.value = conversations.value[0]!.id;
  }
}

function ensureActiveConversation() {
  let conversation = conversations.value.find((item) => item.id === activeId.value);
  if (!conversation) {
    conversation = newConversation();
    conversations.value.unshift(conversation);
    activeId.value = conversation.id;
  }
  return conversation;
}

async function loadModels() {
  modelsLoading.value = true;
  modelsError.value = '';
  try {
    const data = await getModelsOverview();
    overview.value = data;
    if (!modelOptions.value.some((option) => option.key === selectedKey.value)) {
      selectedKey.value = modelOptions.value[0]?.key ?? '';
    }
    persistState();
  } catch (error) {
    modelsError.value = error instanceof Error ? error.message : String(error);
  } finally {
    modelsLoading.value = false;
  }
}

function onModelChange(event: Event) {
  selectedKey.value = (event.target as HTMLSelectElement).value;
  persistState();
}

function setConversationTitle(conversation: Conversation, content: string) {
  const compact = content.replace(/\s+/g, ' ').trim();
  if (!compact) return;
  conversation.title = compact.length > 28 ? `${compact.slice(0, 28)}…` : compact;
}

function selectConversation(id: string) {
  if (streaming.value) return;
  activeId.value = id;
  persistState();
  void nextTick(() => scrollToBottom());
}

function newConversationWithFocus() {
  if (streaming.value) return;
  const current = activeConversation.value;
  if (current && current.messages.length === 0) {
    void nextTick(() => inputEl.value?.focus());
    return;
  }
  const conversation = newConversation();
  conversations.value.unshift(conversation);
  activeId.value = conversation.id;
  inputText.value = '';
  persistState();
  void nextTick(() => {
    scrollToBottom();
    inputEl.value?.focus();
  });
}

function deleteConversation(id: string) {
  if (streaming.value) return;
  const target = conversations.value.find((item) => item.id === id);
  if (!target) return;
  if (target.messages.length > 0 && !window.confirm('删除这个对话？此操作只影响当前浏览器中的本地历史。')) return;
  conversations.value = conversations.value.filter((item) => item.id !== id);
  if (activeId.value === id) {
    if (conversations.value.length === 0) conversations.value = [newConversation()];
    activeId.value = conversations.value[0]!.id;
  }
  persistState();
}

async function scrollToBottom() {
  await nextTick();
  const element = messagesEl.value;
  if (element) element.scrollTop = element.scrollHeight;
}

function formatDuration(ms?: number) {
  if (typeof ms !== 'number' || !Number.isFinite(ms)) return '';
  if (ms < 1000) return `${ms} ms`;
  return `${(ms / 1000).toFixed(1)} s`;
}

function formatUsage(usage?: ChatUsage | null) {
  if (!usage) return '';
  const total = usage.totalTokens ?? (typeof usage.promptTokens === 'number' && typeof usage.completionTokens === 'number' ? usage.promptTokens + usage.completionTokens : null);
  if (typeof total !== 'number') return 'Token 未知';
  return `Token ${total}`;
}

function buildHistory(source: ChatMessage[]) {
  const history: Array<{ content: string; role: 'assistant' | 'user' }> = [];
  let pendingUser: null | string = null;
  for (const message of source) {
    if (message.role === 'user') {
      pendingUser = message.content;
      continue;
    }
    if (pendingUser !== null && (message.status === 'done' || message.status === 'stopped') && message.content) {
      history.push({ role: 'user', content: pendingUser }, { role: 'assistant', content: message.content });
      pendingUser = null;
    }
  }
  return history;
}

function onInput() {
  const element = inputEl.value;
  if (!element) return;
  element.style.height = 'auto';
  element.style.height = `${Math.min(element.scrollHeight, 200)}px`;
}

function resetInputHeight() {
  if (inputEl.value) inputEl.value.style.height = '';
}

function onKeydown(event: KeyboardEvent) {
  if (event.key !== 'Enter' || event.shiftKey) return;
  if (event.isComposing || (event as KeyboardEvent & { keyCode?: number }).keyCode === 229) return;
  event.preventDefault();
  void send();
}

function processSseBlock(block: string, message: ChatMessage) {
  const lines = block.split(/\r?\n/);
  const eventLine = lines.find((line) => line.startsWith('event:'));
  const dataLines = lines.filter((line) => line.startsWith('data:')).map((line) => line.slice(5).trimStart());
  if (dataLines.length === 0) return;
  let payload: any;
  try {
    payload = JSON.parse(dataLines.join('\n'));
  } catch {
    return;
  }
  const event = eventLine ? eventLine.slice(6).trim() : 'message';
  if (event === 'start') {
    if (typeof payload.callId === 'string') message.callId = payload.callId;
    schedulePersist();
  } else if (event === 'text_delta') {
    if (typeof payload.delta === 'string') message.content += payload.delta;
    schedulePersist();
    void scrollToBottom();
  } else if (event === 'reasoning_delta') {
    if (typeof payload.delta === 'string') message.reasoning = `${message.reasoning ?? ''}${payload.delta}`;
    schedulePersist();
  } else if (event === 'response') {
    if (typeof payload.durationMs === 'number') message.durationMs = payload.durationMs;
    if (payload.usage) message.usage = payload.usage;
    schedulePersist();
  } else if (event === 'done') {
    if (typeof payload.callId === 'string') message.callId = payload.callId;
    message.status = 'done';
    schedulePersist();
  } else if (event === 'error') {
    message.status = 'error';
    message.error = payload.message || payload.code || '模型调用失败';
    message.errorCode = payload.code;
    schedulePersist();
  }
}

async function readSse(stream: ReadableStream<Uint8Array>, message: ChatMessage) {
  const reader = stream.getReader();
  const decoder = new TextDecoder();
  let buffer = '';
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      buffer += decoder.decode(value, { stream: true });
      while (true) {
        const lf = buffer.indexOf('\n\n');
        const crlf = buffer.indexOf('\r\n\r\n');
        const index = lf === -1 ? crlf : crlf === -1 ? lf : Math.min(lf, crlf);
        if (index === -1) break;
        const length = index === crlf && crlf !== lf ? 4 : 2;
        const block = buffer.slice(0, index);
        buffer = buffer.slice(index + length);
        processSseBlock(block, message);
      }
    }
    if (buffer.trim()) processSseBlock(buffer, message);
  } finally {
    reader.releaseLock();
  }
}

async function send() {
  if (streaming.value || modelsLoading.value) return;
  const option = selectedOption.value;
  if (!option) {
    modelsError.value = '还没有可用模型，请先到模型页配置模型源并拉取模型清单。';
    return;
  }
  const text = inputText.value.trim();
  if (!text) return;
  const conversation = ensureActiveConversation();
  const history = buildHistory(conversation.messages);
  const now = Date.now();
  const userMessage: ChatMessage = { id: newId('msg'), role: 'user', content: text, status: 'done', createdAt: now };
  const assistantMessage: ChatMessage = {
    id: newId('msg'), role: 'assistant', content: '', status: 'streaming', createdAt: now + 1,
    model: option.modelId, providerId: option.providerId,
  };
  if (conversation.title === '新对话') setConversationTitle(conversation, text);
  conversation.messages.push(userMessage, assistantMessage);
  const streamingMessage = conversation.messages[conversation.messages.length - 1]!;
  conversation.updatedAt = now;
  inputText.value = '';
  resetInputHeight();
  persistState();
  void scrollToBottom();

  const requestMessages = [...history, { role: 'user', content: text }];
  streaming.value = true;
  streamingMessageId.value = streamingMessage.id;
  stopRequested = false;
  const controller = new AbortController();
  abortController = controller;
  const headers: Record<string, string> = {
    Accept: 'text/event-stream',
    'Content-Type': 'application/json',
    'X-Aether-Caller': 'vben-chat',
    'X-Aether-Feature': 'chat',
    'X-Aether-Session-Id': conversation.id,
  };
  if (accessStore.accessToken) headers.Authorization = `Bearer ${accessStore.accessToken}`;
  try {
    const response = await fetch(`/api/v1/models/chat?provider=${encodeURIComponent(option.providerId)}`, {
      method: 'POST',
      headers,
      signal: controller.signal,
      body: JSON.stringify({ model: option.modelId, messages: requestMessages, stream: true }),
    });
    if (!response.ok) {
      let body: any = null;
      try {
        body = await response.json();
      } catch {
        body = null;
      }
      throw new Error(body?.error?.message || body?.message || `HTTP ${response.status}`);
    }
    if (!response.body) throw new Error('模型响应为空');
    await readSse(response.body, streamingMessage);
    if (streamingMessage.status === 'streaming') {
      if (streamingMessage.content || streamingMessage.reasoning) streamingMessage.status = 'done';
      else {
        streamingMessage.status = 'error';
        streamingMessage.error = '连接结束但未收到模型响应';
      }
    }
  } catch (error) {
    if (controller.signal.aborted || stopRequested) {
      streamingMessage.status = 'stopped';
    } else {
      streamingMessage.status = 'error';
      streamingMessage.error = error instanceof Error ? error.message : String(error);
    }
  } finally {
    if (streamingMessageId.value === streamingMessage.id) {
      streaming.value = false;
      streamingMessageId.value = null;
      abortController = null;
      stopRequested = false;
    }
    conversation.updatedAt = Date.now();
    persistState();
    void scrollToBottom();
  }
}

function stop() {
  stopRequested = true;
  const message = messages.value.find((item) => item.id === streamingMessageId.value);
  if (message?.callId) {
    void cancelModelCall(message.callId).catch(() => {});
  }
  abortController?.abort();
}

function goModels() {
  void router.push('/models');
}

onMounted(async () => {
  restoreState();
  await loadModels();
  await nextTick();
  await scrollToBottom();
  inputEl.value?.focus();
});

onBeforeUnmount(() => {
  if (persistTimer) clearTimeout(persistTimer);
  if (streamingMessageId.value) {
    const message = conversations.value
      .flatMap((conversation) => conversation.messages)
      .find((item) => item.id === streamingMessageId.value);
    if (message?.callId) void cancelModelCall(message.callId).catch(() => {});
  }
  abortController?.abort();
  persistState();
});
</script>

<template>
  <Page
    title="聊天"
    description="Chat Lite 体验预览 · 多轮纯文本对话 · 历史保存在当前浏览器 · 模型在输入区右下角选择"
    auto-content-height
    content-class="p-0"
  >
    <div class="flex h-full min-h-0 overflow-hidden">
      <aside class="hidden h-full w-60 shrink-0 flex-col border-r border-border bg-card md:flex">
        <div class="border-b border-border p-3">
          <button
            type="button"
            class="h-9 w-full rounded-md bg-primary px-3 text-sm font-medium text-primary-foreground transition-opacity hover:opacity-90 disabled:cursor-not-allowed disabled:opacity-50"
            :disabled="streaming"
            @click="newConversationWithFocus"
          >
            ＋ 新对话
          </button>
        </div>
        <div class="min-h-0 flex-1 overflow-y-auto p-2">
          <div
            v-for="conversation in sortedConversations"
            :key="conversation.id"
            class="mb-1 flex items-center gap-1 rounded-md px-1"
            :class="conversation.id === activeId ? 'bg-background-deep' : 'hover:bg-background-deep/70'"
          >
            <button
              type="button"
              class="min-w-0 flex-1 truncate rounded px-2 py-2 text-left text-sm"
              :class="conversation.id === activeId ? 'font-medium text-primary' : 'text-foreground'"
              :title="conversation.title"
              :disabled="streaming"
              @click="selectConversation(conversation.id)"
            >
              {{ conversation.title }}
            </button>
            <button
              type="button"
              class="flex h-7 w-7 shrink-0 items-center justify-center rounded text-muted-foreground hover:bg-red-500/10 hover:text-red-500 disabled:opacity-40"
              title="删除对话"
              aria-label="删除对话"
              :disabled="streaming"
              @click="deleteConversation(conversation.id)"
            >
              ×
            </button>
          </div>
        </div>
        <div class="border-t border-border px-3 py-2 text-[11px] text-muted-foreground">
          本地聊天预览；不是云端账号同步。
        </div>
      </aside>

      <section class="flex h-full min-w-0 flex-1 flex-col">
        <div class="flex shrink-0 flex-wrap items-center justify-between gap-2 border-b border-border bg-card px-4 py-2">
          <div class="flex min-w-0 items-center gap-2">
            <button
              type="button"
              class="h-8 rounded-md border border-border bg-background-deep px-2 text-xs text-foreground md:hidden"
              :disabled="streaming"
              @click="newConversationWithFocus"
            >
              新对话
            </button>
            <div class="truncate text-sm font-medium text-foreground">{{ activeConversation?.title || '新对话' }}</div>
          </div>
          <button
            type="button"
            class="h-8 rounded-md border border-border bg-background-deep px-3 text-xs text-foreground transition-colors hover:border-primary/50 hover:text-primary disabled:opacity-50"
            :disabled="modelsLoading"
            @click="loadModels"
          >
            {{ modelsLoading ? '模型读取中…' : '刷新模型' }}
          </button>
        </div>

        <div v-if="modelsError && !modelsLoading" class="mx-4 mt-3 rounded-md border border-amber-500/40 bg-amber-500/10 px-3 py-2 text-sm text-foreground" role="alert">
          {{ modelsError }}
          <button type="button" class="ml-2 font-medium text-primary underline-offset-2 hover:underline" @click="goModels">去模型页配置</button>
        </div>

        <div ref="messagesEl" class="min-h-0 flex-1 overflow-y-auto px-4 py-5 sm:px-6">
          <div v-if="messages.length === 0" class="mx-auto flex h-full max-w-2xl flex-col items-center justify-center text-center">
            <div class="flex h-14 w-14 items-center justify-center rounded-2xl border border-border bg-background-deep text-2xl font-semibold text-primary">太</div>
            <h2 class="mt-4 text-xl font-semibold text-foreground">开始和太衍聊天</h2>
            <p class="mt-2 max-w-lg text-sm leading-6 text-muted-foreground">
              纯文本多轮对话预览。先在模型页配置 OpenAI 兼容模型源，或在输入区右下角选择已拉取的模型。
              本版本不包含工具调用、ReAct、DAG、长期记忆和上下文压缩。
            </p>
            <button
              v-if="modelOptions.length === 0 && !modelsLoading"
              type="button"
              class="mt-4 h-9 rounded-md bg-primary px-4 text-sm font-medium text-primary-foreground"
              @click="goModels"
            >
              去配置模型
            </button>
          </div>

          <div v-else class="mx-auto flex max-w-4xl flex-col gap-5">
            <div
              v-for="message in messages"
              :key="message.id"
              class="flex gap-2"
              :class="message.role === 'user' ? 'justify-end' : 'justify-start'"
              :data-message-role="message.role"
              :aria-label="message.role === 'user' ? '用户消息' : 'AI 消息'"
            >
              <template v-if="message.role === 'assistant'">
                <div class="flex h-8 w-8 shrink-0 items-center justify-center rounded-full border border-border bg-background-deep text-[11px] font-semibold text-primary" aria-label="AI 头像">
                  AI
                </div>
                <div class="min-w-0 max-w-[82%]">
                  <div
                    class="rounded-2xl rounded-tl-md border px-4 py-3 text-sm leading-6"
                    :class="message.status === 'error' ? 'border-red-500/40 bg-red-500/5 text-foreground' : 'border-border bg-card text-foreground'"
                  >
                    <details v-if="message.reasoning" class="mb-2 rounded-md border border-border bg-background-deep px-3 py-2 text-xs text-muted-foreground">
                      <summary class="cursor-pointer select-none">思考过程</summary>
                      <pre class="mt-2 max-h-60 overflow-auto whitespace-pre-wrap break-words">{{ message.reasoning }}</pre>
                    </details>
                    <ChatMessageContent v-if="message.content" :content="message.content" />
                    <div v-else-if="message.status === 'streaming'" class="animate-pulse text-muted-foreground">正在思考…</div>
                    <div v-else-if="message.status === 'stopped'" class="text-muted-foreground">已停止生成。</div>
                    <div
                      v-if="message.status === 'error'"
                      class="mt-2 rounded-md border border-red-500/30 bg-red-500/10 px-2 py-1.5 text-xs text-red-600 dark:text-red-400"
                      role="alert"
                    >
                      模型调用失败：{{ message.error || '未知错误' }}
                      <span v-if="message.errorCode">（{{ message.errorCode }}）</span>
                    </div>
                  </div>
                  <div class="mt-1 flex flex-wrap items-center gap-2 px-1 text-[11px] text-muted-foreground">
                    <span v-if="message.model" class="font-mono">{{ message.model }}</span>
                    <span v-if="message.durationMs !== undefined">{{ formatDuration(message.durationMs) }}</span>
                    <span v-if="message.usage">{{ formatUsage(message.usage) }}</span>
                    <span v-if="message.status === 'streaming'" class="text-amber-600 dark:text-amber-400">生成中…</span>
                    <span v-if="message.status === 'stopped'" class="text-muted-foreground">已停止</span>
                  </div>
                </div>
              </template>

              <template v-else>
                <div class="max-w-[82%] rounded-2xl rounded-tr-md bg-primary px-4 py-3 text-sm leading-6 text-primary-foreground">
                  <ChatMessageContent :content="message.content" />
                </div>
                <div class="flex h-8 w-8 shrink-0 items-center justify-center rounded-full border border-border bg-primary text-[11px] font-semibold text-primary-foreground" aria-label="用户头像">
                  我
                </div>
              </template>
            </div>
          </div>
        </div>

        <div class="shrink-0 border-t border-border bg-card p-3 sm:p-4">
          <div class="mx-auto max-w-4xl">
            <div v-if="modelsLoading" class="mb-2 text-xs text-muted-foreground">正在读取模型清单…</div>
            <div v-else-if="modelOptions.length === 0" class="mb-2 rounded-md border border-amber-500/40 bg-amber-500/10 px-3 py-2 text-xs text-foreground">
              还没有可用模型。
              <button type="button" class="font-medium text-primary underline-offset-2 hover:underline" @click="goModels">先去模型页添加并拉取模型</button>
            </div>
            <div class="flex items-end gap-2">
              <textarea
                ref="inputEl"
                v-model="inputText"
                rows="1"
                class="max-h-[200px] min-h-[46px] flex-1 resize-none rounded-xl border border-border bg-background px-3 py-2.5 text-sm text-foreground outline-none focus:border-primary disabled:opacity-60"
                placeholder="给太衍发消息… Enter 发送，Shift+Enter 换行"
                aria-label="聊天输入"
                :disabled="streaming"
                @input="onInput"
                @keydown="onKeydown"
              ></textarea>
              <button
                v-if="streaming"
                type="button"
                class="h-[46px] rounded-xl border border-border bg-background-deep px-4 text-sm font-medium text-foreground hover:border-red-500/50 hover:text-red-500"
                @click="stop"
              >
                停止生成
              </button>
              <button
                v-else
                type="button"
                class="h-[46px] rounded-xl bg-primary px-4 text-sm font-medium text-primary-foreground transition-opacity hover:opacity-90 disabled:cursor-not-allowed disabled:opacity-40"
                :disabled="!inputText.trim() || !selectedOption || modelsLoading"
                aria-label="发送消息"
                @click="send"
              >
                发送
              </button>
            </div>
            <div class="mt-2 flex flex-col gap-2 sm:flex-row sm:items-end sm:justify-between">
              <div class="text-[11px] leading-5 text-muted-foreground">
                Enter 发送 · Shift+Enter 换行 · 历史保存在当前浏览器 · 纯文本多轮对话
              </div>
              <div class="flex flex-col items-end gap-1">
                <div class="flex items-center gap-2">
                  <label for="chat-model-select" class="text-xs text-muted-foreground">模型</label>
                  <select
                    id="chat-model-select"
                    :value="selectedKey"
                    class="h-8 max-w-[260px] rounded-md border border-border bg-background px-2 text-xs text-foreground outline-none focus:border-primary disabled:opacity-50"
                    aria-label="选择模型"
                    :disabled="streaming || modelsLoading || modelOptions.length === 0"
                    @change="onModelChange"
                  >
                    <option v-if="modelOptions.length === 0" value="">暂无可用模型</option>
                    <optgroup
                      v-for="provider in providersWithModels"
                      :key="provider.id"
                      :label="provider.displayName"
                    >
                      <option
                        v-for="model in provider.models"
                        :key="`${provider.id}::${model.id}`"
                        :value="`${provider.id}::${model.id}`"
                      >
                        {{ model.id }}
                      </option>
                    </optgroup>
                  </select>
                </div>
                <div v-if="selectedOption" class="text-[11px] text-muted-foreground">
                  {{ selectedOption.providerName }} / {{ selectedOption.modelId }} · {{ selectedMeta }}
                </div>
              </div>
            </div>
          </div>
        </div>
      </section>
    </div>
  </Page>
</template>
