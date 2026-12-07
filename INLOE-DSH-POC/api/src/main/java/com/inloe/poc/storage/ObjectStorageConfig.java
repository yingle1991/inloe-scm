package com.inloe.poc.storage;

import com.inloe.poc.bid.parse.BidDocumentSource;
import com.inloe.poc.bid.parse.ObjectStorageDocumentSource;
import com.inloe.poc.document.DocumentTextExtractor;
import com.inloe.poc.files.DocumentBridge;
import com.inloe.poc.files.FileUploadService;
import com.inloe.poc.gateway.AgentGatewayClient;
import com.inloe.poc.persistence.DocumentStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 仅当 inloe.object-storage.enabled=true 时装配；默认关闭，既有链路与测试不受影响。
 */
@Configuration
@ConditionalOnProperty(prefix = "inloe.object-storage", name = "enabled", havingValue = "true")
public class ObjectStorageConfig {

    @Bean
    public ObjectStorageClient objectStorageClient(ObjectStorageProperties props) {
        return new S3ObjectStorageClient(props);
    }

    @Bean
    public ObjectStorageService objectStorageService(ObjectStorageClient client, ObjectStorageProperties props) {
        return new ObjectStorageService(client, props);
    }

    @Bean
    public FileUploadService fileUploadService(
            ObjectStorageService storage, ObjectStorageProperties props, DocumentStore documents) {
        return new FileUploadService(storage, props, documents);
    }

    @Bean
    public BidDocumentSource bidDocumentSource(ObjectStorageService storage, ObjectStorageProperties props) {
        return new ObjectStorageDocumentSource(storage, props);
    }

    @Bean
    public DocumentBridge documentBridge(
            DocumentStore documents,
            ObjectStorageService storage,
            DocumentTextExtractor extractor,
            AgentGatewayClient gateway) {
        return new DocumentBridge(documents, storage, extractor, gateway);
    }
}
