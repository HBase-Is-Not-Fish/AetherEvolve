<script lang="ts" setup>
import type { ModelCapabilityView, ModelProviderView, ModelsOverview } from '#/api/aether/models';

import { onMounted, reactive, ref } from 'vue';

import { Page } from '@vben/common-ui';

import {
  createModelProvider,
  deleteModelProvider,
  discoverProvider,
  formatContextLength,
  getModelsOverview,
  saveModelPreference,
  updateModelProvider,
} from '#/api/aether/models';

defineOptions({ name: 'AetherModelsPage' });

interface ModelDraft {
  autoContext: boolean;
  contextValue: number;
  multimodal: boolean;
}

interface ProviderForm {
  id: string;
  displayName: string;
  baseUrl: string;
  apiKey: string;
  fallbackText: string;
  timeoutMs: number;
  enabled: boolean;
}

interface ContextPreset {
  label: string;
  value: null | number;
}

const CONTEXT_MIN = 16 * 1024;
const CONTEXT_MAX = 2 * 1024 * 1024;
const CONTEXT_STEP = 8 * 1024;
const CONTEXT_DEFAULT = 128 * 1024;
const CONTEXT_PRESETS: ContextPreset[] = [
  { label: '128K', value: 128 * 1024 },
  { label: '256K', value: 256 * 1024 },
  { label: '512K', value: 512 * 1024 },
  { label: '1M', value: 1024 * 1024 },
  { label: 'Auto', value: null },
];

const overview = ref<ModelsOverview | null>(null);
const loading = ref(true);
const pageError = ref('');
const notice = ref('');
const modalOpen = ref(false);
const editingId = ref<null | string>(null);
const savingProvider = ref(false);
const formError = ref('');
const busyProviders = reactive<Record<string, boolean>>({});
const savingSettings = reactive<Record<string, boolean>>({});
const savingSelection = reactive<Record<string, boolean>>({});
const modelDrafts = reactive<Record<string, ModelDraft>>({});
const form = reactive<ProviderForm>({
  id: '',
  displayName: '',
  baseUrl: '',
  apiKey: '',
  fallbackText: '',
  timeoutMs: 300000,
  enabled: true,
});

function modelKey(providerId: string, modelId: string) {
  return `${providerId}::${modelId}`;
}

function clampContext(value: number) {
  const numeric = Number.isFinite(value) ? value : CONTEXT_DEFAULT;
  return Math.min(CONTEXT_MAX, Math.max(CONTEXT_MIN, Math.round(numeric / CONTEXT_STEP) * CONTEXT_STEP));
}

function draftFor(providerId: string, model: ModelCapabilityView): ModelDraft {
  const key = modelKey(providerId, model.id);
  let draft = modelDrafts[key];
  if (!draft) {
    const autoContext = model.contextLengthSource !== 'manual' || model.contextLength === null || model.contextLength === undefined;
    const effective = model.contextLength ?? model.autoContextLength ?? CONTEXT_DEFAULT;
    draft = {
      autoContext,
      contextValue: clampContext(effective),
      multimodal: Boolean(model.multimodal),
    };
    modelDrafts[key] = draft;
  }
  return draft;
}

function setContextDraft(providerId: string, model: ModelCapabilityView, event: Event) {
  const draft = draftFor(providerId, model);
  draft.contextValue = clampContext(Number((event.target as HTMLInputElement).value));
  draft.autoContext = false;
}

function setContextPreset(providerId: string, model: ModelCapabilityView, preset: ContextPreset) {
  const draft = draftFor(providerId, model);
  if (preset.value === null) {
    const autoValue = model.autoContextLength ?? CONTEXT_DEFAULT;
    draft.contextValue = clampContext(autoValue);
    draft.autoContext = true;
    return;
  }
  draft.contextValue = preset.value;
  draft.autoContext = false;
}

function contextPresetActive(draft: ModelDraft, preset: ContextPreset) {
  if (preset.value === null) return draft.autoContext;
  return !draft.autoContext && draft.contextValue === preset.value;
}

function contextSummary(model: ModelCapabilityView, draft: ModelDraft) {
  if (draft.autoContext) return `自动 · ${formatContextLength(model.autoContextLength)}`;
  return `手动 · ${formatContextLength(draft.contextValue)}`;
}

