package com.inloe.poc.video;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;

/** 视频知识模块对外请求体：字段约束通过 Bean Validation 与 service 二次校验共同收敛。 */
public final class VideoDtos {

    private VideoDtos() {
    }

    public record UploadRequest(
            @NotBlank @Size(max = 255) String filename,
            @Size(max = 128) String contentType,
            @NotNull @Min(1) Long sizeBytes,
            @NotBlank @Pattern(regexp = "[0-9a-fA-F]{64}", message = "sha256 须为 64 位十六进制")
            String sha256,
            @Size(max = 200) String title,
            @Size(max = 1000) String description,
            @Size(max = 32) String category,
            @Size(max = 20) List<@Size(max = 40) String> tags,
            @Size(max = 32) String classification,
            @Size(max = 16) String language,
            @Size(max = 64) String projectId) {
    }

    public record UpdateRequest(
            @Size(max = 200) String title,
            @Size(max = 1000) String description,
            @Size(max = 32) String category,
            @Size(max = 20) List<@Size(max = 40) String> tags,
            @Size(max = 32) String classification) {
    }

    public record SubtitleUploadRequest(
            @NotBlank @Size(max = 255) String filename,
            @NotNull @Min(1) @Max(2097152) Long sizeBytes,
            @Size(max = 128) String contentType) {
    }

    public record SubtitleCompleteRequest(Boolean reprocess) {
    }

    public record AnalysisSaveRequest(
            @Size(max = 32) String kind,
            @Size(max = 5000) String summary,
            List<Map<String, Object>> topics,
            List<Map<String, Object>> chapters,
            List<Map<String, Object>> knowledgePoints,
            List<Map<String, Object>> actions,
            List<Map<String, Object>> decisions,
            List<Map<String, Object>> keyClips,
            List<Map<String, Object>> quiz,
            @Size(max = 480) String comment) {
    }

    public record ConfirmRequest(@Size(max = 480) String comment) {
    }

    public record KbSyncRequest(
            @Size(max = 16) String mode,
            @Size(max = 128) String knowledgebaseId,
            @Size(max = 128) String documentId,
            @Size(max = 480) String comment) {
    }

    public record QaRequest(
            @NotBlank @Size(max = 1024) String query,
            @Min(1) @Max(12) Integer topK,
            Boolean useQianfan,
            @Size(max = 50) List<@Size(max = 128) String> knowledgebaseIds) {
    }
}
