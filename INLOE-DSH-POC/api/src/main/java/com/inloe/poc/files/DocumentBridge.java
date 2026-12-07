package com.inloe.poc.files;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.document.DocumentTextExtractor;
import com.inloe.poc.gateway.AgentGatewayClient;
import com.inloe.poc.persistence.DocumentRecord;
import com.inloe.poc.persistence.DocumentStore;
import com.inloe.poc.storage.ObjectStorageService;
import com.inloe.poc.web.ApiDtos;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 建任务时把直传文件桥接到网关：下载对象 -> 抽取文本 -> /internal/files -> 替换 fileIds。
 * 网关仍只接收文本与受控文件目录，对象存储留在业务侧，二者用 document_id 关联。
 */
public class DocumentBridge {

    public record Resolved(ApiDtos.CreateTaskRequest request, Map<String, String> links) {}

    private final DocumentStore documents;
    private final ObjectStorageService storage;
    private final DocumentTextExtractor extractor;
    private final AgentGatewayClient gateway;

    public DocumentBridge(
            DocumentStore documents,
            ObjectStorageService storage,
            DocumentTextExtractor extractor,
            AgentGatewayClient gateway) {
        this.documents = documents;
        this.storage = storage;
        this.extractor = extractor;
        this.gateway = gateway;
    }

    public Resolved resolve(ApiDtos.CreateTaskRequest request, PilotUserPrincipal user) {
        List<String> fileIds = request.input() == null ? null : request.input().fileIds();
        if (fileIds == null || fileIds.isEmpty()) {
            return new Resolved(request, Map.of());
        }

        List<String> resolvedIds = new ArrayList<>(fileIds.size());
        Map<String, String> links = new LinkedHashMap<>();
        for (String fileId : fileIds) {
            DocumentRecord document = documents.find(fileId)
                    .filter(d -> "READY".equals(d.status()))
                    .filter(d -> d.tenantId().equals(user.tenantId()))
                    .filter(d -> d.projectId().equals(request.projectId()))
                    .orElse(null);
            if (document == null) {
                resolvedIds.add(fileId);
                continue;
            }
            byte[] bytes = storage.readAll(
                    document.tenantId(), document.projectId(), document.storageKey(),
                    DocumentTextExtractor.MAX_INPUT_BYTES);
            String text = extractor.extract(bytes, document.filename());
            Map<String, Object> uploaded = gateway.uploadFile(document.filename(), text, user.tenantId());
            Object runtimeFileId = uploaded.get("fileId");
            if (runtimeFileId == null) {
                throw new IllegalStateException("网关文件上传未返回 fileId");
            }
            resolvedIds.add(String.valueOf(runtimeFileId));
            links.put(document.documentId(), String.valueOf(runtimeFileId));
        }

        ApiDtos.CreateTaskRequest mapped = new ApiDtos.CreateTaskRequest(
                request.tenantId(),
                request.projectId(),
                request.taskType(),
                request.agentProfile(),
                request.clientRequestId(),
                new ApiDtos.CreateTaskRequest.Input(resolvedIds, request.input().requirements(),
                        request.input().documentId(), request.input().history()),
                request.context());
        return new Resolved(mapped, links);
    }

    public void link(String taskId, Map<String, String> links) {
        links.forEach((documentId, runtimeFileId) -> documents.linkTask(documentId, taskId, runtimeFileId));
    }
}
