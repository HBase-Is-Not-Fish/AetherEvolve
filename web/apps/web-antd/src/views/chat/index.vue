<script lang="ts" setup>
import type {
  ChatAttachment,
  ChatMessagePatch,
  ChatConversationDetail,
  ChatConversationSummary,
  ServerChatMessage,
} from '#/api/aether/chat';
import type { ModelCapabilityView, ModelsOverview } from '#/api/aether/models';

import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';

import { Page } from '@vben/common-ui';
import { useAccessStore } from '@vben/stores';

import {
  appendChatTurn,
  createChatConversation,
  deleteChatConversation,
  getChatConversation,
  listChatConversations,
  patchChatMessage,
} from '#/api/aether/chat';
import {
  cancelModelCall,
  formatContextLength,
  getModelsOverview,
} from '#/api/aether/models';
import ChatMessageContent from './components/ChatMessageContent.vue';

defineOptions({ name: 'AetherChatPage' });

interface ModelOption {
  auto?: boolean;
  key: string;
  model: ModelCapabilityView;
  modelId: string;
  providerId: string;
  providerName: string;
}

interface OpenAiTextPart {
  text: string;
  type: 'text';
}

interface OpenAiImagePart {
  image_url: { url: string };
  type: 'image_url';
}

interface OpenAiChatMessage {
  content: OpenAiTextPart[] | OpenAiImagePart[] | string | Array<OpenAiImagePart | OpenAiTextPart>;
  role: 'assistant' | 'user';
}

interface PendingAttachment extends ChatAttachment {
  key: string;
}

interface TrimResult {
  estimatedTokens: number;
  messages: OpenAiChatMessage[];
  omittedMessages: number;
  overLimit: boolean;
}

const ACTIVE_KEY = 'aether.chat.active.v2';
const MODEL_KEY = 'aether.chat.model.v2';
const AUTO_KEY = '__auto__';
const MAX_IMAGES = 6;
const MAX_IMAGE_DIMENSION = 1600;
const MAX_IMAGE_DATA_URL_LENGTH = 6_600_000;
const MAX_ORIGINAL_IMAGE_BYTES = 2 * 1024 * 1024;
const IMAGE_TOKEN_ESTIMATE = 1024;
const MESSAGE_OVERHEAD_TOKENS = 8;
const ACCEPTED_IMAGE_TYPES = new Set(['image/gif', 'image/jpeg', 'image/png', 'image/webp']);
const ACCEPT_IMAGE_ATTRIBUTE = 'image/png,image/jpeg,image/webp,image/gif';

const accessStore = useAccessStore();
const router = useRouter();

function readStored(key: string) {
  try {
    return localStorage.getItem(key) ?? '';
  } catch {
    return '';
  }
}

function writeStored(key: string, value: string) {
  try {
    if (value) localStorage.setItem(key, value);
    else localStorage.removeItem(key);
  } catch {
    // Local storage only keeps UI preferences now; chat history lives on the server.
  }
}

function newId(prefix: string) {
  const random = globalThis.crypto?.randomUUID?.() ?? `${Date.now()}-${Math.random().toString(16).slice(2)}`;
  return `${prefix}-${random}`;
}

const overview = ref<ModelsOverview | null>(null);
const modelsLoading = ref(true);
const modelsError = ref('');
const selectedKey = ref(readStored(MODEL_KEY));
const conversations = ref<ChatConversationSummary[]>([]);
const conversationsLoading = ref(false);
const conversationLoading = ref(false);
const activeId = ref('');
const activeDetail = ref<ChatConversationDetail | null>(null);
const historyError = ref('');
const composerError = ref('');
const attachmentError = ref('');
const persistenceError = ref('');
const contextNotice = ref('');
const inputText = ref('');
const pendingAttachments = ref<PendingAttachment[]>([]);
const processingImages = ref(false);
const dragActive = ref(false);
const streaming = ref(false);
const streamingMessageId = ref<null | string>(null);
const messagesEl = ref<HTMLElement>();
const inputEl = ref<HTMLTextAreaElement>();
const fileInputEl = ref<HTMLInputElement>();
let dragDepth = 0;
let abortController: AbortController | null = null;
let stopRequested = false;

let activeSyncConversationId = '';
let activeSyncMessageId = '';
let syncTimer: ReturnType<typeof setTimeout> | undefined;
let syncChain: Promise<void> = Promise.resolve();

