package com.inloe.poc.storage;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 直传链路服务层：统一做租户/项目范围校验与上传后校验（大小、类型、SHA-256）。
 * 校验不通过时删除对象，避免脏对象继续被任务引用。
 */
public class ObjectStorageService {

    private final ObjectStorageClient client;
    private final ObjectStorageProperties props;

    public ObjectStorageService(ObjectStorageClient client, ObjectStorageProperties props) {
        this.client = client;
        this.props = props;
    }

    /** 懒创建桶：本地 MinIO 首次直传前保证桶存在；已存在视为成功。 */
    public void ensureBucket() {
        client.ensureBucket();
    }

    public ObjectStorageClient.PresignedUrl presignPut(String tenantId, String projectId, String key, String contentType) {
        ObjectKeys.requireScoped(tenantId, projectId, key);
        return client.presignPut(key, contentType);
    }

    public ObjectStorageClient.PresignedUrl presignGet(String tenantId, String projectId, String key) {
        ObjectKeys.requireScoped(tenantId, projectId, key);
        return client.presignGet(key);
    }

    /** 服务端内部组件（ASR/OCR）下载地址：走内网 endpoint，Pod 间可达。 */
    public ObjectStorageClient.PresignedUrl presignGetInternal(String tenantId, String projectId, String key) {
        ObjectKeys.requireScoped(tenantId, projectId, key);
        return client.presignGetInternal(key);
    }

    public void put(String tenantId, String projectId, String key, byte[] content, String contentType) {
        ObjectKeys.requireScoped(tenantId, projectId, key);
        client.put(key, content, contentType);
    }

    public ObjectStorageClient.ObjectStat head(String tenantId, String projectId, String key) {
        ObjectKeys.requireScoped(tenantId, projectId, key);
        return client.head(key);
    }

    public void delete(String tenantId, String projectId, String key) {
        ObjectKeys.requireScoped(tenantId, projectId, key);
        client.delete(key);
    }

    public void putSupplier(String tenantId, String key, byte[] content, String contentType) {
        ObjectKeys.requireSupplierScoped(tenantId, key);
        client.put(key, content, contentType);
    }

    public ObjectStorageClient.ObjectStat headSupplier(String tenantId, String key) {
        ObjectKeys.requireSupplierScoped(tenantId, key);
        return client.head(key);
    }

    public void deleteSupplier(String tenantId, String key) {
        ObjectKeys.requireSupplierScoped(tenantId, key);
        client.delete(key);
    }

    public void putIssuer(String tenantId, String key, byte[] content, String contentType) {
        ObjectKeys.requireIssuerScoped(tenantId, key);
        client.put(key, content, contentType);
    }

    public ObjectStorageClient.ObjectStat headIssuer(String tenantId, String key) {
        ObjectKeys.requireIssuerScoped(tenantId, key);
        return client.head(key);
    }

