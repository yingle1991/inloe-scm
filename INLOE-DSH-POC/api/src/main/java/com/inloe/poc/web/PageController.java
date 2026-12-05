package com.inloe.poc.web;

import com.inloe.poc.auth.PilotUserPrincipal;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.util.HtmlUtils;

/**
 * 试点登录页。业务操作在工作台完成。
 */
@Controller
public class PageController {

    @GetMapping("/login")
    public ResponseEntity<String> login(
            @AuthenticationPrincipal PilotUserPrincipal user,
            @RequestParam(name = "error", required = false) String error,
            @RequestParam(name = "logout", required = false) String logout,
            CsrfToken csrfToken) {
        if (user != null) {
            return ResponseEntity.status(302).header("Location", "/").build();
        }
        String message = switch (error == null ? "" : error) {
            case "bad" -> "<p class=\"msg error\">账号或密码错误，请重试。</p>";
            case "locked" -> "<p class=\"msg error\">账号已锁定，请稍后再试或联系管理员。</p>";
            case "disabled" -> "<p class=\"msg error\">账号已停用，请联系管理员。</p>";
            case "expired" -> "<p class=\"msg error\">登录已超过最长会话时长，请重新登录。</p>";
            default -> "";
        };
        String notice = logout == null ? "" : "<p class=\"msg ok\">已退出登录。</p>";
        String html = """
                <!doctype html>
                <html lang="zh-CN">
                <head>
                  <meta charset="utf-8">
                  <meta name="viewport" content="width=device-width, initial-scale=1">
                  <title>登录 · INLOE 试点</title>
                  <style>
                    :root { color-scheme: light; }
                    * { box-sizing: border-box; }
                    body { margin: 0; min-height: 100vh; display: grid; place-items: center;
                      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Microsoft YaHei", sans-serif;
                      background: radial-gradient(1200px 600px at 20% -10%, #d8efe9 0%, #f4f7f6 55%, #eef2f1 100%); color: #17322d; }
                    .card { width: min(420px, calc(100vw - 40px)); background: #fff; border: 1px solid #dbe5e2;
                      border-radius: 18px; padding: 34px 32px 28px; box-shadow: 0 18px 50px rgba(18, 63, 55, .12); }
                    .brand { display: flex; align-items: center; gap: 10px; font-weight: 700; letter-spacing: .04em; color: #0f5c4d; }
                    .dot { width: 10px; height: 10px; border-radius: 50%; background: #12a37f; box-shadow: 0 0 0 5px rgba(18,163,127,.14); }
                    h1 { margin: 20px 0 6px; font-size: 24px; letter-spacing: .01em; }
                    .sub { margin: 0 0 22px; color: #5d736e; font-size: 14px; line-height: 1.6; }
                    label { display: block; font-size: 13px; color: #38544e; margin: 14px 0 6px; }
                    input { width: 100%; height: 44px; padding: 0 12px; border: 1px solid #cfdad7; border-radius: 10px;
                      font-size: 15px; color: #17322d; background: #fbfcfc; outline: none; }
                    input:focus { border-color: #12a37f; box-shadow: 0 0 0 3px rgba(18,163,127,.14); background: #fff; }
                    button { width: 100%; height: 46px; margin-top: 22px; border: 0; border-radius: 10px; cursor: pointer;
                      background: #0f5c4d; color: #fff; font-size: 15px; font-weight: 600; letter-spacing: .06em; }
                    button:hover { background: #0b4a3e; }
                    .msg { margin: 0 0 8px; padding: 10px 12px; border-radius: 9px; font-size: 13px; line-height: 1.5; }
                    .msg.error { background: #fff1f0; color: #a3281d; border: 1px solid #f3ceca; }
                    .msg.ok { background: #eefaf5; color: #12664f; border: 1px solid #c9ecdf; }
                    .foot { margin-top: 18px; font-size: 12px; color: #7c918c; line-height: 1.6; }
                  </style>
                </head>
                <body>
                  <main class="card">
                    <div class="brand"><span class="dot"></span>INLOE × DSH 试点</div>
                    <h1>登录业务工作台</h1>
                    <p class="sub">使用管理员分配的试点账号登录。账号仅用于本期评审与联调，集团统一身份接入后停用。</p>
                    __NOTICE____MESSAGE__
                    <form method="post" action="/login">
                      <input type="hidden" name="__CSRF_PARAM__" value="__CSRF_TOKEN__">
                      <label for="username">账号</label>
                      <input id="username" name="username" type="text" autocomplete="username" required autofocus>
                      <label for="password">密码</label>
                      <input id="password" name="password" type="password" autocomplete="current-password" required>
                      <button type="submit">登 录</button>
                    </form>
                    <p class="foot">连续登录失败会临时锁定账号；登录行为记入审计日志。</p>
                  </main>
                </body>
                </html>
                """;
        html = html.replace("__NOTICE__", notice)
                .replace("__MESSAGE__", message)
                .replace("__CSRF_PARAM__", HtmlUtils.htmlEscape(csrfToken.getParameterName()))
                .replace("__CSRF_TOKEN__", HtmlUtils.htmlEscape(csrfToken.getToken()));
        return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).body(html);
    }
}
