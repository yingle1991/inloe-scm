package com.inloe.poc.storage;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/**
 * S3 兼容实现（MinIO / 集团对象存储），路径风格寻址，SigV4 由 {@link SigV4Signer} 生成。
 * 仅用于 W2-D2 PoC；生产接入如需分片上传/临时凭据，替换为官方 SDK 实现即可。
 */
public class S3ObjectStorageClient implements ObjectStorageClient {

    private final ObjectStorageProperties props;
    private final SigV4Signer signer;
    private final HttpClient http;
    private final URI endpoint;
    private final URI presignEndpoint;

    public S3ObjectStorageClient(ObjectStorageProperties props) {
        props.requireCredentials();
        this.props = props;
        this.signer = new SigV4Signer(props.accessKey(), props.secretKey(), props.region());
        this.endpoint = normalize(props.endpoint());
        this.presignEndpoint = props.publicEndpoint() == null || props.publicEndpoint().isBlank()
                ? endpoint
                : normalize(props.publicEndpoint());
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    @Override
    public void ensureBucket() {
        HttpResponse<byte[]> res = execute("PUT", bucketUri(""), Map.of(), new byte[0]);
        if (res.statusCode() != 200 && res.statusCode() != 409) {
            throw failure("创建桶失败", res);
        }
    }

    @Override
    public PresignedUrl presignPut(String key, String contentType) {
        SigV4Signer.Presigned presigned = signer.presign(
                "PUT", objectUri(key, presignEndpoint), Duration.ofSeconds(props.presignTtlSeconds()));
        return new PresignedUrl(presigned.url(), presigned.expiresAt());
    }

    @Override
    public PresignedUrl presignGet(String key) {
        SigV4Signer.Presigned presigned = signer.presign(
                "GET", objectUri(key, presignEndpoint), Duration.ofSeconds(props.presignTtlSeconds()));
        return new PresignedUrl(presigned.url(), presigned.expiresAt());
    }

    @Override
    public PresignedUrl presignGetInternal(String key) {
        SigV4Signer.Presigned presigned = signer.presign(
                "GET", objectUri(key, endpoint), Duration.ofSeconds(props.presignTtlSeconds()));
        return new PresignedUrl(presigned.url(), presigned.expiresAt());
    }

    @Override
    public void put(String key, byte[] content, String contentType) {
        HttpResponse<byte[]> res = execute("PUT", objectUri(key, endpoint),
                Map.of("content-type", contentType == null ? "application/octet-stream" : contentType),
                content == null ? new byte[0] : content);
        if (res.statusCode() != 200 && res.statusCode() != 201) {
            throw failure("写入对象失败", res);
        }
    }

    @Override
    public ObjectStat head(String key) {
        HttpResponse<byte[]> res = execute("HEAD", objectUri(key, endpoint), Map.of(), null);
        if (res.statusCode() == 404) {
            throw new ObjectStorageException(ObjectStorageException.OBJECT_NOT_FOUND, "对象不存在：" + key);
        }
        if (res.statusCode() != 200) {
            throw failure("HEAD 失败", res);
        }
        return new ObjectStat(
                res.headers().firstValueAsLong("content-length").orElse(-1L),
                res.headers().firstValue("content-type").orElse(null),
                res.headers().firstValue("etag").orElse(null));
    }

    @Override
    public InputStream open(String key) {
        // 服务端读取走内网 endpoint；外部预签名地址在容器内不可达
        String url = presignGetInternal(key).url();
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .GET()
                .build();
        try {
            HttpResponse<InputStream> res = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
            if (res.statusCode() == 404) {
                res.body().close();
                throw new ObjectStorageException(ObjectStorageException.OBJECT_NOT_FOUND, "对象不存在：" + key);
            }
            if (res.statusCode() != 200) {
                res.body().close();
                throw new ObjectStorageException(
                        ObjectStorageException.OBJECT_ACCESS_DENIED, "读取对象失败：HTTP " + res.statusCode());
            }
            return res.body();
        } catch (IOException e) {
            throw new ObjectStorageException("OBJECT_IO_ERROR", "读取对象异常：" + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ObjectStorageException("OBJECT_IO_ERROR", "读取对象被中断", e);
        }
    }

    @Override
    public void delete(String key) {
        HttpResponse<byte[]> res = execute("DELETE", objectUri(key, endpoint), Map.of(), null);
        if (res.statusCode() != 200 && res.statusCode() != 204 && res.statusCode() != 404) {
            throw failure("删除对象失败", res);
        }
    }

    private HttpResponse<byte[]> execute(String method, URI uri, Map<String, String> headers, byte[] payload) {
        SigV4Signer.SignedRequest signed = signer.sign(method, uri, headers, payload);
        HttpRequest.BodyPublisher body = payload == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(payload);
        HttpRequest.Builder builder = HttpRequest.newBuilder(signed.uri())
                .timeout(Duration.ofSeconds(15))
                .method(method, body);
        Map<String, String> merged = new HashMap<>(signed.headers());
        merged.forEach(builder::header);
        try {
            return http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException e) {
            throw new ObjectStorageException("OBJECT_IO_ERROR", "对象存储请求失败：" + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ObjectStorageException("OBJECT_IO_ERROR", "对象存储请求被中断", e);
        }
    }

    private ObjectStorageException failure(String action, HttpResponse<byte[]> res) {
        String body = new String(res.body() == null ? new byte[0] : res.body(), StandardCharsets.UTF_8);
        if (body.length() > 300) {
            body = body.substring(0, 300) + "...";
        }
        String code = res.statusCode() == 403
                ? ObjectStorageException.OBJECT_ACCESS_DENIED
                : "OBJECT_STORAGE_ERROR";
        return new ObjectStorageException(code, action + "：HTTP " + res.statusCode() + " " + body);
    }

    private URI objectUri(String key, URI base) {
        String encoded = SigV4Signer.encodeKey(key);
        return props.pathStyle() ? pathStyle(base, "/" + props.bucket() + "/" + encoded) : virtualHost(base, "/" + encoded);
    }

    private URI bucketUri(String suffix) {
        return props.pathStyle() ? pathStyle(endpoint, "/" + props.bucket() + suffix) : virtualHost(endpoint, suffix);
    }

    private static URI pathStyle(URI base, String path) {
        return URI.create(base.getScheme() + "://" + base.getRawAuthority() + path);
    }

    private URI virtualHost(URI base, String path) {
        return URI.create(base.getScheme() + "://" + props.bucket() + "." + base.getRawAuthority() + path);
    }

    private static URI normalize(String value) {
        return URI.create(value.replaceAll("/+$", ""));
    }
}
