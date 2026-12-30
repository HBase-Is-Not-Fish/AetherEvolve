const fs = require('node:fs');
const path = require('node:path');
const { startObservabilityStub } = require('./support/observability-stub.cjs');

const repoRoot = path.resolve(__dirname, '..', '..');
const webDir = path.join(repoRoot, 'web');
let playwright;
try {
  playwright = require(path.join(webDir, 'node_modules', 'playwright'));
} catch {
  playwright = require('playwright');
}

const baseUrl = (process.argv[2] || 'http://127.0.0.1:8080').replace(/\/$/, '');
const screenshotPath = process.argv[3];
const suffix = Date.now();
const providerId = `obs-ui-provider-${suffix}`;
const providerName = '观测 UI 测试源';
const MODEL = 'obs-ui-model';
const REACT_TOKEN = `OBS_UI_REACT_GOAL_${suffix}`;
const DAG_TOKEN = `OBS_UI_DAG_GOAL_${suffix}`;
const RETRY_TOKEN = `OBS_UI_RETRY_GOAL_${suffix}`;
const CANCEL_TOKEN = `OBS_UI_CANCEL_GOAL_${suffix}`;
const REACT_GOAL = `${REACT_TOKEN}：调用 system-info 查询当前节点真实的 Java 版本与操作系统，并把读数写进最终回答。`;
const DAG_GOAL = `${DAG_TOKEN}：多 Stage / 多子图 / 扇出扇入 / 跨层边 / N:N 节点，用于执行观测 DAG Graph 验收。`;
const RETRY_GOAL = `${RETRY_TOKEN}：首次 file-read 失败，外部创建文件后从 UI 重试恢复。`;
const CANCEL_GOAL = `${CANCEL_TOKEN}：长 delay 任务，从 UI 取消并核对 interrupt 结果。`;
const RETRY_PATH = `obs-ui-smoke/heal-${suffix}.txt`;

function toolDagNode(id, title, dependsOn) {
  return {
    id,
    title,
    kind: 'tool',
    toolName: 'system-info',
    arguments: {},
    dependsOn,
    timeoutMs: 5000,
  };
}

function assert(condition, message) {
  if (!condition) throw new Error(message);
}

function shotTarget(shotSuffix) {
  if (!screenshotPath) return null;
  const extension = path.extname(screenshotPath) || '.png';
  const base = extension ? screenshotPath.slice(0, -extension.length) : screenshotPath;
  return shotSuffix ? `${base}-${shotSuffix}${extension}` : screenshotPath;
}

async function shot(page, shotSuffix) {
  const target = shotTarget(shotSuffix);
  if (!target) return;
  fs.mkdirSync(path.dirname(path.resolve(target)), { recursive: true });
  await page.screenshot({ path: target, fullPage: true });
}

async function waitForText(page, text, timeout = 15000) {
  if (typeof page.waitForFunction === 'function') {
    await page.waitForFunction((expected) => document.body.innerText.includes(expected), text, { timeout });
    return;
  }
  const deadline = Date.now() + timeout;
  let last = '';
  while (Date.now() < deadline) {
    try {
      last = await page.innerText();
    } catch {
      // The drawer may be in the middle of a transition; retry until the deadline.
      last = '';
    }
    if (last.includes(text)) return;
    await new Promise((resolve) => setTimeout(resolve, 150));
  }
  throw new Error(`Timed out waiting for text in locator: ${text}; last text: ${last.slice(0, 300)}`);
}

