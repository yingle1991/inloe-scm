(function () {
  var fab = document.getElementById('askFab');
  var panel = document.getElementById('askPanel');
  if (!fab || !panel) return;
  var body = document.getElementById('askBody');
  var input = document.getElementById('askInput');
  var sendBtn = document.getElementById('askSend');
  var sel = document.getElementById('askConvSel');
  var stateEl = document.getElementById('askState');
  var scopeEl = document.getElementById('askScope');
  var errEl = document.getElementById('askErr');
  var convs = [];
  var activeId = null;
  var detail = null;
  var timer = null;
  var busy = false;
  var ready = false;
  var csrf = null;

  function esc(v) {
    return String(v == null ? '' : v).replace(/[&<>"']/g, function (c) {
      return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
    });
  }
  function showErr(msg) { errEl.textContent = msg; errEl.classList.add('on'); }
  function clearErr() { errEl.classList.remove('on'); }

  function loadCsrf(force) {
    if (csrf && !force) return Promise.resolve(csrf);
    return fetch('/api/auth/csrf', { credentials: 'same-origin' })
      .then(function (r) { return r.json(); })
      .then(function (j) { csrf = j; return j; });
  }
  function request(path, opts, meta) {
    opts = opts || {};
    meta = meta || {};
    return loadCsrf(meta.force).then(function (c) {
      var headers = Object.assign({ 'Content-Type': 'application/json' }, opts.headers || {});
      headers[c.headerName] = c.token;
      return fetch(path, {
        method: opts.method || 'GET',
        headers: headers,
        body: opts.body,
        credentials: 'same-origin'
      });
    }).then(function (r) {
      if (r.status === 403 && !meta.retried) return request(path, opts, { force: true, retried: true });
      if (r.status === 204) return null;
      return r.text().then(function (t) {
        var j = null;
        try { j = JSON.parse(t); } catch (e) { /* 非 JSON 响应 */ }
        if (!r.ok) {
          var msg = (j && (j.message || (j.error && j.error.message))) || ('请求失败 ' + r.status);
          var err = new Error(msg);
          err.status = r.status;
          throw err;
        }
        return j;
      });
    });
  }

  function inline(s) {
    var parts = String(s).split('**');
    var out = '';
    for (var i = 0; i < parts.length; i++) out += i % 2 ? '<b>' + parts[i] + '</b>' : parts[i];
    return out;
  }
  function md(text) {
    var lines = String(text || '').replace(/\\r\\n|\\n/g, '\n').split('\n');
    var out = [];
    var i = 0;
    while (i < lines.length) {
      var line = lines[i];
      if (line.trim().indexOf('|') === 0) {
        var rows = [];
        while (i < lines.length && lines[i].trim().indexOf('|') === 0) {
          var cells = lines[i].trim().split('|').slice(1, -1);
          rows.push(cells.map(function (c) { return c.trim(); }));
          i++;
        }
        var head = rows[0] || [];
        var trs = '';
        for (var r = 1; r < rows.length; r++) {
          var row = rows[r];
          if (row.every(function (c) { return c.length > 0 && c.replace(/-/g, '') === ''; })) continue;
          trs += '<tr>' + row.map(function (c) { return '<td>' + inline(c) + '</td>'; }).join('') + '</tr>';
        }
        out.push('<table class="ask-tbl"><thead><tr>' +
          head.map(function (c) { return '<th>' + inline(c) + '</th>'; }).join('') +
          '</tr></thead><tbody>' + trs + '</tbody></table>');
        continue;
      }
      if (line.indexOf('- ') === 0) {
        var lis = [];
        while (i < lines.length && lines[i].indexOf('- ') === 0) {
          lis.push('<li>' + inline(lines[i].slice(2)) + '</li>');
          i++;
        }
        out.push('<ul>' + lis.join('') + '</ul>');
        continue;
      }
      if (line.indexOf('### ') === 0) { out.push('<h4>' + inline(line.slice(4)) + '</h4>'); i++; continue; }
      if (line.indexOf('## ') === 0) { out.push('<h3>' + inline(line.slice(3)) + '</h3>'); i++; continue; }
      if (line.indexOf('# ') === 0) { out.push('<h3>' + inline(line.slice(2)) + '</h3>'); i++; continue; }
      if (line.trim() === '') { i++; continue; }
      out.push('<p>' + inline(line) + '</p>');
      i++;
    }
    return out.join('');
  }

  function msgHtml(m) {
    if (m.role === 'user') return '<div class="ask-msg user"><div class="ask-bub">' + esc(m.content) + '</div></div>';
    if (m.status === 'RUNNING') {
      return '<div class="ask-msg"><div class="ask-bub think"><span class="ask-dot"></span>正在查询数据并整理答案…</div></div>';
    }
    if (m.status === 'FAILED') {
      var why = (m.limits || []).join('；') || '模型任务未完成';
      return '<div class="ask-msg"><div class="ask-bub err">' + esc(m.errorCode || 'ASK_FAILED') + ' · ' + esc(why) + '</div></div>';
    }
    var h = '<div class="ask-msg"><div class="ask-bub">' + md(m.content);
    if ((m.citations || []).length) {
      h += '<div class="ask-cites">' + m.citations.map(function (c) {
        return '<div class="ask-cite' + (c.verified === false ? ' unv' : '') + '"><span class="k">' + esc(c.kind) + '</span>' +
          esc(c.title || c.id) + (c.verified === false ? ' <em>未回验</em>' : '') +
          (c.locator ? '<span class="loc">' + esc(c.locator) + '</span>' : '') + '</div>';
      }).join('') + '</div>';
    }
    if ((m.limits || []).length) {
      h += '<details class="ask-limits"><summary>口径与局限</summary><ul>' +
        m.limits.map(function (x) { return '<li>' + esc(x) + '</li>'; }).join('') + '</ul></details>';
    }
    if ((m.dataMeta || []).length) {
      var d = m.dataMeta[0];
      h += '<div class="ask-meta">数据截至 ' + esc(d.data_as_of) + ' · ' + esc(d.scope) + ' · 掩码 ' + esc(d.mask_level) + '</div>';
    }
    if ((m.usedTools || []).length) {
      h += '<div class="ask-tools">工具：' + m.usedTools.map(esc).join('、') + '</div>';
    }
    return h + '</div></div>';
  }

  function render() {
    var msgs = (detail && detail.messages) || [];
    body.innerHTML = msgs.length ? msgs.map(msgHtml).join('')
      : '<div class="ask-empty"><b>可以直接问我</b>例如：本公司近一年中标金额最高的供应商是谁？<br>某个条款在招标文件里的原文与定位？</div>';
    body.scrollTop = body.scrollHeight;
    setTimeout(function () { body.scrollTop = body.scrollHeight; }, 0);
    sel.innerHTML = convs.length ? convs.map(function (c) {
      return '<option value="' + esc(c.conversationId) + '"' + (c.conversationId === activeId ? ' selected' : '') + '>' +
        esc(c.title || '新对话') + '</option>';
    }).join('') : '<option value="">暂无会话</option>';
    sendBtn.disabled = busy;
    input.disabled = busy;
    stateEl.textContent = busy ? '处理中…（可离开页面，稍后回来查看）' : '就绪';
  }

  function schedule(ms) { clearTimeout(timer); timer = setTimeout(refresh, ms); }
  function running(d) { return ((d && d.messages) || []).some(function (m) { return m.status === 'RUNNING'; }); }

  function refresh() {
    if (!activeId) return Promise.resolve();
    return request('/api/ask/conversations/' + encodeURIComponent(activeId)).then(function (d) {
      if (!d || d.conversation.conversationId !== activeId) return;
      detail = d;
      busy = running(d);
      render();
      if (busy) schedule(2500);
    }).catch(function (e) { showErr(e.message); });
  }

  function loadConvs() {
    return request('/api/ask/conversations').then(function (list) {
      convs = list || [];
      if (!activeId && convs.length) return openConv(convs[0].conversationId);
      if (!convs.length) detail = null;
      render();
    });
  }

  function openConv(id) {
    activeId = id;
    clearErr();
    return request('/api/ask/conversations/' + encodeURIComponent(id)).then(function (d) {
      detail = d;
      busy = running(d);
      render();
      if (busy) schedule(1200);
    }).catch(function (e) { showErr(e.message); });
  }

  function newConv() {
    clearErr();
    return request('/api/ask/conversations', { method: 'POST', body: '{}' }).then(function (d) {
      detail = d;
      activeId = d.conversation.conversationId;
      convs.unshift(d.conversation);
      busy = false;
      render();
      input.focus();
    }).catch(function (e) { showErr(e.message); });
  }

  function send() {
    var q = input.value.trim();
    if (!q || busy) return;
    clearErr();
    input.value = '';
    busy = true;
    render();
    var go = activeId ? Promise.resolve() : newConv();
    go.then(function () {
      return request('/api/ask/conversations/' + encodeURIComponent(activeId) + '/messages', {
        method: 'POST',
        body: JSON.stringify({
          question: q,
          clientRequestId: crypto.randomUUID ? crypto.randomUUID() : String(Date.now())
        })
      });
    }).then(loadConvs).then(refresh).catch(function (e) {
      busy = false;
      render();
      showErr(e.message);
    });
  }

  function open() {
    panel.classList.add('on');
    if (ready) return;
    ready = true;
    loadConvs().catch(function (e) { showErr(e.message); });
  }

  fab.addEventListener('click', function () {
    if (panel.classList.contains('on')) panel.classList.remove('on');
    else open();
  });
  document.getElementById('askClose').addEventListener('click', function () { panel.classList.remove('on'); });
  document.getElementById('askNew').addEventListener('click', newConv);
  sel.addEventListener('change', function () { if (sel.value) openConv(sel.value); });
  sendBtn.addEventListener('click', send);
  input.addEventListener('keydown', function (e) {
    if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); send(); }
  });
  if (scopeEl) {
    fetch('/api/auth/me', { credentials: 'same-origin' })
      .then(function (r) { return r.ok ? r.json() : null; })
      .then(function (j) {
        if (j && j.companyName) {
          scopeEl.textContent = j.companyName + ' 口径 · 数仓 T+1 · 只读';
        }
      })
      .catch(function () { /* 保留默认口径文案 */ });
  }
})();
