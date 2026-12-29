package com.inloe.poc.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.util.Map;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 应用运行时编排：在独立命名空间 inloe-apps 为每个应用创建 ConfigMap + Deployment + Service。
 * 身份使用 Pod 默认 ServiceAccount（RBAC 仅限 inloe-apps 命名空间）；令牌只从内存读取，不落日志。
 */
@Component
public class KubernetesAppDeployer {

    private static final Logger log = LoggerFactory.getLogger(KubernetesAppDeployer.class);
    private static final Path SA_DIR = Path.of("/var/run/secrets/kubernetes.io/serviceaccount");
    private static final int MAX_K8S_MESSAGE = 300;

    private final ObjectMapper mapper;
    private final String namespace;
    private final String runtimeImage;
    private final HttpClient http;
    private final String apiBase;
    private final boolean inCluster;

    public KubernetesAppDeployer(
            ObjectMapper mapper,
            @Value("${inloe.app.namespace:inloe-apps}") String namespace,
            @Value("${inloe.app.runtime-image:inloe-app-runtime:v1}") String runtimeImage) {
        this.mapper = mapper;
        this.namespace = namespace;
        this.runtimeImage = runtimeImage;
        this.apiBase = apiBase();
        this.inCluster = Files.isReadable(SA_DIR.resolve("token"));
        HttpClient.Builder builder = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5));
        SSLContext sslContext = sslContext();
        if (sslContext != null) {
            builder.sslContext(sslContext);
        } else if (!inCluster) {
            // 非 K8s 环境（本地/Docker 部署）没有集群 CA：降级为默认信任库，
            // 部署类操作仍由 requireCluster() 拦截，不影响其他功能。
            log.warn("未检测到 Kubernetes ServiceAccount，应用部署功能降级不可用");
        }
        this.http = builder.build();
    }

    public String configMapName(String slug, int version) {
        return "inloe-app-" + slug + "-v" + version;
    }

    public String resourceName(String slug) {
        return "inloe-app-" + slug;
    }

    public String serviceHost(String slug) {
        return resourceName(slug) + "." + namespace + ".svc.cluster.local:8080";
    }

    public DeploymentStatus deploy(String slug, String appName, int version, Map<String, String> files) {
        requireCluster();
        String configMapName = configMapName(slug, version);
        upsertConfigMap(slug, appName, configMapName, files);
        upsertDeployment(slug, appName, configMapName, 1);
        ensureService(slug, appName);
        return status(slug);
    }

    public DeploymentStatus rollback(String slug, String appName, int version) {
        requireCluster();
        upsertDeployment(slug, appName, configMapName(slug, version), 1);
        ensureService(slug, appName);
        return status(slug);
    }

    public void scale(String slug, int replicas) {
        requireCluster();
        String path = deploymentsPath() + "/" + resourceName(slug);
        HttpResponse<String> get = send("GET", path, null);
        if (get.statusCode() == 404) {
            throw AppException.conflict("APP_NOT_DEPLOYED", "应用尚未部署，不能调整运行状态");
        }
        if (get.statusCode() / 100 != 2) {
            throw AppException.deployFailed("读取应用 Deployment 失败：" + k8sMessage(get));
        }
        try {
            ObjectNode body = (ObjectNode) mapper.readTree(get.body());
            ((ObjectNode) body.with("spec")).put("replicas", replicas);
            HttpResponse<String> put = send("PUT", path, body.toString());
            if (put.statusCode() / 100 != 2) {
                throw AppException.deployFailed("调整应用副本数失败：" + k8sMessage(put));
            }
        } catch (IOException e) {
            throw AppException.deployFailed("解析应用 Deployment 失败");
        }
    }

    public void delete(String slug) {
        requireCluster();
        String name = resourceName(slug);
        ignore(send("DELETE", deploymentsPath() + "/" + name, null));
        ignore(send("DELETE", servicesPath() + "/" + name, null));
        String selector = URLEncoder.encode("app.kubernetes.io/instance=" + slug, StandardCharsets.UTF_8);
        HttpResponse<String> list = send("GET", "/api/v1/namespaces/" + namespace + "/configmaps?labelSelector=" + selector, null);
        if (list.statusCode() / 100 == 2) {
            try {
                JsonNode items = mapper.readTree(list.body()).path("items");
                for (JsonNode item : items) {
                    String cmName = item.path("metadata").path("name").asText("");
                    if (!cmName.isEmpty()) {
                        ignore(send("DELETE", "/api/v1/namespaces/" + namespace + "/configmaps/" + cmName, null));
                    }
                }
            } catch (IOException e) {
                log.warn("清理应用 ConfigMap 列表解析失败 slug={}", slug);
            }
        }
    }

    public DeploymentStatus status(String slug) {
        if (!inCluster) {
            return new DeploymentStatus(false, 0, 0, 0);
        }
        HttpResponse<String> response = send("GET", deploymentsPath() + "/" + resourceName(slug), null);
        if (response.statusCode() == 404) {
            return new DeploymentStatus(false, 0, 0, 0);
        }
        if (response.statusCode() / 100 != 2) {
            return new DeploymentStatus(false, 0, 0, 0);
        }
        try {
            JsonNode root = mapper.readTree(response.body());
            int desired = root.path("spec").path("replicas").asInt(0);
            int ready = root.path("status").path("readyReplicas").asInt(0);
            int available = root.path("status").path("availableReplicas").asInt(0);
            return new DeploymentStatus(true, desired, ready, available);
        } catch (IOException e) {
            return new DeploymentStatus(false, 0, 0, 0);
        }
    }

    public String logs(String slug, int tailLines) {
        if (!inCluster) {
            return "";
        }
        int tail = Math.max(10, Math.min(500, tailLines));
        String selector = URLEncoder.encode("app.kubernetes.io/instance=" + slug, StandardCharsets.UTF_8);
        HttpResponse<String> pods = send("GET", "/api/v1/namespaces/" + namespace + "/pods?labelSelector=" + selector, null);
        if (pods.statusCode() / 100 != 2) {
            return "";
        }
        try {
            JsonNode items = mapper.readTree(pods.body()).path("items");
            if (!items.isArray() || items.isEmpty()) {
                return "";
            }
            String podName = items.get(0).path("metadata").path("name").asText("");
            if (podName.isEmpty()) {
                return "";
            }
            HttpResponse<String> log = send("GET",
                    "/api/v1/namespaces/" + namespace + "/pods/" + podName + "/log?tailLines=" + tail + "&timestamps=true", null);
            return log.statusCode() / 100 == 2 ? log.body() : "";
        } catch (IOException e) {
            return "";
        }
    }

    public String namespace() {
        return namespace;
    }

    private void upsertConfigMap(String slug, String appName, String configMapName, Map<String, String> files) {
        ObjectNode body = mapper.createObjectNode();
        body.put("apiVersion", "v1");
        body.put("kind", "ConfigMap");
        ObjectNode metadata = body.putObject("metadata");
        metadata.put("name", configMapName);
        metadata.put("namespace", namespace);
        ObjectNode labels = metadata.putObject("labels");
        labels.put("app.kubernetes.io/managed-by", "inloe-app-workshop");
        labels.put("app.kubernetes.io/part-of", "inloe-app");
        labels.put("app.kubernetes.io/instance", slug);
        labels.put("inloe/slug", slug);
        ObjectNode annotations = metadata.putObject("annotations");
        annotations.put("inloe/app-name", appName == null ? slug : appName);
        ObjectNode data = body.putObject("data");
        files.forEach(data::put);
        String path = "/api/v1/namespaces/" + namespace + "/configmaps/" + configMapName;
        HttpResponse<String> get = send("GET", path, null);
        HttpResponse<String> result;
        if (get.statusCode() == 404) {
            result = send("POST", "/api/v1/namespaces/" + namespace + "/configmaps", body.toString());
        } else if (get.statusCode() / 100 == 2) {
            try {
                String rv = mapper.readTree(get.body()).path("metadata").path("resourceVersion").asText("");
                metadata.put("resourceVersion", rv);
            } catch (IOException ignored) {
                // 无 resourceVersion 时仍尝试更新，失败会由 K8s 返回原因
            }
            result = send("PUT", path, body.toString());
        } else {
            throw AppException.deployFailed("读取应用 ConfigMap 失败：" + k8sMessage(get));
        }
        if (result.statusCode() / 100 != 2) {
            throw AppException.deployFailed("写入应用 ConfigMap 失败：" + k8sMessage(result));
        }
    }

    private void upsertDeployment(String slug, String appName, String configMapName, int replicas) {
        String name = resourceName(slug);
        ObjectNode body = mapper.createObjectNode();
        body.put("apiVersion", "apps/v1");
        body.put("kind", "Deployment");
        ObjectNode metadata = body.putObject("metadata");
        metadata.put("name", name);
        metadata.put("namespace", namespace);
        ObjectNode labels = metadata.putObject("labels");
        labels.put("app.kubernetes.io/managed-by", "inloe-app-workshop");
        labels.put("app.kubernetes.io/part-of", "inloe-app");
        labels.put("app.kubernetes.io/instance", slug);
        labels.put("app.kubernetes.io/name", "inloe-app");
        ObjectNode spec = body.putObject("spec");
        spec.put("replicas", replicas);
        spec.put("revisionHistoryLimit", 3);
        spec.put("progressDeadlineSeconds", 120);
        ObjectNode selector = spec.putObject("selector").putObject("matchLabels");
        selector.put("app.kubernetes.io/part-of", "inloe-app");
        selector.put("app.kubernetes.io/instance", slug);
        ObjectNode strategy = spec.putObject("strategy");
        strategy.put("type", "RollingUpdate");
        ObjectNode rolling = strategy.putObject("rollingUpdate");
        rolling.put("maxUnavailable", 0);
        rolling.put("maxSurge", 1);
        ObjectNode template = spec.putObject("template");
        ObjectNode tmeta = template.putObject("metadata");
        ObjectNode tlabels = tmeta.putObject("labels");
        tlabels.put("app.kubernetes.io/part-of", "inloe-app");
        tlabels.put("app.kubernetes.io/instance", slug);
        tlabels.put("app.kubernetes.io/name", "inloe-app");
        tmeta.putObject("annotations").put("inloe/configmap", configMapName);
        ObjectNode podSpec = template.putObject("spec");
        podSpec.put("automountServiceAccountToken", false);
        podSpec.put("enableServiceLinks", false);
        podSpec.put("terminationGracePeriodSeconds", 10);
        ObjectNode podSec = podSpec.putObject("securityContext");
        podSec.put("runAsNonRoot", true);
        podSec.put("runAsUser", 101);
        podSec.put("runAsGroup", 101);
        podSec.put("fsGroup", 101);
        podSec.put("seccompProfile", mapper.createObjectNode().put("type", "RuntimeDefault"));
        ArrayNode containers = podSpec.putArray("containers");
        ObjectNode container = containers.addObject();
        container.put("name", "app");
        container.put("image", runtimeImage);
        container.put("imagePullPolicy", "IfNotPresent");
        ArrayNode ports = container.putArray("ports");
        ports.addObject().put("name", "http").put("containerPort", 8080).put("protocol", "TCP");
        ObjectNode sec = container.putObject("securityContext");
        sec.put("allowPrivilegeEscalation", false);
        sec.put("readOnlyRootFilesystem", true);
        sec.put("runAsNonRoot", true);
        ObjectNode caps = sec.putObject("capabilities");
        caps.putArray("drop").add("ALL");
        ObjectNode resources = container.putObject("resources");
        ObjectNode requests = resources.putObject("requests");
        requests.put("cpu", "20m");
        requests.put("memory", "32Mi");
        ObjectNode limits = resources.putObject("limits");
        limits.put("cpu", "200m");
        limits.put("memory", "128Mi");
        ObjectNode readiness = container.putObject("readinessProbe");
        readiness.put("periodSeconds", 3);
        readiness.put("timeoutSeconds", 2);
        readiness.put("failureThreshold", 20);
        ObjectNode rhttp = readiness.putObject("httpGet");
        rhttp.put("path", "/healthz");
        rhttp.put("port", 8080);
        ObjectNode liveness = container.putObject("livenessProbe");
        liveness.put("periodSeconds", 15);
        liveness.put("timeoutSeconds", 2);
        liveness.put("failureThreshold", 3);
        ObjectNode lhttp = liveness.putObject("httpGet");
        lhttp.put("path", "/healthz");
        lhttp.put("port", 8080);
        ArrayNode mounts = container.putArray("volumeMounts");
        mounts.addObject().put("name", "html").put("mountPath", "/usr/share/nginx/html").put("readOnly", true);
        mounts.addObject().put("name", "tmp").put("mountPath", "/tmp");
        ArrayNode volumes = podSpec.putArray("volumes");
        ObjectNode htmlVol = volumes.addObject();
        htmlVol.put("name", "html");
        ObjectNode cm = htmlVol.putObject("configMap");
        cm.put("name", configMapName);
        ObjectNode tmpVol = volumes.addObject();
        tmpVol.put("name", "tmp");
        tmpVol.putObject("emptyDir");

        String path = deploymentsPath() + "/" + name;
        HttpResponse<String> get = send("GET", path, null);
        HttpResponse<String> result;
        if (get.statusCode() == 404) {
            result = send("POST", deploymentsPath(), body.toString());
        } else if (get.statusCode() / 100 == 2) {
            try {
                String rv = mapper.readTree(get.body()).path("metadata").path("resourceVersion").asText("");
                metadata.put("resourceVersion", rv);
            } catch (IOException ignored) {
                // 同上
            }
            result = send("PUT", path, body.toString());
        } else {
            throw AppException.deployFailed("读取应用 Deployment 失败：" + k8sMessage(get));
        }
        if (result.statusCode() / 100 != 2) {
            throw AppException.deployFailed("部署应用失败：" + k8sMessage(result));
        }
    }

    private void ensureService(String slug, String appName) {
        String name = resourceName(slug);
        String path = servicesPath() + "/" + name;
        if (send("GET", path, null).statusCode() / 100 == 2) {
            return;
        }
        ObjectNode body = mapper.createObjectNode();
        body.put("apiVersion", "v1");
        body.put("kind", "Service");
        ObjectNode metadata = body.putObject("metadata");
        metadata.put("name", name);
        metadata.put("namespace", namespace);
        ObjectNode labels = metadata.putObject("labels");
        labels.put("app.kubernetes.io/managed-by", "inloe-app-workshop");
        labels.put("app.kubernetes.io/part-of", "inloe-app");
        labels.put("app.kubernetes.io/instance", slug);
        ObjectNode spec = body.putObject("spec");
        spec.put("type", "ClusterIP");
        spec.putObject("selector").put("app.kubernetes.io/part-of", "inloe-app").put("app.kubernetes.io/instance", slug);
        ObjectNode port = spec.putArray("ports").addObject();
        port.put("name", "http");
        port.put("port", 8080);
        port.put("targetPort", 8080);
        port.put("protocol", "TCP");
        HttpResponse<String> result = send("POST", servicesPath(), body.toString());
        if (result.statusCode() / 100 != 2 && result.statusCode() != 409) {
            throw AppException.deployFailed("创建应用 Service 失败：" + k8sMessage(result));
        }
    }

    private String deploymentsPath() {
        return "/apis/apps/v1/namespaces/" + namespace + "/deployments";
    }

    private String servicesPath() {
        return "/api/v1/namespaces/" + namespace + "/services";
    }

    private HttpResponse<String> send(String method, String path, String body) {
        try {
            String token = Files.readString(SA_DIR.resolve("token"), StandardCharsets.UTF_8).trim();
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(apiBase + path))
                    .timeout(Duration.ofSeconds(15))
                    .header("Authorization", "Bearer " + token)
                    .header("Accept", "application/json");
            if (body != null) {
                builder.header("Content-Type", "application/json");
                builder.method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            } else {
                builder.method(method, HttpRequest.BodyPublishers.noBody());
            }
            return http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw AppException.deployFailed("Kubernetes API 不可用：" + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw AppException.deployFailed("Kubernetes API 调用被中断");
        }
    }

    private void requireCluster() {
        if (!inCluster) {
            throw new AppException(503, "APP_K8S_UNAVAILABLE", "当前服务未运行在 Kubernetes 集群内，无法部署应用");
        }
    }

    private static void ignore(HttpResponse<String> response) {
        // 删除时资源不存在视为成功
    }

    private String k8sMessage(HttpResponse<String> response) {
        try {
            JsonNode root = mapper.readTree(response.body());
            String message = root.path("message").asText("");
            if (!message.isBlank()) {
                return message.length() > MAX_K8S_MESSAGE ? message.substring(0, MAX_K8S_MESSAGE) : message;
            }
        } catch (IOException ignored) {
            // 返回体不是 JSON 时退回状态码
        }
        return "HTTP " + response.statusCode();
    }

    private static String apiBase() {
        String host = System.getenv("KUBERNETES_SERVICE_HOST");
        String port = System.getenv("KUBERNETES_SERVICE_PORT");
        if (host != null && !host.isBlank()) {
            return "https://" + host + ":" + (port == null || port.isBlank() ? "443" : port);
        }
        return "https://kubernetes.default.svc";
    }

    private static SSLContext sslContext() {
        try {
            Path ca = SA_DIR.resolve("ca.crt");
            if (Files.isReadable(ca)) {
                CertificateFactory factory = CertificateFactory.getInstance("X.509");
                try (var in = Files.newInputStream(ca)) {
                    Certificate cert = factory.generateCertificate(in);
                    KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
                    store.load(null, null);
                    store.setCertificateEntry("k8s-ca", cert);
                    TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
                    tmf.init(store);
                    SSLContext ctx = SSLContext.getInstance("TLS");
                    ctx.init(null, tmf.getTrustManagers(), null);
                    return ctx;
                }
            }
        } catch (Exception e) {
            log.warn("加载 Kubernetes CA 失败，使用默认信任库：{}", e.getMessage());
        }
        return null;
    }

    public record DeploymentStatus(boolean exists, int replicas, int readyReplicas, int availableReplicas) {
        public boolean running() {
            return exists && replicas > 0 && availableReplicas > 0;
        }
    }
}