async function api(method, pathname, body, token) {
  const headers = {};
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  if (token) headers.Authorization = `Bearer ${token}`;
  const response = await fetch(baseUrl + pathname, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await response.text();
  let payload;
  try {
    payload = text ? JSON.parse(text) : {};
  } catch {
    payload = { raw: text };
  }
  if (!response.ok || payload?.ok === false) {
    throw new Error(`${method} ${pathname} failed: HTTP ${response.status} ${text.slice(0, 600)}`);
  }
  return payload;
}

async function apiToken() {
  const login = await api('POST', '/api/v1/auth/login', { username: 'AetherEvolve', password: '123456' });
  return login.accessToken;
}

async function apiAllowFailedRecord(method, pathname, body, token) {
  const response = await fetch(baseUrl + pathname, {
    method,
    headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await response.text();
  let payload;
  try {
    payload = text ? JSON.parse(text) : {};
  } catch {
    payload = { raw: text };
  }
  if (!response.ok) {
    throw new Error(`${method} ${pathname} failed: HTTP ${response.status} ${text.slice(0, 600)}`);
  }
  return payload;
}

async function waitForReactRun(token, runId) {
  const deadline = Date.now() + 30_000;
  let last;
  while (Date.now() < deadline) {
    const payload = await api('GET', `/api/v1/react/runs/${encodeURIComponent(runId)}`, undefined, token);
    last = payload.run;
    if (['canceled', 'completed', 'failed', 'limited', 'timeout'].includes(last.status)) return last;
    await new Promise((resolve) => setTimeout(resolve, 400));
  }
  throw new Error(`ReAct run did not finish: ${JSON.stringify(last)}`);
}

async function waitForDagTask(token, taskId) {
  const deadline = Date.now() + 20_000;
  let last;
  while (Date.now() < deadline) {
    last = await api('GET', `/api/v1/tasks/${encodeURIComponent(taskId)}`, undefined, token);
    if (['canceled', 'failed', 'succeeded'].includes(last.status)) return last;
    await new Promise((resolve) => setTimeout(resolve, 300));
  }
  throw new Error(`DAG task did not finish: ${JSON.stringify(last)}`);
}

async function seed(stub) {
  const token = await apiToken();
  const created = await api('POST', '/api/v1/models/providers', {
    id: providerId,
    displayName: providerName,
    type: 'openai-compatible',
    baseUrl: stub.baseUrl,
    apiKey: 'obs-ui-placeholder',
    fallbackBaseUrls: [],
    timeoutMs: 15000,
    enabled: true,
  }, token);
  assert(created.source?.id === providerId || created.provider?.id === providerId || created.id === providerId,
    `created provider response unexpected: ${JSON.stringify(created).slice(0, 300)}`);
  await api('POST', `/api/v1/models/providers/${encodeURIComponent(providerId)}/discover?refresh=true`, undefined, token);
  await api('PUT', `/api/v1/models/providers/${encodeURIComponent(providerId)}/model-preferences`, {
    modelId: MODEL,
    selected: true,
  }, token);

  const dagCreated = await api('POST', '/api/v1/tasks', {
    goal: DAG_GOAL,
    autoStart: true,
    maxParallelism: 4,
    nodes: [
      // Main subgraph: 1:N fan-out, N:1 fan-in, an N:N node, a 1:1 chain tail
      // and a skip edge (intake -> release) routed through intermediate stages.
      toolDagNode('intake', '采集节点信息', []),
      toolDagNode('check-java', '检查 Java 版本', ['intake']),
      toolDagNode('check-os', '检查操作系统', ['intake']),
      toolDagNode('check-memory', '检查内存读数', ['intake']),
      toolDagNode('join', '汇总检查结果', ['check-java', 'check-os', 'check-memory']),
      toolDagNode('release', '发布汇总结果', ['intake', 'join']),
      toolDagNode('publish', '交叉发布结果', ['join', 'check-os']),
      toolDagNode('audit', '审计发布', ['publish']),
      toolDagNode('notify', '通知发布', ['publish']),
      // Second independent subgraph: a pure 1:1 chain.
      toolDagNode('backup-plan', '备份计划', []),
      toolDagNode('backup-run', '执行备份', ['backup-plan']),
      toolDagNode('backup-verify', '校验备份', ['backup-run']),
      // Third component: an isolated node with no edges.
      toolDagNode('standalone', '孤立巡检节点', []),
    ],
  }, token);
  const taskId = dagCreated.taskId;
  const task = await waitForDagTask(token, taskId);
  assert(task.status === 'succeeded', `seeded DAG task must succeed, got ${task.status}: ${JSON.stringify(task.error)}`);

  const retryCreated = await api('POST', '/api/v1/tasks', {
    goal: RETRY_GOAL,
    autoStart: true,
    maxParallelism: 1,
    nodes: [
      {
        id: 'heal',
        title: '等待外部文件后读取',
        kind: 'tool',
        toolName: 'file-read',
        arguments: { path: RETRY_PATH },
        dependsOn: [],
        timeoutMs: 5000,
        maxAttempts: 1,
      },
    ],
  }, token);
  const retryTaskId = retryCreated.taskId;
  const retryTask = await waitForDagTask(token, retryTaskId);
  assert(retryTask.status === 'failed', `retry seed must fail first, got ${retryTask.status}`);
  // Create the missing file through the public tool API: the UI retry must
  // then succeed without changing the plan.
  await api('POST', '/api/v1/tools/file-write/invoke', {
    arguments: { path: RETRY_PATH, content: 'ui-retry-ok' },
  }, token);

  const cancelCreated = await api('POST', '/api/v1/tasks', {
    goal: CANCEL_GOAL,
    autoStart: true,
    maxParallelism: 1,
    nodes: [
      {
        id: 'wait',
        title: '长等待节点',
        kind: 'delay',
        durationMs: 600000,
        dependsOn: [],
      },
    ],
  }, token);
  const cancelTaskId = cancelCreated.taskId;
  const cancelDeadline = Date.now() + 10_000;
  let cancelSeed;
  while (Date.now() < cancelDeadline) {
    cancelSeed = await api('GET', `/api/v1/tasks/${encodeURIComponent(cancelTaskId)}`, undefined, token);
    if (cancelSeed.status === 'running' && cancelSeed.nodes?.some((node) => node.status === 'running')) break;
    await new Promise((resolve) => setTimeout(resolve, 150));
  }
  assert(cancelSeed?.status === 'running', `cancel seed must be running, got ${cancelSeed?.status}`);

  // Seed the ReAct run last so its completion events stay inside the O0 tab's
  // initial 50-event (latest-first) page after the larger DAG fixture.
  const reactCreated = await api('POST', '/api/v1/react/runs', {
    goal: REACT_GOAL,
    provider: providerId,
    model: MODEL,
    allowedTools: ['system-info'],
    sessionId: 'obs-ui-smoke',
    limits: {
      maxRounds: 5,
      maxToolCalls: 3,
      timeoutMs: 60_000,
      maxReviewRounds: 4,
      maxReviewToolCalls: 3,
      requireReviewRecheck: true,
    },
  }, token);
  const runId = reactCreated.run.runId;
  const run = await waitForReactRun(token, runId);
  assert(run.status === 'completed', `seeded ReAct run must complete, got ${run.status}: ${JSON.stringify(run.error)}`);
  assert(run.review?.status === 'passed', `seeded ReAct review must pass, got ${JSON.stringify(run.review?.status)}`);

  // A direct tool call without taskId exercises the "unlinked task" display and summary list.
  await api('POST', '/api/v1/tools/system-info/invoke', { arguments: {} }, token);
  // A failed tool record has top-level ok=false; the detail UI must still open it.
  const failed = await apiAllowFailedRecord('POST', '/api/v1/tools/file-read/invoke', {
    arguments: { path: `obs-ui-smoke/missing-${suffix}.txt` },
  }, token);
  assert(failed.status === 'failed' && failed.ok === false,
    `seeded file-read call should fail as expected: ${JSON.stringify(failed).slice(0, 300)}`);

  return { runId, taskId, retryTaskId, cancelTaskId, token };
}

async function cleanupProvider() {
  try {
    const token = await apiToken();
    await api('DELETE', `/api/v1/models/providers/${encodeURIComponent(providerId)}`, undefined, token);
  } catch {
    // Best-effort cleanup; test result is already recorded.
  }
}

async function login(page) {
  await page.goto(`${baseUrl}/`, { waitUntil: 'domcontentloaded', timeout: 30000 });
  await page.waitForTimeout(2500);
  const inputs = page.locator('input');
  assert((await inputs.count()) >= 2, 'login form inputs not found');
  await inputs.nth(0).fill('AetherEvolve');
  await inputs.nth(1).fill('123456');
  await page.locator('button').filter({ hasText: /^登录$/ }).last().click();
  await page.waitForURL((url) => url.href.includes('/workspace'), { timeout: 15000 });
  await page.waitForTimeout(800);
  console.log('UI_LOGIN_OK');
}

(async () => {
  const stub = await startObservabilityStub();
  let browser;
  try {
    const seeded = await seed(stub);
    const token = seeded.token;
    console.log(`OBS_DATA_SEEDED run=${seeded.runId} task=${seeded.taskId} retry=${seeded.retryTaskId} cancel=${seeded.cancelTaskId}`);

    browser = await playwright.chromium.launch({
      headless: true,
      executablePath: process.env.AETHER_BROWSER_PATH || undefined,
      args: ['--no-sandbox', '--no-proxy-server'],
    });
    const page = await browser.newPage({ viewport: { width: 1640, height: 1120 } });
    const errors = [];
    page.on('console', (message) => {
      if (message.type() === 'error' && !message.text().includes('Permissions policy violation')) errors.push(message.text());
    });
    page.on('pageerror', (error) => errors.push(`PAGEERR ${error.message}`));

    await login(page);
    await page.goto(`${baseUrl}/#/observability`, { waitUntil: 'domcontentloaded', timeout: 30000 });
    await waitForText(page, '执行观测');
    await waitForText(page, '运行总览');
    await waitForText(page, '数据水位');
    await waitForText(page, '逐消息 token 未采集');
    await waitForText(page, '执行总数');
    await waitForText(page, '模型 Token');
    await waitForText(page, '工具调用');
    await waitForText(page, 'O0 事件');
    await waitForText(page, REACT_TOKEN);
    await waitForText(page, DAG_TOKEN);
    await waitForText(page, '最后刷新');
    await page.waitForFunction(() => !document.body.innerText.includes('登录成功'), null, { timeout: 8000 }).catch(() => {});
    await page.waitForTimeout(800);
    console.log('UI_OBSERVABILITY_KPI_AND_HEALTH_OK');
    await shot(page, 'main');

    // Run overview filters: kind filter, then text search.
    const typeSelect = page.locator('select').filter({ has: page.locator('option[value="react"]') }).first();
    await typeSelect.selectOption('react');
    await page.waitForTimeout(400);
    let bodyText = await page.locator('body').innerText();
    assert(bodyText.includes(REACT_TOKEN), 'React row should remain when filtering type=react');
    assert(!bodyText.includes(DAG_TOKEN), 'DAG row should be hidden when filtering type=react');
    assert(!bodyText.includes(RETRY_TOKEN), 'retry DAG row should be hidden when filtering type=react');
    assert(!bodyText.includes(CANCEL_TOKEN), 'cancel DAG row should be hidden when filtering type=react');
    await typeSelect.selectOption('all');
    await page.waitForTimeout(300);
    const search = page.getByPlaceholder('目标 / 运行 ID / 模型 / 复核结论');
    await search.fill(REACT_TOKEN);
    await page.waitForTimeout(400);
    bodyText = await page.locator('body').innerText();
    assert(bodyText.includes(REACT_TOKEN), 'React row should match its goal search');
    assert(!bodyText.includes(DAG_TOKEN), 'DAG row should be filtered out by a React goal search');
    await search.fill('');
    await page.waitForTimeout(300);
    console.log('UI_OBSERVABILITY_RUN_FILTER_OK');

    // ReAct detail: budgets, final answer, timelines, context and O0 events.
    const reactRow = page.locator('tr').filter({ hasText: REACT_TOKEN }).first();
    await reactRow.getByRole('button', { name: '查看', exact: true }).click();
    const reactDialog = page.getByRole('dialog', { name: 'ReAct 运行详情' });
    await reactDialog.waitFor({ state: 'visible', timeout: 15000 });
    await waitForText(reactDialog, '预算与真实用量');
    await waitForText(reactDialog, '最终回答');
    await waitForText(reactDialog, '终态复核');
    await waitForText(reactDialog, 'OBS_UI_FINAL_ANSWER');
    await waitForText(reactDialog, 'Act 时间线');
    await waitForText(reactDialog, 'Review 时间线');
    await waitForText(reactDialog, 'locked · 显式模型锁定');
    await waitForText(reactDialog, '已进入宿主');
    let reactText = await reactDialog.innerText();
    for (const expected of ['Act 模型轮次', 'Act 工具尝试', '活动耗时', 'Review 轮次', 'Review 工具尝试', '复核 · pass', '运行已终止']) {
      assert(reactText.includes(expected), `ReAct detail missing expected text: ${expected}`);
    }
    assert(!reactText.includes('工具错误'), 'successful ReAct detail should not show a tool error');
    console.log('UI_OBSERVABILITY_REACT_OVERVIEW_OK');
    await shot(page, 'react-overview');

    await reactDialog.getByRole('button', { name: /^上下文/ }).click();
    await waitForText(reactDialog, '持久化消息');
    await waitForText(reactDialog, '逐消息 token 数未采集');
    await waitForText(reactDialog, '不是 token 数');
    await waitForText(reactDialog, '逐轮实际上报 usage');
    await waitForText(reactDialog, 'Act 上下文');
    await waitForText(reactDialog, 'Review 上下文');
    await waitForText(reactDialog, 'tool_calls');
    reactText = await reactDialog.innerText();
    assert(reactText.includes('消息构成'), 'context browser is missing the composition summary');
    assert(reactText.includes('不是每一轮请求的完整 prompt 快照'), 'context browser is missing the prompt snapshot boundary');
    assert(reactText.includes('OBS_UI_FINAL_ANSWER'), 'persisted assistant final message is missing in the context browser');
    await reactDialog.getByRole('button', { name: /^Review 上下文/ }).click();
    await waitForText(reactDialog, 'Review 阶段');
    await waitForText(reactDialog, 'fresh read-only system-info re-check passed');
    console.log('UI_OBSERVABILITY_CONTEXT_OK');
    await shot(page, 'react-context');

    await reactDialog.getByRole('button', { name: /^O0 事件/ }).click();
    await waitForText(reactDialog, 'O0 执行事件');
    await waitForText(reactDialog, 'react.run.completed');
    await waitForText(reactDialog, 'tool.call.completed');
    await waitForText(reactDialog, 'model.call.completed');
    console.log('UI_OBSERVABILITY_REACT_EVENTS_OK');
    await shot(page, 'react-events');
    await reactDialog.getByRole('button', { name: '关闭', exact: true }).click();
    await reactDialog.waitFor({ state: 'hidden', timeout: 15000 });

    // DAG detail, its tool tab, and navigation from tool detail back to the DAG.
    const dagRow = page.locator('tr').filter({ hasText: DAG_TOKEN }).first();
    await dagRow.getByRole('button', { name: '查看', exact: true }).click();
    const dagDialog = page.getByRole('dialog', { name: 'DAG 任务详情' });
    await dagDialog.waitFor({ state: 'visible', timeout: 15000 });
    await waitForText(dagDialog, 'DAG Graph');
    await waitForText(dagDialog, 'Attempts');
    await waitForText(dagDialog, '检查 Java 版本');
    await waitForText(dagDialog, '汇总检查结果');
    await waitForText(dagDialog, 'system-info');
    await waitForText(dagDialog, '并行上限');
    let dagText = await dagDialog.innerText();
    assert(dagText.includes('成功'), 'DAG detail is missing a succeeded node state label');
    assert(dagText.includes('v1'), 'DAG detail is missing the plan revision');
    await waitForText(dagDialog, '13 个节点 · 14 条有向边 · 5 个 Stage · 3 个子图');
    assert((await dagDialog.locator('[data-dag-node]').count()) === 13, 'DAG Graph must render all thirteen node boxes');
    assert((await dagDialog.locator('[data-dag-edge]').count()) === 14, 'DAG Graph must render all fourteen directed edges');
    assert((await dagDialog.locator('[data-dag-arrow]').count()) === 14, 'DAG Graph must render an arrowhead for every edge');
    assert((await dagDialog.locator('[data-dag-stage]').count()) === 5, 'DAG Graph must render five stage bands');
    assert((await dagDialog.locator('[data-dag-relation-count]').count()) === 5, 'DAG Graph must show all five relation classes');
    for (const edge of [
      ['intake', 'check-java'],
      ['intake', 'check-os'],
      ['intake', 'check-memory'],
      ['check-java', 'join'],
      ['check-os', 'join'],
      ['check-memory', 'join'],
      ['join', 'release'],
      ['intake', 'release'],
      ['join', 'publish'],
      ['check-os', 'publish'],
      ['publish', 'audit'],
      ['publish', 'notify'],
      ['backup-plan', 'backup-run'],
      ['backup-run', 'backup-verify'],
    ]) {
      const edgeLocator = dagDialog.locator(`[data-dag-edge="${edge[0]}->${edge[1]}"]`);
      assert((await edgeLocator.count()) === 1, `DAG Graph edge missing: ${edge[0]} -> ${edge[1]}`);
      assert((await edgeLocator.getAttribute('data-dag-edge-from')) === edge[0], `DAG Graph edge direction source wrong: ${edge[0]} -> ${edge[1]}`);
      assert((await edgeLocator.getAttribute('data-dag-edge-to')) === edge[1], `DAG Graph edge direction target wrong: ${edge[0]} -> ${edge[1]}`);
      const pathData = await edgeLocator.locator('path').first().getAttribute('d');
      assert(pathData && pathData.startsWith('M ') && pathData.includes('C '), `DAG Graph edge has no drawable path: ${edge[0]} -> ${edge[1]}`);
    }
    // The skip edge must be routed through intermediate stages, not one direct stroke.
    const skipPath = await dagDialog.locator('[data-dag-edge="intake->release"] path').first().getAttribute('d');
    assert((skipPath.match(/ C /g) || []).length >= 2, 'skip-layer edge must route through virtual waypoints');
    dagText = await dagDialog.innerText();
    assert(dagText.includes('5 个 Stage'), 'DAG detail must report all stages');
    assert(dagText.includes('3 个子图'), 'DAG detail must report multiple subgraphs');
    assert(dagText.includes('子图 A') && dagText.includes('子图 B') && dagText.includes('独立节点 C'), 'DAG Graph must label all connected components');
    assert((await dagDialog.locator('[data-dag-node="intake"]').getAttribute('data-dag-component')) === 'A', 'intake must belong to component A');
    assert((await dagDialog.locator('[data-dag-node="backup-plan"]').getAttribute('data-dag-component')) === 'B', 'backup-plan must belong to component B');
    assert((await dagDialog.locator('[data-dag-node="standalone"]').getAttribute('data-dag-component')) === 'C', 'standalone must be its own component');
    const relationTexts = {
      chain: await dagDialog.locator('[data-dag-relation-count="chain"]').innerText(),
      fork: await dagDialog.locator('[data-dag-relation-count="fork"]').innerText(),
      join: await dagDialog.locator('[data-dag-relation-count="join"]').innerText(),
      mixed: await dagDialog.locator('[data-dag-relation-count="mixed"]').innerText(),
      isolated: await dagDialog.locator('[data-dag-relation-count="isolated"]').innerText(),
    };
    assert(relationTexts.chain.includes('7'), `1:1 chain count wrong: ${relationTexts.chain}`);
    assert(relationTexts.fork.includes('2'), `1:N fork count wrong: ${relationTexts.fork}`);
    assert(relationTexts.join.includes('1'), `N:1 join count wrong: ${relationTexts.join}`);
    assert(relationTexts.mixed.includes('2'), `N:N mixed count wrong: ${relationTexts.mixed}`);
    assert(relationTexts.isolated.includes('1'), `isolated count wrong: ${relationTexts.isolated}`);
    await waitForText(dagDialog, '最新检查点');
    await dagDialog.locator('[data-dag-node="intake"]').click();
    await page.waitForFunction(() => document.querySelectorAll('[data-dag-edge].text-primary').length === 4, null, { timeout: 5000 });
    await waitForText(dagDialog, 'STAGE 0');
    await waitForText(dagDialog, '入边 0 · 出边 4');
    await waitForText(dagDialog, '关系 1:N 扇出');
    await dagDialog.locator('[data-dag-node="publish"]').click();
    await page.waitForFunction(() => document.querySelectorAll('[data-dag-edge].text-primary').length === 4, null, { timeout: 5000 });
    await waitForText(dagDialog, '入边 2 · 出边 2');
    await waitForText(dagDialog, '关系 N:N 交叉');
    await waitForText(dagDialog, '祖先 5 · 后代 2');
    await dagDialog.locator('[data-dag-node="intake"]').click();
    await dagDialog.getByRole('button', { name: /适应/ }).waitFor({ state: 'visible', timeout: 5000 });
    console.log('UI_OBSERVABILITY_DAG_GRAPH_OK');
    await shot(page, 'dag');

    await dagDialog.getByRole('button', { name: /^工具调用/ }).click();
    await waitForText(dagDialog, '任务相关工具调用');
    await waitForText(dagDialog, 'system-info');
    await dagDialog.getByRole('button', { name: '详情', exact: true }).first().click();
    const toolDialog = page.getByRole('dialog', { name: '工具调用详情' });
    await toolDialog.waitFor({ state: 'visible', timeout: 15000 });
    await waitForText(toolDialog, '参数');
    await waitForText(toolDialog, '输出');
    await waitForText(toolDialog, 'O0 事件');
    await waitForText(toolDialog, 'javaVersion');
    let toolText = await toolDialog.innerText();
    assert(toolText.includes('查看关联执行'), 'tool detail is missing the related-execution link');
    assert(toolText.includes('tool.call.completed'), 'tool detail is missing its O0 events');
    console.log('UI_OBSERVABILITY_TOOL_DETAIL_OK');
    await shot(page, 'tool');
    await toolDialog.getByRole('button', { name: /查看关联执行/ }).click();
    await dagDialog.waitFor({ state: 'visible', timeout: 15000 });
    await toolDialog.waitFor({ state: 'hidden', timeout: 15000 });
    await dagDialog.getByRole('button', { name: '关闭', exact: true }).click();
    await dagDialog.waitFor({ state: 'hidden', timeout: 15000 });

    // UI retry: a failed task becomes runnable after the external environment heals.
    const retryRow = page.locator('tr').filter({ hasText: RETRY_TOKEN }).first();
    await retryRow.getByRole('button', { name: '查看', exact: true }).click();
    const retryDialog = page.getByRole('dialog', { name: 'DAG 任务详情' });
    await retryDialog.waitFor({ state: 'visible', timeout: 15000 });
    await waitForText(retryDialog, '失败');
    await retryDialog.locator('[data-dag-action="retry-task"]').click();
    const retryConfirm = page.locator('[data-dag-confirm]');
    await retryConfirm.waitFor({ state: 'visible', timeout: 5000 });
    await waitForText(retryConfirm, '重试当前任务');
    await retryConfirm.locator('[data-dag-confirm-submit]').click();
    const retried = await waitForDagTask(token, seeded.retryTaskId);
    assert(retried.status === 'succeeded', `UI retry should heal the task: ${JSON.stringify(retried.error)}`);
    await retryDialog.getByRole('button', { name: '刷新', exact: true }).click();
    await waitForText(retryDialog, '1 / 1');
    await waitForText(retryDialog, '已重新打开任务');
    console.log('UI_OBSERVABILITY_DAG_RETRY_ACTION_OK');
    await shot(page, 'dag-retry');
    await retryDialog.getByRole('button', { name: '关闭', exact: true }).click();
    await retryDialog.waitFor({ state: 'hidden', timeout: 15000 });

    // UI cancel: a running delay is interrupted and the task becomes canceled.
    const cancelRow = page.locator('tr').filter({ hasText: CANCEL_TOKEN }).first();
    await cancelRow.getByRole('button', { name: '查看', exact: true }).click();
    const cancelDialog = page.getByRole('dialog', { name: 'DAG 任务详情' });
    await cancelDialog.waitFor({ state: 'visible', timeout: 15000 });
    await waitForText(cancelDialog, '运行中');
    await cancelDialog.locator('[data-dag-action="cancel"]').click();
    const cancelConfirm = page.locator('[data-dag-confirm]');
    await cancelConfirm.waitFor({ state: 'visible', timeout: 5000 });
    await waitForText(cancelConfirm, '取消 DAG 任务');
    await cancelConfirm.locator('[data-dag-confirm-submit]').click();
    const canceled = await waitForDagTask(token, seeded.cancelTaskId);
    assert(canceled.status === 'canceled', `UI cancel should cancel the task: ${canceled.status}`);
    await cancelDialog.getByRole('button', { name: '刷新', exact: true }).click();
    await waitForText(cancelDialog, '已取消');
    await waitForText(cancelDialog, 'TASK_CANCELED');
    console.log('UI_OBSERVABILITY_DAG_CANCEL_ACTION_OK');
    await shot(page, 'dag-cancel');
    await cancelDialog.getByRole('button', { name: '关闭', exact: true }).click();
    await cancelDialog.waitFor({ state: 'hidden', timeout: 15000 });

    // Tools tab: server-side filter, empty state, reset, details.
    await page.getByRole('button', { name: /^工具调用/ }).first().click();
    await waitForText(page, '服务端筛选');
    await waitForText(page, '应用筛选');
    await waitForText(page, '匹配 ');
    // The page remounts when the explicit tab query is applied; wait for the
    // freshly mounted filter form and list before typing.
    await page.waitForTimeout(800);
    const toolNameInput = page.getByPlaceholder('如 system-info');
    await toolNameInput.fill('obs-ui-no-such-tool');
    await page.getByRole('button', { name: '应用筛选', exact: true }).click();
    try {
      await waitForText(page, '没有符合当前条件的工具调用记录', 6000);
    } catch {
      // A late remount can clear the input between fill and submit; retry once
      // against the settled form rather than treating it as a product failure.
      await toolNameInput.fill('obs-ui-no-such-tool');
      await page.getByRole('button', { name: '应用筛选', exact: true }).click();
      await waitForText(page, '没有符合当前条件的工具调用记录');
    }
    await page.getByRole('button', { name: '清空', exact: true }).click();
    await waitForText(page, '匹配 ');
    const toolsRow = page.locator('tr').filter({ hasText: 'system-info' }).first();
    await toolsRow.waitFor({ state: 'visible', timeout: 15000 });
    await waitForText(page, '未关联任务');
    await page.waitForTimeout(200);
    await shot(page, 'tools');
    await waitForText(page, 'file-read');
    // The retry seed now also produces file-read records (one failed, one
    // healed), so pick a failed one explicitly instead of relying on row order.
    const failedToolRow = page.locator('tr').filter({ hasText: 'file-read' }).filter({ hasText: '失败' }).first();
    await failedToolRow.waitFor({ state: 'visible', timeout: 15000 });
    await failedToolRow.getByRole('button', { name: '详情', exact: true }).click();
    const directToolDialog = page.getByRole('dialog', { name: '工具调用详情' });
    await directToolDialog.waitFor({ state: 'visible', timeout: 15000 });
    await waitForText(directToolDialog, '参数');
    await waitForText(directToolDialog, '输出');
    await waitForText(directToolDialog, 'O0 事件');
    await waitForText(directToolDialog, '工具错误：FILE_NOT_FOUND');
    await waitForText(directToolDialog, 'tool.call.completed');
    await shot(page, 'tool-failed');
    await directToolDialog.getByRole('button', { name: '关闭', exact: true }).click();
    await directToolDialog.waitFor({ state: 'hidden', timeout: 15000 });
    console.log('UI_OBSERVABILITY_TOOLS_LIST_OK');

    // O0 events and health tab.
    await page.getByRole('button', { name: /^O0 事件与健康/ }).first().click();
    await waitForText(page, 'O0 数据健康与水位');
    await waitForText(page, '事件总数');
    await waitForText(page, '最新 localSeq');
    await waitForText(page, 'Schema 版本');
    await waitForText(page, 'O0 已知缺口');
    await waitForText(page, 'react.run.completed');
    const eventSearch = page.getByPlaceholder('事件类型 / taskId / toolCallId / status / source');
    await eventSearch.fill('tool.call.completed');
    await page.waitForTimeout(400);
    const eventSearchText = await page.locator('body').innerText();
    assert(eventSearchText.includes('显示 ') && eventSearchText.includes('已载入 '), 'event search summary is missing');
    await eventSearch.fill('');
    await page.waitForTimeout(300);
    console.log('UI_OBSERVABILITY_EVENTS_HEALTH_OK');
    await shot(page, 'events');

    assert(errors.length === 0, `browser console errors: ${errors.slice(0, 6).join(' | ')}`);
    console.log('UI_OBSERVABILITY_SMOKE_OK');
  } finally {
    if (browser) await browser.close().catch(() => {});
    await cleanupProvider();
    await stub.close();
  }
})().catch((error) => {
  console.error(error.stack || error.message);
  process.exit(1);
});
