(function () {
  var live = document.getElementById('live');
  if (!live || !window.EventSource) return;
  var taskId = live.getAttribute('data-task-id');
  if (!taskId) return;

  var state = live.getAttribute('data-state') || '';
  var reloading = false;
  var failures = 0;
  var renderedEventId = null;
  var scrollKey = 'inloe:task-scroll:' + taskId;

  function captureScroll() {
    var viewport = document.querySelector('.viewport');
    return {
      viewportTop: viewport ? viewport.scrollTop : 0,
      windowTop: window.scrollY || document.documentElement.scrollTop || 0
    };
  }

  function saveScroll() {
    try {
      sessionStorage.setItem(scrollKey, JSON.stringify(captureScroll()));
    } catch (e) {
      // 浏览器禁用 sessionStorage 时忽略，退化为默认刷新行为
    }
  }

  function restoreScroll() {
    var saved = null;
    try {
      saved = JSON.parse(sessionStorage.getItem(scrollKey) || 'null');
      if (saved) sessionStorage.removeItem(scrollKey);
    } catch (e) {
      saved = null;
    }
    if (!saved) return;
    if (window.history && 'scrollRestoration' in window.history) {
      window.history.scrollRestoration = 'manual';
    }
    function apply() {
      var viewport = document.querySelector('.viewport');
      if (viewport && typeof saved.viewportTop === 'number') {
        viewport.scrollTop = saved.viewportTop;
      }
      if (typeof saved.windowTop === 'number') {
        window.scrollTo(0, saved.windowTop);
      }
    }
    apply();
    window.requestAnimationFrame(apply);
    window.setTimeout(apply, 60);
  }

  var scrollTimer = null;
  function scheduleSaveScroll() {
    if (scrollTimer) return;
    scrollTimer = window.setTimeout(function () {
      scrollTimer = null;
      saveScroll();
    }, 80);
  }

  restoreScroll();
  document.addEventListener('scroll', scheduleSaveScroll, true);
  window.addEventListener('pagehide', saveScroll);

  var source = new EventSource('/workbench/tasks/' + encodeURIComponent(taskId) + '/stream');

  function reload() {
    if (reloading) return;
    reloading = true;
    saveScroll();
    source.close();
    window.location.reload();
  }

  function pad(n) {
    return (n < 10 ? '0' : '') + n;
  }

  function formatTime(iso) {
    if (!iso) return '';
    var date = new Date(iso);
    if (isNaN(date.getTime())) return iso;
    return pad(date.getMonth() + 1) + '-' + pad(date.getDate()) + ' '
      + pad(date.getHours()) + ':' + pad(date.getMinutes()) + ':' + pad(date.getSeconds());
  }

  function line(parts) {
    var frag = document.createDocumentFragment();
    parts.forEach(function (part) {
      if (!part) return;
      frag.appendChild(part);
      frag.appendChild(document.createTextNode(' '));
    });
    return frag;
  }

  function renderEvents(events) {
    var box = document.getElementById('events-body');
    if (!box || !Array.isArray(events)) return;
    box.textContent = '';
    if (!events.length) {
      var empty = document.createElement('p');
      empty.className = 'hint';
      empty.textContent = '暂无本地事件。';
      box.appendChild(empty);
      return;
    }
    var frag = document.createDocumentFragment();
    events.forEach(function (event) {      var row = document.createElement('div');
      row.className = 'event';
      var tag = document.createElement('span');
      tag.className = 'tag';
      tag.textContent = '#' + (event.seq == null ? '' : event.seq);
      var label = document.createElement('strong');
      label.textContent = event.label || event.type || '';
      var time = document.createElement('span');
      time.className = 'hint';
      time.textContent = formatTime(event.at);
      row.appendChild(line([tag, label, time]));
      if (event.detail) {
        var detail = document.createElement('p');
        detail.className = 'event-detail';
        detail.textContent = event.detail;
        row.appendChild(detail);
      }
      if (event.type === 'AGENT_THINKING') {
        var btn = document.createElement('button');
        btn.type = 'button';
        btn.className = 'btn secondary small thinking-btn';
        btn.textContent = '查看思考';
        btn.setAttribute('data-turn', event.turn == null ? '' : String(event.turn));
        btn.setAttribute('data-step', event.step == null ? '' : String(event.step));
        var pre = document.createElement('pre');
        pre.className = 'thinking-text';
        pre.hidden = true;
        row.appendChild(btn);
        row.appendChild(pre);
      }
      frag.appendChild(row);
    });
    box.appendChild(frag);
  }

  function sameRef(a, b) {
    return (a == null ? '' : String(a)) === (b == null ? '' : String(b));
  }

  function loadThinking(btn, pre) {
    if (!pre.hidden) {
      pre.hidden = true;
      btn.textContent = '查看思考';
      return;
    }
    btn.disabled = true;
    fetch('/workbench/tasks/' + encodeURIComponent(taskId) + '/thinking', {
      headers: { Accept: 'application/json' }
    }).then(function (res) {
      if (!res.ok) throw new Error('HTTP ' + res.status);
      return res.json();
    }).then(function (data) {
      var entries = Array.isArray(data.entries) ? data.entries : [];
      var hit = null;
      entries.forEach(function (item) {
        if (sameRef(item.turn, btn.getAttribute('data-turn'))
            && sameRef(item.step, btn.getAttribute('data-step'))) {
          hit = item;
        }
      });
      pre.textContent = hit && hit.text ? hit.text : '未找到思考记录。';
      pre.hidden = false;
      btn.textContent = '收起思考';
    }).catch(function () {
      pre.textContent = '思考记录加载失败，请稍后重试。';
      pre.hidden = false;
    }).finally(function () {
      btn.disabled = false;
    });
  }

  var eventsBox = document.getElementById('events-body');
  if (eventsBox) {
    eventsBox.addEventListener('click', function (e) {
      var btn = e.target.closest ? e.target.closest('.thinking-btn') : null;
      if (!btn) return;
      var row = btn.closest('.event');
      var pre = row ? row.querySelector('.thinking-text') : null;
      if (pre) loadThinking(btn, pre);
    });
  }

  source.addEventListener('update', function (message) {
    failures = 0;
    var data;
    try {
      data = JSON.parse(message.data);
    } catch (e) {
      return;
    }
    if (reloading) return;
    if (data.state && data.state !== state) return reload();
    if (data.resultAvailable && !document.querySelector('[data-result-ready="true"]')) return reload();
    var tools = document.getElementById('live-tools');
    var lastEvent = document.getElementById('live-last-event');
    var activity = document.getElementById('live-activity');
    var error = document.getElementById('live-error');
    if (tools && data.toolCallCount != null) tools.textContent = data.toolCallCount;
    if (lastEvent && data.lastEventSeq) {
      lastEvent.textContent = '#' + data.lastEventSeq + ' ' + (data.lastEventLabel || '');
    } else if (lastEvent && data.lastEventId) {
      lastEvent.textContent = data.lastEventId;
    }
    if (activity) {
      if (data.state === 'WAITING_APPROVAL') {
        activity.textContent = '等待人工审批';
      } else if (data.state && ['COMPLETED', 'FAILED', 'CANCELLED', 'TIMEOUT'].indexOf(data.state) >= 0) {
        activity.textContent = '—';
      } else if (data.lastEventLabel) {
        activity.textContent = data.lastEventLabel
          + (data.lastEventDetail ? ' · ' + data.lastEventDetail : '');
      }
    }
    if (error && data.errorCode) error.textContent = data.errorCode;
    if (data.events && data.lastEventId !== renderedEventId) {
      renderedEventId = data.lastEventId;
      renderEvents(data.events);
    }
  });

  source.addEventListener('done', function () {
    source.close();
  });

  source.onerror = function () {
    failures += 1;
    if (failures >= 6) source.close();
  };
})();
