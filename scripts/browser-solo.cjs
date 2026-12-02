const { chromium } = require('playwright');
const assert = require('node:assert/strict');
const path = require('node:path');
const fs = require('node:fs');

const fileRoot = path.resolve(__dirname, '../src/main/resources/static');
const base = process.env.EXAM_TEST_ORIGIN;
const mobile = { viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true };
const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aYioAAAAASUVORK5CYII=', 'base64');

async function actualFlow(browser) {
  const page = await browser.newPage(mobile);
  try {
    const username = 'solo_qa_' + Date.now();
    const password = require('node:crypto').randomUUID();
    await page.goto(base + '/login.html');
    const demoUser = process.env.EXAM_TEST_DEMO_USER;
    if (demoUser) {
      await page.getByRole('button', {name: demoUser, exact: true}).click();
      assert.equal(await page.locator('#lg-username').inputValue(), demoUser);
      assert.ok(await page.locator('#lg-password').inputValue());
    }
    await page.locator('#tab-register').click();
    await page.locator('#rg-username').fill(username);
    await page.locator('#rg-password').fill(password);
    await page.locator('#btn-register').click();
    await page.waitForURL('**/student/exams.html');
    await page.getByRole('link', { name: '自由练习', exact: true }).last().click();
    await page.waitForURL('**/student/practice.html');
    await page.locator('#p-type').selectOption('4');
    await page.locator('#btn-start').click();
    await page.locator('#p-input').fill('用于验证单人模式的练习作答');
    await page.locator('#btn-submit').click();
    await page.locator('#feedback').getByText('参考答案', { exact: false }).first().waitFor();

    await page.goto(base + '/student/scores.html');
    await page.locator('#first-grade').getByText('第一场考试出分后', { exact: false }).waitFor();
    assert.equal(await page.locator('#score-charts').isVisible(), false);
    await page.goto(base + '/student/exams.html');
    await page.locator('button[data-act="start"]').first().click();
    await page.waitForURL('**/student/exam.html?recordId=*');
    await page.locator('#btn-submit-top').click();
    await page.locator('.modal-text').getByText('未答', { exact: false }).waitFor();
    await page.locator('.modal-footer [data-act="ok"]').click();
    await page.waitForURL('**/student/scores.html?recordId=*');
    await page.locator('#detail-body .score-hero').waitFor();
    assert.equal(await page.locator('.student-records').evaluate(el => el.scrollWidth <= el.clientWidth), true);
    console.log('390px, one fresh student: registered, logged in, practiced a written question, read its reference answer, submitted a published paper and opened the result.');
  } finally {
    await page.close();
  }
}

