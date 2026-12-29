package com.inloe.poc.issuer.semantic;

/**
 * 语义判定模型调用层配置。默认 disabled；mock 仅供框架验证。
 *
 * <p>apiKeyRef 只存密钥引用（如环境变量名 {@code env:SEMANTIC_API_KEY}
 * 或密钥管理服务的引用标识），绝不存密钥明文、不写死在代码或配置文件里。
 * 真实模型接入（mode=model）须经 Boss 确认模型、数据出境口径与费用上限后
 * 再启用，见同目录 README.md 的报价方案说明。
 */
public record SemanticJudgeConfig(
        boolean enabled,
        String mode,
        String model,
        String baseUrl,
        String apiKeyRef) {

    public static final String MODE_MOCK = "mock";
    public static final String MODE_MODEL = "model";

    public SemanticJudgeConfig {
        mode = (mode == null || mode.isBlank()) ? MODE_MOCK : mode.trim().toLowerCase();
    }

    /** 默认配置：未启用，判定返回未判定状态，不调用任何模型。 */
    public static SemanticJudgeConfig disabled() {
        return new SemanticJudgeConfig(false, MODE_MOCK, null, null, null);
    }

    /** 框架验证用：启用确定性 mock，不产生任何模型费用。 */
    public static SemanticJudgeConfig mock() {
        return new SemanticJudgeConfig(true, MODE_MOCK, null, null, null);
    }

    /** 真实模型配置占位：仅保存引用，启用前须完成确认与密钥注入。 */
    public static SemanticJudgeConfig model(String model, String baseUrl, String apiKeyRef) {
        return new SemanticJudgeConfig(true, MODE_MODEL, model, baseUrl, apiKeyRef);
    }

    public static final String ENV_ENABLED = "ISSUER_SEMANTIC_ENABLED";
    public static final String ENV_MODE = "ISSUER_SEMANTIC_MODE";
    public static final String ENV_BASE_URL = "ISSUER_SEMANTIC_BASE_URL";
    public static final String ENV_MODEL = "ISSUER_SEMANTIC_MODEL";
    public static final String ENV_API_KEY = "ISSUER_SEMANTIC_API_KEY";

    /**
     * 从环境变量读取配置：ISSUER_SEMANTIC_ENABLED / _MODE / _BASE_URL /
     * _MODEL / _API_KEY。端点与密钥不写死进代码；apiKeyRef 只记
     * {@code env:ISSUER_SEMANTIC_API_KEY} 引用，密钥明文不进配置对象。
     * 默认（未设 ENABLED）为 disabled；MODE=mock 走 mock，MODE=model
     * 且 enabled=true 时走真实 OpenAI 兼容端点。
     */
    public static SemanticJudgeConfig fromEnv() {
        boolean enabled = Boolean.parseBoolean(System.getenv(ENV_ENABLED));
        String mode = System.getenv(ENV_MODE);
        return new SemanticJudgeConfig(enabled,
                mode == null || mode.isBlank() ? MODE_MODEL : mode,
                System.getenv(ENV_MODEL),
                System.getenv(ENV_BASE_URL),
                "env:" + ENV_API_KEY);
    }

    public boolean isMock() {
        return MODE_MOCK.equals(mode);
    }

    /** mode=model 时必填项是否齐全；不齐全时判定层返回未判定，不猜不硬调。 */
    public boolean modelConfigComplete() {
        // apiKey 可选：自建端点可无密钥，配置了才带 Authorization
        return model != null && !model.isBlank()
                && baseUrl != null && !baseUrl.isBlank();
    }
}
