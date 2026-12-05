package com.inloe.poc;

import com.inloe.poc.auth.PilotAuthProperties;
import com.inloe.poc.config.GatewayProperties;
import com.inloe.poc.storage.ObjectStorageProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * INLOE 业务主系统 POC 入口。
 * 边界：本服务只负责业务状态、权限、审批与对外 API，不持有任何 Agent 提示词或模型调用逻辑。
 */
@SpringBootApplication
@EnableConfigurationProperties({GatewayProperties.class, PilotAuthProperties.class, ObjectStorageProperties.class})
public class InloeApiApplication {

    public static void main(String[] args) {
        SpringApplication.run(InloeApiApplication.class, args);
    }
}