<script lang="ts" setup>
import { Page } from '@vben/common-ui';

defineOptions({ name: 'AetherEvolveAbout' });

const repositoryUrl = 'https://github.com/HBase-Is-Not-Fish/AetherEvolve';
const docsUrl = `${repositoryUrl}/tree/main/docs`;
const authorUrl = 'https://github.com/HBase-Is-Not-Fish';

const mavenDependencies = [
  { artifact: 'spring-boot-starter-web', group: 'org.springframework.boot', note: 'Spring MVC、嵌入式 Tomcat、JSON', scope: 'compile', version: '4.2.1' },
  { artifact: 'spring-boot-starter-test', group: 'org.springframework.boot', note: 'JUnit、Spring Test', scope: 'test', version: '4.2.1' },
  { artifact: 'spring-boot-starter-parent', group: 'org.springframework.boot', note: 'Spring Boot 依赖与插件版本管理', scope: 'parent', version: '4.2.1' },
  { artifact: 'sqlite-jdbc', group: 'org.xerial', note: 'SQLite WAL：DAG检查点与更新状态本地存储', scope: 'compile', version: '3.46.1.3' },
];

const resolvedDependencies = [
  { name: 'Spring Boot', version: '4.2.1' },
  { name: 'Spring Framework', version: '7.1.1' },
  { name: 'Spring Web MVC', version: '7.1.1' },
  { name: 'Apache Tomcat Embed Core', version: '11.0.30' },
  { name: 'Jackson Databind', version: '3.1.9' },
  { name: 'SQLite JDBC', version: '3.46.1.3' },
  { name: 'Vben Admin', version: '5.7.0' },
];

const buildPlugins = [
  { name: 'maven-compiler-plugin', version: '3.16.0', note: 'Java release 25' },
  { name: 'spring-boot-maven-plugin', version: '4.2.1', note: 'repackage 可执行 jar' },
  { name: 'maven-resources-plugin', version: '父工程管理', note: '复制 Vben dist 与第三方许可证到发行 jar' },
];
</script>

<template>
  <Page title="关于-太衍(AetherEvolve)">
    <template #description>
      <p class="mt-3 text-sm/6 text-foreground">
    平权智能体节点 · 多轮聊天 · 模型源配置 · Token 账本 · 统一执行观测地基 · 任务DAG · 版本化自更新 · 节点可观测 · 步步生长。
      </p>
    </template>

    <div class="card-box p-5">
      <h5 class="text-lg text-foreground">基本信息</h5>
      <dl class="mt-4 grid grid-cols-1 gap-x-6 sm:grid-cols-2 md:grid-cols-3 xl:grid-cols-6">
        <div class="border-t border-border py-4">
          <dt class="text-sm/6 font-medium text-foreground">项目</dt>
          <dd class="mt-1 text-sm/6 text-foreground sm:mt-2">太衍 AetherEvolve</dd>
        </div>
        <div class="border-t border-border py-4">
          <dt class="text-sm/6 font-medium text-foreground">当前核心版本</dt>
              <dd class="mt-1 text-sm/6 text-foreground sm:mt-2"><code>0.0.8.0</code>（执行可观测性：一屏查看 ReAct 运行、DAG 任务、工具调用、上下文与 O0 事件，支持暂停恢复取消；累计最小 ReAct、模型成本性能星与 Auto 路由、Chat Lite；早期开发验证中）</dd>
        </div>
        <div class="border-t border-border py-4">
          <dt class="text-sm/6 font-medium text-foreground">作者</dt>
          <dd class="mt-1 text-sm/6 text-foreground sm:mt-2"><a :href="authorUrl" class="vben-link" target="_blank" rel="noreferrer">虎鲸不是鱼</a></dd>
        </div>
        <div class="border-t border-border py-4">
          <dt class="text-sm/6 font-medium text-foreground">开源许可</dt>
          <dd class="mt-1 text-sm/6 text-foreground sm:mt-2">Apache License 2.0（代码与文档）</dd>
        </div>
        <div class="border-t border-border py-4">
          <dt class="text-sm/6 font-medium text-foreground">代码仓库</dt>
          <dd class="mt-1 break-words text-sm/6 text-foreground sm:mt-2"><a :href="repositoryUrl" class="vben-link" target="_blank" rel="noreferrer">HBase-Is-Not-Fish/AetherEvolve</a></dd>
        </div>
        <div class="border-t border-border py-4">
          <dt class="text-sm/6 font-medium text-foreground">使用文档</dt>
          <dd class="mt-1 text-sm/6 text-foreground sm:mt-2"><a :href="docsUrl" class="vben-link" target="_blank" rel="noreferrer">打开太衍文档</a></dd>
        </div>
      </dl>
    </div>

    <div class="card-box mt-6 p-5">
      <div class="flex flex-wrap items-baseline justify-between gap-2">
        <h5 class="text-lg text-foreground">Maven 依赖</h5>
        <span class="font-mono text-xs text-muted-foreground">pom.xml · direct / managed</span>
      </div>
      <div class="mt-4 overflow-x-auto">
        <table class="w-full text-left text-sm text-foreground">
          <thead class="text-muted-foreground">
            <tr>
              <th class="pb-3 pr-4 font-medium">artifact</th>
              <th class="pb-3 pr-4 font-medium">版本</th>
              <th class="pb-3 pr-4 font-medium">scope</th>
              <th class="pb-3 font-medium">用途</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in mavenDependencies" :key="item.artifact" class="border-t border-border">
              <td class="py-3 pr-4">
                <div class="font-medium">{{ item.artifact }}</div>
                <div class="mt-0.5 font-mono text-xs text-muted-foreground">{{ item.group }}</div>
              </td>
              <td class="py-3 pr-4 font-mono">{{ item.version }}</td>
              <td class="py-3 pr-4"><span class="rounded-full border border-border bg-background-deep px-2 py-0.5 font-mono text-xs text-primary">{{ item.scope }}</span></td>
              <td class="py-3 text-muted-foreground">{{ item.note }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>

    <div class="mt-6 grid gap-4 lg:grid-cols-3">
      <div class="card-box p-5 lg:col-span-2">
        <h5 class="text-lg text-foreground">运行时依赖</h5>
        <ul class="mt-4 grid gap-2 sm:grid-cols-2">
          <li v-for="item in resolvedDependencies" :key="item.name" class="flex items-center justify-between gap-4 rounded-md border border-border bg-background-deep px-3 py-2 text-sm text-foreground">
            <span class="font-medium">{{ item.name }}</span>
            <code class="font-mono text-xs text-muted-foreground">{{ item.version }}</code>
          </li>
        </ul>
      </div>
      <div class="card-box p-5">
        <h5 class="text-lg text-foreground">Maven 构建插件</h5>
        <ul class="mt-4 space-y-3">
          <li v-for="item in buildPlugins" :key="item.name" class="border-l-2 border-primary pl-3">
            <code class="font-mono text-xs text-foreground">{{ item.name }} {{ item.version }}</code>
            <div class="mt-0.5 text-xs text-muted-foreground">{{ item.note }}</div>
          </li>
        </ul>
      </div>
    </div>

    <div class="mt-6 flex flex-col gap-2 border-t border-border pt-4 text-xs text-muted-foreground sm:flex-row sm:justify-between">
      <span>太衍 AetherEvolve</span>
      <span>Windows 与 Linux 平权节点 · 自铸新我，敢换新天</span>
    </div>
  </Page>
</template>
