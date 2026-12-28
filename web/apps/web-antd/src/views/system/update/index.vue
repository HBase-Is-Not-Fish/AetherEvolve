<script lang="ts" setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue';

import { Page } from '@vben/common-ui';
import { useAccessStore } from '@vben/stores';

defineOptions({ name: 'AetherUpdateCenter' });

const accessStore = useAccessStore();
const status = ref<any>(null);
const busy = ref(false);
const message = ref('请选择在线 URL 或本地 .zip 更新包。');
const lastResult = ref<any>(null);
const url = ref('');
const sha256 = ref('');
const activateNow = ref(true);
const fileInput = ref<HTMLInputElement>();
const github = ref<any>(null);
const githubBusy = ref(false);
const githubError = ref('');
const selectedReleaseTag = ref('');
let unmounted = false;

const selectedRelease = computed(() => github.value?.compiledReleases?.find((item: any) => item.tag === selectedReleaseTag.value));
const sourceOnlyReleases = computed(() => github.value?.releases?.filter((item: any) => !item.compiled) || []);

function authHeaders(extra: Record<string, string> = {}) {
  const headers: Record<string, string> = { ...extra };
  if (accessStore.accessToken) headers.Authorization = `Bearer ${accessStore.accessToken}`;
  return headers;
}

async function requestJson(path: string, init: RequestInit = {}) {
  const response = await fetch(path, init);
  let body: any = null;
  try {
    body = await response.json();
  } catch {
    body = { ok: false, error: { message: `HTTP ${response.status}` } };
  }
  if (!response.ok || body?.ok === false) {
    throw new Error(body?.error?.message || body?.message || `HTTP ${response.status}`);
  }
  return body;
}

async function loadStatus() {
  try {
    status.value = await requestJson('/api/v1/updates', { headers: authHeaders() });
  } catch (error) {
    message.value = `读取更新状态失败：${error instanceof Error ? error.message : String(error)}`;
  }
}

async function discoverGitHub(refresh = true) {
  if (githubBusy.value) return;
  githubBusy.value = true;
  try {
    github.value = await requestJson(`/api/v1/updates/github/releases?refresh=${refresh}`, { headers: authHeaders() });
    githubError.value = '';
    const selectedStillExists = github.value.compiledReleases?.some((item: any) => item.tag === selectedReleaseTag.value);
    if (!selectedStillExists) selectedReleaseTag.value = '';
  } catch (error) {
    githubError.value = error instanceof Error ? error.message : String(error);
  } finally {
    githubBusy.value = false;
  }
}

async function installSelectedRelease(release: any) {
  if (!release?.packageAsset?.url) {
    message.value = '该 Release 没有可用的编译 zip 包。';
    return;
  }
  selectedReleaseTag.value = release.tag;
  url.value = release.packageAsset.url;
  sha256.value = release.packageAsset.sha256 || '';
  await installByUrl();
}

function openReleasePage(release?: any) {
  const target = release?.htmlUrl || github.value?.htmlUrl || status.value?.githubReleasesUrl;
  if (target) window.open(target, '_blank', 'noopener,noreferrer');
}

async function waitForRestart(targetVersion: string) {
  message.value = `已切换到 ${targetVersion}，等待 supervisor 重启并确认健康...`;
  for (let index = 0; index < 80 && !unmounted; index += 1) {
    await new Promise((resolve) => setTimeout(resolve, 500));
    try {
      const response = await fetch(`/api/v1/version?ts=${Date.now()}`);
      if (response.ok) {
        const body = await response.json();
        if (body.coreVersion === targetVersion) {
          await new Promise((resolve) => setTimeout(resolve, 1200));
          message.value = `升级/回退完成：节点当前运行 ${targetVersion}，服务健康。`;
          message.value += ' 重启后内存登录令牌失效，即将返回登录页重新登录。';
          window.setTimeout(() => window.location.assign('/auth/login'), 1400);
          return;
        }
      }
    } catch {
      // supervisor is replacing the child process; transient connection errors are expected.
    }
  }
  if (!unmounted) message.value = '等待重启超时，请稍后在更新状态里核对活动版本；旧版本指针仍保留用于回退。';
}

async function applyResult(result: any) {
  lastResult.value = result;
  if (result?.restartRequested) {
    await waitForRestart(result.toVersion);
  } else {
    if (result?.restartRequired) message.value = '变更已写入，但当前不是 supervisor 模式：请手工重启服务后生效。';
    await loadStatus();
  }
}

