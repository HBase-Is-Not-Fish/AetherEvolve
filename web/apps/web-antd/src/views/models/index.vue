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
  contextText: string;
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

const overview = ref<ModelsOverview | null>(null);
const loading = ref(true);
const pageError = ref('');
const notice = ref('');
const modalOpen = ref(false);
const editingId = ref<null | string>(null);
const savingProvider = ref(false);
const formError = ref('');
const busyProviders = reactive<Record<string, boolean>>({});
const savingModels = reactive<Record<string, boolean>>({});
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

function draftFor(providerId: string, model: ModelCapabilityView): ModelDraft {
  return (
    modelDrafts[modelKey(providerId, model.id)] ?? {
      contextText: model.contextLength === null || model.contextLength === undefined ? '' : String(model.contextLength),
      multimodal: Boolean(model.multimodal),
    }
  );
}

function setContextDraft(providerId: string, model: ModelCapabilityView, event: Event) {
  draftFor(providerId, model).contextText = (event.target as HTMLInputElement).value;
}

function setMultimodalDraft(providerId: string, model: ModelCapabilityView, event: Event) {
  draftFor(providerId, model).multimodal = (event.target as HTMLInputElement).checked;
}

function resetDrafts(data: ModelsOverview) {
  for (const key of Object.keys(modelDrafts)) delete modelDrafts[key];
  for (const provider of data.providers ?? []) {
    for (const model of provider.models ?? []) {
      modelDrafts[modelKey(provider.id, model.id)] = {
        contextText: model.contextLength === null || model.contextLength === undefined ? '' : String(model.contextLength),
        multimodal: Boolean(model.multimodal),
      };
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
    const count = result?.source?.models?.length ?? 0;
    notice.value = `已从 ${provider.displayName} 拉取 ${count} 个模型。`;
    await loadOverview();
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
  if (provider.builtIn) return;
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
    }
  } catch (error) {
    formError.value = error instanceof Error ? error.message : String(error);
  } finally {
    savingProvider.value = false;
  }
}

async function removeProvider(provider: ModelProviderView) {
  if (provider.builtIn) return;
  const confirmed = window.confirm(`删除模型源「${provider.displayName}」？其模型清单缓存也会移除。`);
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
  const contextText = draft.contextText.trim();
  let contextLength: null | number = null;
  if (contextText !== '') {
    const parsed = Number(contextText);
    if (!Number.isInteger(parsed) || parsed <= 0) {
      pageError.value = `模型 ${model.id} 的上下文长度必须是正整数，或留空使用自动值。`;
      return;
    }
    contextLength = parsed === (model.autoContextLength ?? null) ? null : parsed;
  }
  const autoMultimodal = Boolean(model.autoMultimodal);
  const multimodalOverride = draft.multimodal === autoMultimodal ? null : draft.multimodal;
  savingModels[key] = true;
  pageError.value = '';
  notice.value = '';
  try {
    await saveModelPreference(provider.id, model.id, contextLength, multimodalOverride);
    notice.value = `已保存模型 ${model.id} 的上下文/多模态设置。`;
    await loadOverview();
  } catch (error) {
    pageError.value = error instanceof Error ? error.message : String(error);
  } finally {
    savingModels[key] = false;
  }
}

async function resetModel(provider: ModelProviderView, model: ModelCapabilityView) {
  const key = modelKey(provider.id, model.id);
  savingModels[key] = true;
  pageError.value = '';
  notice.value = '';
  try {
    await saveModelPreference(provider.id, model.id, null, null);
    notice.value = `已恢复模型 ${model.id} 的自动识别值。`;
    await loadOverview();
  } catch (error) {
    pageError.value = error instanceof Error ? error.message : String(error);
  } finally {
    savingModels[key] = false;
  }
}

onMounted(async () => {
  await loadOverview();
});
</script>

