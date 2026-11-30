(function (global) {
  'use strict';

  function render(recordId, ids, removable) {
    if (!ids || !ids.length) { return ''; }
    return '<ul class="answer-image-list">' + ids.map(function (id, index) {
      var label = '图片 ' + (index + 1);
      return '<li><button type="button" class="btn btn-ghost btn-sm" data-answer-image="' + UI.esc(id)
        + '" data-image-record="' + UI.esc(recordId) + '">' + label + '</button>'
        + (removable ? '<button type="button" class="btn btn-ghost btn-sm" data-remove-image="'
          + UI.esc(id) + '" aria-label="删除' + label + '">删除</button>' : '') + '</li>';
    }).join('') + '</ul>';
  }

  function preview(button) {
    var dialog = document.createElement('dialog');
    dialog.className = 'answer-image-dialog';
    dialog.setAttribute('aria-label', '作答图片预览');
    dialog.innerHTML = '<div class="answer-image-dialog-head"><strong>作答图片</strong>'
      + '<button type="button" class="btn btn-ghost btn-sm" autofocus>关闭</button></div>'
      + '<p class="muted" role="status">正在加载图片…</p>';
    document.body.appendChild(dialog);
    dialog.showModal();
    var objectUrl;
    var status = dialog.querySelector('[role="status"]');
    dialog.querySelector('button').addEventListener('click', function () { dialog.close(); });
    dialog.addEventListener('close', function () {
      if (objectUrl) { URL.revokeObjectURL(objectUrl); }
      dialog.remove();
      button.focus();
    });

    var path = '/api/exams/records/' + encodeURIComponent(button.dataset.imageRecord)
      + '/images/' + encodeURIComponent(button.dataset.answerImage);
    API.get(path, { blob: true, headers: { Accept: 'image/*, application/json' }, timeoutMs: 15000 }).then(function (blob) {
      if (!dialog.open) { return; }
      if (!(blob instanceof Blob)) { throw new Error('服务器未返回图片'); }
      objectUrl = URL.createObjectURL(blob);
      var image = document.createElement('img');
      image.alt = button.textContent;
      image.addEventListener('load', function () { status.remove(); });
      image.addEventListener('error', function () {
        image.remove();
        status.textContent = '无法显示这张图片';
      });
      image.src = objectUrl;
      dialog.appendChild(image);
    }).catch(function (err) {
      status.textContent = '图片加载失败：' + err.message;
    });
  }

  document.addEventListener('click', function (event) {
    var button = event.target.closest('[data-answer-image]');
    if (button) { preview(button); }
  });

  global.AnswerImages = { render: render };
})(window);
