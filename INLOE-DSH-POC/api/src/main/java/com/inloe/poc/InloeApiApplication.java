package com.inloe.poc;

import com.inloe.poc.ask.AskProperties;
import com.inloe.poc.auth.PilotAuthProperties;
import com.inloe.poc.bid.clause.BidAssistProperties;
import com.inloe.poc.bid.flow.BidEvalFlowProperties;
import com.inloe.poc.bid.writing.BidWritingProperties;
import com.inloe.poc.config.GatewayProperties;
import com.inloe.poc.config.InternalApiProperties;
import com.inloe.poc.data.DataMcpProperties;
import com.inloe.poc.hr.HrBridgeProperties;
import com.inloe.poc.knowledge.QianfanAppProperties;
import com.inloe.poc.knowledge.QianfanKnowledgeProperties;
import com.inloe.poc.notice.MostNoticeProperties;
import com.inloe.poc.notice.NoticeMcpProperties;
import com.inloe.poc.notice.NoticePushProperties;
import com.inloe.poc.notice.NoticeSiteProperties;
import com.inloe.poc.storage.ObjectStorageProperties;
import com.inloe.poc.video.VideoProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * INLOE 业务主系统 POC 入口。
 * 边界：本服务负责业务状态、权限、审批与对外 API；不持有 Agent 提示词，模型调用仅限服务端能力（连接测试/消歧辅助）。
 */
@SpringBootApplication
@EnableConfigurationProperties({GatewayProperties.class, PilotAuthProperties.class,
        ObjectStorageProperties.class, InternalApiProperties.class, BidAssistProperties.class,
        DataMcpProperties.class, HrBridgeProperties.class, AskProperties.class,
        QianfanKnowledgeProperties.class, QianfanAppProperties.class,
        BidEvalFlowProperties.class, BidWritingProperties.class, VideoProperties.class,
        MostNoticeProperties.class, NoticeSiteProperties.class, NoticePushProperties.class,
        NoticeMcpProperties.class})
public class InloeApiApplication {

    public static void main(String[] args) {
        SpringApplication.run(InloeApiApplication.class, args);
    }
}