package com.inloe.poc.web;

import com.inloe.poc.ask.AskDtos;
import com.inloe.poc.ask.AskService;
import com.inloe.poc.auth.PilotUserPrincipal;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 问数接口：会话列表中问数入口使用，身份只取自登录主体。
 */
@RestController
@RequestMapping("/api/ask")
public class AskController {

    private final AskService askService;

    public AskController(AskService askService) {
        this.askService = askService;
    }

    @GetMapping("/context")
    public AskDtos.AskContextView context(@AuthenticationPrincipal PilotUserPrincipal user,
            @RequestParam(name = "page", required = false) String page) {
        return askService.context(user, page);
    }

    @GetMapping("/conversations")
    public List<AskDtos.ConversationView> list(@AuthenticationPrincipal PilotUserPrincipal user,
            @RequestParam(name = "limit", defaultValue = "20") int limit) {
        return askService.list(user, limit);
    }

    @PostMapping("/conversations")
    public AskDtos.ConversationDetail create(@AuthenticationPrincipal PilotUserPrincipal user,
            @Valid @RequestBody(required = false) AskDtos.CreateConversation body) {
        return askService.create(user, body == null ? null : body.title());
    }

    @GetMapping("/conversations/{conversationId}")
    public AskDtos.ConversationDetail detail(@AuthenticationPrincipal PilotUserPrincipal user,
            @PathVariable String conversationId) {
        return askService.detail(user, conversationId);
    }

    @PostMapping("/conversations/{conversationId}/messages")
    public ResponseEntity<AskDtos.AskAccepted> ask(@AuthenticationPrincipal PilotUserPrincipal user,
            @PathVariable String conversationId,
            @Valid @RequestBody AskDtos.AskQuestion body) {
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(askService.ask(user, conversationId, body.question(), body.clientRequestId(),
                        body.page()));
    }

    @DeleteMapping("/conversations/{conversationId}")
    public ResponseEntity<Void> delete(@AuthenticationPrincipal PilotUserPrincipal user,
            @PathVariable String conversationId) {
        askService.delete(user, conversationId);
        return ResponseEntity.noContent().build();
    }
}
