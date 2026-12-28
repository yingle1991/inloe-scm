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
            case "bad" -> "<div class=\"banner bad\">账号或密码错误，请重试。</div>";
            case "locked" -> "<div class=\"banner bad\">账号已锁定，请稍后再试或联系管理员。</div>";
            case "disabled" -> "<div class=\"banner bad\">账号已停用，请联系管理员。</div>";
            case "expired" -> "<div class=\"banner warn\">登录已超过最长会话时长，请重新登录。</div>";
            default -> "";
        };
        String notice = logout == null ? "" : "<div class=\"banner ok\">已退出登录。</div>";
        String html = """
                <!doctype html>
                <html lang="zh-CN">
                <head>
                  <meta charset="utf-8">
                  <meta name="viewport" content="width=device-width, initial-scale=1">
                  <link rel="icon" href="data:,">
                  <title>登录 · INLOE 试点</title>
                  <style>
                    :root { color-scheme: light;
                      --bg:#F5F6F8; --ink:#0F1115; --ink2:#61666B; --ink3:#9AA4B2;
                      --line:#E2E7F0; --field:#D7DEEA; --primary:#0F1115; --primary-hover:#43454A;
                      --redsoft:#FEF2F2; --redline:#F6D5DA; --red:#A2263B;
                      --greensoft:#EFFAF3; --greenline:#C9EBD6; --green:#1D7A46;
                      --ambersoft:#FFF7E8; --amberline:#F0E0BF; --amber:#8A5B0A; }
                    * { box-sizing: border-box; }
                    body { margin: 0; min-height: 100vh; display: grid; place-items: center; background: var(--bg); color: var(--ink);
                      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Hiragino Sans GB", "Microsoft YaHei", "Helvetica Neue", Helvetica, Arial, sans-serif;
                      font-size: 14px; line-height: 1.55; -webkit-font-smoothing: antialiased; -moz-osx-font-smoothing: grayscale; }
                    .card { width: min(400px, calc(100vw - 32px)); background: #fff; border: 1px solid var(--line);
                      border-radius: 16px; padding: 36px 32px 28px; box-shadow: 0 12px 40px #0f111514; }
                    .brand { display: flex; align-items: center; gap: 12px; }
                    .logo { width: 48px; height: 48px; border-radius: 14px; flex: 0 0 48px;
                      background: var(--primary); color: #fff; display: flex; align-items: center;
                      justify-content: center; font-weight: 700; font-size: 16px; letter-spacing: .5px; }
                    .brand b { display: block; font-size: 15px; letter-spacing: .2px; line-height: 1.2; }
                    .brand span { display: block; font-size: 12px; color: var(--ink2); margin-top: 2px; }
                    h1 { margin: 24px 0 8px; font-size: 24px; font-weight: 700; letter-spacing: -.3px; }
                    .sub { margin: 0 0 26px; color: #697386; font-size: 14px; line-height: 1.6; }
                    label { display: block; font-size: 13px; font-weight: 600; margin: 16px 0 7px; }
                    input { width: 100%; padding: 10px 11px; border: 1px solid var(--field); border-radius: 8px;
                      font-size: 14px; color: var(--ink); background: #fff; outline: none; font-family: inherit;
                      transition: border-color .16s ease; }
                    input:focus { border-color: var(--primary); outline: 2px solid #0f11152e; outline-offset: 0; }
                    button { width: 100%; margin-top: 24px; padding: 11px 0; border: 0; border-radius: 9px;
                      cursor: pointer; background: var(--primary); color: #fff; font-size: 14px; font-weight: 600;
                      letter-spacing: .3em; font-family: inherit; transition: background-color .16s ease; }
                    button:hover { background: var(--primary-hover); }
                    :where(button,a,input):focus-visible { outline: 2px solid var(--primary); outline-offset: 2px; }
                    .banner { border-radius: 8px; padding: 9px 12px; font-size: 13px; border: 1px solid; margin-bottom: 10px; }
                    .banner.bad { background: var(--redsoft); border-color: var(--redline); color: var(--red); }
                    .banner.ok { background: var(--greensoft); border-color: var(--greenline); color: var(--green); }
                    .banner.warn { background: var(--ambersoft); border-color: var(--amberline); color: var(--amber); }
                    .foot { margin: 18px 0 0; text-align: center; font-size: 12px; color: var(--ink3); line-height: 1.7; }
                  </style>
                </head>
                <body>
                  <main class="card">
                    <div class="brand">
                      <div class="logo">IN</div>
                      <div><b>INLOE</b><span>AI 招投标数字员工平台</span></div>
                    </div>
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
