package com.inloe.poc.bid;

import com.inloe.poc.bid.parse.BidDocumentParser;
import com.inloe.poc.bid.parse.BidDocumentSource;
import com.inloe.poc.bid.parse.BidParseResult;
import com.inloe.poc.bid.tools.BidToolException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * 解析登记服务：登记文档类型/投标人，按需解析为文本块。
 * 解析失败先把 parse_status 落 FAILED 再抛异常，避免事务回滚把失败状态一起撤销。
 */
@Service
public class BidParseService {

    private static final int MAX_REASON_LENGTH = 200;

    private final BidDocumentRepository documents;
    private final BidBlockStore blocks;
    private final ObjectProvider<BidDocumentSource> sourceProvider;
    private final BidDocumentParser parser;

    public BidParseService(BidDocumentRepository documents, BidBlockStore blocks,
            ObjectProvider<BidDocumentSource> sourceProvider, BidDocumentParser parser) {
        this.documents = documents;
        this.blocks = blocks;
        this.sourceProvider = sourceProvider;
        this.parser = parser;
    }

    public Map<String, Object> register(String tenantId, String projectId,
            String documentId, String runtimeFileId, String kind, String subject, String version) {
        boolean hasDocument = hasText(documentId);
        boolean hasRuntime = hasText(runtimeFileId);
        if (hasDocument == hasRuntime) {
            throw BidToolException.badParam("documentId 与 runtimeFileId 必须且只能提供一个");
        }
        if (kind == null || !BidConstants.DOC_KINDS.contains(kind)) {
            throw BidToolException.badParam("kind 须为：" + String.join("/", BidConstants.DOC_KINDS));
        }
        boolean bidLike = "bid".equals(kind) || "boq".equals(kind);
        if (bidLike && !hasText(subject)) {
            throw BidToolException.badParam("kind=" + kind + " 时 subject（投标人全称）必填");
        }

        BidDocumentView document = hasDocument
                ? documents.find(tenantId, projectId, documentId).orElseThrow(
                        () -> BidToolException.documentNotFound(documentId))
                : documents.findByRuntimeFileId(tenantId, projectId, runtimeFileId).orElseThrow(
                        () -> BidToolException.documentNotFound("runtimeFileId=" + runtimeFileId));

        documents.register(tenantId, projectId, document.documentId(), kind,
                hasText(subject) ? subject.trim() : null, hasText(version) ? version.trim() : null);
        BidDocumentView updated = documents.find(tenantId, projectId, document.documentId())
                .orElseThrow(() -> BidToolException.documentNotFound(document.documentId()));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", BidConstants.SCHEMA_VERSION);
        result.put("document", updated.toMap());
        return result;
    }

    public Map<String, Object> parse(String tenantId, String projectId, String documentId) {
        BidDocumentView document = documents.find(tenantId, projectId, documentId)
                .orElseThrow(() -> BidToolException.documentNotFound(documentId));
        if (!"READY".equals(document.status())) {
            throw BidToolException.documentNotReady(documentId);
        }
        BidDocumentSource source = sourceProvider.getIfAvailable();
        if (source == null) {
            throw BidToolException.storageUnavailable("对象存储未启用，无法读取解析原件");
        }

        documents.markParseStatus(document.documentId(), "PARSING", null, null);
        BidParseResult parsed;
        try {
            parsed = parser.parse(source.read(document), document.filename(), document.contentType());
        } catch (BidToolException e) {
            documents.markParseStatus(document.documentId(), "FAILED", reason(e), null);
            throw e;
        } catch (RuntimeException e) {
            documents.markParseStatus(document.documentId(), "FAILED", reason(e), null);
            throw BidToolException.parseFailed("解析异常：" + e.getMessage());
        }

        if (parsed.blocks().isEmpty()) {
            documents.markParseStatus(document.documentId(), "FAILED", "无可用文本块", null);
            throw BidToolException.parseEmpty("未提取到可用文本：" + document.filename());
        }

        int inserted = blocks.replaceBlocks(tenantId, projectId, document.documentId(), parsed.blocks());
        Integer pages = pageCount(parsed);
        documents.markParseStatus(document.documentId(), "PARSED", null, pages);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", BidConstants.SCHEMA_VERSION);
        result.put("documentId", document.documentId());
        result.put("filename", document.filename());
        result.put("docType", parsed.docType());
        result.put("parseStatus", "PARSED");
        result.put("blockCount", inserted);
        result.put("pageCount", pages);
        result.put("stats", parsed.stats());
        result.put("headings", parsed.headings());
        result.put("toc", parsed.toc());
        return result;
    }

    private static Integer pageCount(BidParseResult parsed) {
        Object pages = parsed.stats().get("pages");
        return pages instanceof Number n ? n.intValue() : null;
    }

    private static String reason(RuntimeException e) {
        String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        return message.length() > MAX_REASON_LENGTH ? message.substring(0, MAX_REASON_LENGTH) : message;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
