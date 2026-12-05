package com.inloe.poc.document;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import org.apache.tika.Tika;
import org.apache.tika.exception.EncryptedDocumentException;
import org.apache.tika.exception.TikaException;
import org.apache.tika.exception.WriteLimitReachedException;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.xml.sax.SAXException;

/**
 * 招标文件抽取纯文本。网关与 DSH 只接收文本，格式解析统一放在业务侧。
 */
@Service
public class DocumentTextExtractor {

    public static final int MAX_INPUT_BYTES = 10 * 1024 * 1024;
    // 抽取结果先按字符数兜底，防止压缩文档解压后失控；再按 UTF-8 字节数对齐上传上限
    private static final int MAX_EXTRACTED_CHARS = 20_000_000;

    private static final Set<String> PDF = Set.of("application/pdf");
    private static final Set<String> DOC = Set.of("application/msword", "application/x-tika-msoffice", "application/vnd.ms-word");
    private static final Set<String> DOCX = Set.of(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/x-tika-ooxml");
    private static final Set<String> TEXT = Set.of("text/plain", "text/markdown", "text/x-web-markdown");

    public String extract(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("请选择招标文件");
        }
        if (file.getSize() > MAX_INPUT_BYTES) {
            throw new IllegalArgumentException("文件超过 10MB 上限");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new IllegalArgumentException("读取上传文件失败，请重试", e);
        }
        return extract(bytes, safeFilename(file));
    }

    /** 直传链路：对象存储取回的原始字节与文件名，解析规则与表单上传一致。 */
    public String extract(byte[] bytes, String filename) {
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("请选择招标文件");
        }
        if (bytes.length > MAX_INPUT_BYTES) {
            throw new IllegalArgumentException("文件超过 10MB 上限");
        }
        String name = safeFilename(filename);
        String extension = extensionOf(name);
        String mediaType = detect(bytes, name);
        requireCompatible(extension, mediaType);

        String text = parse(bytes, name);
        text = text.replace("\r\n", "\n").replace('\r', '\n').replace("\u0000", "").strip();
        if (text.isBlank()) {
            throw new IllegalArgumentException(
                    "未能从文件中提取到文本，可能是扫描件或图片型文档；本期不支持 OCR，请上传含可复制文本的 PDF/Word");
        }
        int textBytes = text.getBytes(StandardCharsets.UTF_8).length;
        if (textBytes > MAX_INPUT_BYTES) {
            throw new IllegalArgumentException("解析后文本约 " + textBytes / 1024 / 1024 + "MB，超过 10MB 上限");
        }
        return text;
    }

    private static String detect(byte[] bytes, String filename) {
        try {
            return new Tika().detect(new ByteArrayInputStream(bytes), filename).toLowerCase(Locale.ROOT);
        } catch (IOException e) {
            throw new IllegalArgumentException("识别文件类型失败，请重试", e);
        }
    }

    private static void requireCompatible(String extension, String mediaType) {
        boolean supported = switch (extension) {
            case "pdf" -> PDF.contains(mediaType);
            case "doc" -> DOC.contains(mediaType);
            case "docx" -> DOCX.contains(mediaType);
            case "txt", "md" -> TEXT.contains(mediaType);
            case "" -> PDF.contains(mediaType) || DOC.contains(mediaType) || DOCX.contains(mediaType) || TEXT.contains(mediaType);
            default -> false;
        };
        if (supported) {
            return;
        }
        if (Set.of("pdf", "doc", "docx", "txt", "md", "").contains(extension)) {
            throw new IllegalArgumentException("文件扩展名与实际格式不一致（检测为 " + mediaType + "），请修正后重试");
        }
        throw new IllegalArgumentException("仅支持 PDF、Word（.doc/.docx）和纯文本（.txt/.md）");
    }

    private static String parse(byte[] bytes, String filename) {
        Metadata metadata = new Metadata();
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, filename);
        BodyContentHandler handler = new BodyContentHandler(MAX_EXTRACTED_CHARS);
        try {
            new AutoDetectParser().parse(new ByteArrayInputStream(bytes), handler, metadata, new ParseContext());
            return handler.toString();
        } catch (EncryptedDocumentException e) {
            throw new IllegalArgumentException("文件已加密，无法解析；请上传未加密版本");
        } catch (SAXException e) {
            if (WriteLimitReachedException.isWriteLimitReached(e)) {
                throw new IllegalArgumentException("文件解析后文本过大，请拆分后再上传");
            }
            throw new IllegalArgumentException("文件解析失败，请确认文件未损坏", e);
        } catch (TikaException e) {
            if (e instanceof EncryptedDocumentException || e.getCause() instanceof EncryptedDocumentException) {
                throw new IllegalArgumentException("文件已加密，无法解析；请上传未加密版本");
            }
            throw new IllegalArgumentException("文件解析失败，请确认文件未损坏", e);
        } catch (IOException e) {
            throw new IllegalArgumentException("文件解析失败，请确认文件未损坏", e);
        }
    }

    private static String safeFilename(MultipartFile file) {
        return safeFilename(file.getOriginalFilename());
    }

    private static String safeFilename(String original) {
        if (original == null || original.isBlank()) {
            return "招标文件";
        }
        String normalized = original.replace('\\', '/');
        return normalized.substring(normalized.lastIndexOf('/') + 1);
    }

    private static String extensionOf(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot < 0 || dot == filename.length() - 1
                ? ""
                : filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
