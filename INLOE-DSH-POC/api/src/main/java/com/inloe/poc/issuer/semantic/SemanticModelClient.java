package com.inloe.poc.issuer.semantic;

/**
 * 模型调用层抽象：输入提示词，返回模型原始文本。
 * 真实实现为 {@link OpenAiCompatibleModelClient}（OpenAI 兼容
 * chat completions）；测试可注入假实现，不产生真实调用与费用。
 */
@FunctionalInterface
public interface SemanticModelClient {

    String complete(String prompt) throws Exception;

    /** 带 token 用量的完成结果；端点不返回 usage 时三项为 null，明示无不估算。 */
    record Completion(String content, Integer promptTokens,
            Integer completionTokens, Integer totalTokens) {
    }

    default Completion completeWithUsage(String prompt) throws Exception {
        return new Completion(complete(prompt), null, null, null);
    }
}
