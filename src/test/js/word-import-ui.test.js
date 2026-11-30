'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');

class Element {
  constructor() { this.listeners = {}; this.value = ''; this.textContent = ''; this.innerHTML = ''; this.hidden = false; this.checked = false; this.disabled = false; }
  addEventListener(name, fn) { (this.listeners[name] ||= []).push(fn); }
  emit(name, event = {}) { for (const fn of this.listeners[name] || []) fn.call(this, event); }
  scrollIntoView() {}
  querySelectorAll() { return []; }
}
async function flush() { await new Promise(resolve => setImmediate(resolve)); await new Promise(resolve => setImmediate(resolve)); }

async function main() {
  const ids = ['word-file', 'word-status', 'word-review', 'word-questions', 'word-warnings', 'word-errors', 'word-source',
    'word-confirm', 'word-title', 'word-duration', 'word-pass-score', 'word-template', 'word-count', 'word-add',
    'word-submit', 'word-success', 'f-bank'];
  const elements = Object.fromEntries(ids.map(id => [id, new Element()]));
  const posted = [];
  const data = { title: '测试试卷', duration: 60, passScore: 6, sourceText: '1. & 原文', warnings: [], questions: [
    { number: 1, type: 0, score: 10, content: '原题', options: { A: '甲', B: '乙' }, answer: '', analysis: '', source: '<script>原题</script>' }
  ] };
  const sandbox = {
    document: { getElementById: id => elements[id], createElement: () => new Element(), body: { appendChild() {} } },
    UI: { esc: value => String(value).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;').replace(/'/g, '&#39;') },
    Store: { getToken: () => 'test-token' },
    FormData: class { append() {} },
    fetch: async () => ({ ok: true, status: 200, json: async () => ({ code: 200, data }) }),
    API: { post: async (path, payload) => { posted.push({ path, payload }); return { createdQuestions: 1 }; } },
    URL: { createObjectURL: () => 'blob:test', revokeObjectURL() {} },
    setTimeout, console
  };
  vm.runInNewContext(fs.readFileSync(process.argv[2], 'utf8'), sandbox, { filename: 'word-import.js' });
  elements['word-file'].files = [{ name: 'paper.docx', size: 100 }];
  elements['word-file'].emit('change');
  await flush();
  assert.equal(elements['word-review'].hidden, false);
  assert.match(elements['word-questions'].innerHTML, /&lt;script&gt;原题&lt;\/script&gt;/);
  assert.match(elements['word-count'].textContent, /1 题/);
  elements['f-bank'].value = '42';
  elements['word-confirm'].checked = true;
  elements['word-submit'].emit('click');
  assert.match(elements['word-errors'].textContent, /请填写参考答案/);
  assert.equal(posted.length, 0);
  const card = { dataset: { index: '0' } };
  elements['word-questions'].emit('input', { target: { dataset: { field: 'answer' }, value: 'A', closest: () => card } });
  assert.equal(elements['word-confirm'].checked, false);
  elements['word-confirm'].checked = true;
  elements['word-submit'].emit('click');
  await flush();
  assert.equal(posted.length, 1);
  assert.equal(posted[0].path, '/api/exams/import');
  assert.equal(posted[0].payload.questions[0].answer, 'A');
  assert.equal(posted[0].payload.bankId, 42);
  assert.equal(elements['word-success'].hidden, false);
  elements['word-review'].hidden = false;
  elements['word-file'].files = [{ name: 'wrong.pdf', size: 100 }];
  elements['word-file'].emit('change');
  assert.equal(elements['word-review'].hidden, true);
  assert.match(elements['word-status'].textContent, /请选择 \.docx/);
  console.log('Word import UI: preview escaping, missing answer, edit, draft submission and invalid file passed.');
}
main().catch(err => { console.error(err); process.exitCode = 1; });
