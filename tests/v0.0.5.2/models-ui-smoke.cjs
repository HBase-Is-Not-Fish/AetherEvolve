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
    assert(cardText.includes(apiKey), 'plaintext SK is not shown');
    assert(cardText.includes('自动：16K') && cardText.includes('自动：32K'), 'auto context detection missing');
    assert(cardText.includes('ui-vision'), 'vision model missing from discovery');
    console.log('UI_MODEL_SOURCE_ADD_DISCOVER_OK');

    const fastRow = card.locator('tr').filter({ hasText: 'ui-fast' });
    const contextInput = fastRow.locator('input[type="number"]');
    const multimodalCheckbox = fastRow.locator('input[type="checkbox"]');
    assert((await contextInput.inputValue()) === '16384', 'auto context value not prefilled');
    assert((await multimodalCheckbox.isChecked()) === false, 'text-only model checkbox should be unchecked');
    await contextInput.fill('8192');
    await multimodalCheckbox.check();
    await fastRow.getByRole('button', { name: '保存', exact: true }).click();
    await page.waitForFunction((id) => {
      const section = document.querySelector(`section[data-provider-id="${id}"]`);
      const row = section && [...section.querySelectorAll('tr')].find((item) => item.innerText.includes('ui-fast'));
      const input = row && row.querySelector('input[type="number"]');
      return section && section.innerText.includes('上下文：手动') && section.innerText.includes('多模态：手动') && input && input.value === '8192';
    }, providerId, { timeout: 15000 });
    if (screenshotPath) {
      fs.mkdirSync(path.dirname(path.resolve(screenshotPath)), { recursive: true });
      await page.screenshot({ path: screenshotPath, fullPage: true });
    }
    console.log('UI_MODEL_PREFERENCE_SAVE_OK');

    await page.reload({ waitUntil: 'domcontentloaded', timeout: 30000 });
    await page.waitForTimeout(2500);
    const reloadedCard = page.locator(`section[data-provider-id="${providerId}"]`);
    await reloadedCard.waitFor({ state: 'visible', timeout: 15000 });
    const reloadedRow = reloadedCard.locator('tr').filter({ hasText: 'ui-fast' });
    assert((await reloadedRow.locator('input[type="number"]').inputValue()) === '8192', 'manual context length did not persist');
    assert(await reloadedRow.locator('input[type="checkbox"]').isChecked(), 'manual multimodal flag did not persist');
    console.log('UI_MODEL_PREFERENCE_PERSIST_OK');

    await reloadedRow.getByRole('button', { name: '恢复自动', exact: true }).click();
    await page.waitForFunction((id) => {
      const section = document.querySelector(`section[data-provider-id="${id}"]`);
      const row = section && [...section.querySelectorAll('tr')].find((item) => item.innerText.includes('ui-fast'));
      const input = row && row.querySelector('input[type="number"]');
      return input && input.value === '16384' && section.innerText.includes('上下文：自动识别');
    }, providerId, { timeout: 15000 });
    console.log('UI_MODEL_PREFERENCE_RESET_OK');

    await page.locator(`section[data-provider-id="${providerId}"]`).getByRole('button', { name: '删除', exact: true }).click();
    await page.waitForFunction((id) => !document.querySelector(`section[data-provider-id="${id}"]`), providerId, { timeout: 15000 });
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
