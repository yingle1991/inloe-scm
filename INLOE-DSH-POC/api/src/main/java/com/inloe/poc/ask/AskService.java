package com.inloe.poc.ask;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.gateway.AgentGatewayClient;
import com.inloe.poc.persistence.TaskPersistence;
import com.inloe.poc.web.ApiDtos;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

/**
 * 问数业务编排：会话归属、限流、多轮上下文、网关 bid-ask 任务与结果回验都在这里。
 * 网关只读工具（T1），问数不触发审批。
 */
@Service
public class AskService {

    private static final Logger log = LoggerFactory.getLogger(AskService.class);
    private static final Set<String> TERMINAL = Set.of("COMPLETED", "FAILED", "CANCELLED", "TIMEOUT");
    private static final String DEFAULT_TITLE = "新对话";
    private static final int MAX_MESSAGES = 200;

    private final AgentGatewayClient gateway;
    private final AskConversationRepository repository;
    private final AskCitationVerifier verifier;
    private final AskRateLimiter rateLimiter;
    private final AskProperties properties;
    private final TaskPersistence persistence;
    private final com.inloe.poc.org.OrgScopeService orgScope;

    public AskService(AgentGatewayClient gateway, AskConversationRepository repository,
            AskCitationVerifier verifier, AskRateLimiter rateLimiter, AskProperties properties,
            TaskPersistence persistence) {
        this(gateway, repository, verifier, rateLimiter, properties, persistence, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public AskService(AgentGatewayClient gateway, AskConversationRepository repository,
            AskCitationVerifier verifier, AskRateLimiter rateLimiter, AskProperties properties,
            TaskPersistence persistence, com.inloe.poc.org.OrgScopeService orgScope) {
        this.gateway = gateway;
        this.repository = repository;
        this.verifier = verifier;
        this.rateLimiter = rateLimiter;
        this.properties = properties;
        this.persistence = persistence;
        this.orgScope = orgScope;
    }

    public List<AskDtos.ConversationView> list(PilotUserPrincipal user, int limit) {
        requireAskAccess(user);
        int size = Math.max(1, Math.min(50, limit));
        Map<String, List<AskConversationRepository.CapabilityTrace>> traces =
                repository.conversationCapabilities(user.tenantId(), user.userId());
        if (traces == null) {
            traces = Map.of();
        }
        Map<String, List<AskConversationRepository.CapabilityTrace>> finalTraces = traces;
        return repository.listConversations(user.tenantId(), user.userId(), size).stream()
                .map(conversation -> toView(conversation,
                        capabilities(finalTraces.get(conversation.conversationId()))))
                .toList();
    }

    /** 当前页面上下文与按角色裁剪的推荐问题/能力标签；页面键不在白名单时回落到默认助手口径。 */
    public AskDtos.AskContextView context(PilotUserPrincipal user, String pageKey) {
        requireAskAccess(user);
        AskPageContext.Page page = AskPageContext.resolve(pageKey).orElse(AskPageContext.fallback());
        return new AskDtos.AskContextView(
                page.key(),
                page.label(),
                page.scope(),
                AskPageContext.suggestions(page.key(), user.role()),
                AskPageContext.roleCapabilities(user.role()));
    }

    public AskDtos.ConversationDetail create(PilotUserPrincipal user, String title) {
        requireAskAccess(user);
        String conversationId = newId("ask_");
        String projectId = user.projectId() != null
                ? user.projectId()
                : ("ADMIN".equals(user.role())
                        ? repository.defaultProject(user.tenantId())
                                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                                        "当前账号未绑定项目，无法创建问数会话"))
                        : null);
        if (projectId == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前账号未绑定项目，无法创建问数会话");
        }
        String cleanTitle = title == null || title.isBlank() ? DEFAULT_TITLE : title.trim();
        String orgId = orgScope == null ? user.orgId() : orgScope.primaryOrgId(user);
        if (orgId == null) {
            repository.insertConversation(conversationId, user.tenantId(), projectId,
                    user.userId(), cleanTitle, Instant.now());
        } else {
            repository.insertConversation(conversationId, user.tenantId(), projectId, orgId,
                    user.userId(), cleanTitle, Instant.now());
        }
        AskConversationRepository.Conversation conversation = repository
                .findConversation(user.tenantId(), user.userId(), conversationId)
                .orElseThrow(() -> new IllegalStateException("会话创建后读取失败"));
        return new AskDtos.ConversationDetail(toView(conversation), List.of());
    }

