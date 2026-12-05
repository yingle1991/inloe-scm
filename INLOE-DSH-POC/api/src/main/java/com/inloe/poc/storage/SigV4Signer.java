package com.inloe.poc.storage;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 最小 SigV4 实现（零第三方依赖），供 S3 兼容存储的预签名与带签名请求使用。
 * 只覆盖本 PoC 需要的 GET/PUT/HEAD/DELETE；不实现分片、流式签名与临时凭据。
 */
final class SigV4Signer {

    static final String ALGORITHM = "AWS4-HMAC-SHA256";
    static final String UNSIGNED_PAYLOAD = "UNSIGNED-PAYLOAD";
    static final String EMPTY_SHA256 =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

    private static final DateTimeFormatter AMZ_DATE =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter DATE_STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);

    private final String accessKey;
    private final String secretKey;
    private final String region;
    private final Clock clock;

    SigV4Signer(String accessKey, String secretKey, String region) {
        this(accessKey, secretKey, region, Clock.systemUTC());
    }

    SigV4Signer(String accessKey, String secretKey, String region, Clock clock) {
        this.accessKey = accessKey;
        this.secretKey = secretKey;
        this.region = region;
        this.clock = clock;
    }

    record SignedRequest(URI uri, Map<String, String> headers) {}

    record Presigned(String url, Instant expiresAt) {}

    Presigned presign(String method, URI uri, java.time.Duration ttl) {
        Instant now = clock.instant();
        String amzDate = AMZ_DATE.format(now);
        String dateStamp = DATE_STAMP.format(now);
        String scope = scope(dateStamp);
        String canonicalUri = canonicalUri(uri);
        String canonicalQuery = "X-Amz-Algorithm=" + uriEncode(ALGORITHM)
                + "&X-Amz-Credential=" + uriEncode(accessKey + "/" + scope)
                + "&X-Amz-Date=" + uriEncode(amzDate)
                + "&X-Amz-Expires=" + ttl.toSeconds()
                + "&X-Amz-SignedHeaders=host";
        String host = authority(uri);
        String canonicalRequest = method + "\n" + canonicalUri + "\n" + canonicalQuery + "\n"
                + "host:" + host + "\n"
                + "\n"
                + "host\n"
                + UNSIGNED_PAYLOAD;
        String signature = signature(dateStamp, amzDate, canonicalRequest);
        String url = uri.getScheme() + "://" + host + canonicalUri + "?" + canonicalQuery
                + "&X-Amz-Signature=" + signature;
        return new Presigned(url, now.plus(ttl));
    }

    SignedRequest sign(String method, URI uri, Map<String, String> headers, byte[] payload) {
        Instant now = clock.instant();
        String amzDate = AMZ_DATE.format(now);
        String dateStamp = DATE_STAMP.format(now);
        String payloadHash = payload == null || payload.length == 0 ? EMPTY_SHA256 : sha256Hex(payload);

        Map<String, String> toSign = new TreeMap<>();
        headers.forEach((name, value) -> toSign.put(name.toLowerCase(Locale.ROOT), value.trim()));
        toSign.put("host", authority(uri));
        toSign.put("x-amz-content-sha256", payloadHash);
        toSign.put("x-amz-date", amzDate);

        StringBuilder canonicalHeaders = new StringBuilder();
        toSign.forEach((name, value) -> canonicalHeaders.append(name).append(':').append(value).append('\n'));
        String signedHeaders = String.join(";", toSign.keySet());
        String canonicalRequest = method + "\n" + canonicalUri(uri) + "\n" + canonicalQuery(uri) + "\n"
                + canonicalHeaders + "\n"
                + signedHeaders + "\n"
                + payloadHash;
        String signature = signature(dateStamp, amzDate, canonicalRequest);

        Map<String, String> out = new LinkedHashMap<>(headers);
        out.put("x-amz-date", amzDate);
        out.put("x-amz-content-sha256", payloadHash);
        out.put("Authorization", ALGORITHM + " Credential=" + accessKey + "/" + scope(dateStamp)
                + ", SignedHeaders=" + signedHeaders + ", Signature=" + signature);
        return new SignedRequest(uri, Map.copyOf(out));
    }

    static String encodeKey(String key) {
        StringBuilder out = new StringBuilder();
        for (String segment : key.split("/", -1)) {
            if (!out.isEmpty()) {
                out.append('/');
            }
            out.append(uriEncode(segment));
        }
        return out.toString();
    }

    private String signature(String dateStamp, String amzDate, String canonicalRequest) {
        String scope = scope(dateStamp);
        String stringToSign = ALGORITHM + "\n" + amzDate + "\n" + scope + "\n"
                + sha256Hex(canonicalRequest.getBytes(StandardCharsets.UTF_8));
        byte[] key = hmac(("AWS4" + secretKey).getBytes(StandardCharsets.UTF_8), dateStamp);
        key = hmac(key, region);
        key = hmac(key, "s3");
        key = hmac(key, "aws4_request");
        return hex(hmac(key, stringToSign));
    }

    private String scope(String dateStamp) {
        return dateStamp + "/" + region + "/s3/aws4_request";
    }

    private static String canonicalUri(URI uri) {
        String path = uri.getRawPath();
        return path == null || path.isEmpty() ? "/" : path;
    }

    private static String canonicalQuery(URI uri) {
        String raw = uri.getRawQuery();
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        Map<String, String> params = new TreeMap<>();
        for (String pair : raw.split("&")) {
            int idx = pair.indexOf('=');
            String name = idx >= 0 ? pair.substring(0, idx) : pair;
            String value = idx >= 0 ? pair.substring(idx + 1) : "";
            params.put(name, value);
        }
        StringBuilder out = new StringBuilder();
        params.forEach((name, value) -> {
            if (!out.isEmpty()) {
                out.append('&');
            }
            out.append(name).append('=').append(value);
        });
        return out.toString();
    }

    private static String authority(URI uri) {
        String authority = uri.getRawAuthority();
        if (authority == null) {
            throw new IllegalArgumentException("对象存储 endpoint 缺少主机名：" + uri);
        }
        return authority;
    }

    static String uriEncode(String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        StringBuilder out = new StringBuilder(bytes.length);
        for (byte b : bytes) {
            int c = b & 0xff;
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '.' || c == '~') {
                out.append((char) c);
            } else {
                out.append('%').append(Character.toUpperCase(Character.forDigit(c >> 4, 16)))
                        .append(Character.toUpperCase(Character.forDigit(c & 0x0f, 16)));
            }
        }
        return out.toString();
    }

    static String sha256Hex(byte[] data) {
        try {
            return hex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] hmac(byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            out.append(Character.forDigit((b >> 4) & 0x0f, 16)).append(Character.forDigit(b & 0x0f, 16));
        }
        return out.toString();
    }
}
