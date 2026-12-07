package com.inloe.poc.ask;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 问数配置：限流窗口与多轮上下文轮数，均可由环境变量覆盖。
 */
@ConfigurationProperties(prefix = "inloe.ask")
public record AskProperties(
        @DefaultValue("20") int questionsPer10Minutes,
        @DefaultValue("8") int historyMessages) {
}
