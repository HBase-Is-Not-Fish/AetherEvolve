const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');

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
const tempDir = fs.mkdtempSync(path.join(os.tmpdir(), 'aether-ui-smoke-'));
const payloadPath = path.join(tempDir, 'ui-payload.txt');
const downloadedPath = path.join(tempDir, 'ui-downloaded.txt');
const payload = `vben-ui-upload-太衍-${Date.now()}`;
fs.writeFileSync(payloadPath, payload, 'utf8');

function assert(condition, message) {
  if (!condition) throw new Error(message);
}

async function waitForBodyText(page, text, timeout = 15000) {
  await page.waitForFunction((value) => document.body.innerText.includes(value), text, { timeout });
}

(async () => {
  let browser;
  try {
    const executablePath = process.env.AETHER_BROWSER_PATH || undefined;
    browser = await playwright.chromium.launch({
      headless: true,
      ...(executablePath ? { executablePath } : {}),
      args: ['--no-sandbox'],
    });
    const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } });
    const errors = [];
    page.on('console', (message) => {
      if (message.type() === 'error' && !message.text().includes('Permissions policy violation')) errors.push(message.text());
    });
    page.on('pageerror', (error) => errors.push(`PAGEERR ${error.message}`));

    const response = await page.goto(`${baseUrl}/`, { waitUntil: 'domcontentloaded', timeout: 30000 });
    assert(response && response.ok(), `root page did not return HTTP success: ${response ? response.status() : 'no response'}`);
    await page.waitForTimeout(3000);
    assert((await page.title()).includes('AetherEvolve'), 'page title does not contain AetherEvolve');
    assert(!(await page.locator('body').innerText()).includes('大型中后台管理系统'), 'old Vben demo marketing copy is still present');

    const inputs = page.locator('input');
    assert((await inputs.count()) >= 2, 'login form inputs not found');
    await inputs.nth(0).fill('AetherEvolve');
    await inputs.nth(1).fill('123456');
    await page.locator('button').filter({ hasText: /^登录$/ }).last().click();
    await page.waitForURL((url) => url.href.includes('/workspace'), { timeout: 15000 });
    await page.waitForTimeout(1000);
    console.log('UI_LOGIN_OK');

    await page.locator('button').filter({ hasText: '检查健康' }).click();
    await waitForBodyText(page, '200 · UP');
    console.log('UI_HEALTH_OK');

    await page.locator('input[type=file]').setInputFiles(payloadPath);
    await page.locator('button').filter({ hasText: '上传并校验' }).click();
    await waitForBodyText(page, '上传 200');
    console.log('UI_UPLOAD_OK');

    await page.locator('button').filter({ hasText: /^执行$/ }).click();
    await waitForBodyText(page, 'hello from AetherEvolve');
    const afterExec = await page.locator('body').innerText();
    assert(afterExec.includes('exitCode=0'), 'default script did not finish with exitCode=0');
    console.log('UI_EXEC_OK');

    const downloadPromise = page.waitForEvent('download', { timeout: 15000 });
    await page.locator('button').filter({ hasText: /^下载$/ }).click();
    const download = await downloadPromise;
    await download.saveAs(downloadedPath);
    assert(fs.readFileSync(downloadedPath, 'utf8') === payload, 'downloaded UI payload differs from uploaded file');
    console.log('UI_DOWNLOAD_OK');

    assert(errors.length === 0, `browser console errors: ${errors.slice(0, 5).join(' | ')}`);
    if (screenshotPath) {
      fs.mkdirSync(path.dirname(path.resolve(screenshotPath)), { recursive: true });
      await page.screenshot({ path: screenshotPath, fullPage: true });
    }
    console.log('UI_SMOKE_OK');
  } finally {
    if (browser) await browser.close().catch(() => {});
    fs.rmSync(tempDir, { recursive: true, force: true });
  }
})().catch((error) => {
  console.error(error.stack || error.message);
  process.exit(1);
});
