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

interface ModelEditForm {
  autoContext: boolean;
  costStars: number;
  contextError: string;
  contextText: string;
  contextValue: number;
  error: string;
  multimodal: boolean;
  performanceStars: number;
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

interface EditingModel {
  model: ModelCapabilityView;
  provider: ModelProviderView;
}

const CONTEXT_MIN = 128 * 1024;
const CONTEXT_MAX = 2 * 1024 * 1024;
const CONTEXT_DEFAULT = 128 * 1024;
const CONTEXT_KEY_STEP = 1024;
const CONTEXT_PAGE_STEP = 64 * 1024;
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
const savingSelection = reactive<Record<string, boolean>>({});
const modelEditorOpen = ref(false);
const editingModel = ref<EditingModel | null>(null);
const savingModelSettings = ref(false);
const form = reactive<ProviderForm>({
  id: '',
  displayName: '',
  baseUrl: '',
  apiKey: '',
  fallbackText: '',
  timeoutMs: 300000,
  enabled: true,
});
const modelForm = reactive<ModelEditForm>({
  autoContext: true,
  costStars: 5,
  contextError: '',
  contextText: '',
  contextValue: CONTEXT_MIN,
  error: '',
  multimodal: false,
  performanceStars: 5,
});

function modelKey(providerId: string, modelId: string) {
  return `${providerId}::${modelId}`;
}

function clampContext(value: number) {
  const numeric = Number.isFinite(value) ? value : CONTEXT_DEFAULT;
  return Math.min(CONTEXT_MAX, Math.max(CONTEXT_MIN, Math.round(numeric)));
}

function clampStar(value: unknown) {
  const numeric = typeof value === 'number' && Number.isFinite(value) ? Math.round(value) : 5;
  return Math.min(10, Math.max(1, numeric));
}

function starRow(value: number) {
  const stars = clampStar(value);
  return `${'★'.repeat(stars)}${'☆'.repeat(10 - stars)}`;
}

function formatCapacity(value: number) {
  if (value % (1024 * 1024) === 0) return `${value / (1024 * 1024)}M`;
  if (value % 1024 === 0) return `${value / 1024}K`;
  return String(value);
}

function parseCapacity(text: string) {
  const match = /^(\d+(?:\.\d+)?)([km])?$/i.exec(text.trim());
  if (!match) return Number.NaN;
  const suffix = match[2]?.toLowerCase();
  const scale = suffix === 'm' ? 1024 * 1024 : suffix === 'k' ? 1024 : 1;
  const scaled = Number(match[1]) * scale;
  const rounded = Math.round(scaled);
  return Math.abs(scaled - rounded) < 1e-6 ? rounded : scaled;
}

function clampSliderContext(value: number) {
  return clampContext(Math.round(value / CONTEXT_KEY_STEP) * CONTEXT_KEY_STEP);
}

function autoContextValue() {
  return editingModel.value?.model.autoContextLength ?? CONTEXT_MIN;
}

function contextSliderValue() {
  return modelForm.autoContext
    ? clampContext(autoContextValue())
    : clampContext(modelForm.contextValue);
}

function contextInputPlaceholder() {
  const model = editingModel.value?.model;
  if (!model) return '留空 = 自动';
  return `自动（${formatContextLength(model.autoContextLength)}）`;
}

function contextStateLabel() {
  if (modelForm.autoContext) return `自动 · ${formatContextLength(autoContextValue())}`;
  if (modelForm.contextError) return '手动 · 待修正';
  return `手动 · ${formatCapacity(modelForm.contextValue)}`;
}

function contextPresetActive(preset: ContextPreset) {
  if (preset.value === null) return modelForm.autoContext;
  return !modelForm.autoContext && modelForm.contextValue === preset.value;
}

function clearModelFormErrors() {
  modelForm.contextError = '';
  modelForm.error = '';
}

function openModelEditor(provider: ModelProviderView, model: ModelCapabilityView) {
  editingModel.value = { provider, model };
  const manual = model.contextLengthSource === 'manual' && typeof model.contextLength === 'number';
  modelForm.autoContext = !manual;
  modelForm.multimodal = Boolean(model.multimodal);
  modelForm.costStars = clampStar(model.costStars);
  modelForm.performanceStars = clampStar(model.performanceStars);
  clearModelFormErrors();
  if (manual) {
    modelForm.contextValue = model.contextLength as number;
    modelForm.contextText = formatCapacity(model.contextLength as number);
    if ((model.contextLength as number) < CONTEXT_MIN || (model.contextLength as number) > CONTEXT_MAX) {
      modelForm.contextError = `旧手动值 ${formatCapacity(model.contextLength as number)} 超出当前手动范围 ${formatCapacity(CONTEXT_MIN)}–${formatCapacity(CONTEXT_MAX)}，请调整或选择 Auto。`;
    }
  } else {
    modelForm.contextValue = clampContext(autoContextValue());
    modelForm.contextText = '';
  }
  modelEditorOpen.value = true;
}

function closeModelEditor() {
  if (savingModelSettings.value) return;
  modelEditorOpen.value = false;
  editingModel.value = null;
}

function setContextAuto() {
  modelForm.autoContext = true;
  modelForm.contextText = '';
  modelForm.contextValue = clampContext(autoContextValue());
  clearModelFormErrors();
}

function setContextPreset(preset: ContextPreset) {
  clearModelFormErrors();
  if (preset.value === null) {
    setContextAuto();
    return;
  }
  modelForm.autoContext = false;
  modelForm.contextValue = preset.value;
  modelForm.contextText = formatCapacity(preset.value);
}

function setManualContext(value: number) {
  modelForm.autoContext = false;
  modelForm.contextValue = value;
  modelForm.contextText = formatCapacity(value);
  clearModelFormErrors();
}

function onContextTextInput(event: Event) {
  const text = (event.target as HTMLInputElement).value;
  modelForm.contextText = text;
  modelForm.error = '';
  if (!text.trim()) {
    setContextAuto();
    return;
  }
  modelForm.autoContext = false;
  const parsed = parseCapacity(text);
  if (!Number.isFinite(parsed) || !Number.isInteger(parsed)) {
    modelForm.contextError = '请输入整数 token 数，或 256K、512K、1M 这类写法。';
    return;
  }
  if (parsed < CONTEXT_MIN || parsed > CONTEXT_MAX) {
    modelForm.contextError = `手动范围是 ${formatCapacity(CONTEXT_MIN)}–${formatCapacity(CONTEXT_MAX)}（${CONTEXT_MIN}–${CONTEXT_MAX} tokens）。`;
    return;
  }
  modelForm.contextError = '';
  modelForm.contextValue = parsed;
}

function onContextSliderInput(event: Event) {
  setManualContext(clampSliderContext(Number((event.target as HTMLInputElement).value)));
}

function onContextSliderKeydown(event: KeyboardEvent) {
  let next: null | number = null;
  if (event.key === 'ArrowLeft' || event.key === 'ArrowDown') next = modelForm.contextValue - CONTEXT_KEY_STEP;
  else if (event.key === 'ArrowRight' || event.key === 'ArrowUp') next = modelForm.contextValue + CONTEXT_KEY_STEP;
  else if (event.key === 'PageDown') next = modelForm.contextValue - CONTEXT_PAGE_STEP;
  else if (event.key === 'PageUp') next = modelForm.contextValue + CONTEXT_PAGE_STEP;
  else if (event.key === 'Home') next = CONTEXT_MIN;
  else if (event.key === 'End') next = CONTEXT_MAX;
  if (next === null) return;
  event.preventDefault();
  setManualContext(clampContext(next));
}

function resetModelEditorToAuto() {
  const model = editingModel.value?.model;
  if (!model) return;
  setContextAuto();
  modelForm.multimodal = Boolean(model.autoMultimodal);
  clearModelFormErrors();
}

function modelRowContextLabel(model: ModelCapabilityView) {
  const manual = model.contextLengthSource === 'manual';
  const value = manual ? model.contextLength : model.autoContextLength;
  return `输入 ${manual ? '手动' : '自动'} ${formatContextLength(value)}`;
}

function modelRowImageLabel(model: ModelCapabilityView) {
  if (model.multimodalSource === 'manual') return `图片输入 ${model.multimodal ? '手动开启' : '手动关闭'}`;
  return `图片输入 ${model.multimodal ? '自动支持' : '自动不支持'}`;
}

function modelRowSummary(model: ModelCapabilityView) {
  return `${modelRowContextLabel(model)} · ${modelRowImageLabel(model)} · 成本 ${clampStar(model.costStars)}/10 · 性能 ${clampStar(model.performanceStars)}/10`;
}

function starSourceLabel(model: ModelCapabilityView, field: 'costStarsSource' | 'performanceStarsSource') {
  if (model[field] === 'manual') return '手动登记';
  return '默认估值（可在弹窗内调整）';
}

function setMultimodalDraft(event: Event) {
  modelForm.multimodal = (event.target as HTMLInputElement).checked;
  modelForm.error = '';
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

async function saveModelEditor() {
  if (savingModelSettings.value || !editingModel.value || modelForm.contextError) return;
  const { provider, model } = editingModel.value;
  const contextLength = modelForm.autoContext ? null : modelForm.contextValue;
  const autoMultimodal = Boolean(model.autoMultimodal);
  const multimodalOverride = modelForm.multimodal === autoMultimodal ? null : modelForm.multimodal;
  const starsPatch: { costStars?: number; performanceStars?: number } = {};
  if (clampStar(model.costStars) !== modelForm.costStars) starsPatch.costStars = clampStar(modelForm.costStars);
  if (clampStar(model.performanceStars) !== modelForm.performanceStars) starsPatch.performanceStars = clampStar(modelForm.performanceStars);
  savingModelSettings.value = true;
  modelForm.error = '';
  pageError.value = '';
  notice.value = '';
  try {
    await saveModelPreference(provider.id, model.id, { contextLength, multimodal: multimodalOverride, ...starsPatch });
    notice.value = `已保存模型 ${model.id} 的输入上下文、图片输入与成本/性能星设置；是否加入聊天仍由列表勾选单独控制。`;
    modelEditorOpen.value = false;
    editingModel.value = null;
    await loadOverview();
  } catch (error) {
    modelForm.error = error instanceof Error ? error.message : String(error);
  } finally {
    savingModelSettings.value = false;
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
    description="配置 OpenAI 兼容模型源，拉取后由你勾选要加入聊天的模型；模型卡片保持紧凑，点击“编辑模型”在弹窗中配置输入上下文上限、图片输入与 1–10 星成本/性能（Auto 路由按星级选最便宜/最强）。输出长度不在本页设置。"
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
            <span class="text-xs text-muted-foreground">拉取不会自动加入聊天。勾选“加入聊天”后，聊天页才会显示；详细参数在“编辑模型”弹窗中修改。</span>
          </div>
          <div v-if="!provider.models?.length" class="mt-3 text-sm text-muted-foreground">
            尚未拉取模型清单。点击“拉取模型清单”读取此模型源当前可用的模型；拉取后需要自行勾选。
          </div>
          <div v-else class="mt-3 divide-y divide-border overflow-hidden rounded-lg border border-border bg-background-deep/40">
            <div
              v-for="model in provider.models"
              :key="model.id"
              class="flex flex-wrap items-center gap-3 px-3 py-3"
              :data-model-id="model.id"
            >
              <label class="inline-flex shrink-0 items-center gap-2 text-xs font-medium text-foreground">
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
              <div class="min-w-0 flex-1">
                <div class="break-all font-mono text-xs font-medium text-foreground">{{ model.id }}</div>
                <div v-if="model.ownedBy" class="mt-0.5 text-[11px] text-muted-foreground">{{ model.ownedBy }}</div>
                <div class="mt-0.5 text-[11px] text-muted-foreground">{{ modelRowSummary(model) }}</div>
              </div>
              <button
                type="button"
                class="h-8 shrink-0 rounded-md border border-border bg-background px-3 text-xs font-medium text-foreground transition-colors hover:border-primary/50 hover:text-primary"
                :aria-label="`编辑模型 ${model.id} 配置`"
                @click="openModelEditor(provider, model)"
              >
                编辑模型
              </button>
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

    <div
      v-if="modelEditorOpen && editingModel"
      class="fixed inset-0 z-[1100] flex items-center justify-center bg-black/50 p-4"
      role="dialog"
      aria-modal="true"
      aria-label="编辑模型配置"
    >
      <div class="w-full max-w-2xl rounded-lg border border-border bg-card p-5 shadow-xl">
        <div class="flex items-start justify-between gap-3">
          <div class="min-w-0">
            <h3 class="text-base font-semibold text-foreground">编辑模型</h3>
            <div class="mt-1 break-all font-mono text-xs text-foreground">{{ editingModel.model.id }}</div>
            <div class="mt-0.5 text-[11px] text-muted-foreground">{{ editingModel.provider.displayName }} / {{ editingModel.provider.id }}</div>
          </div>
          <button type="button" class="shrink-0 text-sm text-muted-foreground hover:text-foreground" @click="closeModelEditor">关闭</button>
        </div>

        <div v-if="modelForm.contextError || modelForm.error" class="mt-3 rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-sm text-red-600 dark:text-red-400" role="alert">
          {{ modelForm.contextError || modelForm.error }}
        </div>

        <div class="mt-4 space-y-4">
          <div>
            <label for="model-context-input" class="text-xs font-medium text-foreground">输入上下文上限</label>
            <div class="mt-1 flex flex-wrap items-center gap-2">
              <input
                id="model-context-input"
                type="text"
                inputmode="text"
                autocomplete="off"
                spellcheck="false"
                class="h-9 w-48 rounded-md border border-border bg-background px-3 font-mono text-sm text-foreground outline-none focus:border-primary disabled:opacity-60"
                :value="modelForm.contextText"
                :placeholder="contextInputPlaceholder()"
                :disabled="savingModelSettings"
                @input="onContextTextInput"
              />
              <span class="text-xs text-muted-foreground">tokens</span>
              <span class="ml-auto rounded-full border border-border bg-background-deep px-2 py-0.5 font-mono text-[11px] text-primary">
                {{ contextStateLabel() }}
              </span>
            </div>
            <div class="mt-1 text-[11px] leading-5 text-muted-foreground">
              留空即自动（{{ formatContextLength(editingModel.model.autoContextLength) }}）；可直接输入 <code>256K</code>、<code>1M</code> 或精确 token 数（K=1024）。手动范围 {{ formatCapacity(CONTEXT_MIN) }}–{{ formatCapacity(CONTEXT_MAX) }}。
            </div>
          </div>

          <div class="rounded-lg border border-border bg-background-deep/50 p-3">
            <div class="flex flex-wrap items-center justify-between gap-2">
              <span class="text-xs text-foreground">
                滑块微调
                <span class="ml-1 font-mono text-[11px] text-muted-foreground">{{ formatCapacity(CONTEXT_MIN) }}–{{ formatCapacity(CONTEXT_MAX) }}</span>
              </span>
              <span class="font-mono text-[11px] text-primary">{{ contextStateLabel() }}</span>
            </div>
            <input
              id="model-context-slider"
              type="range"
              class="mt-3 h-2 w-full cursor-pointer accent-primary disabled:cursor-not-allowed disabled:opacity-50"
              :value="contextSliderValue()"
              :min="CONTEXT_MIN"
              :max="CONTEXT_MAX"
              step="1"
              :disabled="savingModelSettings || modelForm.autoContext"
              aria-label="输入上下文上限滑块"
              :aria-valuetext="contextStateLabel()"
              @input="onContextSliderInput"
              @keydown="onContextSliderKeydown"
            />
            <div class="mt-1 flex justify-between font-mono text-[10px] text-muted-foreground">
              <span>{{ formatCapacity(CONTEXT_MIN) }}</span>
              <span>{{ formatCapacity(CONTEXT_MAX) }}</span>
            </div>
            <div v-if="modelForm.autoContext" class="mt-2 text-[11px] leading-5 text-muted-foreground">
              当前使用自动识别。选择下面的 128K/256K/512K/1M 预设，或在上方输入框填写具体数值后，会切换为手动。
            </div>
            <div v-else class="mt-2 text-[11px] leading-5 text-muted-foreground">
              拖动滑块按 1K 微调；方向键 ±1K，PageUp/PageDown ±64K，Home/End 到最小/最大值。
            </div>
            <div class="mt-3 flex flex-wrap items-center gap-1.5" role="group" aria-label="输入上下文预设">
              <button
                v-for="preset in CONTEXT_PRESETS"
                :key="preset.label"
                type="button"
                class="h-7 rounded-md border px-2 font-mono text-[11px] transition-colors disabled:opacity-50"
                :class="contextPresetActive(preset) ? 'border-primary bg-primary/10 font-semibold text-primary' : 'border-border bg-background text-muted-foreground hover:border-primary/50 hover:text-primary'"
                :aria-pressed="contextPresetActive(preset)"
                :data-context-preset="preset.label"
                :disabled="savingModelSettings"
                @click="setContextPreset(preset)"
              >
                {{ preset.label }}
              </button>
            </div>
          </div>

          <div>
            <label class="inline-flex items-center gap-2 text-sm text-foreground">
              <input
                type="checkbox"
                class="h-4 w-4 accent-primary"
                :checked="modelForm.multimodal"
                :disabled="savingModelSettings"
                @change="setMultimodalDraft"
              />
              支持图片输入
            </label>
            <div class="mt-1 text-[11px] leading-5 text-muted-foreground">
              自动识别：{{ editingModel.model.autoMultimodal ? '支持图片' : '不支持图片' }} · 当前来源：{{ sourceLabel(editingModel.model.multimodalSource) }}。与自动值相同的选择会保持自动。
            </div>
          </div>

          <div class="rounded-lg border border-border bg-background-deep/50 p-3">
            <div class="text-xs font-medium text-foreground">模型成本与性能（1–10 星，仅供路由选择）</div>
            <div class="mt-1 text-[11px] leading-5 text-muted-foreground">
              星越高：成本越贵、性能越强。内置路由按任务复杂度选择——简单任务取成本星最低的候选，复杂任务取性能星最高的候选。星级是你登记的偏好，不代替 Token 费用估算。
            </div>
            <div class="mt-3 space-y-3">
              <div>
                <div class="flex flex-wrap items-center justify-between gap-2">
                  <label for="model-cost-stars" class="text-xs text-foreground">成本</label>
                  <span class="font-mono text-[11px] text-primary" data-cost-stars-value>{{ modelForm.costStars }} / 10 · {{ starRow(modelForm.costStars) }}</span>
                </div>
                <input
                  id="model-cost-stars"
                  v-model.number="modelForm.costStars"
                  type="range"
                  min="1"
                  max="10"
                  step="1"
                  class="mt-2 h-2 w-full cursor-pointer accent-primary disabled:cursor-not-allowed disabled:opacity-50"
                  :disabled="savingModelSettings"
                  aria-label="模型成本星级（1-10，越高越贵）"
                  :aria-valuetext="`成本 ${modelForm.costStars} / 10 星`"
                />
                <div class="mt-1 flex justify-between text-[10px] text-muted-foreground">
                  <span>1 · 便宜</span><span>10 · 昂贵</span>
                </div>
                <div class="mt-0.5 text-[11px] text-muted-foreground">当前：{{ starSourceLabel(editingModel.model, 'costStarsSource') }} · 默认 {{ editingModel.model.costStars ?? 5 }} → 现在 {{ modelForm.costStars }}</div>
              </div>
              <div>
                <div class="flex flex-wrap items-center justify-between gap-2">
                  <label for="model-performance-stars" class="text-xs text-foreground">性能</label>
                  <span class="font-mono text-[11px] text-primary" data-performance-stars-value>{{ modelForm.performanceStars }} / 10 · {{ starRow(modelForm.performanceStars) }}</span>
                </div>
                <input
                  id="model-performance-stars"
                  v-model.number="modelForm.performanceStars"
                  type="range"
                  min="1"
                  max="10"
                  step="1"
                  class="mt-2 h-2 w-full cursor-pointer accent-primary disabled:cursor-not-allowed disabled:opacity-50"
                  :disabled="savingModelSettings"
                  aria-label="模型性能星级（1-10，越高越强）"
                  :aria-valuetext="`性能 ${modelForm.performanceStars} / 10 星`"
                />
                <div class="mt-1 flex justify-between text-[10px] text-muted-foreground">
                  <span>1 · 较弱</span><span>10 · 最强</span>
                </div>
                <div class="mt-0.5 text-[11px] text-muted-foreground">当前：{{ starSourceLabel(editingModel.model, 'performanceStarsSource') }} · 默认 {{ editingModel.model.performanceStars ?? 5 }} → 现在 {{ modelForm.performanceStars }}</div>
              </div>
            </div>
          </div>

          <div class="rounded-md border border-border bg-background-deep px-3 py-2 text-[11px] leading-5 text-muted-foreground">
            “恢复自动识别”只重置输入上下文与图片输入选项，不改变成本/性能星与列表里的“加入聊天”选择。输出长度不设置，避免异常截断。
          </div>
        </div>

        <div class="mt-5 flex flex-wrap items-center justify-between gap-2 border-t border-border pt-4">
          <button
            type="button"
            class="h-9 rounded-md border border-border bg-background-deep px-3 text-sm font-medium text-foreground transition-colors hover:border-primary/50 hover:text-primary disabled:opacity-50"
            :disabled="savingModelSettings"
            @click="resetModelEditorToAuto"
          >
            恢复自动识别
          </button>
          <div class="flex items-center gap-2">
            <button
              type="button"
              class="h-9 rounded-md border border-border bg-background-deep px-4 text-sm font-medium text-foreground disabled:opacity-50"
              :disabled="savingModelSettings"
              @click="closeModelEditor"
            >
              取消
            </button>
            <button
              type="button"
              class="h-9 rounded-md bg-primary px-4 text-sm font-medium text-primary-foreground transition-opacity hover:opacity-90 disabled:cursor-not-allowed disabled:opacity-50"
              :disabled="savingModelSettings || Boolean(modelForm.contextError)"
              @click="saveModelEditor"
            >
              {{ savingModelSettings ? '保存中…' : '保存设置' }}
            </button>
          </div>
        </div>
      </div>
    </div>
  </Page>
</template>