function setMultimodalDraft(providerId: string, model: ModelCapabilityView, event: Event) {
  draftFor(providerId, model).multimodal = (event.target as HTMLInputElement).checked;
}

function resetDrafts(data: ModelsOverview) {
  for (const key of Object.keys(modelDrafts)) delete modelDrafts[key];
  for (const provider of data.providers ?? []) {
    for (const model of provider.models ?? []) {
      draftFor(provider.id, model);
    }
  }
}

function sourceLabel(source?: string) {
  if (source === 'manual') return '手动';
  if (source === 'provider') return '自动识别';
  return '未识别';
}

function modeLabel(provider: ModelProviderView) {
  return provider.builtIn ? '内置' : '自定义';
}

function selectedCount(provider: ModelProviderView) {
  return (provider.models ?? []).filter((model) => model.selected).length;
}

async function loadOverview() {
  loading.value = true;
  try {
    const data = await getModelsOverview();
    overview.value = data;
    resetDrafts(data);
    pageError.value = '';
  } catch (error) {
    pageError.value = error instanceof Error ? error.message : String(error);
  } finally {
    loading.value = false;
  }
}

async function discover(provider: ModelProviderView, refresh = true) {
  if (busyProviders[provider.id]) return;
  busyProviders[provider.id] = true;
  notice.value = '';
  pageError.value = '';
  try {
    const result = await discoverProvider(provider.id, refresh);
    const models: ModelCapabilityView[] = result?.source?.models ?? [];
    await loadOverview();
    const selected = models.filter((model) => model.selected).length;
    notice.value =
      selected > 0
        ? `已拉取 ${models.length} 个模型，保留了 ${selected} 个已加入聊天的模型；新模型不会自动加入，请勾选需要的模型。`
        : `已拉取 ${models.length} 个模型，均未自动加入聊天；请勾选需要的模型。`;
  } catch (error) {
    pageError.value = error instanceof Error ? error.message : String(error);
    await loadOverview();
  } finally {
    busyProviders[provider.id] = false;
  }
}

function openCreate() {
  editingId.value = null;
  form.id = '';
  form.displayName = '';
  form.baseUrl = '';
  form.apiKey = '';
  form.fallbackText = '';
  form.timeoutMs = 300000;
  form.enabled = true;
  formError.value = '';
  modalOpen.value = true;
}

function openEdit(provider: ModelProviderView) {
  editingId.value = provider.id;
  form.id = provider.id;
  form.displayName = provider.displayName;
  form.baseUrl = provider.baseUrl;
  form.apiKey = provider.apiKey;
  form.fallbackText = (provider.fallbackBaseUrls ?? []).join('\n');
  form.timeoutMs = provider.timeoutMs;
  form.enabled = provider.enabled;
  formError.value = '';
  modalOpen.value = true;
}

function closeModal() {
  if (savingProvider.value) return;
  modalOpen.value = false;
}

async function submitProvider() {
  formError.value = '';
  const id = form.id.trim();
  const baseUrl = form.baseUrl.trim();
  if (!id || !baseUrl) {
    formError.value = '请填写模型源 ID 与 Base URL。';
    return;
  }
  savingProvider.value = true;
  try {
    const input = {
      id,
      displayName: form.displayName.trim() || id,
      type: 'openai-compatible',
      baseUrl,
      apiKey: form.apiKey,
      fallbackBaseUrls: form.fallbackText
        .split(/\r?\n/)
        .map((line) => line.trim())
        .filter(Boolean),
      timeoutMs: Number(form.timeoutMs) || 300000,
      enabled: form.enabled,
    };
    if (editingId.value) {
      await updateModelProvider(editingId.value, input);
    } else {
      await createModelProvider(input);
    }
    modalOpen.value = false;
    notice.value = `已保存模型源「${input.displayName}」。正在尝试拉取模型清单…`;
    await loadOverview();
    const saved = overview.value?.providers?.find((provider) => provider.id === id);
    if (saved) {
      await discover(saved, true);
      notice.value = `已保存模型源「${input.displayName}」，已拉取模型清单；已有选择与上下文偏好不会因编辑源而被清空，新模型默认不加入聊天。`;
    }
  } catch (error) {
    formError.value = error instanceof Error ? error.message : String(error);
  } finally {
    savingProvider.value = false;
  }
}