    public AskDtos.ConversationDetail detail(PilotUserPrincipal user, String conversationId) {
        requireAskAccess(user);
        requireConversation(user, conversationId);
        refreshPending(user, conversationId);
        AskConversationRepository.Conversation conversation = requireConversation(user, conversationId);
        List<AskConversationRepository.Message> rawMessages = repository.listMessages(conversationId, MAX_MESSAGES);
        List<AskDtos.MessageView> messages = rawMessages.stream()
                .map(AskService::toView)
                .toList();
        return new AskDtos.ConversationDetail(
                toView(conversation, capabilitiesFromMessages(rawMessages)), messages);
    }

    public AskDtos.AskAccepted ask(PilotUserPrincipal user, String conversationId,
            String question, String clientRequestId) {
        return ask(user, conversationId, question, clientRequestId, null);
    }

    public AskDtos.AskAccepted ask(PilotUserPrincipal user, String conversationId,
            String question, String clientRequestId, String pageKey) {
        requireAskAccess(user);
        AskConversationRepository.Conversation conversation = requireConversation(user, conversationId);
        String requestId = clientRequestId == null || clientRequestId.isBlank() ? null : clientRequestId.trim();
        if (requestId != null) {
            Optional<AskConversationRepository.Message> existing =
                    repository.findMessageByRequest(conversationId, requestId);
            if (existing.isPresent()) {
                return existingAccepted(conversationId, existing.get());
            }
        }
        if (!rateLimiter.allow(user.tenantId() + ":" + user.userId())) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "问数频率超限，请稍后再试");
        }

        List<ApiDtos.CreateTaskRequest.Input.HistoryTurn> history = history(conversationId);
        AskPageContext.Page page = AskPageContext.resolve(pageKey).orElse(null);
        ApiDtos.CreateTaskRequest.Input.PageContext pageContext = page == null
                ? null
                : new ApiDtos.CreateTaskRequest.Input.PageContext(page.key(), page.label());
        Instant now = Instant.now();
        String userMessageId = newId("asm_");
        String assistantMessageId = newId("asm_");
        try {
            repository.insertMessage(user.tenantId(), user.userId(), new AskConversationRepository.Message(
                    userMessageId, conversationId, "user", question, "DONE", null, requestId,
                    List.of(), List.of(), List.of(), List.of(), null, now), requestId);
        } catch (DuplicateKeyException e) {
            return repository.findMessageByRequest(conversationId, requestId)
                    .map(message -> existingAccepted(conversationId, message))
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "同一请求正在处理，请稍后刷新"));
        }
        repository.insertMessage(user.tenantId(), user.userId(), new AskConversationRepository.Message(
                assistantMessageId, conversationId, "assistant", null, "RUNNING", null, null,
                List.of(), List.of(), List.of(), List.of(), null, now), null);
        repository.renameIfDefault(conversationId, titleOf(question));

        ApiDtos.CreateTaskRequest request = new ApiDtos.CreateTaskRequest(
                user.tenantId(),
                conversation.projectId(),
                "bid-ask",
                "bid-ask",
                "ask-" + userMessageId,
                new ApiDtos.CreateTaskRequest.Input(null, question, null, history, pageContext),
                new ApiDtos.CreateTaskRequest.Context("project", false,
                        AskAssistantPolicy.toolAllowlist(user.role()),
                        null, null, null, null, null, null, null, null, null));
        String orgId = conversation.orgId() != null && !conversation.orgId().isBlank()
                ? conversation.orgId()
                : (orgScope == null ? user.orgId() : orgScope.primaryOrgId(user));
        Map<String, Object> response;
        try {
            response = orgId == null
                    ? gateway.createTask(request, user.tenantId(), user.userId())
                    : gateway.createTask(request, user.tenantId(), user.userId(), orgId);
        } catch (RuntimeException e) {
            repository.failAssistant(assistantMessageId, "GW_UNREACHABLE",
                    List.of("问数服务暂时不可用，请稍后重试"));
            audit(user, conversationId, "FAILED", null, question.length(), history.size(),
                    page == null ? null : page.key());
            throw e;
        }
        String taskId = text(response.get("taskId"));
        if (taskId == null) {
            repository.failAssistant(assistantMessageId, "GW_TASK_MISSING", List.of("网关未返回任务 ID"));
            audit(user, conversationId, "FAILED", null, question.length(), history.size(),
                    page == null ? null : page.key());
            throw new IllegalStateException("网关创建问数任务未返回 taskId");
        }
        repository.attachTask(userMessageId, taskId);
        repository.attachTask(assistantMessageId, taskId);
        repository.touch(conversationId, now);
        audit(user, conversationId, "SUCCESS", taskId, question.length(), history.size(),
                page == null ? null : page.key());
        return new AskDtos.AskAccepted(conversationId, assistantMessageId, taskId, text(response.get("state")));
    }

    public void delete(PilotUserPrincipal user, String conversationId) {
        requireAskAccess(user);
        if (repository.softDelete(user.tenantId(), user.userId(), conversationId) == 0) {
            throw conversationNotFound();
        }
    }

    /** 懒轮询：每次读会话时收敛进行中的任务，避免额外调度线程。 */
    private void refreshPending(PilotUserPrincipal user, String conversationId) {
        for (AskConversationRepository.Message message : repository.runningAssistantMessages(conversationId)) {
            Map<String, Object> task;
            try {
                task = gateway.getTask(message.taskId(), user.tenantId());
            } catch (RestClientException e) {
                log.debug("ask task {} refresh degraded: {}", message.taskId(), e.getMessage());
                continue;
            }
            String state = text(task.get("state"));
            if (state == null || !TERMINAL.contains(state)) {
                continue;
            }
            if ("COMPLETED".equals(state) && task.get("result") instanceof Map<?, ?> raw) {
                complete(user, conversationId, message, mapOf(raw));
            } else {
                int updated = repository.failAssistant(message.messageId(),
                        text(task.get("errorCode")) == null ? state : text(task.get("errorCode")),
                        List.of("模型任务未完成：" + state));
                if (updated > 0) {
                    auditResult(user, conversationId, message.taskId(), "FAILED", 0, 0, 0);
                }
            }
            repository.touch(conversationId, Instant.now());
        }
    }

    private void complete(PilotUserPrincipal user, String conversationId,
            AskConversationRepository.Message message, Map<String, Object> result) {
        AskConversationRepository.Conversation conversation = requireConversation(user, conversationId);
        String answer = text(result.get("answer"));
        List<Map<String, Object>> citations = maps(result.get("citations"));
        AskCitationVerifier.Result verified = verifier.verify(user.tenantId(),
                conversation.projectId(), citations);
        List<String> limits = new ArrayList<>(strings(result.get("limits")));
        if (verified.unverified() > 0) {
            limits.add("有 " + verified.unverified()
                    + " 条引用未能回验（条款/结论/文档可能已删除或跨项目），请以原文为准");
        }
        boolean failed = answer == null || answer.isBlank() || "failed".equals(text(result.get("status")));
        String errorCode = failed ? (text(result.get("errorCode")) == null ? "ASK_MODEL_FAILED" : text(result.get("errorCode"))) : null;
        List<Map<String, Object>> actions = failed ? List.of()
                : AskActions.resolve(result.get("actions"), user.role(), conversation.projectId());
        int updated = repository.completeAssistant(message.messageId(), answer, failed ? "FAILED" : "DONE",
                verified.citations(), maps(result.get("dataMeta")), strings(result.get("usedTools")),
                limits, actions, errorCode);
        if (updated > 0) {
            auditResult(user, conversationId, message.taskId(), failed ? "FAILED" : "SUCCESS",
                    verified.checked(), verified.verified(), verified.unverified());
        }
    }

    private List<ApiDtos.CreateTaskRequest.Input.HistoryTurn> history(String conversationId) {
        int turns = Math.max(0, properties.historyMessages());
        if (turns == 0) {
            return List.of();
        }
        List<ApiDtos.CreateTaskRequest.Input.HistoryTurn> history = new ArrayList<>();
        for (AskConversationRepository.Message message
                : repository.recentCompletedMessages(conversationId, turns)) {
            String content = message.content();
            if (content == null || content.isBlank()) {
                continue;
            }
            history.add(new ApiDtos.CreateTaskRequest.Input.HistoryTurn(message.role(),
                    content.length() <= 4000 ? content : content.substring(0, 4000)));
        }
        return history;
    }

    private AskDtos.AskAccepted existingAccepted(String conversationId, AskConversationRepository.Message message) {
        if (message.taskId() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "同一请求正在处理，请稍后刷新");
        }
        String messageId = repository.findAssistantByTask(conversationId, message.taskId())
                .map(AskConversationRepository.Message::messageId)
                .orElse(message.messageId());
        return new AskDtos.AskAccepted(conversationId, messageId, message.taskId(), null);
    }

    private AskConversationRepository.Conversation requireConversation(PilotUserPrincipal user, String conversationId) {
        return repository.findConversation(user.tenantId(), user.userId(), conversationId)
                .orElseThrow(AskService::conversationNotFound);
    }

    private static ResponseStatusException conversationNotFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "会话不存在或无权访问");
    }

    private static void requireAskAccess(PilotUserPrincipal user) {
        if (user == null || !AskAssistantPolicy.canUse(user.role())) {
            throw new AccessDeniedException("当前角色无权使用智能助手");
        }
    }

    private void audit(PilotUserPrincipal user, String conversationId, String result,
            String taskId, int questionLength, int historyTurns, String page) {
        persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN", "ASK_QUERY", conversationId,
                detail("result", result, "taskId", taskId, "questionLength", questionLength,
                        "historyTurns", historyTurns, "page", page));
    }

    private void auditResult(PilotUserPrincipal user, String conversationId, String taskId, String result,
            int citations, int verified, int unverified) {
        persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN", "ASK_QUERY_RESULT", conversationId,
                detail("result", result, "taskId", taskId, "citations", citations,
                        "verified", verified, "unverified", unverified));
    }

    private static Map<String, Object> detail(Object... pairs) {
        Map<String, Object> detail = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            if (pairs[i + 1] != null) {
                detail.put(String.valueOf(pairs[i]), pairs[i + 1]);
            }
        }
        return detail;
    }

    private static AskDtos.ConversationView toView(AskConversationRepository.Conversation conversation) {
        return toView(conversation, List.of());
    }

    private static AskDtos.ConversationView toView(AskConversationRepository.Conversation conversation,
            List<String> capabilities) {
        return new AskDtos.ConversationView(conversation.conversationId(), conversation.title(),
                instant(conversation.lastMessageAt()), instant(conversation.createdAt()),
                conversation.messageCount(), capabilities);
    }

    private static List<String> capabilities(List<AskConversationRepository.CapabilityTrace> traces) {
        if (traces == null || traces.isEmpty()) {
            return List.of();
        }
        List<String> tools = new ArrayList<>();
        List<String> kinds = new ArrayList<>();
        for (AskConversationRepository.CapabilityTrace trace : traces) {
            tools.addAll(trace.usedTools());
            kinds.addAll(trace.citationKinds());
        }
        return AskPageContext.conversationCapabilities(tools, kinds);
    }

    private static List<String> capabilitiesFromMessages(List<AskConversationRepository.Message> messages) {
        if (messages == null || messages.isEmpty()) {
            return List.of();
        }
        List<String> tools = new ArrayList<>();
        List<String> kinds = new ArrayList<>();
        for (AskConversationRepository.Message message : messages) {
            if (!"assistant".equals(message.role()) || !"DONE".equals(message.status())) {
                continue;
            }
            tools.addAll(message.usedTools());
            for (Map<String, Object> citation : message.citations()) {
                Object kind = citation.get("kind");
                if (kind != null && !String.valueOf(kind).isBlank()) {
                    kinds.add(String.valueOf(kind));
                }
            }
        }
        return AskPageContext.conversationCapabilities(tools, kinds);
    }

    private static AskDtos.MessageView toView(AskConversationRepository.Message message) {
        return new AskDtos.MessageView(message.messageId(), message.role(), message.content(),
                message.status(), message.taskId(), message.citations(), message.dataMeta(),
                message.usedTools(), message.limits(), message.actions(), message.errorCode(),
                instant(message.createdAt()));
    }

    private static String instant(Instant value) {
        return value == null ? null : value.toString();
    }

    private static String titleOf(String question) {
        String flat = question.replaceAll("\\s+", " ").trim();
        return flat.length() <= 40 ? flat : flat.substring(0, 40) + "…";
    }

    private static String newId(String prefix) {
        return prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static Map<String, Object> mapOf(Map<?, ?> raw) {
        Map<String, Object> map = new LinkedHashMap<>();
        raw.forEach((key, value) -> map.put(String.valueOf(key), value));
        return map;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> maps(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                result.add(mapOf(map));
            }
        }
        return result;
    }

    private static List<String> strings(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<String> result = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item != null && !String.valueOf(item).isBlank()) {
                result.add(String.valueOf(item));
            }
        }
        return result;
    }
}