async function installByUrl() {
  if (!url.value.trim()) {
    message.value = '请输入 .zip 更新包的 http(s) URL。';
    return;
  }
  busy.value = true;
  message.value = '下载更新包、校验清单、隔离预验并准备切换...（不会影响当前版本直到预验通过）';
  try {
    const result = await requestJson('/api/v1/updates/download', {
      method: 'POST',
      headers: authHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ url: url.value.trim(), sha256: sha256.value.trim() || undefined, activate: activateNow.value }),
    });
    if (result.activated) await applyResult(result);
    else {
      lastResult.value = result;
      message.value = `版本 ${result.package?.version} 已通过预验并暂存，尚未切换活动版本。`;
      await loadStatus();
    }
  } catch (error) {
    message.value = `在线更新失败：${error instanceof Error ? error.message : String(error)}`;
    await loadStatus();
  } finally {
    busy.value = false;
  }
}

async function installByUpload() {
  const file = fileInput.value?.files?.[0];
  if (!file) {
    message.value = '请先选择本地 .zip 更新包。';
    return;
  }
  busy.value = true;
  message.value = '上传更新包、逐项校验 SHA-256、隔离预验并准备切换...';
  try {
    const form = new FormData();
    form.append('file', file);
    form.append('activate', String(activateNow.value));
    if (sha256.value.trim()) form.append('sha256', sha256.value.trim());
    const result = await requestJson('/api/v1/updates/upload', { method: 'POST', headers: authHeaders(), body: form });
    if (result.activated) await applyResult(result);
    else {
      lastResult.value = result;
      message.value = `版本 ${result.package?.version} 已通过预验并暂存，尚未切换活动版本。`;
      await loadStatus();
    }
  } catch (error) {
    message.value = `本地更新失败：${error instanceof Error ? error.message : String(error)}`;
    await loadStatus();
  } finally {
    busy.value = false;
  }
}

async function activateInstalled(item: any) {
  busy.value = true;
  message.value = `预验并切换到 ${item.version}...`;
  try {
    const result = await requestJson('/api/v1/updates/activate', {
      method: 'POST',
      headers: authHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ version: item.version, sha256: item.sha256, autoRestart: true }),
    });
    await applyResult(result);
  } catch (error) {
    message.value = `激活失败：${error instanceof Error ? error.message : String(error)}`;
    await loadStatus();
  } finally {
    busy.value = false;
  }
}

async function rollbackPrevious() {
  busy.value = true;
  message.value = '预验上一版本并准备回退...';
  try {
    const result = await requestJson('/api/v1/updates/rollback', {
      method: 'POST',
      headers: authHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ autoRestart: true }),
    });
    await applyResult(result);
  } catch (error) {
    message.value = `回退未执行：${error instanceof Error ? error.message : String(error)}`;
  } finally {
    busy.value = false;
  }
}

function shortSha(value: unknown) {
  return typeof value === 'string' ? `${value.slice(0, 12)}…` : '--';
}

onMounted(() => {
  void loadStatus();
  void discoverGitHub(false);
});
onBeforeUnmount(() => { unmounted = true; });
</script>

