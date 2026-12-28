package com.inloe.poc.app;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 应用文件校验：只接受静态前端文本文件，防止路径穿越与超大产物；
 * 所有文件最终写入版本化 ConfigMap，由只读静态运行时提供服务。
 */
@Component
public class AppFileValidator {

    private static final Pattern PATH = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._/-]*$");
    private static final Set<String> EXTENSIONS = Set.of(
            "html", "css", "js", "json", "svg", "txt", "md", "csv", "ico", "xml");
    private static final Set<String> RESERVED = Set.of("inloe-app.json");
    private static final int MAX_FILES = 30;
    private static final int MAX_FILE_BYTES = 200_000;
    private static final int MAX_TOTAL_BYTES = 480_000;

    public record FileSet(Map<String, String> files, int totalBytes) {
    }

    public FileSet validate(List<?> rawFiles) {
        if (rawFiles == null || rawFiles.isEmpty()) {
            throw AppException.badRequest("应用文件不能为空，至少需要 index.html");
        }
        if (rawFiles.size() > MAX_FILES) {
            throw AppException.badRequest("应用文件数量不能超过 " + MAX_FILES + " 个");
        }
        Map<String, String> files = new LinkedHashMap<>();
        int totalBytes = 0;
        for (Object entry : rawFiles) {
            if (!(entry instanceof Map<?, ?> map)) {
                throw AppException.badRequest("files 每一项必须是 {path, content} 对象");
            }
            String path = normalizePath(str(map.get("path")));
            String content = stripFences(str(map.get("content")));
            if (content == null) {
                throw AppException.badRequest("文件缺少 content：" + path);
            }
            if (RESERVED.contains(path)) {
                continue;
            }
            int bytes = content.getBytes(StandardCharsets.UTF_8).length;
            if (bytes > MAX_FILE_BYTES) {
                throw AppException.badRequest("单个文件不能超过 " + MAX_FILE_BYTES + " 字节：" + path);
            }
            totalBytes += bytes;
            if (totalBytes > MAX_TOTAL_BYTES) {
                throw AppException.badRequest("应用文件总大小不能超过 " + MAX_TOTAL_BYTES + " 字节，请精简为单页应用");
            }
            files.put(path, content);
        }
        if (!files.containsKey("index.html")) {
            throw AppException.badRequest("应用必须包含 " + "index.html（入口页）");
        }
        return new FileSet(files, totalBytes);
    }

    public String normalizePath(String raw) {
        if (raw == null || raw.isBlank()) {
            throw AppException.badRequest("文件路径不能为空");
        }
        String path = raw.trim().replace('\\', '/');
        while (path.startsWith("./")) {
            path = path.substring(2);
        }
        if (path.startsWith("/") || path.contains("..") || path.length() > 120 || path.contains("//")) {
            throw AppException.badRequest("文件路径非法：" + raw);
        }
        if (!PATH.matcher(path).matches()) {
            throw AppException.badRequest("文件路径只允许字母、数字、点、下划线、连字符与斜杠：" + raw);
        }
        String[] segments = path.split("/");
        for (String segment : segments) {
            if (segment.isEmpty() || segment.startsWith(".")) {
                throw AppException.badRequest("文件路径不能包含隐藏路径段：" + raw);
            }
        }
        if (segments.length > 1) {
            throw AppException.badRequest("应用文件需平铺在根目录（如 index.html、app.js、style.css），不支持子目录：" + raw);
        }
        int dot = path.lastIndexOf('.');
        String ext = dot < 0 ? "" : path.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (!EXTENSIONS.contains(ext)) {
            throw AppException.badRequest("不支持的文件类型（仅静态前端文本文件）：" + raw);
        }
        return path;
    }

    private static String stripFences(String content) {
        if (content == null) {
            return null;
        }
        String text = content;
        String trimmed = text.strip();
        if (trimmed.startsWith("```") && trimmed.endsWith("```") && trimmed.length() > 6) {
            int firstLineEnd = trimmed.indexOf('\n');
            if (firstLineEnd > 0) {
                String body = trimmed.substring(firstLineEnd + 1, trimmed.length() - 3);
                return body.stripTrailing() + "\n";
            }
        }
        return text;
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    public List<String> fileNames(Map<String, String> files) {
        return new ArrayList<>(files.keySet());
    }
}
