package com.inloe.poc.video;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 视频模块内部 JSON 工具（列表字段以 JSON 文本落库，输出时还原为结构化对象）。 */
final class VideoJson {

    static final ObjectMapper MAPPER = new ObjectMapper();

    private VideoJson() {
    }

    static String write(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("JSON 序列化失败", e);
        }
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> list(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            Object parsed = MAPPER.readValue(json, Object.class);
            if (!(parsed instanceof List<?> raw)) {
                return List.of();
            }
            List<Map<String, Object>> out = new ArrayList<>();
            for (Object item : raw) {
                if (item instanceof Map<?, ?> map) {
                    Map<String, Object> copy = new LinkedHashMap<>();
                    map.forEach((k, v) -> copy.put(String.valueOf(k), v));
                    out.add(copy);
                }
            }
            return out;
        } catch (Exception e) {
            return List.of();
        }
    }

    static List<String> strList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            Object parsed = MAPPER.readValue(json, Object.class);
            if (!(parsed instanceof List<?> raw)) {
                return List.of();
            }
            List<String> out = new ArrayList<>();
            for (Object item : raw) {
                if (item != null) {
                    out.add(String.valueOf(item));
                }
            }
            return out;
        } catch (Exception e) {
            return List.of();
        }
    }

    static Map<String, Object> object(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            Object parsed = MAPPER.readValue(json, Object.class);
            if (parsed instanceof Map<?, ?> map) {
                Map<String, Object> copy = new LinkedHashMap<>();
                map.forEach((k, v) -> copy.put(String.valueOf(k), v));
                return copy;
            }
        } catch (Exception ignored) {
            // 非法 JSON 由调用方回退
        }
        return null;
    }

    static String str(Map<String, Object> map, String key) {
        if (map == null) {
            return null;
        }
        Object v = map.get(key);
        if (v == null) {
            return null;
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    static int intVal(Map<String, Object> map, String key, int def) {
        if (map == null) {
            return def;
        }
        Object v = map.get(key);
        if (v instanceof Number n) {
            return n.intValue();
        }
        if (v instanceof String s) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return def;
            }
        }
        return def;
    }

    static String cut(String value, int max) {
        if (value == null) {
            return null;
        }
        String s = value.strip();
        return s.length() > max ? s.substring(0, max) : s;
    }

    /** 从模型输出中剥离 ```json 围栏并截取第一个完整 JSON 对象。 */
    static String extractJsonObject(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.strip();
        if (s.startsWith("```")) {
            int firstLine = s.indexOf('\n');
            if (firstLine > 0) {
                s = s.substring(firstLine + 1);
            }
            int endFence = s.lastIndexOf("```");
            if (endFence >= 0) {
                s = s.substring(0, endFence);
            }
            s = s.strip();
        }
        int start = s.indexOf('{');
        if (start < 0) {
            return null;
        }
        int depth = 0;
        boolean inString = false;
        boolean escape = false;
        for (int i = start; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inString) {
                if (escape) {
                    escape = false;
                } else if (c == '\\') {
                    escape = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return s.substring(start, i + 1);
                }
            }
        }
        return null;
    }
}