async function removeProvider(provider: ModelProviderView) {
  if (provider.builtIn) return;
  const confirmed = window.confirm(`删除模型源「${provider.displayName}」？其模型清单缓存与已选模型配置也会移除。`);
  if (!confirmed) return;
  pageError.value = '';
  try {
    await deleteModelProvider(provider.id);
    notice.value = `已删除模型源「${provider.displayName}」。`;
    await loadOverview();
  } catch (error) {
    pageError.value = error instanceof Error ? error.message : String(error);
  }
}

async function saveModel(provider: ModelProviderView, model: ModelCapabilityView) {
  const key = modelKey(provider.id, model.id);
  const draft = draftFor(provider.id, model);
  const contextLength = draft.autoContext ? null : clampContext(draft.contextValue);
  const autoMultimodal = Boolean(model.autoMultimodal);
  const multimodalOverride = draft.multimodal === autoMultimodal ? null : draft.multimodal;
  savingSettings[key] = true;
  pageError.value = '';
  notice.value = '';
  try {
    await saveModelPreference(provider.id, model.id, { contextLength, multimodal: multimodalOverride });
    notice.value = `已保存模型 ${model.id} 的输入上下文与多模态设置；是否加入聊天由上方勾选单独控制。`;
    await loadOverview();
  } catch (error) {
    pageError.value = error instanceof Error ? error.message : String(error);
  } finally {
    savingSettings[key] = false;
  }
}

async function resetModel(provider: ModelProviderView, model: ModelCapabilityView) {
  const key = modelKey(provider.id, model.id);
  savingSettings[key] = true;
  pageError.value = '';
  notice.value = '';
  try {
    await saveModelPreference(provider.id, model.id, { contextLength: null, multimodal: null });
    notice.value = `已恢复模型 ${model.id} 的自动识别值；仍保留它是否加入聊天的选择。`;
    await loadOverview();
  } catch (error) {
    pageError.value = error instanceof Error ? error.message : String(error);
  } finally {
    savingSettings[key] = false;
  }
}

async function toggleSelected(provider: ModelProviderView, model: ModelCapabilityView, event: Event) {
  const key = modelKey(provider.id, model.id);
  const selected = (event.target as HTMLInputElement).checked;
  savingSelection[key] = true;
  pageError.value = '';
  notice.value = '';
  try {
    await saveModelPreference(provider.id, model.id, { selected });
    notice.value = selected
      ? `已将模型 ${model.id} 加入聊天；聊天页只显示已加入的模型。`
      : `已将模型 ${model.id} 移出聊天；历史聊天仍保留在服务器。`;
    await loadOverview();
  } catch (error) {
    pageError.value = error instanceof Error ? error.message : String(error);
    await loadOverview();
  } finally {
    savingSelection[key] = false;
  }
}

onMounted(async () => {
  await loadOverview();
});
</script>

