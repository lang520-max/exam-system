/* ============================================================================
 *  learning/common.js —— 个人刷题三个页面共用的小工具
 *
 *  只做「多页都会用到」的事：配置探测、错误短码解析、字典文案、答案序列化。
 *  业务状态（当前第几题、保存队列）留给各页面自己管，避免三个页面共享一份
 *  隐式全局状态。
 *
 *  依赖：/js/api.js（必须在本文件之前加载）
 * ========================================================================== */

(function (global) {
  'use strict';

  ['get', 'post', 'put', 'patch'].forEach(function (method) {
    var original = API[method];
    API[method] = function (path, body, opts) {
      if (String(path).indexOf('/api/learning/') === 0) {
        if (method === 'get') { body = Object.assign({ timeoutMs: 15000 }, body || {}); }
        else { opts = Object.assign({ timeoutMs: 15000 }, opts || {}); }
      }
      return original.call(API, path, body, opts);
    };
  });

  var TYPE_NAME = { 0: '单选题', 1: '多选题', 2: '判断题', 3: '填空题', 4: '简答题' };
  var TYPE_SHORT = { 0: '单选', 1: '多选', 2: '判断', 3: '填空', 4: '简答' };
  var DIFF_NAME = { 1: '简单', 2: '中等', 3: '困难' };
  var DIFF_BADGE = { 1: 'badge-info', 2: 'badge-warn', 3: 'badge-danger' };

  var SELF_LEVEL = {
    UNSET: '未自评',
    UNFAMILIAR: '不会',
    REVIEW: '需要巩固',
    FAMILIAR: '比较熟悉'
  };

  var LEVEL = {
    INSUFFICIENT: '记录不足',
    WEAK: '近期薄弱',
    DEVELOPING: '正在巩固',
    STABLE: '近期表现较稳'
  };

  var LEVEL_BADGE = {
    INSUFFICIENT: 'badge-gray',
    WEAK: 'badge-danger',
    DEVELOPING: 'badge-warn',
    STABLE: 'badge-success'
  };

  var REASON = {
    DUE_REVIEW: '到期复习',
    WEAK: '薄弱知识点',
    UNSEEN: '还没练过',
    OTHER: '其他已练题',
    RANDOM: '随机抽题',
    PAPER: '整卷题目'
  };

  var VERDICT = {
    CORRECT: '答对了',
    WRONG: '答错了',
    PARTIAL: '部分分',
    UNANSWERED: '未作答',
    PENDING: '待自评'
  };

  var MODE = { FREE: '自由练题', SIMULATION: '模拟练习' };
  var STRATEGY = { RANDOM: '随机', RECOMMENDED: '推荐', PAPER: '整卷', DAILY: '今日任务' };
  var STATUS = { ACTIVE: '进行中', FINISHED: '已结束', ABANDONED: '已放弃' };
  var STATUS_BADGE = { ACTIVE: 'badge-info', FINISHED: 'badge-success', ABANDONED: 'badge-gray' };

  /* ------------------------------------------------------------ 配置探测 */

  var configPromise = null;

  /**
   * 读取 /api/learning/config。
   *
   * <p>404 表示学习模块未开启（后端开关关闭时控制器根本不注册），
   * 这属于**正常状态**，不是错误：页面应当安静地告诉用户「功能未开放」并给出退路，
   * 而不是弹一个红色报错。</p>
   */
  function loadConfig() {
    if (!configPromise) {
      configPromise = API.get('/api/learning/config').catch(function (err) {
        // 缓存失败结果，避免每个页面重复打一个必然 404 的请求
        configPromise = null;
        throw err;
      });
    }
    return configPromise;
  }

  /** 页面守卫：登录 + 学生角色 + 学习模块可用。不可用时给出说明并停止渲染。 */
  function guard(onUnavailable) {
    Auth.requireRole('student');
    return loadConfig().then(function (config) {
      return config;
    }, function (err) {
      if (err && err.code === 404) {
        if (onUnavailable) { onUnavailable(); }
        throw err;
      }
      UI.toast('学习模块配置读取失败：' + (err && err.message || '未知错误'), 'error');
      throw err;
    });
  }

  /* -------------------------------------------------------------- 错误码 */

  /**
   * 从 message 里取出后端约定的短码：`[VERSION_CONFLICT] 数据已更新，请刷新`。
   * 拿不到就返回空串，调用方按「普通错误」处理。
   */
  function errorCode(err) {
    var msg = (err && err.message) || '';
    var m = /^\[([A-Z_]+)\]\s*/.exec(msg);
    return m ? m[1] : '';
  }

  function errorText(err) {
    var msg = (err && err.message) || '请求失败';
    return msg.replace(/^\[[A-Z_]+\]\s*/, '');
  }

  /** 统一提示；409/413/429 给出比「操作失败」更有用的说明。 */
  function toastError(err) {
    var code = errorCode(err);
    if (code === 'VERSION_CONFLICT') {
      UI.toast('数据已更新，已为你刷新，请确认后重试', 'warn');
    } else if (code === 'SESSION_EXPIRED' || code === 'SESSION_NOT_ACTIVE') {
      UI.toast('这一轮已经结束，不能再修改作答', 'warn');
    } else if (code === 'ALREADY_SUBMITTED') {
      UI.toast('本题已提交，不能修改答案', 'warn');
    } else if (code === 'IDEMPOTENCY_CONFLICT') {
      UI.toast('同一个请求编号被用于了不同内容，请刷新后重试', 'error');
    } else if (err && err.code === 413) {
      UI.toast('内容太长，请精简后再提交', 'error');
    } else if (err && err.code === 429) {
      UI.toast(errorText(err) || '今天的额度已用完', 'warn');
    } else if (err && err.code === 503) {
      UI.toast(errorText(err) || '该功能暂时不可用', 'warn');
    } else {
      UI.toast(errorText(err), 'error');
    }
  }

  /* ---------------------------------------------------------------- 字典 */

  function typeName(t) { return TYPE_NAME[t] || '题目'; }
  function typeShort(t) { return TYPE_SHORT[t] || '题'; }
  function diffName(d) { return DIFF_NAME[d] || '未标难度'; }
  function diffBadge(d) { return DIFF_BADGE[d] || 'badge-gray'; }
  function selfLevelName(v) { return SELF_LEVEL[v] || SELF_LEVEL.UNSET; }
  function levelName(v) { return LEVEL[v] || LEVEL.INSUFFICIENT; }
  function levelBadge(v) { return LEVEL_BADGE[v] || 'badge-gray'; }
  function reasonName(v) { return REASON[v] || '推荐'; }
  function verdictName(v) { return VERDICT[v] || ''; }
  function modeName(v) { return MODE[v] || v; }
  function strategyName(v) { return STRATEGY[v] || v; }
  function statusName(v) { return STATUS[v] || v; }
  function statusBadge(v) { return STATUS_BADGE[v] || 'badge-gray'; }

  /* ------------------------------------------------------------ 数值格式 */

  /** 服务端给的是两位小数字符串；空值显示为「—」而不是 0。 */
  function score(v) {
    return (v === null || v === undefined || v === '') ? '—' : String(v);
  }

  function isNegative(v) {
    return v !== null && v !== undefined && String(v).charAt(0) === '-';
  }

  /** 0.6667 → 66.67% */
  function percent(v) {
    if (v === null || v === undefined || v === '') { return '—'; }
    var n = Number(v);
    if (isNaN(n)) { return String(v); }
    return (n * 100).toFixed(1).replace(/\.0$/, '') + '%';
  }

  function isObjective(type) { return type === 0 || type === 1 || type === 2; }
  function isSubjective(type) { return type === 3 || type === 4; }

  /* ------------------------------------------------------------ 答案序列化 */

  /** 多选题统一升序字母（A,C → AC），与后端 normalize 的口径一致。 */
  function joinLetters(list) {
    var arr = (list || []).slice().sort();
    return arr.join('');
  }

  function lettersOf(answer) {
    return String(answer || '').toUpperCase().replace(/[^A-Z]/g, '').split('');
  }

  /**
   * 把一道题的作答状态整理成「可提交的字符串」。
   *
   * @param {object} item 会话题目
   * @param {object} picked { letters: ['A','C'] } 或 { text: '...' }
   */
  function answerPayload(item, picked) {
    if (!picked) { return ''; }
    if (isObjective(item.type)) {
      if (item.type === 2) { return picked.letters && picked.letters[0] ? picked.letters[0] : ''; }
      return joinLetters(picked.letters || []);
    }
    return picked.text === undefined || picked.text === null ? '' : String(picked.text);
  }

  /* ------------------------------------------------------------ 时间处理 */

  /**
   * 用服务端时间校准的倒计时。
   *
   * <p>浏览器时钟可能差几分钟，直接用 `new Date(deadline) - Date.now()` 会让
   * 倒计时提前或延后结束。这里记下「拿到 serverNow 的那一刻」与本地时间的差值，
   * 之后一律用 `deadlineAt - serverNow - 本地经过时间`。</p>
   */
  function Countdown(deadlineAt, serverNow) {
    this.deadline = deadlineAt ? new Date(deadlineAt).getTime() : null;
    this.base = serverNow ? new Date(serverNow).getTime() : Date.now();
    this.loadedAt = Date.now();
  }

  Countdown.prototype.remainingSeconds = function () {
    if (this.deadline === null) { return null; }
    var elapsed = Date.now() - this.loadedAt;
    return Math.max(0, Math.round((this.deadline - this.base - elapsed) / 1000));
  };

  Countdown.prototype.expired = function () {
    var left = this.remainingSeconds();
    return left !== null && left <= 0;
  };

  /* ------------------------------------------------------------ 页面骨架 */

  /** 学习模块不可用时统一展示的说明（不弹错误，也不留一个点不动的按钮）。 */
  function showUnavailable(container, message) {
    if (!container) { return; }
    container.innerHTML = '<div class="card"><div class="empty">'
      + UI.esc(message || '个人刷题功能暂未开放，请稍后再试。')
      + '<div style="margin-top:12px"><a class="btn btn-ghost" href="/student/practice.html">去自由练习</a></div>'
      + '</div></div>';
  }

  // Excel absolute cell references contain dollar signs but are not TeX.
  function questionText(node, value) {
    var text = String(value || '');
    var pattern = /\$[A-Z]{1,3}\$\d+/g;
    var match, start = 0;
    node.textContent = '';
    while ((match = pattern.exec(text))) {
      node.appendChild(document.createTextNode(text.slice(start, match.index)));
      var literal = document.createElement('span');
      literal.className = 'no-math'; literal.textContent = match[0];
      node.appendChild(literal); start = pattern.lastIndex;
    }
    node.appendChild(document.createTextNode(text.slice(start)));
  }

  global.Ln = {
    questionText: questionText,
    loadConfig: loadConfig,
    guard: guard,
    errorCode: errorCode,
    errorText: errorText,
    toastError: toastError,
    typeName: typeName,
    typeShort: typeShort,
    diffName: diffName,
    diffBadge: diffBadge,
    selfLevelName: selfLevelName,
    levelName: levelName,
    levelBadge: levelBadge,
    reasonName: reasonName,
    verdictName: verdictName,
    modeName: modeName,
    strategyName: strategyName,
    statusName: statusName,
    statusBadge: statusBadge,
    score: score,
    isNegative: isNegative,
    percent: percent,
    isObjective: isObjective,
    isSubjective: isSubjective,
    lettersOf: lettersOf,
    joinLetters: joinLetters,
    answerPayload: answerPayload,
    Countdown: Countdown,
    showUnavailable: showUnavailable
  };
})(window);
