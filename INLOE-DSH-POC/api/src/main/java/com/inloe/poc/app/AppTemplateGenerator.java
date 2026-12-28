package com.inloe.poc.app;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 紧凑应用蓝图 → 可运行静态应用文件。
 * 小参数模型无法稳定输出整段 HTML 工具参数时，只需给出字段与布局，
 * 由服务端生成统一的原生 HTML/CSS/JS 应用（localStorage 持久化、增删改查、搜索、筛选、统计、CSV 导出）。
 */
@Component
public class AppTemplateGenerator {

    private static final Set<String> TYPES = Set.of("text", "textarea", "number", "date", "checkbox", "select");
    private static final Map<String, String> LABELS = Map.ofEntries(
            Map.entry("title", "标题"), Map.entry("name", "名称"), Map.entry("done", "已完成"),
            Map.entry("completed", "已完成"), Map.entry("desc", "说明"), Map.entry("description", "描述"),
            Map.entry("note", "备注"), Map.entry("priority", "优先级"), Map.entry("status", "状态"),
            Map.entry("due", "截止日期"), Map.entry("dueDate", "截止日期"), Map.entry("date", "日期"),
            Map.entry("owner", "负责人"), Map.entry("assignee", "负责人"), Map.entry("amount", "金额"),
            Map.entry("category", "分类"), Map.entry("type", "类型"), Map.entry("phone", "联系电话"),
            Map.entry("email", "邮箱"), Map.entry("score", "评分"), Map.entry("progress", "进度"));
    private static final Map<String, String> DEFAULT_OPTIONS = Map.of(
            "priority", "高|中|低", "status", "待处理|进行中|已完成");

    private final ObjectMapper mapper;

    public AppTemplateGenerator(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public record Field(String key, String label, String type, List<String> options) {
        Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("key", key);
            map.put("label", label);
            map.put("type", type);
            if (!options.isEmpty()) map.put("options", options);
            return map;
        }
    }

    public record Generated(Map<String, String> files, Map<String, Object> blueprint) {
    }

    public Generated generate(String appName, String appDescription, Object rawBlueprint) {
        Map<String, Object> raw = toMap(rawBlueprint);
        String title = firstNonBlank(str(raw.get("title")), appName, "我的应用");
        String desc = firstNonBlank(str(raw.get("desc")), str(raw.get("description")), appDescription, "");
        String layout = normalizeLayout(firstNonBlank(str(raw.get("layout")), "list"));
        String itemLabel = firstNonBlank(str(raw.get("itemLabel")), str(raw.get("item")), "事项");
        List<Field> fields = parseFields(raw.get("fields"));
        Set<String> features = parseFeatures(raw.get("features"));
        if (fields.isEmpty()) {
            fields = parseFields("title:text,done:checkbox,note:textarea");
        }

        Map<String, Object> blueprint = new LinkedHashMap<>();
        blueprint.put("title", title);
        blueprint.put("desc", desc);
        blueprint.put("layout", layout);
        blueprint.put("itemLabel", itemLabel);
        blueprint.put("fields", fields.stream().map(Field::toMap).toList());
        blueprint.put("features", new ArrayList<>(features));

        String blueprintJson;
        try {
            blueprintJson = mapper.writeValueAsString(blueprint);
        } catch (Exception e) {
            throw AppException.badRequest("应用蓝图序列化失败");
        }

        Map<String, String> files = new LinkedHashMap<>();
        files.put("index.html", renderHtml(title, desc));
        files.put("styles.css", STYLES);
        files.put("app.js", renderScript(blueprintJson));
        return new Generated(files, blueprint);
    }

