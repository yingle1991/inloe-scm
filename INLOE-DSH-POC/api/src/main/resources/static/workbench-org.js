/* 组织树展开/收起、组织搜索与组织下拉筛选。外链引入以满足 CSP default-src 'self'。 */
(function () {
    'use strict';

    var tree = document.querySelector('[data-org-tree]');
    if (tree) initTree(tree);

    document.querySelectorAll('input[data-org-filter]').forEach(initFilter);
    initGrantsEditor();

    function initTree(table) {
        var rows = Array.prototype.slice.call(table.querySelectorAll('tr[data-org-row]'));
        if (!rows.length) return;

        var byId = new Map();
        rows.forEach(function (row) {
            byId.set(row.dataset.orgId, row);
            if (row.dataset.orgCode) byId.set(row.dataset.orgCode, row);
        });

        var collapsed = new Set();
        var search = document.getElementById('org-tree-search');
        var expandAll = document.getElementById('org-expand-all');
        var collapseAll = document.getElementById('org-collapse-all');

        function refresh() {
            var query = search ? search.value.trim().toLowerCase() : '';
            var matched = null;
            if (query) {
                matched = new Set();
                rows.forEach(function (row) {
                    var haystack = (row.dataset.orgName + ' ' + row.dataset.orgCode).toLowerCase();
                    if (haystack.indexOf(query) < 0) return;
                    var id = row.dataset.orgId;
                    while (id && !matched.has(id)) {
                        matched.add(id);
                        var current = byId.get(id);
                        id = current ? current.dataset.orgParent : '';
                    }
                });
            }
            rows.forEach(function (row) {
                var id = row.dataset.orgId;
                var visible;
                if (matched) {
                    visible = matched.has(id);
                } else {
                    visible = true;
                    var parent = row.dataset.orgParent;
                    while (parent) {
                        if (collapsed.has(parent)) { visible = false; break; }
                        var parentRow = byId.get(parent);
                        parent = parentRow ? parentRow.dataset.orgParent : '';
                    }
                }
                row.style.display = visible ? '' : 'none';
                var toggle = row.querySelector('.org-toggle');
                if (!toggle) return;
                var isCollapsed = !matched && collapsed.has(id);
                toggle.setAttribute('aria-expanded', String(!isCollapsed));
                var caret = toggle.querySelector('.org-caret');
                if (caret) caret.textContent = isCollapsed ? '▸' : '▾';
            });
        }

        table.addEventListener('click', function (event) {
            var toggle = event.target.closest ? event.target.closest('.org-toggle') : null;
            if (!toggle) return;
            var id = toggle.dataset.orgToggle;
            if (collapsed.has(id)) collapsed.delete(id);
            else collapsed.add(id);
            refresh();
        });

        if (expandAll) expandAll.addEventListener('click', function () {
            collapsed.clear();
            refresh();
        });
        if (collapseAll) collapseAll.addEventListener('click', function () {
            rows.forEach(function (row) {
                if (row.querySelector('.org-toggle')) collapsed.add(row.dataset.orgId);
            });
            refresh();
        });
        if (search) search.addEventListener('input', refresh);

        refresh();
    }

    function initFilter(input) {
        var select = document.getElementById(input.dataset.orgFilter);
        if (!select) return;

        function apply() {
            var query = input.value.trim().toLowerCase();
            Array.prototype.forEach.call(select.options, function (option) {
                if (!query) { option.hidden = false; return; }
                var hit = option.textContent.toLowerCase().indexOf(query) >= 0
                    || option.value.toLowerCase().indexOf(query) >= 0;
                option.hidden = !hit && !option.selected;
            });
        }

        input.addEventListener('input', apply);
        input.addEventListener('keydown', function (event) {
            if (event.key !== 'Enter' || select.multiple) return;
            var first = Array.prototype.find.call(select.options, function (option) {
                return !option.hidden && option.value;
            });
            if (!first) return;
            event.preventDefault();
            select.value = first.value;
            select.focus();
        });
    }

    function initGrantsEditor() {
        var chips = document.getElementById('grantChips');
        var hidden = document.getElementById('grantHidden');
        var search = document.getElementById('grantSearch');
        var results = document.getElementById('grantResults');
        var pool = document.getElementById('grantPool');
        if (!chips || !hidden || !search || !results || !pool) return;

        var options = Array.prototype.slice.call(pool.options);

        function grantedIds() {
            var ids = new Set();
            Array.prototype.forEach.call(hidden.querySelectorAll('input[name="grants"]'), function (input) {
                ids.add(input.value);
            });
            return ids;
        }

        function closeResults() {
            results.hidden = true;
            results.innerHTML = '';
        }

        function addGrant(id, name, code) {
            if (!id || grantedIds().has(id)) return;
            var chip = document.createElement('span');
            chip.className = 'grant-chip';
            chip.dataset.orgId = id;

            var nameEl = document.createElement('span');
            nameEl.className = 'grant-chip-name';
            nameEl.textContent = name;
            chip.appendChild(nameEl);

            if (code) {
                var codeEl = document.createElement('span');
                codeEl.className = 'grant-chip-code';
                codeEl.textContent = code;
                chip.appendChild(codeEl);
            }

            var remove = document.createElement('button');
            remove.type = 'button';
            remove.className = 'grant-remove';
            remove.setAttribute('aria-label', '移除 ' + name);
            remove.textContent = '×';
            chip.appendChild(remove);
            chips.appendChild(chip);

            var input = document.createElement('input');
            input.type = 'hidden';
            input.name = 'grants';
            input.value = id;
            hidden.appendChild(input);

            search.value = '';
            closeResults();
            search.focus();
        }

        function renderResults() {
            var query = search.value.trim().toLowerCase();
            if (!query) {
                closeResults();
                return;
            }
            var taken = grantedIds();
            var items = [];
            for (var i = 0; i < options.length && items.length < 20; i++) {
                var option = options[i];
                if (taken.has(option.value)) continue;
                var code = option.dataset.code || '';
                var label = option.textContent.replace(/^·+\s*/, '');
                if (label.toLowerCase().indexOf(query) < 0 && code.toLowerCase().indexOf(query) < 0) continue;
                items.push({ value: option.value, name: label, code: code });
            }
            results.innerHTML = '';
            if (!items.length) {
                var empty = document.createElement('div');
                empty.className = 'grant-empty';
                empty.textContent = '没有匹配的组织（已授权的不会重复列出）';
                results.appendChild(empty);
            } else {
                items.forEach(function (item) {
                    var button = document.createElement('button');
                    button.type = 'button';
                    button.className = 'grant-result';
                    button.dataset.orgId = item.value;
                    var nameEl = document.createElement('span');
                    nameEl.textContent = item.name;
                    var codeEl = document.createElement('span');
                    codeEl.className = 'hint';
                    codeEl.textContent = item.code;
                    button.appendChild(nameEl);
                    button.appendChild(codeEl);
                    button.addEventListener('click', function () {
                        addGrant(item.value, item.name, item.code);
                    });
                    results.appendChild(button);
                });
            }
            results.hidden = false;
        }

        chips.addEventListener('click', function (event) {
            var button = event.target.closest ? event.target.closest('.grant-remove') : null;
            if (!button) return;
            var chip = button.closest('.grant-chip');
            if (!chip) return;
            var id = chip.dataset.orgId;
            chip.remove();
            Array.prototype.forEach.call(hidden.querySelectorAll('input[name="grants"]'), function (input) {
                if (input.value === id) input.remove();
            });
        });

        search.addEventListener('input', renderResults);
        search.addEventListener('keydown', function (event) {
            if (event.key === 'Enter') {
                var first = results.querySelector('.grant-result');
                if (first) {
                    event.preventDefault();
                    first.click();
                }
            } else if (event.key === 'Escape') {
                closeResults();
            }
        });
        document.addEventListener('click', function (event) {
            if (!event.target.closest || !event.target.closest('.grant-add')) closeResults();
        });
    }
})();