    public byte[] readIssuerAll(String tenantId, String key, long maxBytes) {
        ObjectKeys.requireIssuerScoped(tenantId, key);
        try (InputStream in = client.open(key)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[64 * 1024];
            long total = 0;
            int read;
            while ((read = in.read(buffer)) >= 0) {
                total += read;
                if (total > maxBytes) {
                    throw new ObjectStorageException(
                            ObjectStorageException.OBJECT_TOO_LARGE, "对象超过读取上限 " + maxBytes);
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new ObjectStorageException("OBJECT_IO_ERROR", "读取对象失败：" + e.getMessage(), e);
        }
    }

    public byte[] readSupplierAll(String tenantId, String key, long maxBytes) {
        ObjectKeys.requireSupplierScoped(tenantId, key);
        try (InputStream in = client.open(key)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[64 * 1024];
            long total = 0;
            int read;
            while ((read = in.read(buffer)) >= 0) {
                total += read;
                if (total > maxBytes) {
                    throw new ObjectStorageException(
                            ObjectStorageException.OBJECT_TOO_LARGE, "对象超过读取上限 " + maxBytes);
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new ObjectStorageException("OBJECT_IO_ERROR", "读取对象失败：" + e.getMessage(), e);
        }
    }

    /** 读取对象全量字节，超过 maxBytes 直接失败；供业务侧转文本用。 */
    public byte[] readAll(String tenantId, String projectId, String key, long maxBytes) {
        ObjectKeys.requireScoped(tenantId, projectId, key);
        try (InputStream in = client.open(key)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[64 * 1024];
            long total = 0;
            int read;
            while ((read = in.read(buffer)) >= 0) {
                total += read;
                if (total > maxBytes) {
                    throw new ObjectStorageException(
                            ObjectStorageException.OBJECT_TOO_LARGE, "对象超过读取上限 " + maxBytes);
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new ObjectStorageException("OBJECT_IO_ERROR", "读取对象失败：" + e.getMessage(), e);
        }
    }

    /** 打开对象流（服务端内网读取，供视频解析等大文件链路使用）；调用方负责关闭。 */
    public InputStream open(String tenantId, String projectId, String key) {
        ObjectKeys.requireScoped(tenantId, projectId, key);
        return client.open(key);
    }

    public ObjectStorageClient.ObjectStat verifyUpload(
            String tenantId, String projectId, String key,
            long expectedSize, String expectedSha256, String expectedContentType) {
        return verifyUpload(tenantId, projectId, key, expectedSize, expectedSha256,
                expectedContentType, props.maxObjectBytes());
    }

    /** 按调用方上限校验上传对象（视频等大文件不受全局文本上限约束，但不超过 maxBytes）。 */
    public ObjectStorageClient.ObjectStat verifyUpload(
            String tenantId, String projectId, String key,
            long expectedSize, String expectedSha256, String expectedContentType, long maxBytes) {
        ObjectKeys.requireScoped(tenantId, projectId, key);
        long limit = maxBytes > 0 ? maxBytes : props.maxObjectBytes();
        if (expectedSize <= 0 || expectedSize > limit) {
            throw new ObjectStorageException(
                    ObjectStorageException.OBJECT_TOO_LARGE,
                    "文件大小超出范围：" + expectedSize + "，上限 " + limit);
        }
        ObjectStorageClient.ObjectStat stat = client.head(key);
        if (stat.size() != expectedSize) {
            client.delete(key);
            throw new ObjectStorageException(
                    ObjectStorageException.OBJECT_SIZE_MISMATCH,
                    "大小不一致：实际 " + stat.size() + "，期望 " + expectedSize);
        }
        if (expectedContentType != null && stat.contentType() != null
                && !sameContentType(expectedContentType, stat.contentType())) {
            client.delete(key);
            throw new ObjectStorageException(
                    ObjectStorageException.OBJECT_CONTENT_TYPE_MISMATCH,
                    "Content-Type 不一致：实际 " + stat.contentType() + "，期望 " + expectedContentType);
        }
        String actual = sha256Of(key, limit);
        if (!actual.equalsIgnoreCase(expectedSha256)) {
            client.delete(key);
            throw new ObjectStorageException(
                    ObjectStorageException.OBJECT_HASH_MISMATCH, "SHA-256 不一致：" + actual);
        }
        return stat;
    }

    private String sha256Of(String key, long maxBytes) {
        try (InputStream in = client.open(key)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[64 * 1024];
            long total = 0;
            int read;
            while ((read = in.read(buffer)) >= 0) {
                total += read;
                if (total > maxBytes) {
                    throw new ObjectStorageException(
                            ObjectStorageException.OBJECT_TOO_LARGE, "对象超过校验上限 " + maxBytes);
                }
                digest.update(buffer, 0, read);
            }
            return toHex(digest.digest());
        } catch (IOException e) {
            throw new ObjectStorageException("OBJECT_IO_ERROR", "读取对象失败：" + e.getMessage(), e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean sameContentType(String expected, String actual) {
        return stripParams(expected).equalsIgnoreCase(stripParams(actual));
    }

    private static String stripParams(String value) {
        int idx = value.indexOf(';');
        return (idx >= 0 ? value.substring(0, idx) : value).trim();
    }

    private static String toHex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            out.append(Character.forDigit((b >> 4) & 0x0f, 16)).append(Character.forDigit(b & 0x0f, 16));
        }
        return out.toString();
    }
}
