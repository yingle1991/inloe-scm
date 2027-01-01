package com.inloe.poc.pricematch;

import com.inloe.poc.auth.PilotUserPrincipal;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** 投标侧价格匹配 API（桥架试点）。确认接口只接受候选 ID，不接受价格数值。 */
@RestController
@RequestMapping("/api/pm")
public class PriceMatchController {
    private final PriceMatchService svc;
    public PriceMatchController(PriceMatchService svc) { this.svc = svc; }

    @ExceptionHandler(PriceMatchService.PmException.class)
    public ResponseEntity<Map<String, String>> handle(PriceMatchService.PmException e) {
        return ResponseEntity.status(e.status).body(Map.of("code", e.code, "message", e.getMessage()));
    }

    @PostMapping("/libraries")
    public Map<String, Object> importLibrary(@AuthenticationPrincipal PilotUserPrincipal u,
            @RequestParam String name, @RequestParam MultipartFile file) throws Exception {
        return svc.importLibrary(u, name, file.getBytes());
    }

    @PostMapping("/projects")
    public Map<String, Object> importQuote(@AuthenticationPrincipal PilotUserPrincipal u,
            @RequestParam String name, @RequestParam long libraryVersionId,
            @RequestParam MultipartFile file) throws Exception {
        return svc.importQuote(u, name, libraryVersionId, file.getBytes());
    }

    @PostMapping("/projects/{id}/match")
    public Map<String, Object> match(@AuthenticationPrincipal PilotUserPrincipal u, @PathVariable long id) {
        return svc.runMatch(u, id);
    }

    @GetMapping("/projects/{id}/lines")
    public List<Map<String, Object>> lines(@AuthenticationPrincipal PilotUserPrincipal u,
            @PathVariable long id, @RequestParam(required = false) String status) {
        return svc.lines(u, id, status);
    }

    @GetMapping("/projects/{id}/summary")
    public Map<String, Object> summary(@AuthenticationPrincipal PilotUserPrincipal u, @PathVariable long id) {
        return svc.summary(u, id);
    }

    public record ConfirmRequest(long candidateId) {}
    @PostMapping("/lines/{lineId}/confirm")
    public Map<String, Object> confirm(@AuthenticationPrincipal PilotUserPrincipal u,
            @PathVariable long lineId, @RequestBody ConfirmRequest req) {
        return svc.confirm(u, lineId, req.candidateId());
    }

    public record RejectRequest(String reason) {}
    @PostMapping("/lines/{lineId}/reject")
    public Map<String, Object> reject(@AuthenticationPrincipal PilotUserPrincipal u,
            @PathVariable long lineId, @RequestBody RejectRequest req) {
        return svc.reject(u, lineId, req.reason());
    }

    @GetMapping("/projects/{id}/export")
    public ResponseEntity<byte[]> export(@AuthenticationPrincipal PilotUserPrincipal u, @PathVariable long id) throws Exception {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=price-match-export.xlsx")
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(svc.export(u, id));
    }
}
