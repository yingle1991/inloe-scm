package com.inloe.poc.model;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/** 模型服务商配置的请求模型；API Key 只进不出。 */
public final class ModelProviderDtos {

    private ModelProviderDtos() {
    }

    public record SaveRequest(
            @NotBlank @Pattern(regexp = "[a-z0-9][a-z0-9_-]{1,31}",
                    message = "服务商标识只能是小写字母、数字、- 或 _，2-32 位") String providerId,
            @NotBlank @Size(max = 64) String displayName,
            @NotBlank @Size(max = 32) String apiProtocol,
            @Size(max = 255) String baseUrl,
            @Size(max = 512) String apiKey,
            Boolean clearApiKey,
            @Size(max = 20) List<@NotBlank @Size(max = 128) String> models,
            @NotBlank @Size(max = 64) String defaultModel,
            Boolean enabled) {
    }

    public record TestRequest(
            @Size(max = 32) String providerId,
            @Size(max = 255) String baseUrl,
            @Size(max = 512) String apiKey,
            @Size(max = 64) String model) {
    }
}