const activeConversation = computed(() => activeDetail.value);
const messages = computed(() => activeDetail.value?.messages ?? []);
const sortedConversations = computed(() => [...conversations.value].sort((left, right) => right.updatedAt.localeCompare(left.updatedAt)));
const enabledProviders = computed(() => (overview.value?.providers ?? []).filter((provider) => provider.enabled));
const selectedProviders = computed(() =>
  enabledProviders.value
    .map((provider) => ({
      ...provider,
      models: (provider.models ?? []).filter((model) => model.selected),
    }))
    .filter((provider) => provider.models.length > 0),
);
const modelOptions = computed<ModelOption[]>(() => {
  const options: ModelOption[] = [];
  for (const provider of selectedProviders.value) {
    for (const model of provider.models) {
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
const autoFallbackOption = computed(() => modelOptions.value[0] ?? null);
const selectedOption = computed<ModelOption | null>(() => {
  if (selectedKey.value === AUTO_KEY) {
    const fallback = autoFallbackOption.value;
    return fallback ? { ...fallback, key: AUTO_KEY, auto: true } : null;
  }
  return modelOptions.value.find((option) => option.key === selectedKey.value) ?? null;
});
const selectedMeta = computed(() => {
  const option = selectedOption.value;
  if (!option) return '';
  if (option.auto) {
    return `默认目标 ${option.providerName} / ${option.modelId} · 简单任务取成本星最低，复杂任务取性能星最高；手选具体模型即锁定该模型`;
  }
  return `输入上限 ${formatContextLength(option.model.contextLength)} · ${option.model.multimodal ? '支持图片输入' : '文本输入'}`;
});
function selectedOptionLabel() {
  const option = selectedOption.value;
  if (!option) return '';
  return option.auto ? 'Auto · 自动路由' : `${option.providerName} / ${option.modelId}`;
}

function summaryOfDetail(detail: ChatConversationDetail): ChatConversationSummary {
  return {
    id: detail.id,
    userId: detail.userId,
    title: detail.title,
    createdAt: detail.createdAt,
    updatedAt: detail.updatedAt,
    messageCount: detail.messageCount,
    lastMessagePreview: '（空消息）',
  };
}

function upsertSummary(summary: ChatConversationSummary) {
  const index = conversations.value.findIndex((item) => item.id === summary.id);
  if (index === -1) conversations.value = [summary, ...conversations.value];
  else conversations.value.splice(index, 1, summary);
}

function normalizeLoadedMessage(message: ServerChatMessage): ServerChatMessage {
  if (message.status !== 'streaming') return message;
  const hasText = Boolean(message.content || message.reasoning);
  if (hasText) {
    return {
      ...message,
      status: 'stopped',
      error: null,
      errorCode: null,
    };
  }
  return {
    ...message,
    status: 'error',
    error: message.error || '上次生成被中断（页面关闭或服务重启），回复可能不完整，可重新发送。',
    errorCode: message.errorCode || 'CHAT_STREAM_INTERRUPTED',
  };
}

async function refreshConversations() {
  conversationsLoading.value = true;
  try {
    const result = await listChatConversations();
    conversations.value = result.conversations ?? [];
    historyError.value = '';
  } catch (error) {
    historyError.value = `读取服务器历史失败：${error instanceof Error ? error.message : String(error)}`;
  } finally {
    conversationsLoading.value = false;
  }
}

async function openConversation(id: string, remember = true) {
  if (streaming.value) return;
  conversationLoading.value = true;
  historyError.value = '';
  try {
    const result = await getChatConversation(id);
    activeId.value = id;
    activeDetail.value = {
      ...result.conversation,
      messages: (result.conversation.messages ?? []).map(normalizeLoadedMessage),
    };
    inputText.value = '';
    pendingAttachments.value = [];
    composerError.value = '';
    attachmentError.value = '';
    contextNotice.value = '';
    resetInputHeight();
    if (remember) writeStored(ACTIVE_KEY, id);
    await nextTick();
    await scrollToBottom();
  } catch (error) {
    historyError.value = `读取对话失败：${error instanceof Error ? error.message : String(error)}`;
    await refreshConversations();
    if (!conversations.value.some((item) => item.id === activeId.value)) {
      activeId.value = '';
      activeDetail.value = null;
      writeStored(ACTIVE_KEY, '');
    }
  } finally {
    conversationLoading.value = false;
  }
}

async function restoreActiveConversation() {
  await refreshConversations();
  if (conversations.value.length === 0) {
    activeId.value = '';
    activeDetail.value = null;
    writeStored(ACTIVE_KEY, '');
    return;
  }
  const saved = readStored(ACTIVE_KEY);
  const target = conversations.value.find((item) => item.id === saved) ?? sortedConversations.value[0];
  if (target) await openConversation(target.id, true);
}

async function loadModels() {
  modelsLoading.value = true;
  modelsError.value = '';
  try {
    const data = await getModelsOverview();
    overview.value = data;
    if (selectedKey.value === AUTO_KEY) {
      if (modelOptions.value.length === 0) {
        selectedKey.value = '';
        writeStored(MODEL_KEY, '');
      }
    } else if (!modelOptions.value.some((option) => option.key === selectedKey.value)) {
      selectedKey.value = modelOptions.value.length > 0 ? AUTO_KEY : '';
      writeStored(MODEL_KEY, selectedKey.value);
    }
  } catch (error) {
    modelsError.value = error instanceof Error ? error.message : String(error);
  } finally {
    modelsLoading.value = false;
  }
}

function onModelChange(event: Event) {
  selectedKey.value = (event.target as HTMLSelectElement).value;
  writeStored(MODEL_KEY, selectedKey.value);
}

function newConversationWithFocus() {
  if (streaming.value || conversationLoading.value) return;
  if (activeId.value) {
    activeId.value = '';
    activeDetail.value = null;
    writeStored(ACTIVE_KEY, '');
  }
  inputText.value = '';
  pendingAttachments.value = [];
  composerError.value = '';
  attachmentError.value = '';
  contextNotice.value = '';
  resetInputHeight();
  void nextTick(() => inputEl.value?.focus());
}

function selectConversation(id: string) {
  if (streaming.value || conversationLoading.value || id === activeId.value) return;
  void openConversation(id);
}

async function deleteConversation(id: string) {
  if (streaming.value || conversationLoading.value) return;
  const target = conversations.value.find((item) => item.id === id);
  if (!target) return;
  if (!window.confirm('删除这个对话？此操作会从服务器永久删除，无法恢复。')) return;
  historyError.value = '';
  try {
    await deleteChatConversation(id);
    conversations.value = conversations.value.filter((item) => item.id !== id);
    if (activeId.value === id) {
      const next = sortedConversations.value[0];
      if (next) {
        await openConversation(next.id, true);
      } else {
        activeId.value = '';
        activeDetail.value = null;
        inputText.value = '';
        pendingAttachments.value = [];
        contextNotice.value = '';
        writeStored(ACTIVE_KEY, '');
      }
    }
  } catch (error) {
    historyError.value = `删除对话失败：${error instanceof Error ? error.message : String(error)}`;
  }
}

async function scrollToBottom() {
  await nextTick();
  const element = messagesEl.value;
  if (element) element.scrollTop = element.scrollHeight;
}

function formatDuration(ms?: null | number) {
  if (typeof ms !== 'number' || !Number.isFinite(ms)) return '';
  if (ms < 1000) return `${ms} ms`;
  return `${(ms / 1000).toFixed(1)} s`;
}

function formatUsage(usage?: Record<string, any> | null) {
  if (!usage) return '';
  const total =
    usage.totalTokens
    ?? (typeof usage.promptTokens === 'number' && typeof usage.completionTokens === 'number'
      ? usage.promptTokens + usage.completionTokens
      : null);
  if (typeof total !== 'number') return 'Token 未知';
  return `Token ${total}`;
}

function formatTokenCount(value: number) {
  if (value >= 1000) {
    const thousands = value / 1000;
    return `${thousands >= 100 ? Math.round(thousands) : thousands.toFixed(1).replace(/\.0$/, '')}K`;
  }
  return String(value);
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

function insertTextAtCursor(text: string) {
  const element = inputEl.value;
  if (!element) {
    inputText.value += text;
    return;
  }
  const start = element.selectionStart ?? inputText.value.length;
  const end = element.selectionEnd ?? start;
  inputText.value = `${inputText.value.slice(0, start)}${text}${inputText.value.slice(end)}`;
  void nextTick(() => {
    element.selectionStart = start + text.length;
    element.selectionEnd = start + text.length;
    element.focus();
    onInput();
  });
}

function normalizedImageMime(file: File) {
  if (file.type) {
    const mime = file.type.toLowerCase();
    return mime === 'image/jpg' ? 'image/jpeg' : mime;
  }
  const extension = file.name.toLowerCase().split('.').pop() ?? '';
  if (extension === 'png') return 'image/png';
  if (extension === 'jpg' || extension === 'jpeg') return 'image/jpeg';
  if (extension === 'webp') return 'image/webp';
  if (extension === 'gif') return 'image/gif';
  return '';
}

function safeImageName(file: File) {
  const base = (file.name || '').split(/[\\/]/).pop()?.trim() ?? '';
  return base || `粘贴图片-${Date.now()}`;
}

function readAsDataUrl(file: Blob) {
  return new Promise<string>((resolve, reject) => {
    const reader = new FileReader();
    reader.onerror = () => reject(new Error('读取图片失败'));
    reader.onload = () => resolve(String(reader.result ?? ''));
    reader.readAsDataURL(file);
  });
}

function loadImageElement(file: File) {
  return new Promise<{ image: HTMLImageElement; url: string }>((resolve, reject) => {
    const url = URL.createObjectURL(file);
    const image = new Image();
    image.decoding = 'async';
    image.onerror = () => {
      URL.revokeObjectURL(url);
      reject(new Error('浏览器无法读取这张图片'));
    };
    image.onload = () => resolve({ image, url });
    image.src = url;
  });
}

async function imageFileToAttachment(file: File): Promise<ChatAttachment> {
  const mime = normalizedImageMime(file);
  if (!ACCEPTED_IMAGE_TYPES.has(mime)) {
    throw new Error('仅支持 PNG / JPEG / WebP / GIF 图片');
  }
  const name = safeImageName(file);
  const { image, url } = await loadImageElement(file);
  try {
    const width = image.naturalWidth;
    const height = image.naturalHeight;
    if (!width || !height) throw new Error('图片尺寸无效');
    if (width <= MAX_IMAGE_DIMENSION && height <= MAX_IMAGE_DIMENSION && file.size <= MAX_ORIGINAL_IMAGE_BYTES) {
      const dataUrl = await readAsDataUrl(file);
      if (dataUrl.length <= MAX_IMAGE_DATA_URL_LENGTH) return { name, mimeType: mime, dataUrl };
    }

    const scale = Math.min(1, MAX_IMAGE_DIMENSION / Math.max(width, height));
    let canvasWidth = Math.max(1, Math.round(width * scale));
    let canvasHeight = Math.max(1, Math.round(height * scale));
    const canvas = document.createElement('canvas');
    const context = canvas.getContext('2d');
    if (!context) throw new Error('浏览器不支持图片压缩');
    let quality = 0.86;
    for (let attempt = 0; attempt < 7; attempt += 1) {
      canvas.width = canvasWidth;
      canvas.height = canvasHeight;
      context.fillStyle = '#ffffff';
      context.fillRect(0, 0, canvasWidth, canvasHeight);
      context.drawImage(image, 0, 0, canvasWidth, canvasHeight);
      const dataUrl = canvas.toDataURL('image/jpeg', quality);
      if (dataUrl.length <= MAX_IMAGE_DATA_URL_LENGTH) {
        const extensionChanged = name.replace(/\.(?:gif|jpe?g|png|webp)$/i, '');
        return { name: `${extensionChanged || name}.jpg`, mimeType: 'image/jpeg', dataUrl };
      }
      if (quality > 0.62) {
        quality -= 0.08;
      } else if (canvasWidth > 480) {
        canvasWidth = Math.round(canvasWidth * 0.8);
        canvasHeight = Math.round(canvasHeight * 0.8);
        quality = 0.76;
      } else {
        break;
      }
    }
    throw new Error('图片压缩后仍然过大，请选择较小的图片');
  } finally {
    URL.revokeObjectURL(url);
  }
}

async function addImageFiles(candidates: File[]) {
  if (streaming.value) {
    composerError.value = '正在生成回复，请等待结束后再添加图片。';
    return;
  }
  if (processingImages.value) {
    composerError.value = '上一批图片还在处理中，请稍候再添加。';
    return;
  }
  const images = candidates.filter((file) => ACCEPTED_IMAGE_TYPES.has(normalizedImageMime(file)));
  if (images.length === 0) {
    composerError.value = '仅支持 PNG / JPEG / WebP / GIF 图片。';
    return;
  }
  const remaining = MAX_IMAGES - pendingAttachments.value.length;
  if (remaining <= 0) {
    composerError.value = `每条消息最多添加 ${MAX_IMAGES} 张图片；请先移除一些。`;
    return;
  }
  if (images.length > remaining) {
    composerError.value = `每条消息最多添加 ${MAX_IMAGES} 张图片，已忽略多出的 ${images.length - remaining} 张。`;
  } else {
    composerError.value = '';
  }
  attachmentError.value = '';
  processingImages.value = true;
  try {
    for (const file of images.slice(0, remaining)) {
      try {
        const attachment = await imageFileToAttachment(file);
        pendingAttachments.value.push({ ...attachment, key: newId('attachment') });
      } catch (error) {
        attachmentError.value = `图片「${file.name || '未命名'}」添加失败：${error instanceof Error ? error.message : String(error)}`;
      }
    }
  } finally {
    processingImages.value = false;
    await nextTick();
    onInput();
  }
}

function onFileSelection(event: Event) {
  const input = event.target as HTMLInputElement;
  const files = Array.from(input.files ?? []);
  input.value = '';
  if (files.length > 0) void addImageFiles(files);
}

function removeAttachment(index: number) {
  if (streaming.value) return;
  pendingAttachments.value.splice(index, 1);
  attachmentError.value = '';
}

function openFilePicker() {
  if (streaming.value || processingImages.value || pendingAttachments.value.length >= MAX_IMAGES) return;
  fileInputEl.value?.click();
}

function hasDraggedFiles(event: DragEvent) {
  return Array.from(event.dataTransfer?.types ?? []).includes('Files');
}

function onDragEnter(event: DragEvent) {
  if (!hasDraggedFiles(event)) return;
  event.preventDefault();
  dragDepth += 1;
  dragActive.value = true;
}

function onDragOver(event: DragEvent) {
  if (!hasDraggedFiles(event)) return;
  event.preventDefault();
  if (event.dataTransfer) event.dataTransfer.dropEffect = 'copy';
  dragActive.value = true;
}

function onDragLeave(event: DragEvent) {
  if (!dragActive.value) return;
  event.preventDefault();
  dragDepth = Math.max(0, dragDepth - 1);
  if (dragDepth === 0) dragActive.value = false;
}

function onDrop(event: DragEvent) {
  if (!hasDraggedFiles(event)) return;
  event.preventDefault();
  dragDepth = 0;
  dragActive.value = false;
  const files = Array.from(event.dataTransfer?.files ?? []);
  if (files.length > 0) void addImageFiles(files);
}

function onPaste(event: ClipboardEvent) {
  if (streaming.value) return;
  const files: File[] = [];
  for (const item of Array.from(event.clipboardData?.items ?? [])) {
    if (item.kind !== 'file' || !item.type.startsWith('image/')) continue;
    const file = item.getAsFile();
    if (file) files.push(file);
  }
  if (files.length === 0) return;
  event.preventDefault();
  const pastedText = event.clipboardData?.getData('text/plain') ?? '';
  void addImageFiles(files);
  if (pastedText) insertTextAtCursor(pastedText);
}

function userMessageContent(text: string, attachments: ChatAttachment[]): OpenAiChatMessage['content'] {
  if (attachments.length === 0) return text;
  const parts: Array<OpenAiImagePart | OpenAiTextPart> = [];
  if (text) parts.push({ type: 'text', text });
  for (const attachment of attachments) {
    parts.push({ type: 'image_url', image_url: { url: attachment.dataUrl } });
  }
  return parts;
}

function userMessageForModel(text: string, attachments: ChatAttachment[]): OpenAiChatMessage {
  return { role: 'user', content: userMessageContent(text, attachments) };
}

function buildRequestHistory(source: ServerChatMessage[]): OpenAiChatMessage[] {
  const history: OpenAiChatMessage[] = [];
  let pendingUser: null | ServerChatMessage = null;
  for (const message of source) {
    if (message.role === 'user') {
      pendingUser = message;
      continue;
    }
    if (pendingUser && (message.status === 'done' || message.status === 'stopped') && message.content) {
      history.push(userMessageForModel(pendingUser.content, pendingUser.attachments ?? []));
      history.push({ role: 'assistant', content: message.content });
      pendingUser = null;
    }
  }
  return history;
}

function estimateTextTokens(text: string) {
  let cjk = 0;
  let other = 0;
  for (const character of text) {
    const code = character.codePointAt(0) ?? 0;
    if (
      (code >= 0x2e80 && code <= 0x9fff)
      || (code >= 0xf900 && code <= 0xfaff)
      || (code >= 0xff00 && code <= 0xffef)
    ) {
      cjk += 1;
    } else {
      other += 1;
    }
  }
  return cjk + Math.ceil(other / 4);
}

function estimateMessageTokens(message: OpenAiChatMessage) {
  let total = MESSAGE_OVERHEAD_TOKENS;
  if (typeof message.content === 'string') {
    total += estimateTextTokens(message.content);
    return total;
  }
  for (const part of message.content) {
    if (part.type === 'text') total += estimateTextTokens(part.text);
    else if (part.type === 'image_url') total += IMAGE_TOKEN_ESTIMATE;
  }
  return total;
}

function trimRequestHistory(history: OpenAiChatMessage[], current: OpenAiChatMessage, contextLimit: null | number): TrimResult {
  const currentTokens = estimateMessageTokens(current);
  let total = currentTokens + history.reduce((sum, message) => sum + estimateMessageTokens(message), 0);
  let omittedMessages = 0;
  if (typeof contextLimit === 'number' && contextLimit > 0) {
    while (total > contextLimit && history.length - omittedMessages >= 2) {
      total -= estimateMessageTokens(history[omittedMessages]!);
      total -= estimateMessageTokens(history[omittedMessages + 1]!);
      omittedMessages += 2;
    }
  }
  return {
    messages: [...history.slice(omittedMessages), current],
    omittedMessages,
    overLimit: typeof contextLimit === 'number' && contextLimit > 0 && total > contextLimit,
    estimatedTokens: total,
  };
}

function currentStreamingMessage() {
  return messages.value.find((message) => message.id === activeSyncMessageId) ?? null;
}

function buildSyncPatch(): ChatMessagePatch | null {
  const message = currentStreamingMessage();
  if (!message) return null;
  return {
    callId: message.callId ?? null,
    content: message.content,
    durationMs: message.durationMs ?? null,
    error: message.error ?? null,
    errorCode: message.errorCode ?? null,
    model: message.model ?? undefined,
    providerId: message.providerId ?? undefined,
    reasoning: message.reasoning ?? null,
    status: message.status,
    usage: message.usage ?? null,
  };
}

function enqueueSync(patch: ChatMessagePatch, final: boolean) {
  const conversationId = activeSyncConversationId;
  const messageId = activeSyncMessageId;
  syncChain = syncChain.then(async () => {
    try {
      const result = await patchChatMessage(conversationId, messageId, patch);
      if (final) {
        persistenceError.value = '';
        if (result?.conversation) upsertSummary(result.conversation);
      }
    } catch (error) {
      if (final) {
        persistenceError.value = `回复已在本地显示，但写入服务器历史失败：${error instanceof Error ? error.message : String(error)}`;
      }
    }
  });
  return syncChain;
}

function scheduleSync() {
  if (syncTimer) return;
  syncTimer = setTimeout(() => {
    syncTimer = undefined;
    const patch = buildSyncPatch();
    if (patch) void enqueueSync(patch, false);
  }, 700);
}

async function flushSync() {
  if (syncTimer) {
    clearTimeout(syncTimer);
    syncTimer = undefined;
  }
  const patch = buildSyncPatch();
  if (patch) await enqueueSync(patch, true);
  await syncChain;
}

function processSseBlock(block: string, message: ServerChatMessage) {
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
    scheduleSync();
  } else if (event === 'text_delta') {
    if (typeof payload.delta === 'string') message.content += payload.delta;
    scheduleSync();
    void scrollToBottom();
  } else if (event === 'reasoning_delta') {
    if (typeof payload.delta === 'string') message.reasoning = `${message.reasoning ?? ''}${payload.delta}`;
    scheduleSync();
  } else if (event === 'response') {
    if (typeof payload.durationMs === 'number') message.durationMs = payload.durationMs;
    if (payload.usage) message.usage = payload.usage;
    const routing = payload.routing;
    if (routing && typeof routing.selectedModel === 'string' && routing.selectedModel) {
      message.model = routing.selectedModel;
    }
    if (routing && typeof routing.selectedProviderId === 'string' && routing.selectedProviderId) {
      message.providerId = routing.selectedProviderId;
    }
    scheduleSync();
  } else if (event === 'done') {
    if (typeof payload.callId === 'string') message.callId = payload.callId;
    message.status = 'done';
    scheduleSync();
  } else if (event === 'error') {
    message.status = 'error';
    message.error = payload.message || payload.code || '模型调用失败';
    message.errorCode = payload.code;
    scheduleSync();
  }
}

async function readSse(stream: ReadableStream<Uint8Array>, message: ServerChatMessage) {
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
  if (streaming.value || modelsLoading.value || conversationLoading.value || processingImages.value) return;
  const option = selectedOption.value;
  if (!option) {
    modelsError.value = '还没有已加入聊天的模型，请先到模型页拉取并勾选需要的模型。';
    return;
  }
  const text = inputText.value.trim();
  const pending = pendingAttachments.value;
  const attachments: ChatAttachment[] = pending.map(({ name, mimeType, dataUrl }) => ({ name, mimeType, dataUrl }));
  if (!text && attachments.length === 0) return;
  if (attachments.length > 0 && !option.model.multimodal) {
    composerError.value = '当前模型未标记为支持图片输入。请在模型页为它开启“支持图片输入”，或切换支持图片的模型。';
    return;
  }

  const history = buildRequestHistory(messages.value);
  const currentMessage = userMessageForModel(text, attachments);
  const contextLimit = option.model.contextLength ?? null;
  const trimmed = trimRequestHistory(history, currentMessage, contextLimit);
  if (trimmed.overLimit) {
    composerError.value = `当前消息（含图片）估算约 ${formatTokenCount(trimmed.estimatedTokens)} tokens，超过模型 ${option.modelId} 的输入上限 ${formatContextLength(contextLimit)}。请缩短消息，或在模型页调高输入上下文上限。`;
    return;
  }

  modelsError.value = '';
  composerError.value = '';
  persistenceError.value = '';

  let conversationId = activeId.value;
  try {
    if (!activeDetail.value || !conversationId || activeDetail.value.id !== conversationId) {
      const created = await createChatConversation();
      conversationId = created.conversation.id;
      activeId.value = conversationId;
      activeDetail.value = {
        ...created.conversation,
        messages: [],
      };
      writeStored(ACTIVE_KEY, conversationId);
      upsertSummary(summaryOfDetail(activeDetail.value));
    }
  } catch (error) {
    composerError.value = `创建对话失败：${error instanceof Error ? error.message : String(error)}`;
    return;
  }

  const active = activeDetail.value;
  if (!active) return;
  let turn;
  try {
    turn = await appendChatTurn(conversationId, {
      attachments,
      content: text,
      model: option.modelId,
      providerId: option.providerId,
    });
  } catch (error) {
    composerError.value = `保存消息失败：${error instanceof Error ? error.message : String(error)}`;
    return;
  }

  inputText.value = '';
  pendingAttachments.value = [];
  attachmentError.value = '';
  resetInputHeight();
  active.messages.push(turn.userMessage, turn.assistantMessage);
  active.title = turn.conversation.title;
  active.updatedAt = turn.conversation.updatedAt;
  active.messageCount = turn.conversation.messageCount;
  upsertSummary(turn.conversation);
  const streamingMessage = active.messages[active.messages.length - 1]!;
  contextNotice.value = trimmed.omittedMessages > 0
    ? `为控制成本，已按约 ${formatContextLength(contextLimit)} 的输入上限省略 ${trimmed.omittedMessages} 条较早消息；本轮估算约 ${formatTokenCount(trimmed.estimatedTokens)} tokens。完整历史仍保存在服务器。`
    : '';
  streaming.value = true;
  streamingMessageId.value = streamingMessage.id;
  activeSyncConversationId = conversationId;
  activeSyncMessageId = streamingMessage.id;
  stopRequested = false;
  const controller = new AbortController();
  abortController = controller;
  void scrollToBottom();

  const headers: Record<string, string> = {
    Accept: 'text/event-stream',
    'Content-Type': 'application/json',
    'X-Aether-Caller': 'vben-chat',
    'X-Aether-Feature': 'chat',
    'X-Aether-Session-Id': conversationId,
  };
  if (accessStore.accessToken) headers.Authorization = `Bearer ${accessStore.accessToken}`;
  try {
    const response = await fetch(`/api/v1/models/chat?provider=${encodeURIComponent(option.providerId)}`, {
      method: 'POST',
      headers,
      signal: controller.signal,
      body: JSON.stringify({ model: option.modelId, messages: trimmed.messages, stream: true, ...(option.auto ? { routing: 'auto' } : {}) }),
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
    if (stopRequested || controller.signal.aborted) {
      streamingMessage.status = 'stopped';
      streamingMessage.error = null;
      streamingMessage.errorCode = null;
    } else if (streamingMessage.status === 'streaming') {
      if (streamingMessage.content || streamingMessage.reasoning) {
        streamingMessage.status = 'stopped';
      } else {
        streamingMessage.status = 'error';
        streamingMessage.error = '连接结束但未收到模型响应';
        streamingMessage.errorCode = 'CHAT_EMPTY_RESPONSE';
      }
    }
  } catch (error) {
    if (controller.signal.aborted || stopRequested) {
      streamingMessage.status = 'stopped';
      streamingMessage.error = null;
      streamingMessage.errorCode = null;
    } else {
      streamingMessage.status = 'error';
      streamingMessage.error = error instanceof Error ? error.message : String(error);
      streamingMessage.errorCode = 'CHAT_REQUEST_FAILED';
    }
  } finally {
    if (streamingMessage.status === 'streaming') {
      streamingMessage.status = streamingMessage.content || streamingMessage.reasoning ? 'stopped' : 'error';
      if (streamingMessage.status === 'error' && !streamingMessage.error) {
        streamingMessage.error = '连接结束但未收到模型响应';
        streamingMessage.errorCode = 'CHAT_EMPTY_RESPONSE';
      }
    }
    await flushSync();
    if (streamingMessageId.value === streamingMessage.id) {
      streaming.value = false;
      streamingMessageId.value = null;
      abortController = null;
      stopRequested = false;
    }
    activeSyncConversationId = '';
    activeSyncMessageId = '';
    void scrollToBottom();
  }
}

function stop() {
  stopRequested = true;
  const message = currentStreamingMessage();
  if (message?.callId) {
    void cancelModelCall(message.callId).catch(() => {});
  }
  abortController?.abort();
}

function goModels() {
  void router.push('/models');
}

function onBeforeUnload() {
  if (!streaming.value || !activeSyncMessageId) return;
  const message = currentStreamingMessage();
  if (!message) return;
  if (message.content || message.reasoning) {
    message.status = 'stopped';
  } else {
    message.status = 'error';
    message.error = '页面关闭时会话生成中断，可重新发送。';
    message.errorCode = 'CHAT_PAGE_UNLOADED';
  }
  const patch = buildSyncPatch();
  if (patch) {
    void patchChatMessage(activeSyncConversationId, activeSyncMessageId, patch, true).catch(() => {});
  }
}

onMounted(async () => {
  window.addEventListener('beforeunload', onBeforeUnload);
  await Promise.all([loadModels(), restoreActiveConversation()]);
  await nextTick();
  await scrollToBottom();
  inputEl.value?.focus();
});

onBeforeUnmount(() => {
  window.removeEventListener('beforeunload', onBeforeUnload);
  if (streamingMessageId.value) {
    stopRequested = true;
    const message = currentStreamingMessage();
    if (message?.callId) void cancelModelCall(message.callId).catch(() => {});
  }
  abortController?.abort();
});
</script>

<template>
  <Page
    title="聊天"
    description="Chat Lite 体验预览 · 服务器 SQLite 历史（按用户隔离）· 支持 Ctrl+V / 拖拽多图 · AI 回复安全 Markdown 渲染 · 右下角可选 Auto 自动路由或锁定具体模型"
    auto-content-height
    content-class="p-0"
  >
    <div class="flex h-full min-h-0 overflow-hidden">
      <aside class="hidden h-full w-60 shrink-0 flex-col border-r border-border bg-card md:flex">
        <div class="border-b border-border p-3">
          <button
            type="button"
            class="h-9 w-full rounded-md bg-primary px-3 text-sm font-medium text-primary-foreground transition-opacity hover:opacity-90 disabled:cursor-not-allowed disabled:opacity-50"
            :disabled="streaming || conversationLoading"
            @click="newConversationWithFocus"
          >
            ＋ 新对话
          </button>
        </div>
        <div class="min-h-0 flex-1 overflow-y-auto p-2">
          <div v-if="conversationsLoading && conversations.length === 0" class="px-2 py-3 text-xs text-muted-foreground">正在读取服务器历史…</div>
          <div v-else-if="conversations.length === 0" class="px-2 py-3 text-xs leading-5 text-muted-foreground">
            还没有历史对话。发送第一条消息后会自动保存到服务器。
          </div>
          <div
            v-for="conversation in sortedConversations"
            :key="conversation.id"
            class="mb-1 flex items-center gap-1 rounded-md px-1"
            :class="conversation.id === activeId ? 'bg-background-deep' : 'hover:bg-background-deep/70'"
          >
            <button
              type="button"
              class="min-w-0 flex-1 rounded px-2 py-2 text-left disabled:opacity-60"
              :class="conversation.id === activeId ? 'font-medium text-primary' : 'text-foreground'"
              :title="conversation.title"
              :disabled="streaming || conversationLoading"
              @click="selectConversation(conversation.id)"
            >
              <span class="block truncate text-sm">{{ conversation.title }}</span>
              <span class="mt-0.5 block truncate text-[11px] text-muted-foreground">{{ conversation.lastMessagePreview }}</span>
            </button>
            <button
              type="button"
              class="flex h-7 w-7 shrink-0 items-center justify-center rounded text-muted-foreground hover:bg-red-500/10 hover:text-red-500 disabled:opacity-40"
              title="删除对话"
              aria-label="删除对话"
              :disabled="streaming || conversationLoading"
              @click="deleteConversation(conversation.id)"
            >
              ×
            </button>
          </div>
        </div>
        <div class="border-t border-border px-3 py-2 text-[11px] leading-5 text-muted-foreground">
          历史保存在服务器 SQLite（按用户隔离）。开源版只提供 1 个用户，商业版再启用多用户 RBAC。
        </div>
      </aside>

      <section
        class="relative flex h-full min-w-0 flex-1 flex-col"
        @dragenter="onDragEnter"
        @dragover="onDragOver"
        @dragleave="onDragLeave"
        @drop="onDrop"
      >
        <div class="flex shrink-0 flex-wrap items-center justify-between gap-2 border-b border-border bg-card px-4 py-2">
          <div class="flex min-w-0 items-center gap-2">
            <button
              type="button"
              class="h-8 rounded-md border border-border bg-background-deep px-2 text-xs text-foreground md:hidden"
              :disabled="streaming || conversationLoading"
              @click="newConversationWithFocus"
            >
              新对话
            </button>
            <div class="truncate text-sm font-medium text-foreground">{{ activeConversation?.title || '新对话' }}</div>
            <span class="hidden rounded-full border border-border bg-background-deep px-2 py-0.5 text-[11px] text-muted-foreground sm:inline">服务器历史</span>
          </div>
          <button
            type="button"
            class="h-8 rounded-md border border-border bg-background-deep px-3 text-xs text-foreground transition-colors hover:border-primary/50 hover:text-primary disabled:opacity-50"
            :disabled="modelsLoading || streaming"
            @click="loadModels"
          >
            {{ modelsLoading ? '模型读取中…' : '刷新模型' }}
          </button>
        </div>

        <div v-if="historyError" class="mx-4 mt-3 rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-sm text-red-600 dark:text-red-400" role="alert">
          {{ historyError }}
          <button type="button" class="ml-2 font-medium underline underline-offset-2" @click="restoreActiveConversation">重试</button>
        </div>
        <div v-if="persistenceError" class="mx-4 mt-3 rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-sm text-red-600 dark:text-red-400" role="alert">
          {{ persistenceError }}
        </div>
        <div v-if="modelsError && !modelsLoading" class="mx-4 mt-3 rounded-md border border-amber-500/40 bg-amber-500/10 px-3 py-2 text-sm text-foreground" role="alert">
          {{ modelsError }}
          <button type="button" class="ml-2 font-medium text-primary underline-offset-2 hover:underline" @click="goModels">去模型页配置</button>
        </div>

        <div ref="messagesEl" class="min-h-0 flex-1 overflow-y-auto px-4 py-5 sm:px-6">
          <div v-if="conversationLoading" class="mx-auto flex h-full max-w-2xl flex-col items-center justify-center text-sm text-muted-foreground">
            正在读取服务器历史…
          </div>
          <div v-else-if="messages.length === 0" class="mx-auto flex h-full max-w-2xl flex-col items-center justify-center text-center">
            <div class="flex h-14 w-14 items-center justify-center rounded-2xl border border-border bg-background-deep text-2xl font-semibold text-primary">太</div>
            <h2 class="mt-4 text-xl font-semibold text-foreground">开始和太衍聊天</h2>
            <p class="mt-2 max-w-lg text-sm leading-6 text-muted-foreground">
              对话会保存到服务器，不再依赖浏览器本地历史。支持多张图片：在输入框按 Ctrl+V 粘贴，或把图片拖进聊天区。
              回复正文支持 Markdown 渲染；模型需先在模型页加入聊天。
            </p>
            <button
              v-if="modelOptions.length === 0 && !modelsLoading"
              type="button"
              class="mt-4 h-9 rounded-md bg-primary px-4 text-sm font-medium text-primary-foreground"
              @click="goModels"
            >
              去模型页拉取并勾选模型
            </button>
          </div>

          <div v-else class="mx-auto flex max-w-4xl flex-col gap-5">
            <div
              v-for="message in messages"
              :key="message.id"
              class="flex gap-2"
              :class="message.role === 'user' ? 'justify-end' : 'justify-start'"
              :data-message-role="message.role"
              :data-message-id="message.id"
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
                    <span v-if="message.providerId" class="font-mono">{{ message.providerId }}</span>
                    <span v-if="message.durationMs != null">{{ formatDuration(message.durationMs) }}</span>
                    <span v-if="message.usage">{{ formatUsage(message.usage) }}</span>
                    <span v-if="message.status === 'streaming'" class="text-amber-600 dark:text-amber-400">生成中…</span>
                    <span v-if="message.status === 'stopped'" class="text-muted-foreground">已停止</span>
                  </div>
                </div>
              </template>

              <template v-else>
                <div class="min-w-0 max-w-[82%] rounded-2xl rounded-tr-md bg-primary px-4 py-3 text-sm leading-6 text-primary-foreground">
                  <div v-if="message.attachments?.length" class="mb-2 grid grid-cols-2 gap-2">
                    <img
                      v-for="(attachment, index) in message.attachments"
                      :key="`${message.id}-attachment-${index}`"
                      :src="attachment.dataUrl"
                      :alt="attachment.name"
                      class="max-h-56 min-h-20 w-full rounded-lg border border-white/25 bg-black/10 object-contain"
                      loading="lazy"
                    />
                  </div>
                  <ChatMessageContent v-if="message.content" :content="message.content" />
                </div>
                <div class="flex h-8 w-8 shrink-0 items-center justify-center rounded-full border border-border bg-primary text-[11px] font-semibold text-primary-foreground" aria-label="用户头像">
                  我
                </div>
              </template>
            </div>
          </div>
        </div>

        <div v-if="dragActive" class="pointer-events-none absolute inset-0 z-30 flex items-center justify-center border-2 border-dashed border-primary bg-primary/10 text-sm font-medium text-primary">
          松开鼠标，把图片添加到聊天输入（最多 {{ MAX_IMAGES }} 张）
        </div>

        <div class="shrink-0 border-t border-border bg-card p-3 sm:p-4">
          <div class="mx-auto max-w-4xl">
            <div v-if="modelsLoading" class="mb-2 text-xs text-muted-foreground">正在读取已加入聊天的模型…</div>
            <div v-else-if="modelOptions.length === 0" class="mb-2 rounded-md border border-amber-500/40 bg-amber-500/10 px-3 py-2 text-xs text-foreground">
              还没有已加入聊天的模型。
              <button type="button" class="font-medium text-primary underline-offset-2 hover:underline" @click="goModels">去模型页拉取并勾选需要的模型</button>
            </div>
            <div v-if="contextNotice" class="mb-2 rounded-md border border-sky-500/30 bg-sky-500/10 px-3 py-2 text-xs leading-5 text-foreground" role="status">
              {{ contextNotice }}
            </div>
            <div v-if="composerError" class="mb-2 rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-xs text-red-600 dark:text-red-400" role="alert">
              {{ composerError }}
            </div>
            <div v-if="attachmentError" class="mb-2 rounded-md border border-amber-500/40 bg-amber-500/10 px-3 py-2 text-xs text-foreground" role="alert">
              {{ attachmentError }}
            </div>

            <div v-if="pendingAttachments.length > 0 || processingImages" class="mb-2 flex flex-wrap items-end gap-2">
              <div
                v-for="(attachment, index) in pendingAttachments"
                :key="attachment.key"
                class="relative h-20 w-20 overflow-hidden rounded-lg border border-border bg-background-deep"
              >
                <img :src="attachment.dataUrl" :alt="attachment.name" class="h-full w-full object-cover" />
                <button
                  type="button"
                  class="absolute right-1 top-1 flex h-5 w-5 items-center justify-center rounded-full bg-black/65 text-xs text-white hover:bg-red-500 disabled:opacity-50"
                  :aria-label="`移除图片 ${attachment.name}`"
                  :disabled="streaming"
                  @click="removeAttachment(index)"
                >
                  ×
                </button>
              </div>
              <div v-if="processingImages" class="flex h-20 w-20 items-center justify-center rounded-lg border border-dashed border-border text-[11px] text-muted-foreground">
                处理中…
              </div>
              <div class="pb-1 text-[11px] text-muted-foreground">
                已选择 {{ pendingAttachments.length }} / {{ MAX_IMAGES }} 张；图片会随本条消息保存在服务器。
              </div>
            </div>

            <div class="flex items-end gap-2">
              <input
                ref="fileInputEl"
                type="file"
                :accept="ACCEPT_IMAGE_ATTRIBUTE"
                multiple
                class="hidden"
                aria-label="选择图片文件"
                @change="onFileSelection"
              />
              <button
                type="button"
                class="h-[46px] shrink-0 rounded-xl border border-border bg-background-deep px-3 text-xs font-medium text-foreground transition-colors hover:border-primary/50 hover:text-primary disabled:cursor-not-allowed disabled:opacity-40"
                aria-label="添加图片"
                title="添加图片：支持多选，也可以 Ctrl+V 粘贴或把图片拖入聊天区"
                :disabled="streaming || processingImages || pendingAttachments.length >= MAX_IMAGES"
                @click="openFilePicker"
              >
                图片
              </button>
              <textarea
                ref="inputEl"
                v-model="inputText"
                rows="1"
                class="max-h-[200px] min-h-[46px] flex-1 resize-none rounded-xl border border-border bg-background px-3 py-2.5 text-sm text-foreground outline-none focus:border-primary disabled:opacity-60"
                placeholder="给太衍发消息… Enter 发送，Shift+Enter 换行；可 Ctrl+V 粘贴或拖入多张图片"
                aria-label="聊天输入"
                :disabled="streaming"
                @input="onInput"
                @keydown="onKeydown"
                @paste="onPaste"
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
                :disabled="!selectedOption || modelsLoading || conversationLoading || processingImages || (!inputText.trim() && pendingAttachments.length === 0)"
                aria-label="发送消息"
                @click="send"
              >
                发送
              </button>
            </div>
            <div class="mt-2 flex flex-col gap-2 sm:flex-row sm:items-end sm:justify-between">
              <div class="text-[11px] leading-5 text-muted-foreground">
                Enter 发送 · Shift+Enter 换行 · Ctrl+V / 拖拽可添加多张图片 · 历史在服务器 SQLite，不存入浏览器历史 · AI 回复安全 Markdown 渲染
              </div>
              <div class="flex flex-col items-end gap-1">
                <div class="flex items-center gap-2">
                  <label for="chat-model-select" class="text-xs text-muted-foreground">模型</label>
                  <select
                    id="chat-model-select"
                    :value="selectedKey"
                    class="h-8 max-w-[260px] rounded-md border border-border bg-background px-2 text-xs text-foreground outline-none focus:border-primary disabled:opacity-50"
                    aria-label="选择模型"
                    :disabled="streaming || modelsLoading || conversationLoading || modelOptions.length === 0"
                    @change="onModelChange"
                  >
                    <option v-if="modelOptions.length === 0" value="">暂无已加入聊天的模型</option>
                    <option v-else :value="AUTO_KEY">Auto · 按复杂度自动路由</option>
                    <optgroup
                      v-for="provider in selectedProviders"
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
                  {{ selectedOptionLabel() }} · {{ selectedMeta }}
                </div>
              </div>
            </div>
          </div>
        </div>
      </section>
    </div>
  </Page>
</template>
