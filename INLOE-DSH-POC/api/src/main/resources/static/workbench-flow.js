(function () {
  var root = document.getElementById('flow-live');
  if (!root || !window.fetch) {
    return;
  }
  var flowId = root.getAttribute('data-flow-id');
  var status = root.getAttribute('data-flow-status');
  if (!flowId || (status !== 'RUNNING' && status !== 'AWAITING_RUBRIC')) {
    return;
  }
  var reloading = false;
  var timer = window.setInterval(function () {
    if (reloading) {
      return;
    }
    fetch('/api/bid-eval-flows/' + encodeURIComponent(flowId), {
      headers: { 'Accept': 'application/json' },
      credentials: 'same-origin'
    }).then(function (response) {
      if (!response.ok) {
        return null;
      }
      return response.json();
    }).then(function (data) {
      if (!data || !data.status || data.status === status) {
        return;
      }
      reloading = true;
      window.clearInterval(timer);
      window.location.reload();
    }).catch(function () {
      // 网络瞬断时静默重试
    });
  }, 2000);
})();