<template>
  <Page
    title="模型"
    description="配置 OpenAI 兼容模型源，拉取后由你勾选要加入聊天的模型，并用滑块设置输入上下文上限；输出长度不在本页设置。"
  >
    <template #extra>
      <div class="flex flex-wrap items-center gap-2">
        <button
          type="button"
          class="h-9 rounded-md border border-border bg-background-deep px-3 text-sm font-medium text-foreground transition-colors hover:border-primary/50 hover:text-primary"
          @click="loadOverview"
        >
          刷新
        </button>
        <button
          type="button"
          class="h-9 rounded-md bg-primary px-3 text-sm font-medium text-primary-foreground transition-opacity hover:opacity-90"
          @click="openCreate"
        >
          添加模型源
        </button>
      </div>
    </template>

    <div class="mb-4 rounded-md border border-amber-500/40 bg-amber-500/10 px-4 py-3 text-sm text-foreground" role="note">
      <strong>早期版本 SK 明文策略：</strong>
      模型源 SK 按当前调试策略明文保存、明文返回、明文显示；企业版之前不做隐藏、加密或 KMS。请只使用测试、一次性或包周期 key，并限制 workRoot 访问权限。
    </div>

    <div v-if="pageError" class="mb-4 rounded-md border border-red-500/40 bg-red-500/10 px-4 py-3 text-sm text-red-600 dark:text-red-400" role="alert">
      {{ pageError }}
    </div>
    <div v-if="notice" class="mb-4 rounded-md border border-emerald-500/40 bg-emerald-500/10 px-4 py-3 text-sm text-foreground" role="status">
      {{ notice }}
    </div>

    <div v-if="loading && !overview" class="card-box p-6 text-sm text-muted-foreground">正在读取模型源…</div>

    <div v-else-if="overview" class="space-y-4">
      <div v-if="overview.providers.length === 0" class="card-box p-6 text-sm text-muted-foreground">
        还没有模型源。点击右上角“添加模型源”配置一个 OpenAI 兼容来源。
      </div>

      <section
        v-for="provider in overview.providers"
        :key="provider.id"
        class="card-box p-5"
        :data-provider-id="provider.id"
      >
        <div class="flex flex-wrap items-start justify-between gap-3">
          <div class="min-w-0">
            <div class="flex flex-wrap items-center gap-2">
              <h3 class="text-base font-semibold text-foreground">{{ provider.displayName }}</h3>
              <span class="rounded-full border border-border bg-background-deep px-2 py-0.5 text-xs text-muted-foreground">{{ provider.id }}</span>
              <span class="rounded-full border border-border bg-background-deep px-2 py-0.5 text-xs text-primary">{{ modeLabel(provider) }}</span>
              <span
                class="rounded-full px-2 py-0.5 text-xs"
                :class="provider.enabled ? 'bg-emerald-500/15 text-emerald-600 dark:text-emerald-400' : 'bg-muted text-muted-foreground'"
              >
                {{ provider.enabled ? '已启用' : '已停用' }}
              </span>
              <span v-if="provider.builtIn" class="rounded-full bg-sky-500/10 px-2 py-0.5 text-xs text-sky-600 dark:text-sky-400">样板 · 可编辑不可删除</span>
            </div>
            <div class="mt-2 break-all font-mono text-xs text-muted-foreground">{{ provider.baseUrl }}</div>
            <div v-if="provider.fallbackBaseUrls?.length" class="mt-1 break-all font-mono text-xs text-muted-foreground">
              回退：{{ provider.fallbackBaseUrls.join(' | ') }}
            </div>
          </div>
          <div class="flex flex-wrap items-center gap-2">
            <button
              type="button"
              class="h-8 rounded-md border border-border bg-background-deep px-3 text-xs font-medium text-foreground transition-colors hover:border-primary/50 hover:text-primary disabled:cursor-not-allowed disabled:opacity-50"
              :disabled="busyProviders[provider.id]"
              @click="discover(provider, true)"
            >
              {{ busyProviders[provider.id] ? '拉取中…' : '拉取模型清单' }}
            </button>
            <button
              type="button"
              class="h-8 rounded-md border border-border bg-background-deep px-3 text-xs font-medium text-foreground transition-colors hover:border-primary/50 hover:text-primary"
              @click="openEdit(provider)"
            >
              编辑
            </button>
            <button
              v-if="!provider.builtIn"
              type="button"
              class="h-8 rounded-md border border-red-500/40 bg-red-500/5 px-3 text-xs font-medium text-red-600 transition-colors hover:bg-red-500/10"
              @click="removeProvider(provider)"
            >
              删除
            </button>
            <button
              v-else
              type="button"
              disabled
              class="h-8 cursor-not-allowed rounded-md border border-border bg-background-deep px-3 text-xs font-medium text-muted-foreground opacity-60"
              title="内置 Basalt 本地源作为样板保留，不能删除；可以点击“编辑”修改地址、SK 与回退地址。"
              aria-label="内置 Basalt 模型源不可删除"
            >
              删除
            </button>
          </div>
        </div>

        <div class="mt-4 grid gap-3 border-t border-border pt-4 text-sm sm:grid-cols-2 lg:grid-cols-4">
          <div>
            <div class="text-xs text-muted-foreground">SK（明文）</div>
            <div class="mt-1 break-all font-mono text-xs text-foreground">{{ provider.apiKey || '（空）' }}</div>
          </div>
          <div>
            <div class="text-xs text-muted-foreground">超时</div>
            <div class="mt-1 font-mono text-xs text-foreground">{{ provider.timeoutMs }} ms</div>
          </div>
          <div>
            <div class="text-xs text-muted-foreground">最近拉取</div>
            <div class="mt-1 text-xs text-foreground">{{ provider.discoveredAt || '尚未拉取' }}</div>
          </div>
          <div>
            <div class="text-xs text-muted-foreground">已在用入口</div>
            <div class="mt-1 break-all font-mono text-xs text-foreground">{{ provider.resolvedBaseUrl || provider.baseUrl }}</div>
          </div>
        </div>

        <div class="mt-5 border-t border-border pt-4">
          <div class="flex flex-wrap items-center justify-between gap-2">
            <h4 class="text-sm font-semibold text-foreground">
              模型（{{ provider.models?.length ?? 0 }}）· 已加入聊天 {{ selectedCount(provider) }}
            </h4>
            <span class="text-xs text-muted-foreground">拉取不会自动加入聊天。勾选“加入聊天”后，聊天页的模型下拉框才会出现该模型。</span>
          </div>
          <div v-if="!provider.models?.length" class="mt-3 text-sm text-muted-foreground">
            尚未拉取模型清单。点击“拉取模型清单”读取此模型源当前可用的模型；拉取后需要自行勾选。
          </div>
          <div v-else class="mt-3 space-y-3">
            <div
              v-for="model in provider.models"
              :key="model.id"
              class="rounded-lg border border-border bg-background-deep/40 p-3"
              :data-model-id="model.id"
            >
              <div class="flex flex-wrap items-start justify-between gap-3">
                <div class="min-w-0">
                  <label class="inline-flex items-center gap-2 text-xs font-medium text-foreground">
                    <input
                      type="checkbox"
                      class="h-4 w-4 accent-primary"
                      :checked="Boolean(model.selected)"
                      :disabled="savingSelection[modelKey(provider.id, model.id)]"
                      :aria-label="`将模型 ${model.id} 加入聊天`"
                      @change="toggleSelected(provider, model, $event)"
                    />
                    {{ model.selected ? '已加入聊天' : '加入聊天' }}
                  </label>
                  <div class="mt-1 break-all font-mono text-xs font-medium text-foreground">{{ model.id }}</div>
                  <div v-if="model.ownedBy" class="mt-1 text-xs text-muted-foreground">{{ model.ownedBy }}</div>
                  <div v-if="model.inputModalities?.length" class="mt-1 text-[11px] text-muted-foreground">
                    自动识别输入模态：{{ model.inputModalities.join(' / ') }}
                  </div>
                </div>
                <div class="flex flex-wrap items-center gap-2">
                  <label class="inline-flex items-center gap-2 text-xs text-foreground">
                    <input
                      type="checkbox"
                      class="h-4 w-4 accent-primary"
                      :checked="draftFor(provider.id, model).multimodal"
                      :aria-label="`模型 ${model.id} 支持图片输入`"
                      @change="setMultimodalDraft(provider.id, model, $event)"
                    />
                    支持图片输入
                  </label>
                  <button
                    type="button"
                    class="h-8 rounded-md bg-primary px-3 text-xs font-medium text-primary-foreground transition-opacity hover:opacity-90 disabled:cursor-not-allowed disabled:opacity-50"
                    :disabled="savingSettings[modelKey(provider.id, model.id)]"
                    @click="saveModel(provider, model)"
                  >
                    {{ savingSettings[modelKey(provider.id, model.id)] ? '保存中…' : '保存设置' }}
                  </button>
                  <button
                    type="button"
                    class="h-8 rounded-md border border-border bg-background-deep px-3 text-xs font-medium text-foreground transition-colors hover:border-primary/50 hover:text-primary disabled:opacity-50"
                    :disabled="savingSettings[modelKey(provider.id, model.id)]"
                    @click="resetModel(provider, model)"
                  >
                    恢复自动
                  </button>
                </div>
              </div>

              <div class="mt-3 border-t border-border pt-3">
                <div class="flex flex-wrap items-center justify-between gap-2">
                  <div class="text-xs text-foreground">
                    输入上下文上限
                    <span class="ml-1 font-mono text-[11px] text-primary">{{ contextSummary(model, draftFor(provider.id, model)) }}</span>
                  </div>
                  <div class="flex flex-wrap items-center gap-1.5" role="group" :aria-label="`模型 ${model.id} 上下文预设`">
                    <button
                      v-for="preset in CONTEXT_PRESETS"
                      :key="preset.label"
                      type="button"
                      class="h-7 rounded-md border px-2 font-mono text-[11px] transition-colors"
                      :class="contextPresetActive(draftFor(provider.id, model), preset) ? 'border-primary bg-primary/10 font-semibold text-primary' : 'border-border bg-background text-muted-foreground hover:border-primary/50 hover:text-primary'"
                      :aria-pressed="contextPresetActive(draftFor(provider.id, model), preset)"
                      :data-context-preset="preset.label"
                      :disabled="savingSettings[modelKey(provider.id, model.id)]"
                      @click="setContextPreset(provider.id, model, preset)"
                    >
                      {{ preset.label }}
                    </button>
                  </div>
                </div>
                <input
                  type="range"
                  class="mt-3 h-2 w-full cursor-pointer accent-primary disabled:cursor-not-allowed disabled:opacity-50"
                  :value="draftFor(provider.id, model).contextValue"
                  :min="CONTEXT_MIN"
                  :max="CONTEXT_MAX"
                  :step="CONTEXT_STEP"
                  :disabled="savingSettings[modelKey(provider.id, model.id)]"
                  :aria-label="`模型 ${model.id} 输入上下文上限`"
                  :aria-valuetext="contextSummary(model, draftFor(provider.id, model))"
                  @input="setContextDraft(provider.id, model, $event)"
                />
                <div class="mt-1 flex justify-between font-mono text-[10px] text-muted-foreground">
                  <span>16K</span>
                  <span>128K</span>
                  <span>256K</span>
                  <span>512K</span>
                  <span>1M</span>
                  <span>2M</span>
                </div>
                <div class="mt-2 flex flex-wrap gap-x-4 gap-y-1 text-[11px] text-muted-foreground">
                  <span>自动识别：{{ formatContextLength(model.autoContextLength) }}</span>
                  <span>上下文来源：{{ sourceLabel(model.contextLengthSource) }}</span>
                  <span>多模态：{{ model.multimodalSource === 'manual' ? '手动' : model.autoMultimodal ? '自动识别为支持' : '自动识别为不支持' }}</span>
                </div>
                <div class="mt-1 text-[11px] leading-5 text-muted-foreground">
                  这是发送给模型的输入预算换算用的上下文上限；聊天页会据此省略较早历史以控制成本。不设置输出长度，避免异常截断。
                </div>
              </div>
            </div>
          </div>
        </div>
      </section>
    </div>

    <div
      v-if="modalOpen"
      class="fixed inset-0 z-[1000] flex items-center justify-center bg-black/40 p-4"
      role="dialog"
      aria-modal="true"
      aria-label="模型源配置"
    >
      <div class="w-full max-w-xl rounded-lg border border-border bg-card p-5 shadow-xl">
        <div class="flex items-center justify-between gap-3">
          <h3 class="text-base font-semibold text-foreground">{{ editingId ? '编辑模型源' : '添加模型源' }}</h3>
          <button type="button" class="text-sm text-muted-foreground hover:text-foreground" @click="closeModal">关闭</button>
        </div>
        <p class="mt-2 text-xs text-muted-foreground">
          支持编辑 Base URL（IP/端口）、SK 与回退地址；本版只支持 OpenAI 兼容协议（openai-compatible）。SK 按当前策略明文保存与显示。
        </p>
        <p v-if="editingId" class="mt-1 text-xs text-muted-foreground">
          保存后会重新拉取模型清单。已有模型的选择与上下文偏好保留，新模型默认不加入聊天。
        </p>
        <div v-if="formError" class="mt-3 rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-sm text-red-600 dark:text-red-400" role="alert">
          {{ formError }}
        </div>
        <form class="mt-4 space-y-3" @submit.prevent="submitProvider">
          <div>
            <label for="model-source-id" class="text-xs font-medium text-foreground">模型源 ID</label>
            <input
              id="model-source-id"
              v-model="form.id"
              type="text"
              class="mt-1 h-9 w-full rounded-md border border-border bg-background px-3 font-mono text-sm text-foreground outline-none focus:border-primary disabled:opacity-60"
              placeholder="例如 openai-main"
              autocomplete="off"
              :disabled="Boolean(editingId)"
            />
            <div class="mt-1 text-[11px] text-muted-foreground">字母数字开头，可含 . _ -，最长 64；创建后不能在这里改名。</div>
          </div>
          <div>
            <label for="model-source-name" class="text-xs font-medium text-foreground">显示名称</label>
            <input
              id="model-source-name"
              v-model="form.displayName"
              type="text"
              class="mt-1 h-9 w-full rounded-md border border-border bg-background px-3 text-sm text-foreground outline-none focus:border-primary"
              placeholder="例如 内网 DeepSeek"
              autocomplete="off"
            />
          </div>
          <div>
            <label for="model-source-base-url" class="text-xs font-medium text-foreground">Base URL</label>
            <input
              id="model-source-base-url"
              v-model="form.baseUrl"
              type="url"
              class="mt-1 h-9 w-full rounded-md border border-border bg-background px-3 font-mono text-sm text-foreground outline-none focus:border-primary"
              placeholder="https://api.example.com/v1"
              autocomplete="off"
            />
            <div class="mt-1 text-[11px] text-muted-foreground">OpenAI 兼容接口根地址，通常以 /v1 结尾；可修改 IP 与端口。</div>
          </div>
          <div>
            <label for="model-source-api-key" class="text-xs font-medium text-foreground">SK（API Key，明文）</label>
            <input
              id="model-source-api-key"
              v-model="form.apiKey"
              type="text"
              class="mt-1 h-9 w-full rounded-md border border-border bg-background px-3 font-mono text-sm text-foreground outline-none focus:border-primary"
              placeholder="sk-..."
              autocomplete="off"
            />
            <div class="mt-1 text-[11px] text-muted-foreground">企业版之前不做隐藏/加密/KMS；此字段与列表均明文显示。</div>
          </div>
          <div>
            <label for="model-source-fallback" class="text-xs font-medium text-foreground">回退 Base URL（可选，每行一个）</label>
            <textarea
              id="model-source-fallback"
              v-model="form.fallbackText"
              rows="2"
              class="mt-1 w-full rounded-md border border-border bg-background px-3 py-2 font-mono text-xs text-foreground outline-none focus:border-primary"
              placeholder="http://127.0.0.1:18080/v1"
            ></textarea>
          </div>
          <div class="grid gap-3 sm:grid-cols-2">
            <div>
              <label for="model-source-timeout" class="text-xs font-medium text-foreground">超时（毫秒）</label>
              <input
                id="model-source-timeout"
                v-model.number="form.timeoutMs"
                type="number"
                min="1000"
                max="1800000"
                step="1000"
                class="mt-1 h-9 w-full rounded-md border border-border bg-background px-3 font-mono text-sm text-foreground outline-none focus:border-primary"
              />
            </div>
            <label class="mt-5 inline-flex items-center gap-2 text-sm text-foreground">
              <input v-model="form.enabled" type="checkbox" class="h-4 w-4 accent-primary" />
              启用此模型源
            </label>
          </div>
          <div class="flex justify-end gap-2 border-t border-border pt-4">
            <button type="button" class="h-9 rounded-md border border-border bg-background-deep px-4 text-sm font-medium text-foreground" @click="closeModal">
              取消
            </button>
            <button
              type="submit"
              class="h-9 rounded-md bg-primary px-4 text-sm font-medium text-primary-foreground transition-opacity hover:opacity-90 disabled:cursor-not-allowed disabled:opacity-50"
              :disabled="savingProvider"
            >
              {{ savingProvider ? '保存中…' : '保存并拉取模型' }}
            </button>
          </div>
        </form>
      </div>
    </div>
  </Page>
</template>