<template>
  <Page title="更新中心" description="在线 URL / 本地上传 · 校验与隔离预验 · 原子切换 · 失败自动回退">
    <template #extra>
      <div class="flex flex-wrap gap-2">
        <button class="h-9 rounded-md border border-border bg-background-deep px-4 text-sm font-medium text-foreground disabled:opacity-50" :disabled="busy" @click="loadStatus">刷新状态</button>
        <button class="h-9 rounded-md border border-border bg-background-deep px-4 text-sm font-medium text-foreground disabled:opacity-50" :disabled="busy || !status?.previous" @click="rollbackPrevious">回退到上一版本</button>
      </div>
    </template>

    <div class="mb-4 rounded-lg border border-border bg-card px-4 py-3 text-sm">
      <div class="flex flex-wrap items-center gap-x-4 gap-y-2">
        <span class="font-medium text-foreground">当前运行：{{ status?.currentVersion || '--' }}</span>
        <span class="text-muted-foreground">活动指针：{{ status?.active?.version || '--' }}</span>
        <span class="text-muted-foreground">上一版本：{{ status?.previous?.version || '无' }}</span>
        <span class="rounded-full border border-border px-2 py-0.5 text-xs text-muted-foreground">{{ status?.supervisorMode ? 'Supervisor 模式 · 可自动重启/回退' : '直接进程模式 · 激活后需手工重启' }}</span>
      </div>
      <p class="mt-2 text-muted-foreground">{{ message }}</p>
      <p v-if="busy" class="mt-1 text-xs text-primary">处理中：真实预验要启动候选 JVM，请稍候，当前服务仍在运行。</p>
    </div>

    <div class="mb-4 rounded-xl border border-border bg-card p-5">
      <div class="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h3 class="font-medium text-foreground">GitHub Release 自动发现</h3>
          <p class="mt-1 text-xs text-muted-foreground">只读公开 GitHub Releases（后端缓存60秒，不消耗浏览器跨域额度）：识别已编译 zip，列出仅源码的轻量发布；不会自动下载或安装。</p>
        </div>
        <div class="flex flex-wrap gap-2">
          <span class="rounded-full border border-border px-2 py-1 font-mono text-xs text-muted-foreground">{{ github?.repository || status?.githubRepository || 'HBase-Is-Not-Fish/AetherEvolve' }}</span>
          <button class="h-9 rounded-md bg-primary px-4 text-sm font-medium text-primary-foreground disabled:opacity-50" :disabled="githubBusy" @click="discoverGitHub(true)">{{ githubBusy ? '正在探测...' : '检测最新版' }}</button>
          <button class="h-9 rounded-md border border-border bg-background-deep px-4 text-sm font-medium text-foreground" @click="openReleasePage()">打开 Releases 页面 ↗</button>
        </div>
      </div>
      <p v-if="githubError" class="mt-3 rounded-md border border-amber-500/40 bg-amber-500/10 px-3 py-2 text-xs text-foreground">GitHub 探测暂时失败：{{ githubError }}。仍可点击“打开 Releases 页面”或手工填写已知的 zip URL。</p>

      <div v-if="github" class="mt-4 grid gap-4 lg:grid-cols-2">
        <div class="rounded-lg border border-border bg-background-deep p-4">
          <div class="flex flex-wrap items-center gap-2">
            <span class="text-sm font-medium text-foreground">最新编译版</span>
            <span v-if="github.updateAvailable" class="rounded-full bg-primary px-2 py-0.5 text-xs text-primary-foreground">发现新版本 {{ github.latestCompiled?.version }}</span>
            <span v-else-if="github.latestCompiled" class="rounded-full border border-border px-2 py-0.5 text-xs text-muted-foreground">没有比当前 {{ github.currentVersion }} 更高的编译版</span>
            <span v-else class="rounded-full border border-border px-2 py-0.5 text-xs text-muted-foreground">暂无带编译 zip 的 Release</span>
          </div>
          <template v-if="github.latestCompiled">
            <div class="mt-3 flex flex-wrap items-center gap-2">
              <span class="font-mono text-lg text-foreground">{{ github.latestCompiled.tag }}</span>
              <span class="text-sm text-foreground">{{ github.latestCompiled.title }}</span>
              <span v-if="github.latestCompiled.prerelease" class="rounded-full border border-border px-2 py-0.5 text-xs text-muted-foreground">Pre-release</span>
            </div>
            <p class="mt-1 text-xs text-muted-foreground">发布 {{ github.latestCompiled.publishedAt?.slice(0, 10) }} · 包 {{ github.latestCompiled.packageAsset?.name }} · {{ github.latestCompiled.packageAsset?.size || '?' }} bytes</p>
            <p class="mt-2 whitespace-pre-wrap text-xs text-muted-foreground">{{ github.latestCompiled.notesPreview }}</p>
            <div class="mt-3 flex flex-wrap gap-2">
              <button class="h-8 rounded-md bg-primary px-3 text-xs font-medium text-primary-foreground disabled:opacity-50" :disabled="busy" @click="installSelectedRelease(github.latestCompiled)">下载并更新到 {{ github.latestCompiled.version }}</button>
              <button class="h-8 rounded-md border border-border px-3 text-xs text-foreground" @click="openReleasePage(github.latestCompiled)">查看该版本 Release 页面 ↗</button>
            </div>
            <p class="mt-2 break-all font-mono text-[11px] text-muted-foreground">资产SHA256：{{ github.latestCompiled.packageAsset?.sha256 || 'GitHub未返回digest，可打开Release核对SHA256SUMS' }}</p>
          </template>
        </div>
        <div class="rounded-lg border border-border bg-background-deep p-4">
          <div class="text-sm font-medium text-foreground">选择已编译的 Release 包</div>
          <p class="mt-1 text-xs text-muted-foreground">仅列出确实带有 <code>aether-evolve-X.Y.Z.A.zip</code> 资产的 Release；选择后自动填入下方 URL 与可用 SHA-256，再按“下载 → 校验 → 预验”。</p>
          <select v-model="selectedReleaseTag" class="mt-3 h-10 w-full rounded-md border border-border bg-background px-3 text-sm text-foreground outline-none focus:border-primary" :disabled="githubBusy || !github.compiledReleases?.length">
            <option value="">{{ github.compiledReleases?.length ? '请选择已编译版本...' : '没有可选的编译版 Release' }}</option>
            <option v-for="item in github.compiledReleases" :key="item.tag" :value="item.tag">{{ item.tag }} · {{ item.title }} · {{ item.prerelease ? 'Pre-release' : 'Release' }}</option>
          </select>
          <div class="mt-3 flex flex-wrap gap-2">
            <button class="h-8 rounded-md border border-border px-3 text-xs text-foreground disabled:opacity-50" :disabled="busy || !selectedRelease" @click="installSelectedRelease(selectedRelease)">下载并安装所选版本</button>
            <button class="h-8 rounded-md border border-border px-3 text-xs text-foreground disabled:opacity-50" :disabled="!selectedRelease" @click="openReleasePage(selectedRelease)">查看所选 Release ↗</button>
          </div>
          <p v-if="selectedRelease" class="mt-2 break-all text-xs text-muted-foreground">已选 {{ selectedRelease.tag }}：{{ selectedRelease.htmlUrl }}</p>
        </div>
      </div>

      <div v-if="sourceOnlyReleases.length" class="mt-4 border-t border-border pt-3">
        <div class="text-xs font-medium text-foreground">仅源码的轻量发布（无编译附件，GitHub 自动提供 Source code zip/tar.gz）</div>
        <div class="mt-2 flex flex-wrap gap-2">
          <button v-for="item in sourceOnlyReleases" :key="item.tag" class="rounded-full border border-border px-3 py-1 text-xs text-muted-foreground hover:text-foreground" @click="openReleasePage(item)">{{ item.tag }} · 更新说明与源码 ↗</button>
        </div>
      </div>
      <p class="mt-3 text-xs text-muted-foreground">若 GitHub API 不可达或匿名额度用尽：直接点“打开 Releases 页面”，或从资产的下载 URL 复制到下方在线地址；CDN 同规范同样可填。当前自带仓库地址可通过后端 <code>aether.update.github.repo</code> 更改。</p>
    </div>

    <div class="grid gap-4 lg:grid-cols-2">
      <div class="rounded-xl border border-border bg-card p-5">
        <h3 class="font-medium text-foreground">在线下载更新包</h3>
        <p class="mt-1 text-xs text-muted-foreground">填写 GitHub Release 资产或自建 CDN 上的 .zip 直链；后缀/元数据规范见 docs/releases/RELEASE_STANDARD.md。</p>
            <input v-model="url" class="mt-4 h-10 w-full rounded-md border border-border bg-background px-3 text-sm text-foreground outline-none focus:border-primary" placeholder="https://github.com/.../releases/download/v0.0.5.0/aether-evolve-0.0.5.0.zip" :disabled="busy" />
        <button class="mt-3 h-9 rounded-md bg-primary px-4 text-sm font-medium text-primary-foreground disabled:opacity-50" :disabled="busy" @click="installByUrl">下载 → 校验 → 预验{{ activateNow ? ' → 切换' : ' → 暂存' }}</button>
      </div>

      <div class="rounded-xl border border-border bg-card p-5">
        <h3 class="font-medium text-foreground">本地上传已下载的更新包</h3>
        <p class="mt-1 text-xs text-muted-foreground">离线把 .zip 给节点：不依赖外部网络，同样执行完整性与隔离预验。</p>
        <input ref="fileInput" type="file" accept=".zip,application/zip" class="mt-4 block w-full text-sm text-foreground file:mr-3 file:rounded-md file:border-0 file:bg-background-deep file:px-3 file:py-2 file:text-foreground" :disabled="busy" />
        <button class="mt-3 h-9 rounded-md bg-primary px-4 text-sm font-medium text-primary-foreground disabled:opacity-50" :disabled="busy" @click="installByUpload">上传 → 校验 → 预验{{ activateNow ? ' → 切换' : ' → 暂存' }}</button>
      </div>
    </div>

    <div class="mt-4 grid gap-3 rounded-xl border border-border bg-card p-5 text-sm md:grid-cols-[1fr_auto] md:items-center">
      <div>
        <label class="flex items-center gap-2 font-medium text-foreground"><input v-model="activateNow" type="checkbox" :disabled="busy" />校验/预验通过后立即切换并自动重启</label>
        <p class="mt-1 text-xs text-muted-foreground">取消勾选则仅暂存，可在下方列表里另行激活。降级也是同一流程：上传更低版本号包即可。</p>
      </div>
      <div>
        <label class="text-xs text-muted-foreground">可选：期望的包 SHA-256（强烈建议从 Release 的 SHA256SUMS 复制）</label>
        <input v-model="sha256" class="mt-1 h-9 w-full rounded-md border border-border bg-background px-3 font-mono text-xs text-foreground md:w-96" placeholder="sha256 of .zip（留空则只用包内清单校验完整性）" :disabled="busy" />
      </div>
    </div>

    <div class="mt-4 rounded-xl border border-border bg-card p-5">
      <div class="flex items-center justify-between gap-2">
        <h3 class="font-medium text-foreground">已暂存版本（版本化制品目录）</h3>
        <span class="text-xs text-muted-foreground">updateRoot: {{ status?.updateRoot || '--' }}</span>
      </div>
      <div class="mt-4 overflow-x-auto">
        <table class="w-full text-left text-sm">
          <thead class="text-muted-foreground"><tr><th class="pb-2 pr-4">版本</th><th class="pb-2 pr-4">SHA-256</th><th class="pb-2 pr-4">来源/格式</th><th class="pb-2">操作</th></tr></thead>
          <tbody>
            <tr v-for="item in status?.installed || []" :key="item.version" class="border-t border-border">
              <td class="py-3 pr-4 font-mono">{{ item.version }}<span v-if="item.version === status?.active?.version" class="ml-2 rounded-full bg-primary px-2 py-0.5 text-xs text-primary-foreground">活动</span></td>
              <td class="py-3 pr-4 font-mono text-xs text-muted-foreground" :title="item.sha256">{{ shortSha(item.sha256) }}</td>
              <td class="py-3 pr-4 text-xs text-muted-foreground">{{ item.source || '--' }} · {{ item.legacy ? '旧版兼容包' : 'aether-release.v1' }}</td>
              <td class="py-3"><button class="rounded-md border border-border px-3 py-1 text-xs text-foreground disabled:opacity-50" :disabled="busy || item.version === status?.active?.version" @click="activateInstalled(item)">{{ item.version === status?.active?.version ? '当前' : '预验并激活' }}</button></td>
            </tr>
            <tr v-if="!status?.installed?.length"><td colspan="4" class="py-4 text-sm text-muted-foreground">尚无暂存版本。上传或从 URL 下载第一个更新包后会出现在这里。</td></tr>
          </tbody>
        </table>
      </div>
    </div>

    <div class="mt-4 grid gap-4 lg:grid-cols-2">
      <div class="rounded-xl border border-border bg-card p-5 text-sm">
        <h3 class="font-medium text-foreground">更新安全边界</h3>
        <ul class="mt-2 list-disc space-y-1 pl-5 text-xs text-muted-foreground">
          <li>只有 <code>core</code> 包可切换；<code>plugin</code>/<code>plugin-library</code> 规范已预埋，安装接口返回501。</li>
          <li>接受带 <code>aether-release.json</code> 的新包，以及 <code>aether-evolve-X.Y.Z.A/lib/aether-X.Y.Z.A.jar</code> 布局的旧版 zip（如 v0.0.0.0）。</li>
          <li>预验在独立 JVM、临时端口、临时 workRoot 中运行，确认 <code>/health</code> 与核心版本一致，失败不改活动指针。</li>
          <li>supervisor 重启新版本若启动失败/超时，会原子切回上一版本并重新拉起；已安装候选保留以便排查。</li>
          <li>更新包是受信任代码。请用可信 GitHub/CDN 源，并尽量填写 Release <code>SHA256SUMS</code> 中的期望包 SHA-256。</li>
        </ul>
      </div>
      <div class="rounded-xl border border-border bg-card p-5 text-sm">
        <h3 class="font-medium text-foreground">最近状态</h3>
        <p class="mt-2 text-xs text-muted-foreground">上次失败：{{ status?.lastFailed?.version || '无' }} {{ status?.lastFailedReason ? `· ${status.lastFailedReason}` : '' }}</p>
        <pre class="mt-3 max-h-56 overflow-auto whitespace-pre-wrap rounded-md bg-background-deep p-3 text-xs text-foreground">{{ JSON.stringify(lastResult || status?.history?.slice(-4) || [], null, 2) }}</pre>
      </div>
    </div>
  </Page>
</template>
