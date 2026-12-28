package com.inloe.poc.storage;

import java.io.InputStream;
import java.time.Instant;

/**
 * S3 兼容对象存储最小客户端（W2-D2）：预签名直传/下载、HEAD、删除。
 * 现有的 /internal/files 文本链路保持不变，本接口只服务新直传链路。
 */
public interface ObjectStorageClient {

    record PresignedUrl(String url, Instant expiresAt) {}

    record ObjectStat(long size, String contentType, String etag) {}

    /** 幂等创建桶；已存在视为成功。 */
    void ensureBucket();

    PresignedUrl presignPut(String key, String contentType);

    PresignedUrl presignGet(String key);

    /** 服务端内部组件（如 ASR/OCR 能力服务）下载用：按内网 endpoint 签名。 */
    PresignedUrl presignGetInternal(String key);

    /** 服务端写入小对象（导出件等）；大文件仍走预签名直传。 */
    void put(String key, byte[] content, String contentType);

    ObjectStat head(String key);

    /** 调用方负责关闭流；返回的流不做范围限制，调用方需按 maxBytes 自行截断。 */
    InputStream open(String key);

    void delete(String key);
}
