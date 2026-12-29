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

function editorDialog(page) {
  return page.getByRole('dialog', { name: '编辑模型配置' });
}

async function openEditor(page, provider, modelId) {
  const row = page.locator(`section[data-provider-id="${provider}"] [data-model-id="${modelId}"]`);
  await row.getByRole('button', { name: `编辑模型 ${modelId} 配置`, exact: true }).click();
  const dialog = editorDialog(page);
  await dialog.waitFor({ state: 'visible', timeout: 5000 });
  return dialog;
}

async function saveEditor(page, dialog) {
  await dialog.getByRole('button', { name: '保存设置', exact: true }).click();
  await dialog.waitFor({ state: 'hidden', timeout: 15000 });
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
    assert(cardText.includes('输入 自动 16K') && cardText.includes('输入 自动 32K'), 'compact auto context summary missing');
    assert(cardText.includes('图片输入 自动不支持') && cardText.includes('图片输入 自动支持'), 'compact multimodal summary missing');
    assert(cardText.includes('已加入聊天 0'), 'discovered models must not join chat automatically');
    assert((await card.locator('input[type="range"]').count()) === 0, 'model cards must not expose sliders inline');
    assert((await card.getByRole('button', { name: /^编辑模型 .* 配置$/ }).count()) === 2, 'each model should have one edit button');
    const fastRow = card.locator('[data-model-id="ui-fast"]');
    const fastJoin = fastRow.getByRole('checkbox', { name: '将模型 ui-fast 加入聊天' });
    assert(!(await fastJoin.isChecked()), 'ui-fast should start unselected');
    assert(!(await card.locator('[data-model-id="ui-vision"]').getByRole('checkbox', { name: '将模型 ui-vision 加入聊天' }).isChecked()), 'ui-vision should start unselected');
    console.log('UI_MODEL_SOURCE_ADD_DISCOVER_COMPACT_OK');

    await fastJoin.check();
    await page.waitForFunction(() => {
      const input = document.querySelector('input[aria-label="将模型 ui-fast 加入聊天"]');
      return input && input.checked && document.body.innerText.includes('已将模型 ui-fast 加入聊天');
    }, null, { timeout: 15000 });
    console.log('UI_MODEL_SELECT_CHAT_OK');

    let dialog = await openEditor(page, providerId, 'ui-fast');
    assert((await dialog.getByRole('heading', { name: '编辑模型', exact: true }).isVisible()), 'model editor modal heading missing');
    const contextInput = dialog.locator('#model-context-input');
    const contextSlider = dialog.locator('#model-context-slider');
    assert((await contextInput.inputValue()) === '', 'auto mode should leave the manual input empty');
    assert((await contextInput.getAttribute('placeholder')) === '自动（16K）', 'auto placeholder should show the detected 16K value');
    assert((await contextSlider.getAttribute('min')) === '131072', 'slider minimum must be 128K (131072)');
    assert((await contextSlider.getAttribute('max')) === '2097152', 'slider maximum should be 2M');
    assert(await contextSlider.isDisabled(), 'slider should be disabled while using Auto');
    assert((await dialog.locator('[data-context-preset="Auto"]').getAttribute('aria-pressed')) === 'true', 'Auto preset should be active initially');
    assert((await dialog.locator('input[aria-label*="输出长度"]').count()) === 0, 'there must be no output-length control');
    assert((await dialog.innerText()).includes('输出长度不设置'), 'output-length safety note missing');
    const costSlider = dialog.locator('#model-cost-stars');
    const performanceSlider = dialog.locator('#model-performance-stars');
    assert((await costSlider.inputValue()) === '5', 'cost star slider must default to 5');
    assert((await performanceSlider.inputValue()) === '5', 'performance star slider must default to 5');
    assert((await dialog.locator('[data-cost-stars-value]').innerText()).includes('5 / 10'), 'cost star label must show default 5/10');
    assert((await dialog.locator('[data-performance-stars-value]').innerText()).includes('5 / 10'), 'performance star label must show default 5/10');
    for (const [label, inputValue, tokens] of [['128K', '128K', '131072'], ['256K', '256K', '262144'], ['512K', '512K', '524288'], ['1M', '1M', '1048576']]) {
      await dialog.locator(`[data-context-preset="${label}"]`).click();
      assert((await contextInput.inputValue()) === inputValue, `${label} preset did not fill the input`);
      assert((await contextSlider.inputValue()) === tokens, `${label} preset did not align the slider`);
      assert((await contextSlider.getAttribute('aria-valuetext')) === `手动 · ${label}`, `${label} slider label is inconsistent`);
    }
    await dialog.locator('[data-context-preset="Auto"]').click();
    assert((await contextInput.inputValue()) === '', 'Auto preset did not clear the manual input');
    assert(await contextSlider.isDisabled(), 'Auto preset did not disable the slider');
    await dialog.locator('[data-context-preset="128K"]').click();
    assert((await contextInput.inputValue()) === '128K', '128K preset did not set the input');
    await contextSlider.focus();
    await contextSlider.press('ArrowRight');
    await page.waitForFunction(() => document.querySelector('#model-context-input')?.value === '129K');
    assert((await contextSlider.inputValue()) === '132096', 'slider keyboard step did not synchronize the value');
    await contextInput.fill('300K');
    assert((await contextSlider.inputValue()) === '307200', '300K input did not move the slider to 307200');
    assert((await contextSlider.getAttribute('aria-valuetext')) === '手动 · 300K', 'input-to-slider label mismatch');
    await contextInput.fill('64K');
    await dialog.getByRole('alert').filter({ hasText: '手动范围是' }).waitFor({ timeout: 5000 });
    assert(await dialog.getByRole('button', { name: '保存设置', exact: true }).isDisabled(), 'save must be disabled for a value below 128K');
    await contextInput.fill('128K');
    await dialog.getByRole('alert').waitFor({ state: 'hidden', timeout: 5000 });
    assert((await contextSlider.inputValue()) === '131072', 'corrected 128K input did not align the slider');
    const multimodalCheckbox = dialog.getByRole('checkbox', { name: '支持图片输入' });
    assert(!(await multimodalCheckbox.isChecked()), 'text-only model should start without image input');
    await multimodalCheckbox.check();
    await costSlider.evaluate((el) => { el.value = '2'; el.dispatchEvent(new Event('input', { bubbles: true })); });
    await performanceSlider.evaluate((el) => { el.value = '9'; el.dispatchEvent(new Event('input', { bubbles: true })); });
    assert((await dialog.locator('[data-cost-stars-value]').innerText()).includes('2 / 10'), 'cost star slider did not update its label');
    assert((await dialog.locator('[data-performance-stars-value]').innerText()).includes('9 / 10'), 'performance star slider did not update its label');
    console.log('UI_MODEL_EDITOR_MODAL_SLIDER_INPUT_SYNC_OK');
    await saveEditor(page, dialog);
    await page.waitForFunction((id) => {
      const row = document.querySelector(`section[data-provider-id="${id}"] [data-model-id="ui-fast"]`);
      return row && row.innerText.includes('输入 手动 128K') && row.innerText.includes('图片输入 手动开启') && row.innerText.includes('成本 2/10 · 性能 9/10');
    }, providerId, { timeout: 15000 });
    assert(await fastRow.getByRole('checkbox', { name: '将模型 ui-fast 加入聊天' }).isChecked(), 'saving model settings must preserve Join chat');
    console.log('UI_MODEL_EDITOR_SAVE_OK');

    await page.reload({ waitUntil: 'domcontentloaded', timeout: 30000 });
    await page.waitForTimeout(1500);
    await waitForModelCard(page, providerId);
    const reloadedCard = page.locator(`section[data-provider-id="${providerId}"]`);
    const reloadedFast = reloadedCard.locator('[data-model-id="ui-fast"]');
    assert((await reloadedFast.innerText()).includes('输入 手动 128K'), 'manual 128K did not persist');
    assert((await reloadedFast.innerText()).includes('图片输入 手动开启'), 'manual multimodal flag did not persist');
    assert((await reloadedFast.innerText()).includes('成本 2/10 · 性能 9/10'), 'saved cost/performance stars did not persist');
    assert(await reloadedFast.getByRole('checkbox', { name: '将模型 ui-fast 加入聊天' }).isChecked(), 'chat selection did not persist');
    dialog = await openEditor(page, providerId, 'ui-fast');
    assert((await dialog.locator('#model-context-input').inputValue()) === '128K', 'saved 128K did not reopen in the editor');
    assert((await dialog.locator('#model-context-slider').inputValue()) === '131072', 'saved slider position did not reopen at 128K');
    assert(await dialog.getByRole('checkbox', { name: '支持图片输入' }).isChecked(), 'saved multimodal checkbox did not reopen');
    assert((await dialog.locator('#model-cost-stars').inputValue()) === '2', 'saved cost stars did not reopen');
    assert((await dialog.locator('#model-performance-stars').inputValue()) === '9', 'saved performance stars did not reopen');
    await dialog.locator('#model-context-input').fill('300K');
    await dialog.locator('#model-context-slider').focus();
    await dialog.locator('#model-context-slider').press('End');
    assert((await dialog.locator('#model-context-input').inputValue()) === '2M', 'End key should move the slider to 2M');
    await dialog.locator('#model-context-input').fill('300K');
    await saveEditor(page, dialog);
    await page.waitForFunction((id) => {
      const row = document.querySelector(`section[data-provider-id="${id}"] [data-model-id="ui-fast"]`);
      return row && row.innerText.includes('输入 手动 300K');
    }, providerId, { timeout: 15000 });
    await page.reload({ waitUntil: 'domcontentloaded', timeout: 30000 });
    await page.waitForTimeout(1500);
    await waitForModelCard(page, providerId);
    assert((await page.locator(`section[data-provider-id="${providerId}"] [data-model-id="ui-fast"]`).innerText()).includes('输入 手动 300K'), 'custom 300K input did not persist');
    assert((await page.locator(`section[data-provider-id="${providerId}"] [data-model-id="ui-fast"]`).innerText()).includes('成本 2/10 · 性能 9/10'), 'stars must persist across subsequent context saves');
    console.log('UI_MODEL_INPUT_CUSTOM_PERSIST_OK');

    dialog = await openEditor(page, providerId, 'ui-fast');
    assert((await dialog.locator('#model-context-input').inputValue()) === '300K', 'custom 300K did not reopen in the editor');
    assert((await dialog.locator('#model-context-slider').inputValue()) === '307200', 'custom 300K slider position is inconsistent');
    if (screenshotPath) {
      fs.mkdirSync(path.dirname(path.resolve(screenshotPath)), { recursive: true });
      await page.screenshot({ path: screenshotPath, fullPage: true });
    }
    await dialog.getByRole('button', { name: '取消', exact: true }).click();
    await dialog.waitFor({ state: 'hidden', timeout: 5000 });

    await page.locator(`section[data-provider-id="${providerId}"] [data-model-id="ui-fast"]`).getByRole('checkbox', { name: '将模型 ui-fast 加入聊天' }).uncheck();
    await page.waitForFunction(() => {
      const input = document.querySelector('input[aria-label="将模型 ui-fast 加入聊天"]');
      return input && !input.checked;
    }, null, { timeout: 15000 });
    await page.locator(`section[data-provider-id="${providerId}"]`).getByRole('button', { name: '拉取模型清单', exact: true }).click();
    await page.locator('div[role="status"]').filter({ hasText: '均未自动加入聊天' }).waitFor({ timeout: 15000 });
    const afterPull = page.locator(`section[data-provider-id="${providerId}"] [data-model-id="ui-fast"]`);
    assert(!(await afterPull.getByRole('checkbox', { name: '将模型 ui-fast 加入聊天' }).isChecked()), 'pulling models must not re-add an unselected model');
    assert((await afterPull.innerText()).includes('输入 手动 300K'), 'pulling models must preserve the manual 300K context');
    await afterPull.getByRole('checkbox', { name: '将模型 ui-fast 加入聊天' }).check();
    await page.waitForFunction(() => document.querySelector('input[aria-label="将模型 ui-fast 加入聊天"]')?.checked, null, { timeout: 15000 });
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
      const row = section && section.querySelector('[data-model-id="ui-fast"]');
      return section && section.innerText.includes(apiKey) && row
        && row.querySelector('input[aria-label="将模型 ui-fast 加入聊天"]')?.checked
        && row.innerText.includes('输入 手动 300K');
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
