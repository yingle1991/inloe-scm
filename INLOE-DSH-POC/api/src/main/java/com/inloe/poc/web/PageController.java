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
                  <title>登录 · INLOE 试点</title>
                  <style>
                    :root { color-scheme: light;
                      --bg:#F5F7FB; --line:#E4E9F2; --ink:#0F172A; --ink2:#475569; --ink3:#64748B;
                      --brand:#2563EB; --brand-strong:#1D4ED8; --brandsoft:#EFF4FF; --redsoft:#FCEAE8; --red:#C4382D;
                      --tealsoft:#E3F6F2; --teal:#0E9484; --ambersoft:#FDF3E1; --amber:#A96A0B;
                      --shadow:0 1px 2px rgba(15,23,42,.05), 0 24px 60px rgba(15,23,42,.12); }
                    * { box-sizing: border-box; }
                    body { margin: 0; min-height: 100vh; display: grid; place-items: center; background: var(--bg); color: var(--ink);
                      font-family: "Inter","PingFang SC","Hiragino Sans GB","Microsoft YaHei","Noto Sans CJK SC",system-ui,-apple-system,"Segoe UI",sans-serif;
                      font-size: 13px; line-height: 1.55; -webkit-font-smoothing: antialiased;
                      background-image:
                        radial-gradient(900px 420px at 15% -10%, #DDE7FB 0%, rgba(245,247,251,0) 60%),
                        radial-gradient(700px 380px at 105% 108%, #E8EEFB 0%, rgba(245,247,251,0) 55%),
                        linear-gradient(rgba(37,99,235,.035) 1px, transparent 1px),
                        linear-gradient(90deg, rgba(37,99,235,.035) 1px, transparent 1px);
                      background-size: auto, auto, 28px 28px, 28px 28px; }
                    .card { width: min(412px, calc(100vw - 32px)); background: #fff; border: 1px solid var(--line);
                      border-radius: 16px; padding: 32px 32px 26px; box-shadow: var(--shadow); }
                    .brand { display: flex; align-items: center; gap: 10px; }
                    .logo { width: 36px; height: 36px; border-radius: 10px; flex: 0 0 36px;
                      background: linear-gradient(140deg,#4C86F5,#1238A6); color: #fff; display: flex; align-items: center;
                      justify-content: center; font-weight: 700; font-size: 12.5px; letter-spacing: .5px;
                      box-shadow: 0 4px 14px rgba(37,99,235,.3); }
                    .brand b { display: block; font-size: 14px; letter-spacing: .7px; line-height: 1.2; }
                    .brand span { display: block; font-size: 10.5px; color: var(--ink3); margin-top: 2px; }
                    h1 { margin: 22px 0 6px; font-size: 21px; letter-spacing: -.2px; }
                    .sub { margin: 0 0 20px; color: var(--ink2); font-size: 12px; line-height: 1.7; }
                    label { display: block; font-size: 12px; color: var(--ink2); margin: 14px 0 6px; }
                    input { width: 100%; height: 42px; padding: 0 12px; border: 1px solid #D6DEEB; border-radius: 9px;
                      font-size: 13.5px; color: var(--ink); background: #fff; outline: none; font-family: inherit;
                      transition: border-color .16s ease, box-shadow .16s ease; }
                    input:focus { border-color: var(--brand); box-shadow: 0 0 0 3px rgba(37,99,235,.16); }
                    button { width: 100%; height: 43px; margin-top: 22px; border: 1px solid var(--brand); border-radius: 9px;
                      cursor: pointer; background: var(--brand); color: #fff; font-size: 13.5px; font-weight: 500;
                      letter-spacing: .3em; font-family: inherit; transition: background-color .16s ease, box-shadow .16s ease; }
                    button:hover { background: var(--brand-strong); }
                    :where(button,a,input):focus-visible { outline: 2px solid var(--brand); outline-offset: 2px; }
                    .banner { border-radius: 9px; padding: 9px 12px; font-size: 12px; border: 1px solid; margin-bottom: 10px; }
                    .banner.bad { background: var(--redsoft); border-color: #F4CFCA; color: #8F2A20; }
                    .banner.ok { background: var(--tealsoft); border-color: #C9EBE4; color: #0A6B5E; }
                    .banner.warn { background: var(--ambersoft); border-color: #F0DCB4; color: #7A4E08; }
                    .foot { margin-top: 18px; font-size: 11px; color: var(--ink3); line-height: 1.7; }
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
