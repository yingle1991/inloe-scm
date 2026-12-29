package com.inloe.poc.issuer.semantic;

/**
 * 模型调用层抽象：输入提示词，返回模型原始文本。
 * 真实实现为 {@link OpenAiCompatibleModelClient}（OpenAI 兼容
 * chat completions）；测试可注入假实现，不产生真实调用与费用。
 */
@FunctionalInterface
public interface SemanticModelClient {

    String complete(String prompt) throws Exception;
}