async function simulatedFlow(browser) {
  const page = await browser.newPage(mobile);
  try {
    await page.clock.install();
    let failSave = true, draft = {}, pictures = {}, submissions = 0, finalResults = 0;
    let routeReady, releaseUpload;
    const uploadStarted = new Promise(resolve => { routeReady = resolve; });
    const uploadGate = new Promise(resolve => { releaseUpload = resolve; });
    const questions = [
      {id: 11, type: 3, score: 4, content: '第一道填空题', imageAnswerEnabled: true},
      {id: 12, type: 3, score: 4, content: '第二道填空题', imageAnswerEnabled: true},
      {id: 13, type: 0, score: 2, content: '第三道选择题', options: '[{"label":"A","content":"测试选项"}]'}
    ];
    function grade() {
      return {
        recordId: 1, examId: 4, examTitle: '单人验收卷', status: submissions ? finalResults === 4 ? 2 : 1 : 0,
        score: finalResults === 4 ? 10 : null, totalScore: 10, totalCount: 3,
        correctCount: finalResults === 4 ? 3 : 1, endTime: '2026-12-02T08:00', passed: finalResults === 4 ? true : null,
        gradingState: finalResults === 4 ? 'GRADED' : 'GRADING',
        pendingReviewCount: finalResults === 4 ? 0 : 2 - finalResults,
        retryingCount: finalResults === 1 ? 1 : 0, answers: []
      };
    }

    await page.addInitScript(() => {
      localStorage.setItem('exam.accessToken', 'student-test-token');
      localStorage.setItem('exam.user', JSON.stringify({role: 2, userId: 1, username: 'solo'}));
    });
    await page.route('http://exam.local/**', async route => {
      const req = route.request();
      const p = new URL(req.url()).pathname;
      const ok = data => route.fulfill({json: {code: 200, data}});
      if (p === '/api/exams/my') return ok([grade()]);
      if (p === '/api/exams') return ok([{id: 4, title: '单人验收卷', duration: 45, totalScore: 10, passScore: 6}]);
      if (p === '/api/dashboard/my-stats') return ok({totalExams: 1, submittedCount: submissions, gradedCount: finalResults === 4 ? 1 : 0, passedCount: finalResults === 4 ? 1 : 0, avgScore: 10, maxScore: 10});
      if (p.endsWith('/questions')) return ok(questions);
      if (p.endsWith('/draft')) {
        if (req.method() === 'GET') return ok({answers: draft, images: pictures});
        if (failSave) {
          failSave = false;
          return route.fulfill({status: 503, json: {code: 503, message: '测试断网'}});
        }
        Object.assign(draft, req.postDataJSON().answers);
        return ok({saved: 1});
      }
      if (p.endsWith('/questions/11/images')) {
        pictures[11] = [7];
        return ok(pictures[11]);
      }
      if (p.endsWith('/questions/12/images')) {
        routeReady();
        await uploadGate;
        pictures[12] = [8];
        return ok(pictures[12]);
      }
      if (p.endsWith('/result')) return ok(grade());
      if (p === '/api/exams/submit') {
        assert.deepEqual(req.postDataJSON().answers, {12: '文字与图片', 13: 'A'});
        assert.deepEqual(pictures, {11: [7], 12: [8]});
        submissions++;
        return ok({recordId: 1});
      }
      if (p.startsWith('/api/')) return route.fulfill({status: 404, json: {code: 404}});
      const file = path.join(fileRoot, p);
      if (fs.existsSync(file) && fs.statSync(file).isFile()) return route.fulfill({path: file});
      return route.fulfill({status: 404});
    });

    await page.goto('http://exam.local/student/exam.html?recordId=1');
    const text = page.locator('textarea[data-input="12"]');
    await text.fill('文字与图片');
    await page.clock.runFor(1600);
    await page.locator('#draft-status').getByText('保存失败').waitFor();
    await page.locator('#retry-draft').click();
    await page.locator('#draft-status').getByText('已保存', {exact: false}).waitFor();
    await page.locator('[data-image-question="11"] input').setInputFiles({name: 'only.png', mimeType: 'image/png', buffer: png});
    await page.locator('[data-answer-image="7"]').waitFor();
    await page.reload();
    await page.locator('[data-answer-image="7"]').waitFor();
    assert.equal(await text.inputValue(), '文字与图片');
    await page.locator('[data-input="13"]').check();
    await page.locator('[data-image-question="12"] input').setInputFiles({name: 'text-image.png', mimeType: 'image/png', buffer: png});
    await uploadStarted;

    await page.locator('.timer-actions a').click();
    assert.ok(await page.locator('#answer-sheet').isVisible());
    await page.waitForFunction(() => {
      const box = document.querySelector('#answer-sheet').getBoundingClientRect();
      return box.top < window.innerHeight && box.bottom > 0;
    });
    await page.locator('#btn-submit-top').click();
    assert.match(await page.locator('.modal-text').innerText(), /已答 3 道，未答 0 道.*已上传 1 张图片.*1 道题的图片正在处理/);
    await page.locator('.modal-footer [data-act="ok"]').click();
    assert.equal(submissions, 0);
    releaseUpload();
    await page.waitForURL('**/student/scores.html?recordId=1');
    await page.getByText('已评 1 / 3 道', { exact: false }).waitFor();
    for (let i = 0; i < 38; i++) { await page.clock.runFor(5500); }
    finalResults = 1;
    await page.clock.runFor(5500);
    await page.getByText('1 道已进入重试', { exact: false }).waitFor();
    finalResults = 4;
    await page.clock.runFor(5500);
    await page.locator('#first-grade').getByText('首场得分率', { exact: false }).waitFor();
    assert.equal(await page.locator('#detail-body .score-big').textContent(), '10');
    console.log('390px, one student: save failure/retry, image-only refresh, manual full-paper confirmation during upload, and automatic grade refresh after more than three minutes.');
  } finally {
    await page.close();
  }
}

(async () => {
  const browser = await chromium.launch({
    ...(process.env.CHROMIUM_PATH ? {executablePath: process.env.CHROMIUM_PATH} : {channel: 'chrome'}),
    headless: true
  });
  try {
    if (base) await actualFlow(browser);
    await simulatedFlow(browser);
  } finally {
    await browser.close();
  }
})().catch(error => { console.error(error); process.exitCode = 1; });