    private String renderHtml(String title, String desc) {
        return """
                <!doctype html>
                <html lang="zh-CN">
                <head>
                  <meta charset="utf-8">
                  <meta name="viewport" content="width=device-width, initial-scale=1">
                  <meta name="description" content="%s">
                  <title>%s</title>
                  <link rel="stylesheet" href="./styles.css">
                </head>
                <body>
                  <div id="app"></div>
                  <script src="./app.js"></script>
                </body>
                </html>
                """.formatted(escapeHtml(desc), escapeHtml(title));
    }

    private String renderScript(String blueprintJson) {
        return "const BLUEPRINT = " + blueprintJson + ";\n" + APP_JS;
    }

    private Map<String, Object> toMap(Object raw) {
        if (raw == null) return new LinkedHashMap<>();
        if (raw instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() != null) out.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            return out;
        }
        if (raw instanceof String text) {
            if (text.isBlank()) return new LinkedHashMap<>();
            try {
                return mapper.readValue(text, new TypeReference<LinkedHashMap<String, Object>>() {
                });
            } catch (Exception e) {
                throw AppException.badRequest("blueprint 必须是 JSON 对象或对象字符串");
            }
        }
        throw AppException.badRequest("blueprint 必须是 JSON 对象或对象字符串");
    }

    private List<Field> parseFields(Object raw) {
        List<Field> fields = new ArrayList<>();
        Set<String> keys = new LinkedHashSet<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    for (Map.Entry<?, ?> e : map.entrySet()) m.put(String.valueOf(e.getKey()), e.getValue());
                    addField(fields, keys, str(m.get("key")), str(m.get("label")), str(m.get("type")), m.get("options"));
                } else if (item instanceof String text) {
                    parseFieldSpec(fields, keys, text);
                }
                if (fields.size() >= 12) break;
            }
        } else if (raw instanceof String text) {
            for (String part : text.split("[,，;；\\n]+")) {
                if (part.isBlank()) continue;
                parseFieldSpec(fields, keys, part);
                if (fields.size() >= 12) break;
            }
        }
        return fields;
    }

    private void parseFieldSpec(List<Field> fields, Set<String> keys, String spec) {
        String[] parts = spec.trim().split("[:：]", -1);
        if (parts.length == 0 || parts[0].isBlank()) return;
        String key = parts[0].trim();
        if (parts.length == 1) {
            addField(fields, keys, key, null, "text", null);
            return;
        }
        String second = parts[1].trim().toLowerCase(Locale.ROOT);
        if (TYPES.contains(second)) {
            addField(fields, keys, key, null, second, parts.length > 2 ? parts[2] : null);
            return;
        }
        if (parts.length >= 3 && TYPES.contains(parts[2].trim().toLowerCase(Locale.ROOT))) {
            addField(fields, keys, key, parts[1].trim(), parts[2], parts.length > 3 ? parts[3] : null);
            return;
        }
        addField(fields, keys, key, parts[1].trim(), "text", null);
    }

    private void addField(List<Field> fields, Set<String> keys, String rawKey, String rawLabel, String rawType,
            Object rawOptions) {
        String key = rawKey == null ? "" : rawKey.trim().replaceAll("[^A-Za-z0-9_]", "");
        if (key.isEmpty() || !Character.isLetter(key.charAt(0))) key = "field" + (fields.size() + 1);
        while (keys.contains(key)) key = key + "_" + (fields.size() + 1);
        keys.add(key);
        String type = rawType == null ? "text" : rawType.trim().toLowerCase(Locale.ROOT);
        if (!TYPES.contains(type)) type = "text";
        String label = rawLabel == null || rawLabel.isBlank()
                ? LABELS.getOrDefault(key, key) : rawLabel.trim();
        if (label.length() > 30) label = label.substring(0, 30);
        List<String> options = new ArrayList<>();
        if ("select".equals(type)) {
            Object source = rawOptions != null ? rawOptions : DEFAULT_OPTIONS.get(key);
            if (source instanceof List<?> list) {
                for (Object o : list) {
                    if (o != null && !String.valueOf(o).isBlank()) options.add(String.valueOf(o).trim());
                }
            } else if (source != null) {
                for (String o : String.valueOf(source).split("[|｜/,，]+")) {
                    if (!o.isBlank()) options.add(o.trim());
                }
            }
            if (options.isEmpty()) options.addAll(List.of("选项1", "选项2", "选项3"));
            if (options.size() > 12) options = new ArrayList<>(options.subList(0, 12));
        }
        fields.add(new Field(key, label, type, options));
    }

    private Set<String> parseFeatures(Object raw) {
        Set<String> features = new LinkedHashSet<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    features.add(String.valueOf(item).trim().toLowerCase(Locale.ROOT));
                }
            }
        } else if (raw instanceof String text) {
            for (String part : text.split("[,，\\s]+")) {
                if (!part.isBlank()) features.add(part.trim().toLowerCase(Locale.ROOT));
            }
        }
        if (features.isEmpty()) {
            features.addAll(List.of("add", "edit", "delete", "search", "filter", "stats", "export"));
        } else {
            // 基础 CRUD 始终可用，避免模型只写一个功能导致应用不可用。
            features.add("add");
            features.add("edit");
            features.add("delete");
        }
        return features;
    }

    private static String normalizeLayout(String raw) {
        String layout = raw.trim().toLowerCase(Locale.ROOT);
        return switch (layout) {
            case "table", "cards", "dashboard", "list" -> layout;
            default -> "list";
        };
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) return value.trim();
        }
        return "";
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String escapeHtml(String text) {
        if (text == null) return "";
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private static final String STYLES = """
            :root {
              color-scheme: light;
              --bg: #f3f6fb;
              --card: #ffffff;
              --text: #182230;
              --muted: #667085;
              --line: #e4e7ec;
              --brand: #2563eb;
              --brand-soft: #eff6ff;
              --danger: #dc2626;
              --ok: #059669;
              --radius: 14px;
              font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Microsoft YaHei", sans-serif;
            }
            * { box-sizing: border-box; }
            body {
              margin: 0;
              min-height: 100vh;
              color: var(--text);
              background: radial-gradient(circle at 12% 0%, #dbeafe 0, transparent 34%), var(--bg);
            }
            #app { max-width: 1080px; margin: 0 auto; padding: 28px 20px 56px; }
            header.hero { display: flex; flex-wrap: wrap; gap: 16px; align-items: flex-end; justify-content: space-between; margin-bottom: 18px; }
            .hero h1 { margin: 0 0 6px; font-size: 28px; letter-spacing: -0.02em; }
            .hero p { margin: 0; color: var(--muted); max-width: 720px; line-height: 1.6; }
            .pill { display: inline-flex; align-items: center; gap: 6px; background: var(--brand-soft); color: var(--brand); padding: 6px 12px; border-radius: 999px; font-size: 12px; font-weight: 600; }
            .stats { display: grid; grid-template-columns: repeat(auto-fit, minmax(150px, 1fr)); gap: 12px; margin: 18px 0; }
            .stat { background: var(--card); border: 1px solid var(--line); border-radius: var(--radius); padding: 14px 16px; box-shadow: 0 8px 22px rgba(16, 24, 40, 0.04); }
            .stat span { display: block; color: var(--muted); font-size: 12px; margin-bottom: 6px; }
            .stat strong { font-size: 24px; }
            .panel { background: var(--card); border: 1px solid var(--line); border-radius: var(--radius); padding: 18px; box-shadow: 0 10px 28px rgba(16, 24, 40, 0.05); margin-bottom: 16px; }
            .panel h2 { margin: 0 0 14px; font-size: 16px; }
            .grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(190px, 1fr)); gap: 12px; }
            label.field { display: flex; flex-direction: column; gap: 6px; font-size: 13px; color: #344054; font-weight: 600; }
            label.field.inline { flex-direction: row; align-items: center; gap: 8px; }
            input, select, textarea {
              width: 100%; border: 1px solid #d0d5dd; border-radius: 10px; padding: 9px 11px; font-size: 14px;
              color: var(--text); background: #fff; outline: none; font-family: inherit;
            }
            input[type="checkbox"] { width: 18px; height: 18px; accent-color: var(--brand); }
            input:focus, select:focus, textarea:focus { border-color: var(--brand); box-shadow: 0 0 0 3px rgba(37, 99, 235, 0.14); }
            textarea { min-height: 72px; resize: vertical; }
            .actions { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; margin-top: 14px; }
            button { border: 1px solid transparent; border-radius: 10px; padding: 9px 14px; font-size: 14px; font-weight: 600; cursor: pointer; font-family: inherit; }
            button.primary { background: var(--brand); color: #fff; }
            button.primary:hover { background: #1d4ed8; }
            button.ghost { background: #fff; border-color: #d0d5dd; color: #344054; }
            button.danger { background: #fef2f2; color: var(--danger); border-color: #fecaca; }
            button.small { padding: 6px 10px; font-size: 12px; border-radius: 8px; }
            .toolbar { display: flex; flex-wrap: wrap; gap: 10px; align-items: center; justify-content: space-between; margin-bottom: 12px; }
            .toolbar .filters { display: flex; flex-wrap: wrap; gap: 8px; flex: 1; min-width: 220px; }
            .toolbar input, .toolbar select { max-width: 240px; }
            .item-list { display: grid; gap: 10px; }
            .item-card { border: 1px solid var(--line); border-radius: 12px; padding: 13px 14px; display: flex; gap: 12px; align-items: flex-start; justify-content: space-between; background: #fff; }
            .item-card.done { background: #f8fafc; }
            .item-main { flex: 1; min-width: 0; }
            .item-title { font-weight: 700; font-size: 15px; display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
            .item-title .done-check { display: inline-flex; align-items: center; }
            .item-title .done-check input { width: 18px; height: 18px; }
            .item-meta { display: flex; flex-wrap: wrap; gap: 6px 14px; color: var(--muted); font-size: 13px; margin-top: 6px; line-height: 1.55; }
            .item-meta b { color: #475467; font-weight: 600; }
            .item-actions { display: flex; gap: 6px; flex-shrink: 0; }
            .badge { display: inline-flex; padding: 2px 8px; border-radius: 999px; background: #f2f4f7; color: #475467; font-size: 12px; }
            table.sheet { width: 100%; border-collapse: collapse; font-size: 14px; }
            table.sheet th, table.sheet td { border-bottom: 1px solid var(--line); padding: 10px 8px; text-align: left; vertical-align: top; }
            table.sheet th { color: var(--muted); font-size: 12px; font-weight: 600; white-space: nowrap; }
            .empty { text-align: center; color: var(--muted); padding: 34px 12px; border: 1px dashed #d0d5dd; border-radius: 12px; }
            .toast { position: fixed; right: 20px; bottom: 20px; background: #101828; color: #fff; padding: 10px 14px; border-radius: 10px; font-size: 13px; opacity: 0; transform: translateY(8px); transition: 0.2s; pointer-events: none; z-index: 10; }
            .toast.show { opacity: 1; transform: translateY(0); }
            @media (max-width: 640px) {
              #app { padding: 18px 12px 44px; }
              .hero h1 { font-size: 23px; }
              .item-card { flex-direction: column; }
              .item-actions { width: 100%; justify-content: flex-end; }
              .toolbar input, .toolbar select { max-width: none; }
            }
            """;

    private static final String APP_JS = """
            (function () {
              const STORE_KEY = 'inloe.app.data.v1';
              const FIELDS = Array.isArray(BLUEPRINT.fields) ? BLUEPRINT.fields : [];
              const LAYOUT = BLUEPRINT.layout || 'list';
              const ITEM_LABEL = BLUEPRINT.itemLabel || '事项';
              const FEATURES = new Set(BLUEPRINT.features || []);
              const TEXT_FIELD = FIELDS.find((f) => f.key === 'title' || f.key === 'name') || FIELDS[0] || { key: 'title', label: '标题', type: 'text' };
              const CHECK_FIELD = FIELDS.find((f) => f.type === 'checkbox');
              const SELECT_FIELD = FIELDS.find((f) => f.type === 'select');
              const SEARCH_FIELDS = FIELDS.filter((f) => f.type !== 'checkbox' && f.type !== 'textarea').concat(FIELDS.filter((f) => f.type === 'textarea'));
              const root = document.getElementById('app');
              let items = load();
              let editingId = null;
              let toastTimer = null;

              function uid() { return Date.now().toString(36) + Math.random().toString(36).slice(2, 7); }
              function escapeHtml(v) {
                return String(v == null ? '' : v).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
              }
              function load() {
                try {
                  const raw = localStorage.getItem(STORE_KEY);
                  const parsed = raw ? JSON.parse(raw) : [];
                  return Array.isArray(parsed) ? parsed : [];
                } catch (e) { return []; }
              }
              function save() {
                try { localStorage.setItem(STORE_KEY, JSON.stringify(items)); } catch (e) { toast('保存失败：浏览器存储不可用'); }
              }
              function toast(msg) {
                let el = document.getElementById('toast');
                if (!el) {
                  el = document.createElement('div');
                  el.id = 'toast';
                  el.className = 'toast';
                  document.body.appendChild(el);
                }
                el.textContent = msg;
                el.classList.add('show');
                clearTimeout(toastTimer);
                toastTimer = setTimeout(() => el.classList.remove('show'), 2200);
              }
              function emptyValue(field) { return field.type === 'checkbox' ? false : ''; }
              function emptyForm() {
                const data = {};
                FIELDS.forEach((f) => { data[f.key] = emptyValue(f); });
                return data;
              }
              function isDone(item) {
                if (!CHECK_FIELD) return false;
                return Boolean(item[CHECK_FIELD.key]);
              }
              function displayValue(field, value) {
                if (field.type === 'checkbox') return value ? '是' : '否';
                if (value == null || String(value).trim() === '') return '—';
                return String(value);
              }
              function readForm(form) {
                const data = {};
                FIELDS.forEach((f) => {
                  const input = form.querySelector('[name="' + f.key + '"]');
                  if (!input) { data[f.key] = emptyValue(f); return; }
                  if (f.type === 'checkbox') data[f.key] = Boolean(input.checked);
                  else if (f.type === 'number') data[f.key] = input.value === '' ? '' : Number(input.value);
                  else data[f.key] = input.value.trim();
                });
                return data;
              }
              function statsHtml() {
                if (!FEATURES.has('stats')) return '';
                const total = items.length;
                const parts = [{ label: '全部' + ITEM_LABEL, value: total }];
                if (CHECK_FIELD) {
                  const done = items.filter(isDone).length;
                  parts.push({ label: '已完成', value: done });
                  parts.push({ label: '未完成', value: total - done });
                } else if (SELECT_FIELD) {
                  const counts = {};
                  items.forEach((item) => {
                    const key = item[SELECT_FIELD.key] || '未分类';
                    counts[key] = (counts[key] || 0) + 1;
                  });
                  Object.keys(counts).slice(0, 3).forEach((key) => parts.push({ label: SELECT_FIELD.label + ' · ' + key, value: counts[key] }));
                } else {
                  const today = new Date().toISOString().slice(0, 10);
                  const recent = items.filter((item) => String(item.createdAt || '').slice(0, 10) === today).length;
                  parts.push({ label: '今日新增', value: recent });
                }
                return '<section class="stats">' + parts.map((p) => '<div class="stat"><span>' + escapeHtml(p.label) + '</span><strong>' + escapeHtml(p.value) + '</strong></div>').join('') + '</section>';
              }
              function formFieldsHtml(data) {
                return FIELDS.map((f) => {
                  const value = data[f.key] == null ? '' : data[f.key];
                  if (f.type === 'checkbox') {
                    return '<label class="field inline"><input type="checkbox" name="' + escapeHtml(f.key) + '"' + (value ? ' checked' : '') + '><span>' + escapeHtml(f.label) + '</span></label>';
                  }
                  if (f.type === 'select') {
                    const opts = ['<option value="">请选择</option>'].concat((f.options || []).map((o) => '<option value="' + escapeHtml(o) + '"' + (String(value) === String(o) ? ' selected' : '') + '>' + escapeHtml(o) + '</option>'));
                    return '<label class="field">' + escapeHtml(f.label) + '<select name="' + escapeHtml(f.key) + '">' + opts.join('') + '</select></label>';
                  }
                  if (f.type === 'textarea') {
                    return '<label class="field" style="grid-column:1/-1">' + escapeHtml(f.label) + '<textarea name="' + escapeHtml(f.key) + '" placeholder="请输入' + escapeHtml(f.label) + '">' + escapeHtml(value) + '</textarea></label>';
                  }
                  const type = f.type === 'number' ? 'number' : (f.type === 'date' ? 'date' : 'text');
                  return '<label class="field">' + escapeHtml(f.label) + '<input type="' + type + '" name="' + escapeHtml(f.key) + '" value="' + escapeHtml(value) + '" placeholder="请输入' + escapeHtml(f.label) + '"></label>';
                }).join('');
              }
              function itemHtml(item) {
                const done = isDone(item);
                const titleVal = item[TEXT_FIELD.key] == null || item[TEXT_FIELD.key] === '' ? '未命名' + ITEM_LABEL : item[TEXT_FIELD.key];
                const checkHtml = CHECK_FIELD
                  ? '<span class="done-check"><input type="checkbox" data-toggle="' + escapeHtml(item.id) + '"' + (done ? ' checked' : '') + ' aria-label="' + escapeHtml(CHECK_FIELD.label) + '"></span>'
                  : '';
                const metas = FIELDS.filter((f) => f.key !== TEXT_FIELD.key && f.key !== (CHECK_FIELD && CHECK_FIELD.key) && !(f.type === 'select' && f === SELECT_FIELD && LAYOUT === 'table'))
                  .map((f) => '<span><b>' + escapeHtml(f.label) + '：</b>' + escapeHtml(displayValue(f, item[f.key])) + '</span>').join('');
                const selectBadge = SELECT_FIELD ? '' : '';
                return '<article class="item-card' + (done ? ' done' : '') + '" data-id="' + escapeHtml(item.id) + '">' +
                  '<div class="item-main"><div class="item-title">' + checkHtml + '<span style="' + (done ? 'text-decoration:line-through;color:#667085' : '') + '">' + escapeHtml(titleVal) + '</span>' + selectBadge + '</div>' +
                  '<div class="item-meta">' + metas + '</div></div>' +
                  '<div class="item-actions"><button class="ghost small" data-edit="' + escapeHtml(item.id) + '">编辑</button><button class="danger small" data-delete="' + escapeHtml(item.id) + '">删除</button></div>' +
                  '</article>';
              }
              function tableHtml(visible) {
                const cols = FIELDS;
                const head = '<tr>' + cols.map((f) => '<th>' + escapeHtml(f.label) + '</th>').join('') + '<th>操作</th></tr>';
                const rows = visible.map((item) => '<tr>' + cols.map((f) => {
                  if (f.type === 'checkbox') return '<td><input type="checkbox" data-toggle="' + escapeHtml(item.id) + '"' + (item[f.key] ? ' checked' : '') + '></td>';
                  return '<td>' + escapeHtml(displayValue(f, item[f.key])) + '</td>';
                }).join('') + '<td><button class="ghost small" data-edit="' + escapeHtml(item.id) + '">编辑</button> <button class="danger small" data-delete="' + escapeHtml(item.id) + '">删除</button></td></tr>').join('');
                return '<div style="overflow-x:auto"><table class="sheet"><thead>' + head + '</thead><tbody>' + rows + '</tbody></table></div>';
              }
              function filteredItems() {
                const q = (document.getElementById('search')?.value || '').trim().toLowerCase();
                const filterField = SELECT_FIELD ? SELECT_FIELD : null;
                const filterVal = filterField ? (document.getElementById('filter-' + filterField.key)?.value || '') : '';
                return items.filter((item) => {
                  if (filterField && filterVal && String(item[filterField.key] || '') !== filterVal) return false;
                  if (!q) return true;
                  return SEARCH_FIELDS.some((f) => String(item[f.key] == null ? '' : item[f.key]).toLowerCase().includes(q));
                });
              }
              function render() {
                const editing = editingId ? items.find((item) => item.id === editingId) : null;
                const formData = editing ? editing : emptyForm();
                const visible = filteredItems();
                const filterField = SELECT_FIELD;
                const options = filterField ? Array.from(new Set(items.map((item) => String(item[filterField.key] || '')).filter(Boolean))) : [];
                const filterHtml = filterField && FEATURES.has('filter')
                  ? '<select id="filter-' + escapeHtml(filterField.key) + '" aria-label="筛选' + escapeHtml(filterField.label) + '"><option value="">全部' + escapeHtml(filterField.label) + '</option>' + options.map((o) => '<option value="' + escapeHtml(o) + '">' + escapeHtml(o) + '</option>').join('') + '</select>'
                  : '';
                const searchHtml = FEATURES.has('search') ? '<input id="search" type="search" placeholder="搜索' + escapeHtml(ITEM_LABEL) + '..." aria-label="搜索">' : '';
                const exportHtml = FEATURES.has('export') ? '<button class="ghost" id="export">导出 CSV</button>' : '';
                const bodyHtml = visible.length === 0
                  ? '<div class="empty">' + (items.length === 0 ? '还没有' + escapeHtml(ITEM_LABEL) + '，在上方填写后点击“添加' + escapeHtml(ITEM_LABEL) + '”。' : '没有符合条件的' + escapeHtml(ITEM_LABEL) + '，试试清空搜索或筛选条件。') + '</div>'
                  : (LAYOUT === 'table' ? tableHtml(visible) : '<div class="item-list">' + visible.map(itemHtml).join('') + '</div>');
                root.innerHTML =
                  '<header class="hero"><div><span class="pill">Inloe 应用工坊</span><h1>' + escapeHtml(BLUEPRINT.title || document.title) + '</h1>' + (BLUEPRINT.desc ? '<p>' + escapeHtml(BLUEPRINT.desc) + '</p>' : '') + '</div></header>' +
                  statsHtml() +
                  '<section class="panel"><h2>' + (editing ? '编辑' + escapeHtml(ITEM_LABEL) : '新增' + escapeHtml(ITEM_LABEL)) + '</h2><form id="item-form"><div class="grid">' + formFieldsHtml(formData) + '</div><div class="actions"><button class="primary" type="submit">' + (editing ? '保存修改' : '添加' + escapeHtml(ITEM_LABEL)) + '</button>' + (editing ? '<button class="ghost" type="button" id="cancel-edit">取消编辑</button>' : '') + '</div></form></section>' +
                  '<section class="panel"><div class="toolbar"><div class="filters">' + searchHtml + filterHtml + '</div>' + exportHtml + '</div><div id="items">' + bodyHtml + '</div></section>';
                bind();
              }
              function bind() {
                const form = document.getElementById('item-form');
                if (form) {
                  form.addEventListener('submit', (event) => {
                    event.preventDefault();
                    const data = readForm(form);
                    if (!String(data[TEXT_FIELD.key] == null ? '' : data[TEXT_FIELD.key]).trim()) {
                      toast('请填写' + TEXT_FIELD.label);
                      const input = form.querySelector('[name="' + TEXT_FIELD.key + '"]');
                      if (input) input.focus();
                      return;
                    }
                    if (editingId) {
                      const index = items.findIndex((item) => item.id === editingId);
                      if (index >= 0) items[index] = Object.assign({}, items[index], data, { updatedAt: new Date().toISOString() });
                      editingId = null;
                      toast('已保存修改');
                    } else {
                      items.unshift(Object.assign({ id: uid(), createdAt: new Date().toISOString(), updatedAt: new Date().toISOString() }, data));
                      toast('已添加' + ITEM_LABEL);
                    }
                    save();
                    render();
                  });
                }
                const cancel = document.getElementById('cancel-edit');
                if (cancel) cancel.addEventListener('click', () => { editingId = null; render(); });
                root.querySelectorAll('[data-toggle]').forEach((el) => {
                  el.addEventListener('change', () => {
                    const id = el.getAttribute('data-toggle');
                    const item = items.find((x) => x.id === id);
                    if (!item || !CHECK_FIELD) return;
                    item[CHECK_FIELD.key] = el.checked;
                    item.updatedAt = new Date().toISOString();
                    save();
                    render();
                  });
                });
                root.querySelectorAll('[data-edit]').forEach((el) => {
                  el.addEventListener('click', () => {
                    editingId = el.getAttribute('data-edit');
                    render();
                    const panel = root.querySelector('.panel form');
                    if (panel) panel.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
                  });
                });
                root.querySelectorAll('[data-delete]').forEach((el) => {
                  el.addEventListener('click', () => {
                    const id = el.getAttribute('data-delete');
                    const item = items.find((x) => x.id === id);
                    if (!item) return;
                    if (!window.confirm('确定删除这条' + ITEM_LABEL + '吗？')) return;
                    items = items.filter((x) => x.id !== id);
                    if (editingId === id) editingId = null;
                    save();
                    render();
                    toast('已删除');
                  });
                });
                const search = document.getElementById('search');
                if (search) search.addEventListener('input', () => { const val = search.value; render(); const next = document.getElementById('search'); if (next) { next.value = val; next.focus(); } });
                const filterSel = SELECT_FIELD ? document.getElementById('filter-' + SELECT_FIELD.key) : null;
                if (filterSel) filterSel.addEventListener('change', () => { const val = filterSel.value; render(); const next = SELECT_FIELD ? document.getElementById('filter-' + SELECT_FIELD.key) : null; if (next) next.value = val; });
                const exportBtn = document.getElementById('export');
                if (exportBtn) exportBtn.addEventListener('click', exportCsv);
              }
              function exportCsv() {
                const rows = [FIELDS.map((f) => csvCell(f.label)).join(',')];
                filteredItems().forEach((item) => {
                  rows.push(FIELDS.map((f) => csvCell(f.type === 'checkbox' ? (item[f.key] ? '是' : '否') : item[f.key])).join(','));
                });
                const blob = new Blob(['\\uFEFF' + rows.join('\\r\\n')], { type: 'text/csv;charset=utf-8' });
                const url = URL.createObjectURL(blob);
                const a = document.createElement('a');
                a.href = url;
                a.download = (BLUEPRINT.title || 'export') + '.csv';
                document.body.appendChild(a);
                a.click();
                a.remove();
                setTimeout(() => URL.revokeObjectURL(url), 1000);
                toast('已导出 CSV');
              }
              function csvCell(value) {
                const text = value == null ? '' : String(value);
                return '"' + text.replace(/"/g, '""') + '"';
              }
              window.__INLOE_APP__ = { blueprint: BLUEPRINT, version: 1 };
              render();
            })();
            """;
}
