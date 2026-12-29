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
const providerId = `models-ui-${Date.now()}`;
const providerName = 'UI 模型配置测试源';
const apiKey = 'sk-models-ui-plain';
const updatedApiKey = 'sk-models-ui-updated';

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
    // Best-effort cleanup.
  }
}

async function waitForModelCard(page, id) {
  await page.locator(`section[data-provider-id="${id}"]`).waitFor({ state: 'visible', timeout: 15000 });
  await page.locator(`section[data-provider-id="${id}"] [data-model-id="ui-fast"]`).waitFor({ state: 'visible', timeout: 15000 });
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
    const page = await browser.newPage({ viewport: { width: 1600, height: 1200 } });
    const errors = [];
    page.on('console', (message) => {
      if (message.type() === 'error' && !message.text().includes('Permissions policy violation')) errors.push(message.text());
    });
    page.on('pageerror', (error) => errors.push(`PAGEERR ${error.message}`));
    page.on('dialog', (dialog) => dialog.accept());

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

    const builtin = page.locator('section[data-provider-id="basalt-local"]');
    await builtin.waitFor({ state: 'visible', timeout: 15000 });
    assert((await builtin.innerText()).includes('样板 · 可编辑不可删除'), 'built-in Basalt must be marked as a non-deletable sample');
    const builtinDelete = builtin.getByRole('button', { name: '内置 Basalt 模型源不可删除' });
    assert(await builtinDelete.isVisible(), 'built-in delete guard is missing');
    assert(await builtinDelete.isDisabled(), 'built-in Basalt delete button must be disabled');
    assert(await builtin.getByRole('button', { name: '编辑', exact: true }).isVisible(), 'built-in Basalt edit button is missing');
    await builtin.getByRole('button', { name: '编辑', exact: true }).click();
    await page.getByRole('heading', { name: '编辑模型源' }).waitFor({ timeout: 5000 });
    assert(await page.locator('#model-source-base-url').isEditable(), 'built-in base URL (IP/port) must be editable');
    assert(await page.locator('#model-source-api-key').isEditable(), 'built-in SK must be editable');
    assert(await page.locator('#model-source-fallback').isEditable(), 'built-in fallback URL must be editable');
    assert(await page.locator('#model-source-id').isDisabled(), 'provider id must stay fixed while editing');
    await page.getByRole('button', { name: '关闭', exact: true }).click();
    await page.getByRole('heading', { name: '编辑模型源' }).waitFor({ state: 'hidden', timeout: 5000 });
    console.log('UI_BUILTIN_BASALT_EDIT_GUARD_OK');

    await page.getByRole('button', { name: '添加模型源' }).click();
    await page.locator('#model-source-id').fill(providerId);
    await page.locator('#model-source-name').fill(providerName);
    await page.locator('#model-source-base-url').fill(stub.baseUrl);
    await page.locator('#model-source-api-key').fill(apiKey);
    await page.locator('#model-source-timeout').fill('5000');
    await page.locator('button[type="submit"]').filter({ hasText: '保存并拉取模型' }).click();
    await waitForModelCard(page, providerId);
    const card = page.locator(`section[data-provider-id="${providerId}"]`);
    let cardText = await card.innerText();
    assert(cardText.includes(apiKey), 'plaintext SK is not shown');
    assert(cardText.includes('ui-fast') && cardText.includes('ui-vision'), 'discovered test models missing');
    assert(cardText.includes('自动识别：16K') && cardText.includes('自动识别：32K'), 'auto context detection missing');
    assert(cardText.includes('已加入聊天 0'), 'discovered models must not join chat automatically');
    const fastModel = card.locator('[data-model-id="ui-fast"]');
    const fastJoin = fastModel.getByRole('checkbox', { name: '将模型 ui-fast 加入聊天' });
    assert(!(await fastJoin.isChecked()), 'ui-fast should start unselected');
    assert(!(await card.locator('[data-model-id="ui-vision"]').getByRole('checkbox', { name: '将模型 ui-vision 加入聊天' }).isChecked()), 'ui-vision should start unselected');
    console.log('UI_MODEL_SOURCE_ADD_DISCOVER_SELECTABLE_OK');

    await fastJoin.check();
    await page.waitForFunction(() => {
      const input = document.querySelector('input[aria-label="将模型 ui-fast 加入聊天"]');
      return input && input.checked && document.body.innerText.includes('已将模型 ui-fast 加入聊天');
    }, null, { timeout: 15000 });
    console.log('UI_MODEL_SELECT_CHAT_OK');

    const slider = fastModel.locator('input[type="range"]');
    assert((await slider.inputValue()) === '16384', 'auto context slider value not initialized from discovery');
    assert((await slider.getAttribute('aria-valuetext')) === '自动 · 16K', 'auto slider label missing');
    await slider.focus();
    await slider.press('ArrowRight');
    await page.waitForFunction(() => {
      const input = document.querySelector('section[data-provider-id^="models-ui-"] [data-model-id="ui-fast"] input[type="range"]');
      return input && input.getAttribute('aria-valuetext') === '手动 · 24K';
    }, null, { timeout: 5000 });
    assert((await fastModel.locator('[data-context-preset="Auto"]').getAttribute('aria-pressed')) === 'false', 'dragging the slider should switch from Auto to manual');
    assert((await fastModel.locator('[data-context-preset="Auto"]').isVisible()), 'Auto preset button missing');
    for (const [label, value] of [['128K', '131072'], ['256K', '262144'], ['512K', '524288'], ['1M', '1048576']]) {
      await fastModel.locator(`[data-context-preset="${label}"]`).click();
      assert((await slider.inputValue()) === value, `${label} preset did not set ${value}`);
      assert((await fastModel.locator(`[data-context-preset="${label}"]`).getAttribute('aria-pressed')) === 'true', `${label} preset not highlighted`);
    }
    await fastModel.locator('[data-context-preset="Auto"]').click();
    assert((await slider.inputValue()) === '16384', 'Auto preset did not return to the detected context');
    assert((await slider.getAttribute('aria-valuetext')) === '自动 · 16K', 'Auto preset label did not reset');
    await fastModel.locator('[data-context-preset="128K"]').click();
    assert((await slider.inputValue()) === '131072', '128K preset did not set 131072');
    assert((await page.locator('input[aria-label*="输出长度"]').count()) === 0, 'there must be no output-length control');
    assert(cardText.includes('不设置输出长度'), 'output-length safety note missing');
    const multimodalCheckbox = fastModel.getByRole('checkbox', { name: '模型 ui-fast 支持图片输入' });
    assert(!(await multimodalCheckbox.isChecked()), 'text-only model should start without image input');
    await multimodalCheckbox.check();
    await fastModel.getByRole('button', { name: '保存设置', exact: true }).click();
    await page.waitForFunction((id) => {
      const section = document.querySelector(`section[data-provider-id="${id}"]`);
      const model = section && section.querySelector('[data-model-id="ui-fast"]');
      const input = model && model.querySelector('input[type="range"]');
      return model && input && input.value === '131072' && model.innerText.includes('上下文来源：手动')
        && model.innerText.includes('多模态：手动') && input.getAttribute('aria-valuetext') === '手动 · 128K';
    }, providerId, { timeout: 15000 });
    console.log('UI_MODEL_CONTEXT_SLIDER_PRESETS_OK');

    await page.reload({ waitUntil: 'domcontentloaded', timeout: 30000 });
    await page.waitForTimeout(1500);
    await waitForModelCard(page, providerId);
    const reloadedCard = page.locator(`section[data-provider-id="${providerId}"]`);
    const reloadedFast = reloadedCard.locator('[data-model-id="ui-fast"]');
    assert(await reloadedFast.getByRole('checkbox', { name: '将模型 ui-fast 加入聊天' }).isChecked(), 'chat selection did not persist');
    assert((await reloadedFast.locator('input[type="range"]').inputValue()) === '131072', 'manual context slider did not persist');
    assert((await reloadedFast.locator('input[type="range"]').getAttribute('aria-valuetext')) === '手动 · 128K', 'manual context label did not persist');
    assert(await reloadedFast.getByRole('checkbox', { name: '模型 ui-fast 支持图片输入' }).isChecked(), 'manual multimodal flag did not persist');
    console.log('UI_MODEL_PREFERENCE_PERSIST_OK');
    if (screenshotPath) {
      fs.mkdirSync(path.dirname(path.resolve(screenshotPath)), { recursive: true });
      await page.screenshot({ path: screenshotPath, fullPage: true });
    }

    await reloadedFast.getByRole('checkbox', { name: '将模型 ui-fast 加入聊天' }).uncheck();
    await page.waitForFunction(() => {
      const input = document.querySelector('input[aria-label="将模型 ui-fast 加入聊天"]');
      return input && !input.checked;
    }, null, { timeout: 15000 });
    await reloadedCard.getByRole('button', { name: '拉取模型清单', exact: true }).click();
    await page.locator('div[role="status"]').filter({ hasText: '均未自动加入聊天' }).waitFor({ timeout: 15000 });
    const afterPull = page.locator(`section[data-provider-id="${providerId}"] [data-model-id="ui-fast"]`);
    assert(!(await afterPull.getByRole('checkbox', { name: '将模型 ui-fast 加入聊天' }).isChecked()), 'pulling models must not re-add an unselected model');
    assert((await afterPull.locator('input[type="range"]').getAttribute('aria-valuetext')) === '手动 · 128K', 'pulling models must preserve context preferences');
    await afterPull.getByRole('checkbox', { name: '将模型 ui-fast 加入聊天' }).check();
    await page.waitForFunction(() => {
      const input = document.querySelector('input[aria-label="将模型 ui-fast 加入聊天"]');
      return input && input.checked;
    }, null, { timeout: 15000 });
    console.log('UI_MODEL_REFRESH_DOES_NOT_AUTO_ADD_OK');

    const currentCard = page.locator(`section[data-provider-id="${providerId}"]`);
    await currentCard.getByRole('button', { name: '编辑', exact: true }).click();
    await page.getByRole('heading', { name: '编辑模型源' }).waitFor({ timeout: 5000 });
    assert(await page.locator('#model-source-base-url').isEditable(), 'custom source base URL must be editable');
    assert(await page.locator('#model-source-api-key').isEditable(), 'custom source SK must be editable');
    await page.locator('#model-source-api-key').fill(updatedApiKey);
    await page.locator('button[type="submit"]').filter({ hasText: '保存并拉取模型' }).click();
    await page.waitForFunction(({ apiKey, providerId }) => {
      const section = document.querySelector(`section[data-provider-id="${providerId}"]`);
      const model = section && section.querySelector('[data-model-id="ui-fast"]');
      return section && section.innerText.includes(apiKey) && model
        && model.querySelector('input[aria-label="将模型 ui-fast 加入聊天"]')?.checked
        && model.querySelector('input[type="range"]')?.value === '131072';
    }, { apiKey: updatedApiKey, providerId }, { timeout: 20000 });
    const updatedCardText = await page.locator(`section[data-provider-id="${providerId}"]`).innerText();
    assert(updatedCardText.includes('ui-vision'), 'edited source did not refresh its model list');
    console.log('UI_MODEL_SOURCE_EDIT_PRESERVES_SELECTION_OK');

    await page.locator(`section[data-provider-id="${providerId}"]`).getByRole('button', { name: '删除', exact: true }).click();
    await page.waitForFunction((id) => !document.querySelector(`section[data-provider-id="${id}"]`), providerId, { timeout: 15000 });
    assert(await page.locator('section[data-provider-id="basalt-local"]').isVisible(), 'built-in Basalt must remain after deleting a custom source');
    console.log('UI_MODEL_SOURCE_DELETE_OK');
    assert(errors.length === 0, `browser console errors: ${errors.join(' | ')}`);
    console.log('UI_MODELS_SMOKE_OK');
  } finally {
    if (browser) await browser.close().catch(() => {});
    await cleanupProvider();
    await stub.close();
  }
})().catch((error) => {
  console.error(error.stack || error.message);
  process.exit(1);
});
