const {chromium} = require('playwright');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

async function test() {
  const browser = await chromium.launch({...(process.env.CHROMIUM_PATH ? {executablePath: process.env.CHROMIUM_PATH} : {channel: 'chrome'}), headless: true});
  try {
    const page = await browser.newPage({viewport: {width: 390, height: 844}, isMobile: true, hasTouch: true});
    const root = path.resolve(__dirname, '../src/main/resources/static');
    let answerSent;
    let renewCount = 0;
    let releaseDraft;
    const draftGate = new Promise(resolve => { releaseDraft = resolve; });
    const seen = [];
    await page.route('**/*', async route => {
      const req = route.request();
      const p = new URL(req.url()).pathname;
      const ok = data => route.fulfill({json: {code: 200, data}});
      if (p === '/api/exams/my') {
        return ok([{recordId: 1, status: 0, examTitle: '测试卷', deadlineMillis: null}]);
      }
      if (p.endsWith('/questions')) {
        return ok([{id: 11, type: 4, score: 10, content: '测试题', imageAnswerEnabled: true}]);
      }
      if (p.endsWith('/draft') && req.method() === 'GET') {
        await draftGate;
        return ok({answers: {11: '较早保存的答案'}, images: {}});
      }
      if (p === '/api/auth/refresh') {
        renewCount++;
        assert.equal(req.headers()['x-refresh-token'], 'refresh-key');
        return ok({accessToken: 'renewed-key', refreshToken: 'next-refresh', userId: 1, role: 2});
      }
      if (p.endsWith('/draft') && req.method() === 'POST') {
        seen.push(req.headers().authorization);
        if (req.headers().authorization === 'Bearer old-key') {
          return route.fulfill({status: 401, json: {code: 401}});
        }
        assert.equal(req.postDataJSON().answers[11], '刷新后输入的答案');
        return ok({saved: 1});
      }
      if (p === '/api/exams/submit') {
        answerSent = req.postDataJSON();
        return ok({recordId: 1});
      }
      if (p.startsWith('/api/')) return ok({});
      const f = path.join(root, p);
      if (fs.existsSync(f) && fs.statSync(f).isFile()) return route.fulfill({path: f});
      return route.fulfill({status: 404});
    });
    await page.addInitScript(() => {
      localStorage.setItem('exam.accessToken', 'old-key');
      localStorage.setItem('exam.refreshToken', 'refresh-key');
      localStorage.setItem('exam.user', JSON.stringify({role: 2, userId: 1, username: 'demo'}));
    });
    await page.goto('http://exam.local/student/exam.html?recordId=1');
    const field = page.locator('textarea[data-input]');
    await field.fill('刷新后输入的答案');
    releaseDraft();
    await page.locator('[data-upload-image]:enabled').waitFor();
    assert.equal(await field.inputValue(), '刷新后输入的答案');
    await page.waitForFunction(() => document.querySelector('#draft-status').textContent.includes('已保存'));
    assert.deepEqual(seen, ['Bearer old-key', 'Bearer renewed-key']);
    assert.equal(renewCount, 1);
    await page.locator('#btn-submit-top').click();
    const confirm = page.locator('.modal-text');
    assert.match(await confirm.innerText(), /已答 1 道，未答 0 道/);
    await page.locator('[data-act="ok"]').click();
    await page.waitForURL('**/student/scores.html?recordId=1');
    assert.equal(answerSent.answers[11], '刷新后输入的答案');
    assert.equal(answerSent.preserveOmittedAnswers, true);
    console.log('Delayed draft, expired session, transparent renewal and final submission verified.');
  } finally {
    await browser.close();
  }
}

test().catch(error => { console.error(error.message); process.exitCode = 1; });
