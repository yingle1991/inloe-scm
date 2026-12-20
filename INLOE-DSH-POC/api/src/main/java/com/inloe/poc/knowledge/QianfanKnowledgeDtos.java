package com.inloe.poc.knowledge;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;

/** 千帆知识库对外 DTO：列表与检索结果按 RAG 消费需要保留切片内容、来源与位置信息。 */
public final class QianfanKnowledgeDtos {

    private QianfanKnowledgeDtos() {
    }

    public record KnowledgeBaseView(
            String id,
            String name,
            String description,
            String createdAt) {
    }

    public record KnowledgeBaseListResponse(
            String projectId,
            int pageNo,
            int pageSize,
            int total,
            List<KnowledgeBaseView> items) {
    }

    public record DocumentView(
            String id,
            String name,
            String dataFileType,
            String status) {
    }

    public record DocumentListResponse(
            String knowledgebaseId,
            int totalCount,
            List<DocumentView> items) {
    }

    public record CreatedChunk(
            String chunkId,
            String requestId) {
    }

    public record QueryRequest(
            @Size(max = 128) String projectId,
            @NotBlank @Size(max = 8192) String query,
            @Size(max = 50) List<@NotBlank @Size(max = 128) String> knowledgebaseIds,
            @Pattern(regexp = "fulltext|semantic|hybrid",
                    message = "检索策略只能是 fulltext、semantic 或 hybrid") String type,
            @Min(1) @Max(50) Integer top,
            @Min(0) Integer skip,
            @DecimalMin("0.0") @DecimalMax("1.0") Double rankScoreThreshold,
            @Size(max = 128) String rerankModelName,
            Map<String, Object> metadataFilters,
            Boolean expandChunk,
            Boolean enableCache,
            Map<String, Object> pipelineConfig) {
    }

    public record KnowledgeChunk(
            String chunkId,
            String knowledgebaseId,
            String documentId,
            String documentName,
            String chunkType,
            String content,
            Double retrievalScore,
            Double rankScore,
            Integer position,
            Map<String, Object> meta,
            Map<String, Object> locations,
            List<Map<String, Object>> children,
            String createTime,
            String updateTime) {
    }

    public record QueryResponse(
            String projectId,
            String type,
            List<String> knowledgebaseIds,
            String rerankModelName,
            int totalCount,
            List<KnowledgeChunk> chunks) {
    }
}
