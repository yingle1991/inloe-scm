(function () {
  var forms = document.querySelectorAll('form[data-hr-flow]');
  if (!forms.length) return;

  var progress = document.getElementById('hr-progress');
  var title = document.getElementById('hr-progress-title');
  var elapsed = document.getElementById('hr-progress-elapsed');
  var hint = document.getElementById('hr-progress-hint');
  var submitting = false;
  var timer = null;

  function stopTimer() {
    if (timer) {
      window.clearInterval(timer);
      timer = null;
    }
  }

  function showProgress(form) {
    if (!progress) return;
    var label = form.getAttribute('data-label') || '人才洞察';
    if (title) title.textContent = '正在执行：' + label;
    if (elapsed) elapsed.textContent = '已用时 0 秒';
    if (hint) {
      hint.textContent = label === '人才画像'
        ? '输入校验已通过，正在调用数字员工语义解析与人才画像能力（通常约 5 秒），请勿重复提交。'
        : '输入校验已通过，正在调用数字员工语义解析与只读能力；岗位推荐/储备通常需要 20–30 秒，请勿重复提交。';
    }
    progress.hidden = false;
    try {
      progress.scrollIntoView({ block: 'nearest' });
    } catch (e) {
      // 旧浏览器不支持 scrollIntoView 参数时忽略
    }
    var started = Date.now();
    stopTimer();
    timer = window.setInterval(function () {
      if (elapsed) {
        elapsed.textContent = '已用时 ' + Math.max(0, Math.floor((Date.now() - started) / 1000)) + ' 秒';
      }
    }, 500);
  }

  Array.prototype.forEach.call(forms, function (form) {
    form.addEventListener('submit', function (event) {
      if (submitting) {
        event.preventDefault();
        return;
      }
      if (form.checkValidity && !form.checkValidity()) {
        return;
      }
      submitting = true;
      event.preventDefault();
      showProgress(form);
      var button = form.querySelector('button[type="submit"]');
      if (button) {
        button.disabled = true;
        button.textContent = '数字员工执行中…';
      }
      window.setTimeout(function () {
        HTMLFormElement.prototype.submit.call(form);
      }, 80);
    });
  });

  window.addEventListener('pageshow', function () {
    submitting = false;
    stopTimer();
    if (progress) progress.hidden = true;
  });
})();
