(function () {
  'use strict';
  var fileInput = document.getElementById('word-file');
  var status = document.getElementById('word-status');
  var review = document.getElementById('word-review');
  var list = document.getElementById('word-questions');
  var warnings = document.getElementById('word-warnings');
  var errors = document.getElementById('word-errors');
  var source = document.getElementById('word-source');
  var confirm = document.getElementById('word-confirm');
  var title = document.getElementById('word-title');
  var duration = document.getElementById('word-duration');
  var passScore = document.getElementById('word-pass-score');
  var questions = [];
  var lastWarnings = [];
  var types = ['单选题', '多选题', '判断题', '填空题', '简答题'];

  function escaped(value) { return UI.esc(value == null ? '' : value); }
  function setStatus(text) { status.textContent = text; }
  function authHeaders() {
    var token = Store.getToken();
    return token ? { Authorization: 'Bearer ' + token } : {};
  }
  function explainResponse(response) {
    return response.json().then(function (body) {
      if (!response.ok || !body || body.code !== 200) {
        throw new Error((body && body.message) || ('请求失败（HTTP ' + response.status + '）'));
      }
      return body.data;
    }).catch(function (err) {
      if (err instanceof SyntaxError) throw new Error('服务器返回异常，请重新登录后重试');
      throw err;
    });
  }
  function setBusy(busy) {
    fileInput.disabled = busy;
    document.getElementById('word-template').disabled = busy;
  }
  function renderWarnings() {
    warnings.textContent = lastWarnings.length ? '识别提示：\n' + lastWarnings.join('\n') : '请逐题对照原文检查题型、选项、答案和分值。';
  }
  function renderQuestions() {
    list.innerHTML = questions.map(function (q, index) {
      var select = '<option value="">请选择题型</option>' + types.map(function (label, type) {
        return '<option value="' + type + '"' + (String(q.type) === String(type) ? ' selected' : '') + '>' + label + '</option>';
      }).join('');
      var opts = 'ABCDEFGH'.split('').map(function (label) {
        return '<label class="word-option"><span>' + label + '</span><input type="text" data-option="' + label + '" value="' + escaped((q.options || {})[label]) + '" placeholder="选项 ' + label + '"></label>';
      }).join('');
      return '<details class="word-question" data-index="' + index + '"' + (index === 0 ? ' open' : '') + '>'
        + '<summary>第 ' + (index + 1) + ' 题' + (q.number != null ? ' · 原题号 ' + escaped(q.number) : ' · 手动添加') + '</summary>'
        + '<div class="word-review-grid"><div><b>原文</b><pre class="word-original">' + escaped(q.source || '手动添加的题目') + '</pre></div>'
        + '<div><div class="word-fields"><div class="form-row"><label>题型</label><select data-field="type">' + select + '</select></div>'
        + '<div class="form-row"><label>分值</label><input type="number" min="1" step="1" data-field="score" value="' + escaped(q.score) + '"></div></div>'
        + '<div class="form-row"><label>题干</label><textarea data-field="content">' + escaped(q.content) + '</textarea></div>'
        + '<div class="word-options"' + ((q.type === 0 || q.type === 1) ? '' : ' hidden') + '><label>选项（至少填写两项）</label>' + opts + '</div>'
        + '<div class="form-row"><label>答案 <span class="muted">单选填 B，多选填 AC，判断填 A（正确）或 B（错误）</span></label><textarea data-field="answer">' + escaped(q.answer) + '</textarea></div>'
        + '<div class="form-row"><label>解析（选填）</label><textarea data-field="analysis">' + escaped(q.analysis) + '</textarea></div>'
        + '<div class="form-row"><label>知识点（选填）</label><input type="text" maxlength="50" data-field="category" value="' + escaped(q.category) + '"></div>'
        + '<button type="button" class="btn btn-ghost btn-sm" data-remove="1">删除这道题</button></div></div></details>';
    }).join('');
    document.getElementById('word-count').textContent = '共 ' + questions.length + ' 题';
  }
  function updateQuestion(event) {
    var target = event.target;
    var card = target.closest('.word-question');
    if (!card) return;
    var q = questions[Number(card.dataset.index)];
    if (!q) return;
    var field = target.dataset.field;
    if (field === 'type' || field === 'score') q[field] = target.value === '' ? null : Number(target.value);
    else if (field) q[field] = target.value;
    if (target.dataset.option) {
      q.options = q.options || {};
      q.options[target.dataset.option] = target.value;
    }
    if (field === 'type') card.querySelector('.word-options').hidden = !(q.type === 0 || q.type === 1);
    confirm.checked = false;
    errors.textContent = '';
  }
  list.addEventListener('input', updateQuestion);
  list.addEventListener('change', updateQuestion);
  list.addEventListener('click', function (event) {
    if (!event.target.matches('[data-remove]')) return;
    var card = event.target.closest('.word-question');
    questions.splice(Number(card.dataset.index), 1);
    confirm.checked = false;
    renderQuestions();
  });
  document.getElementById('word-add').addEventListener('click', function () {
    questions.push({ type: null, score: null, content: '', options: {}, answer: '', analysis: '', source: '' });
    confirm.checked = false;
    renderQuestions();
    var cards = list.querySelectorAll('.word-question');
    if (cards.length) { cards[cards.length - 1].open = true; cards[cards.length - 1].scrollIntoView({ behavior: 'smooth', block: 'start' }); }
  });
  [title, duration, passScore, document.getElementById('f-bank')].forEach(function (el) {
    el.addEventListener('input', function () { confirm.checked = false; errors.textContent = ''; });
    el.addEventListener('change', function () { confirm.checked = false; errors.textContent = ''; });
  });

  fileInput.addEventListener('change', function () {
    var file = fileInput.files && fileInput.files[0];
    if (!file) return;
    review.hidden = true;
    confirm.checked = false;
    document.getElementById('word-success').hidden = true;
    if (!/\.docx$/i.test(file.name)) { setStatus('请选择 .docx 文件。'); fileInput.value = ''; return; }
    if (file.size > 5 * 1024 * 1024) { setStatus('文件不能超过 5 MB。'); fileInput.value = ''; return; }
    setBusy(true);
    setStatus('正在解析 Word 文件…');
    var data = new FormData();
    data.append('file', file);
    fetch('/api/exams/word/parse', { method: 'POST', headers: authHeaders(), body: data })
      .then(explainResponse).then(function (result) {
        questions = result.questions || [];
        lastWarnings = result.warnings || [];
        title.value = result.title || '';
        duration.value = result.duration == null ? '' : result.duration;
        passScore.value = result.passScore == null ? '' : result.passScore;
        source.textContent = result.sourceText || '';
        confirm.checked = false;
        errors.textContent = '';
        renderWarnings();
        renderQuestions();
        review.hidden = false;
        setStatus('识别完成，请逐题核对后导入。');
      }).catch(function (err) { setStatus('解析失败：' + err.message); })
      .finally(function () { setBusy(false); fileInput.value = ''; });
  });

  document.getElementById('word-template').addEventListener('click', function () {
    fetch('/api/exams/word/template', { headers: authHeaders() }).then(function (response) {
      if (!response.ok) throw new Error('模板下载失败，请确认已登录教师账号');
      return response.blob();
    }).then(function (blob) {
      var url = URL.createObjectURL(blob), a = document.createElement('a');
      a.href = url; a.download = 'exam-import-template.docx'; document.body.appendChild(a); a.click(); a.remove();
      setTimeout(function () { URL.revokeObjectURL(url); }, 1000);
    }).catch(function (err) { setStatus(err.message); });
  });

  function validate() {
    var problems = [];
    if (!document.getElementById('f-bank').value) problems.push('请选择目标题库。');
    if (!title.value.trim()) problems.push('请填写试卷名称。');
    if (!Number.isInteger(Number(duration.value)) || Number(duration.value) <= 0) problems.push('考试时长必须是大于 0 的整数。');
    if (passScore.value && (!Number.isInteger(Number(passScore.value)) || Number(passScore.value) < 0)) problems.push('及格分必须是非负整数。');
    if (!questions.length) problems.push('请至少保留一道题。');
    var total = 0;
    questions.forEach(function (q, index) {
      var tag = '第 ' + (index + 1) + ' 题：';
      if (q.type == null || q.type < 0 || q.type > 4) problems.push(tag + '请选择题型');
      if (!q.content || !q.content.trim()) problems.push(tag + '请填写题干');
      if (!Number.isInteger(q.score) || q.score <= 0) problems.push(tag + '请填写大于 0 的整数分值');
      else total += q.score;
      if (!q.answer || !q.answer.trim()) problems.push(tag + '请填写参考答案');
      if (q.type === 0 || q.type === 1) {
        var options = Object.keys(q.options || {}).filter(function (key) { return String(q.options[key] || '').trim(); });
        var answer = String(q.answer || '').toUpperCase().replace(/[\s,，、;；]+/g, '');
        if (options.length < 2) problems.push(tag + '选择题至少需要两个选项');
        if (!/^[A-H]+$/.test(answer) || (q.type === 0 && answer.length !== 1) || (q.type === 1 && answer.length < 2)
          || new Set(answer).size !== answer.length || answer.split('').some(function (label) { return options.indexOf(label) === -1; }))
          problems.push(tag + '答案与题型或选项不匹配');
      }
      if (q.type === 2 && !/^(A|B|对|错|正确|错误|√|×)$/i.test(String(q.answer || '').trim()))
        problems.push(tag + '判断题答案应为 A（正确）或 B（错误）');
    });
    if (passScore.value && Number(passScore.value) > total) problems.push('及格分不能超过总分 ' + total + '。');
    if (!confirm.checked) problems.push('请先勾选已逐题核对。');
    return problems;
  }
  document.getElementById('word-submit').addEventListener('click', function () {
    var problems = validate();
    if (problems.length) { errors.textContent = problems.join('\n'); errors.scrollIntoView({ behavior: 'smooth', block: 'center' }); return; }
    var payload = {
      bankId: Number(document.getElementById('f-bank').value), title: title.value.trim(), duration: Number(duration.value),
      passScore: passScore.value ? Number(passScore.value) : null,
      questions: questions.map(function (q) {
        var answer = q.answer.trim();
        if (q.type === 0 || q.type === 1) answer = answer.toUpperCase().replace(/[\s,，、;；]+/g, '');
        if (q.type === 2) {
          if (/^(对|正确|√)$/i.test(answer)) answer = 'A';
          else if (/^(错|错误|×)$/i.test(answer)) answer = 'B';
          else answer = answer.toUpperCase();
        }
        var options = {};
        Object.keys(q.options || {}).forEach(function (key) { if (String(q.options[key] || '').trim()) options[key] = q.options[key].trim(); });
        return { type: q.type, score: q.score, content: q.content.trim(), options: options, answer: answer,
          analysis: String(q.analysis || '').trim(), category: String(q.category || '').trim() };
      })
    };
    var button = this;
    button.disabled = true; button.textContent = '正在导入…'; errors.textContent = '';
    API.post('/api/exams/import', payload).then(function (result) {
      setStatus('导入成功：' + result.createdQuestions + ' 道题，试卷已保存为草稿。');
      review.hidden = true; questions = [];
      document.getElementById('word-success').hidden = false;
      document.getElementById('word-success').scrollIntoView({ behavior: 'smooth', block: 'center' });
    }).catch(function (err) { errors.textContent = err.message || '导入失败，请重试。'; })
      .finally(function () { button.disabled = false; button.textContent = '导入为草稿'; });
  });
})();
