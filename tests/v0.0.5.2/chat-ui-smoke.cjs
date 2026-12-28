const fs = require('node:fs');
const path = require('node:path');
const { startStubServer } = require('./support/stub-openai.cjs');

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
const providerId = `chat-ui-${Date.now()}`;
const providerName = 'UI 聊天测试源';
const apiKey = 'sk-chat-ui-plain';

function assert(condition, message) {
  if (!condition) throw new Error(message);
}

async function cleanupProvider() {
  try {
    const login = await fetch(baseUrl + '/api/v1/auth/login', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: 'AetherEvolve', password: '123456' }),
    });
    if (!login.ok) return;
    const token = (await login.json()).accessToken;
    await fetch(`${baseUrl}/api/v1/models/providers/${encodeURIComponent(providerId)}`, {
      method: 'DELETE',
      headers: { Authorization: `Bearer ${token}` },
    });
  } catch {
    // Best-effort cleanup; test result already recorded.
  }
}

(async () => {
  const stub = await startStubServer();
  let browser;
  try {
    browser = await playwright.chromium.launch({
      headless: true,
      executablePath: process.env.AETHER_BROWSER_PATH || undefined,
      args: ['--no-sandbox', '--no-proxy-server'],
    });
    const page = await browser.newPage({ viewport: { width: 1600, height: 1100 } });
    const errors = [];
    page.on('console', (message) => {
      if (message.type() === 'error' && !message.text().includes('Permissions policy violation')) errors.push(message.text());
    });
    page.on('pageerror', (error) => errors.push(`PAGEERR ${error.message}`));

    await page.goto(`${baseUrl}/`, { waitUntil: 'domcontentloaded', timeout: 30000 });
    await page.waitForTimeout(2500);
    const inputs = page.locator('input');
    await inputs.nth(0).fill('AetherEvolve');
    await inputs.nth(1).fill('123456');
    await page.locator('button').filter({ hasText: /^登录$/ }).last().click();
    await page.waitForURL((url) => url.href.includes('/workspace'), { timeout: 15000 });
    console.log('UI_LOGIN_OK');

    await page.goto(`${baseUrl}/#/models`, { waitUntil: 'domcontentloaded', timeout: 30000 });
    await page.waitForTimeout(1500);
    await page.getByRole('button', { name: '添加模型源' }).click();
    await page.locator('#model-source-id').fill(providerId);
    await page.locator('#model-source-name').fill(providerName);
    await page.locator('#model-source-base-url').fill(stub.baseUrl);
    await page.locator('#model-source-api-key').fill(apiKey);
    await page.locator('#model-source-timeout').fill('5000');
    await page.locator('button[type="submit"]').filter({ hasText: '保存并拉取模型' }).click();
    const card = page.locator(`section[data-provider-id="${providerId}"]`);
    await card.waitFor({ state: 'visible', timeout: 15000 });
    await card.getByText('ui-fast', { exact: true }).waitFor({ timeout: 15000 });
    const cardText = await card.innerText();
    assert(cardText.includes(apiKey), 'plaintext SK not visible after UI creation');
    assert(cardText.includes('ui-fast') && cardText.includes('ui-vision'), 'discovered test models missing');
    assert(cardText.includes('自动：16K') && cardText.includes('自动：32K'), 'auto context detection missing');
    console.log('UI_CHAT_MODEL_SOURCE_READY_OK');

    await page.goto(`${baseUrl}/#/chat`, { waitUntil: 'domcontentloaded', timeout: 30000 });
    await page.waitForSelector('#chat-model-select', { timeout: 15000 });
    await page.waitForFunction((id) => {
      const select = document.querySelector('#chat-model-select');
      return select && [...select.options].some((option) => option.value.startsWith(id + '::'));
    }, providerId, { timeout: 15000 });
    const value = `${providerId}::ui-fast`;
    await page.locator('#chat-model-select').selectOption(value);
    const selectBox = await page.locator('#chat-model-select').boundingBox();
    const viewport = page.viewportSize();
    assert(selectBox, 'model selector not found');
    assert(selectBox.x > viewport.width * 0.45 && selectBox.y > viewport.height * 0.65, 'model selector is not in the bottom-right area');
    console.log('UI_CHAT_MODEL_SELECTOR_OK');

    const textarea = page.locator('textarea[aria-label="聊天输入"]');
    const sendButton = page.locator('button[aria-label="发送消息"]');
    await textarea.fill('你好太衍');
    await sendButton.click();
    await page.waitForFunction(() => document.body.innerText.includes('多轮测试：收到「你好太衍」'), null, { timeout: 15000 });
    console.log('UI_CHAT_FIRST_TURN_OK');

    const userRow = page.locator('[data-message-role="user"]').last();
    const assistantRow = page.locator('[data-message-role="assistant"]').last();
    const userAvatar = await userRow.locator('[aria-label="用户头像"]').boundingBox();
    const userBubble = await userRow.locator(':scope > div').first().boundingBox();
    const assistantAvatar = await assistantRow.locator('[aria-label="AI 头像"]').boundingBox();
    const assistantBubble = await assistantRow.locator(':scope > div').nth(1).boundingBox();
    assert(userAvatar && userBubble && userAvatar.x > userBubble.x, 'user avatar is not on the right');
    assert(assistantAvatar && assistantBubble && assistantAvatar.x < assistantBubble.x, 'assistant avatar is not on the left');
    console.log('UI_CHAT_AVATAR_SIDES_OK');

    await textarea.fill('第二轮消息');
    await textarea.press('Enter');
    await page.waitForFunction(() => document.body.innerText.includes('本次请求共带 3 条上下文消息'), null, { timeout: 15000 });
    console.log('UI_CHAT_MULTI_TURN_OK');

    await page.locator('#chat-model-select').selectOption(`${providerId}::ui-vision`);
    await textarea.fill('切换模型');
    await textarea.press('Enter');
    await page.waitForFunction(() => document.body.innerText.includes('当前模型 ui-vision'), null, { timeout: 15000 });
    console.log('UI_CHAT_MODEL_SWITCH_OK');

    await textarea.fill('SLOW 请慢慢回答');
    await textarea.press('Enter');
    await page.waitForFunction(() => document.body.innerText.includes('开始输出慢速流'), null, { timeout: 15000 });
    await page.locator('button').filter({ hasText: '停止生成' }).click();
    await page.waitForFunction(() => document.body.innerText.includes('已停止'), null, { timeout: 15000 });
    assert(await sendButton.isVisible(), 'send button did not return after stopping');
    console.log('UI_CHAT_STOP_OK');

    await page.reload({ waitUntil: 'domcontentloaded', timeout: 30000 });
    await page.waitForTimeout(2500);
    const reloaded = await page.locator('body').innerText();
    assert(reloaded.includes('你好太衍') && reloaded.includes('第二轮消息'), 'local chat history did not survive reload');
    assert(reloaded.includes('已停止'), 'stopped state did not survive reload');
    console.log('UI_CHAT_LOCAL_HISTORY_OK');

    if (screenshotPath) {
      fs.mkdirSync(path.dirname(path.resolve(screenshotPath)), { recursive: true });
      await page.screenshot({ path: screenshotPath, fullPage: true });
    }
    assert(errors.length === 0, `browser console errors: ${errors.join(' | ')}`);
    console.log('UI_CHAT_SMOKE_OK');
  } finally {
    if (browser) await browser.close().catch(() => {});
    await cleanupProvider();
    await stub.close();
  }
})().catch((error) => {
  console.error(error.stack || error.message);
  process.exit(1);
});