<template>
  <Page
    title="模型"
    description="配置 OpenAI 兼容模型源，拉取模型清单，并管理上下文长度与多模态能力；聊天页会使用这里启用的模型。"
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
              v-if="!provider.builtIn"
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
            <h4 class="text-sm font-semibold text-foreground">模型（{{ provider.models?.length ?? 0 }}）</h4>
            <span class="text-xs text-muted-foreground">上下文长度与多模态优先自动识别；识别不到时可手动设置。清空上下文长度或点击“恢复自动”会回到自动值。</span>
          </div>
          <div v-if="!provider.models?.length" class="mt-3 text-sm text-muted-foreground">
            尚未拉取模型清单。点击“拉取模型清单”读取此模型源当前可用的模型。
          </div>
          <div v-else class="mt-3 overflow-x-auto">
            <table class="w-full text-left text-sm">
              <thead class="text-xs text-muted-foreground">
                <tr>
                  <th class="pb-2 pr-4 font-medium">模型 ID</th>
                  <th class="pb-2 pr-4 font-medium">上下文长度</th>
                  <th class="pb-2 pr-4 font-medium">多模态</th>
                  <th class="pb-2 pr-4 font-medium">来源</th>
                  <th class="pb-2 font-medium">操作</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="model in provider.models" :key="model.id" class="border-t border-border align-top">
                  <td class="py-3 pr-4">
                    <div class="break-all font-mono text-xs font-medium text-foreground">{{ model.id }}</div>
                    <div v-if="model.ownedBy" class="mt-1 text-xs text-muted-foreground">{{ model.ownedBy }}</div>
                    <div v-if="model.inputModalities?.length" class="mt-1 text-[11px] text-muted-foreground">
                      输入：{{ model.inputModalities.join(' / ') }}
                    </div>
                  </td>
                  <td class="py-3 pr-4">
                    <input
                      :value="draftFor(provider.id, model).contextText"
                      type="number"
                      min="1"
                      step="1"
                      inputmode="numeric"
                      class="h-8 w-32 rounded-md border border-border bg-background px-2 font-mono text-xs text-foreground outline-none focus:border-primary"
                      :placeholder="model.autoContextLength ? String(model.autoContextLength) : '未识别'"
                      :aria-label="`模型 ${model.id} 上下文长度`"
                      @input="setContextDraft(provider.id, model, $event)"
                    />
                    <div class="mt-1 text-[11px] text-muted-foreground">
                      自动：{{ formatContextLength(model.autoContextLength) }} · {{ sourceLabel(model.contextLengthSource) }}
                    </div>
                  </td>
                  <td class="py-3 pr-4">
                    <label class="inline-flex items-center gap-2 text-xs text-foreground">
                      <input
                        :checked="draftFor(provider.id, model).multimodal"
                        type="checkbox"
                        class="h-4 w-4 accent-primary"
                        @change="setMultimodalDraft(provider.id, model, $event)"
                      />
                      支持图片输入
                    </label>
                    <div class="mt-1 text-[11px] text-muted-foreground">
                      自动：{{ model.autoMultimodal ? '是' : '否' }} · {{ sourceLabel(model.multimodalSource) }}
                    </div>
                  </td>
                  <td class="py-3 pr-4">
                    <div class="space-y-1 text-[11px] text-muted-foreground">
                      <div>上下文：{{ sourceLabel(model.contextLengthSource) }}</div>
                      <div>多模态：{{ sourceLabel(model.multimodalSource) }}</div>
                    </div>
                  </td>
                  <td class="py-3">
                    <div class="flex flex-wrap gap-2">
                      <button
                        type="button"
                        class="h-8 rounded-md bg-primary px-3 text-xs font-medium text-primary-foreground transition-opacity hover:opacity-90 disabled:cursor-not-allowed disabled:opacity-50"
                        :disabled="savingModels[modelKey(provider.id, model.id)]"
                        @click="saveModel(provider, model)"
                      >
                        {{ savingModels[modelKey(provider.id, model.id)] ? '保存中…' : '保存' }}
                      </button>
                      <button
                        type="button"
                        class="h-8 rounded-md border border-border bg-background-deep px-3 text-xs font-medium text-foreground transition-colors hover:border-primary/50 hover:text-primary disabled:opacity-50"
                        :disabled="savingModels[modelKey(provider.id, model.id)]"
                        @click="resetModel(provider, model)"
                      >
                        恢复自动
                      </button>
                    </div>
                  </td>
                </tr>
              </tbody>
            </table>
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
          本版只支持 OpenAI 兼容协议（openai-compatible）。SK 按当前策略明文保存与显示。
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
            <div class="mt-1 text-[11px] text-muted-foreground">OpenAI 兼容接口根地址，通常以 /v1 结尾。</div>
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
