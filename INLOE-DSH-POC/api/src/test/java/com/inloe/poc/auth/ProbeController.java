package com.inloe.poc.auth;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** SecurityBoundaryTest 的探针路由，不进入生产组件扫描。 */
@RestController
class ProbeController {

    @GetMapping("/api/probe")
    Map<String, Object> read() {
        return Map.of("ok", true);
    }

    @PostMapping("/api/probe")
    Map<String, Object> write() {
        return Map.of("ok", true);
    }

    @GetMapping("/probe-page")
    String page() {
        return "ok";
    }
}
