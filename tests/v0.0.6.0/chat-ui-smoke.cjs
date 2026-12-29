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
const PNG_BASE64 = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=';

function assert(condition, message) {
  if (!condition) throw new Error(message);
}

async function apiToken() {
  const login = await fetch(baseUrl + '/api/v1/auth/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: 'AetherEvolve', password: '123456' }),
  });
  if (!login.ok) throw new Error(`API login failed: HTTP ${login.status}`);
  return (await login.json()).accessToken;
}

async function setModelPreference(provider, modelId, patch) {
  const token = await apiToken();
  const response = await fetch(`${baseUrl}/api/v1/models/providers/${encodeURIComponent(provider)}/model-preferences`, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` },
    body: JSON.stringify({ modelId, ...patch }),
  });
  if (!response.ok) throw new Error(`setModelPreference failed: HTTP ${response.status} ${await response.text()}`);
}

async function serverConversations() {
  const token = await apiToken();
  const response = await fetch(`${baseUrl}/api/v1/chat/conversations`, { headers: { Authorization: `Bearer ${token}` } });
  if (!response.ok) throw new Error(`list conversations failed: HTTP ${response.status}`);
  return (await response.json()).conversations;
}

async function serverConversation(id) {
  const token = await apiToken();
  const response = await fetch(`${baseUrl}/api/v1/chat/conversations/${encodeURIComponent(id)}`, {
    headers: { Authorization: `Bearer ${token}` },
  });
  if (!response.ok) throw new Error(`get conversation failed: HTTP ${response.status}`);
  return (await response.json()).conversation;
}

async function cleanupProvider() {
  try {
    const token = await apiToken();
    await fetch(`${baseUrl}/api/v1/models/providers/${encodeURIComponent(providerId)}`, {
      method: 'DELETE',
      headers: { Authorization: `Bearer ${token}` },
    });
  } catch {
    // Best-effort cleanup; test result already recorded.
  }
}

async function waitForText(page, text, timeout = 15000) {
  await page.waitForFunction((expected) => document.body.innerText.includes(expected), text, { timeout });
}

async function selectModelForChat(page, provider, model) {
  await page.locator('#chat-model-select').selectOption(`${provider}::${model}`);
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
    assert((await card.innerText()).includes('已加入聊天 0'), 'models discovered by refresh must not auto-join chat');
    console.log('UI_CHAT_MODEL_SOURCE_READY_OK');

    await page.goto(`${baseUrl}/#/chat`, { waitUntil: 'domcontentloaded', timeout: 30000 });
    await page.waitForSelector('#chat-model-select', { timeout: 15000 });
    await page.waitForTimeout(800);
    const leakedIntoChat = await page.locator('#chat-model-select option').evaluateAll(
      (options, id) => options.some((option) => option.value.startsWith(`${id}::`)),
      providerId,
    );
    assert(!leakedIntoChat, 'unselected models must not appear in the chat model dropdown');
    console.log('UI_CHAT_UNSELECTED_MODEL_HIDDEN_OK');

    await page.goto(`${baseUrl}/#/models`, { waitUntil: 'domcontentloaded', timeout: 30000 });
    await page.waitForTimeout(1200);
    const modelCard = page.locator(`section[data-provider-id="${providerId}"]`);
    await modelCard.locator('[data-model-id="ui-fast"]').waitFor({ state: 'visible', timeout: 15000 });
    await modelCard.locator('input[aria-label="将模型 ui-fast 加入聊天"]').check();
    await page.waitForFunction(() => document.querySelector('input[aria-label="将模型 ui-fast 加入聊天"]')?.checked, null, { timeout: 15000 });
    await modelCard.locator('input[aria-label="将模型 ui-vision 加入聊天"]').check();
    await page.waitForFunction(() => document.querySelector('input[aria-label="将模型 ui-vision 加入聊天"]')?.checked, null, { timeout: 15000 });
    await setModelPreference(providerId, 'ui-fast', { contextLength: 16384 });
    console.log('UI_CHAT_MODELS_SELECTED_OK');

    await page.goto(`${baseUrl}/#/chat`, { waitUntil: 'domcontentloaded', timeout: 30000 });
    await page.waitForSelector('#chat-model-select', { timeout: 15000 });
    await page.waitForFunction((value) => {
      const select = document.querySelector('#chat-model-select');
      return select && [...select.options].some((option) => option.value === value);
    }, `${providerId}::ui-fast`, { timeout: 15000 });
    const hasAutoOption = await page.locator('#chat-model-select option').evaluateAll(
      (options) => options.some((option) => option.value === '__auto__' && option.textContent.includes('Auto')),
    );
    assert(hasAutoOption, 'Auto routing option is missing from the chat model selector');
    console.log('UI_CHAT_AUTO_OPTION_OK');
    await selectModelForChat(page, providerId, 'ui-fast');
    const selectBox = await page.locator('#chat-model-select').boundingBox();
    const viewport = page.viewportSize();
    assert(selectBox, 'model selector not found');
    assert(selectBox.x > viewport.width * 0.45 && selectBox.y > viewport.height * 0.65, 'model selector is not in the bottom-right area');
    console.log('UI_CHAT_MODEL_SELECTOR_OK');

    const textarea = page.locator('textarea[aria-label="聊天输入"]');
    const sendButton = page.locator('button[aria-label="发送消息"]');

    await textarea.fill('你好太衍');
    await sendButton.click();
    await waitForText(page, '多轮测试：收到「你好太衍」');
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
    await waitForText(page, '本次请求共带 3 条上下文消息');
    console.log('UI_CHAT_MULTI_TURN_OK');

    await selectModelForChat(page, providerId, 'ui-vision');
    await textarea.fill('切换模型');
    await textarea.press('Enter');
    await waitForText(page, '当前模型 ui-vision');
    console.log('UI_CHAT_MODEL_SWITCH_OK');

    await textarea.fill('MARKDOWN_TEST');
    await textarea.press('Enter');
    await waitForText(page, 'Markdown 响应');
    await waitForText(page, 'window.__aetherXss', 15000);
    await sendButton.waitFor({ state: 'visible', timeout: 15000 });
    const markdownRow = page.locator('[data-message-role="assistant"]').last();
    await markdownRow.locator('h2').waitFor({ timeout: 15000 });
    assert((await markdownRow.locator('h2').innerText()).trim() === 'Markdown 响应', 'Markdown heading not rendered');
    assert((await markdownRow.locator('strong').first().innerText()).includes('加粗内容'), 'bold Markdown not rendered');
    assert((await markdownRow.locator('em').first().innerText()).includes('斜体内容'), 'italic Markdown not rendered');
    assert((await markdownRow.locator('code').filter({ hasText: 'inline-code' }).count()) > 0, 'inline code not rendered');
    assert((await markdownRow.locator('li').count()) >= 2, 'Markdown list not rendered');
    assert((await markdownRow.locator('table td').filter({ hasText: '值1' }).count()) === 1, 'Markdown table not rendered');
    const markdownLink = markdownRow.locator('a').first();
    assert((await markdownLink.getAttribute('href')) === 'https://example.com/markdown', 'Markdown link href missing');
    assert((await markdownLink.getAttribute('target')) === '_blank', 'Markdown link should open in a new tab');
    assert((await markdownLink.getAttribute('rel'))?.includes('noopener'), 'Markdown link rel must include noopener');
    assert((await markdownRow.locator('script').count()) === 0, 'raw script element must not be created from Markdown');
    assert((await markdownRow.innerText()).includes('<script>window.__aetherXss=1</script>'), 'raw HTML should be displayed literally');
    assert((await page.evaluate(() => window.__aetherXss)) === undefined, 'raw HTML in Markdown must never execute');
    console.log('UI_CHAT_MARKDOWN_SAFE_OK');

    await page.evaluate(({ base64 }) => {
      const binary = atob(base64);
      const bytes = new Uint8Array(binary.length);
      for (let index = 0; index < binary.length; index += 1) bytes[index] = binary.charCodeAt(index);
      const makeFile = (name) => new File([bytes], name, { type: 'image/png' });
      const transfer = new DataTransfer();
      transfer.items.add(makeFile('paste-1.png'));
      transfer.items.add(makeFile('paste-2.png'));
      const textareaElement = document.querySelector('textarea[aria-label="聊天输入"]');
      const event = new Event('paste', { bubbles: true, cancelable: true });
      Object.defineProperty(event, 'clipboardData', { value: transfer });
      textareaElement.dispatchEvent(event);
    }, { base64: PNG_BASE64 });
    await page.waitForFunction(() => document.querySelectorAll('button[aria-label^="移除图片"]').length === 2, null, { timeout: 15000 });
    console.log('UI_CHAT_IMAGE_PASTE_MULTI_OK');

    await page.locator('button[aria-label^="移除图片"]').first().click();
    await page.waitForFunction(() => document.querySelectorAll('button[aria-label^="移除图片"]').length === 1, null, { timeout: 5000 });
    await page.evaluate(({ base64 }) => {
      const binary = atob(base64);
      const bytes = new Uint8Array(binary.length);
      for (let index = 0; index < binary.length; index += 1) bytes[index] = binary.charCodeAt(index);
      const makeFile = (name) => new File([bytes], name, { type: 'image/png' });
      const transfer = new DataTransfer();
      transfer.items.add(makeFile('drop-1.png'));
      transfer.items.add(makeFile('drop-2.png'));
      const section = document.querySelector('textarea[aria-label="聊天输入"]').closest('section');
      window.__aetherDragTransfer = transfer;
      section.dispatchEvent(new DragEvent('dragenter', { dataTransfer: transfer, bubbles: true, cancelable: true }));
      section.dispatchEvent(new DragEvent('dragover', { dataTransfer: transfer, bubbles: true, cancelable: true }));
    }, { base64: PNG_BASE64 });
    await waitForText(page, '松开鼠标，把图片添加到聊天输入');
    assert((await page.locator('button[aria-label^="移除图片"]').count()) === 1, 'drag enter should preview, not add yet');
    await page.evaluate(() => {
      const section = document.querySelector('textarea[aria-label="聊天输入"]').closest('section');
      const transfer = window.__aetherDragTransfer;
      section.dispatchEvent(new DragEvent('drop', { dataTransfer: transfer, bubbles: true, cancelable: true }));
      delete window.__aetherDragTransfer;
    });
    await page.waitForFunction(() => document.querySelectorAll('button[aria-label^="移除图片"]').length === 3, null, { timeout: 15000 });
    console.log('UI_CHAT_IMAGE_DRAG_MULTI_OK');

    await textarea.fill('图片测试');
    await sendButton.click();
    await waitForText(page, '图片测试：收到 3 张图片');
    const imageUserRow = page.locator('[data-message-role="user"]').last();
    assert((await imageUserRow.locator('img').count()) === 3, 'three uploaded images should be saved and shown on the user message');
    console.log('UI_CHAT_IMAGE_SEND_OK');
    if (screenshotPath) {
      fs.mkdirSync(path.dirname(path.resolve(screenshotPath)), { recursive: true });
      await page.screenshot({ path: screenshotPath, fullPage: true });
    }

    await textarea.fill('SLOW 请慢慢回答');
    await textarea.press('Enter');
    await waitForText(page, '开始输出慢速流');
    await page.locator('button').filter({ hasText: '停止生成' }).click();
    await waitForText(page, '已停止');
    await sendButton.waitFor({ state: 'visible', timeout: 15000 });
    console.log('UI_CHAT_STOP_OK');

    const localHistoryLeak = await page.evaluate(() => Object.entries(localStorage)
      .filter(([key]) => key.startsWith('aether.chat'))
      .some(([, value]) => value.includes('你好太衍') || value.includes('MARKDOWN_TEST') || value.includes('base64')));
    assert(!localHistoryLeak, 'chat history or image data must not be stored in browser localStorage');
    console.log('UI_CHAT_LOCAL_STORAGE_FREE_OK');

    await page.reload({ waitUntil: 'domcontentloaded', timeout: 30000 });
    await waitForText(page, '你好太衍', 20000);
    await waitForText(page, '第二轮消息');
    await waitForText(page, 'Markdown 响应');
    await waitForText(page, '收到 3 张图片');
    await waitForText(page, '已停止');
    console.log('UI_CHAT_SERVER_HISTORY_RELOAD_OK');

    await page.evaluate(() => {
      localStorage.removeItem('aether.chat.active.v2');
      localStorage.removeItem('aether.chat.model.v2');
      localStorage.removeItem('aether.chat.v1');
    });
    await page.reload({ waitUntil: 'domcontentloaded', timeout: 30000 });
    await waitForText(page, '你好太衍', 20000);
    await waitForText(page, '第二轮消息', 20000);
    await waitForText(page, 'Markdown 响应', 20000);
    await waitForText(page, '收到 3 张图片', 20000);
    const conversations = await serverConversations();
    const serverChat = conversations.find((item) => item.title.includes('你好太衍'));
    assert(serverChat, 'conversation was not saved on the server');
    const serverDetail = await serverConversation(serverChat.id);
    assert(serverDetail.userId === 'AetherEvolve', 'server history is not scoped to the default user');
    assert(serverDetail.messages.some((message) => message.role === 'user' && message.content === '你好太衍'), 'first user message missing on server');
    assert(serverDetail.messages.some((message) => message.role === 'user' && (message.attachments?.length ?? 0) === 3), 'three image attachments missing on server');
    console.log('UI_CHAT_SERVER_HISTORY_WITHOUT_LOCAL_STATE_OK');

    await page.waitForFunction((value) => {
      const select = document.querySelector('#chat-model-select');
      return select && [...select.options].some((option) => option.value === value);
    }, `${providerId}::ui-fast`, { timeout: 15000 });
    await selectModelForChat(page, providerId, 'ui-fast');
    await page.getByRole('button', { name: '＋ 新对话', exact: true }).click();
    await waitForText(page, '开始和太衍聊天');
    await textarea.fill('LONG');
    await textarea.press('Enter');
    await waitForText(page, 'LONG_ANSWER', 30000);
    await sendButton.waitFor({ state: 'visible', timeout: 30000 });
    await textarea.fill('NEXT');
    await textarea.press('Enter');
    await waitForText(page, '本次请求共带 1 条上下文消息', 30000);
    await waitForText(page, '省略 2 条较早消息');
    await waitForText(page, '16K');
    const trimmedConversations = await serverConversations();
    const longChat = trimmedConversations.find((item) => item.title === 'LONG');
    assert(longChat, 'trimmed conversation missing on server');
    const longDetail = await serverConversation(longChat.id);
    assert(longDetail.messages.length === 4, 'trimming must only affect the model request; the server must keep the complete history');
    console.log('UI_CHAT_INPUT_CONTEXT_TRIM_OK');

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
