package com.inloe.poc.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.bid.BidConstants;
import com.inloe.poc.bid.BidDocumentRepository;
import com.inloe.poc.bid.BidDocumentView;
import com.inloe.poc.bid.BidProjectRepository;
import com.inloe.poc.bid.BidProjectSummary;
import com.inloe.poc.bid.flow.BidEvalFlow;
import com.inloe.poc.bid.flow.BidEvalFlowDefinition;
import com.inloe.poc.bid.flow.BidEvalFlowDtos.SaveTemplateRequest;
import com.inloe.poc.bid.flow.BidEvalFlowDtos.StepInput;
import com.inloe.poc.bid.flow.BidEvalFlowException;
import com.inloe.poc.bid.flow.BidEvalFlowService;
import com.inloe.poc.data.DataCredentialException;
import com.inloe.poc.data.DataCredentialStore;
import com.inloe.poc.document.DocumentTextExtractor;
import com.inloe.poc.model.ModelProviderDtos;
import com.inloe.poc.model.ModelProviderException;
import com.inloe.poc.model.ModelProviderStore;
import com.inloe.poc.model.ModelProviderTester;
import com.inloe.poc.org.Org;
import com.inloe.poc.org.OrgException;
import com.inloe.poc.org.OrgRepository;
import com.inloe.poc.org.UserAdminService;
import com.inloe.poc.persistence.AuditEntry;
import com.inloe.poc.persistence.AuditPage;
import com.inloe.poc.persistence.AuditQuery;
import com.inloe.poc.persistence.EventDescriptions;
import com.inloe.poc.persistence.TaskAccess;
import com.inloe.poc.persistence.TaskLiveHub;
import com.inloe.poc.persistence.TaskPage;
import com.inloe.poc.persistence.TaskPersistence;
import com.inloe.poc.persistence.TaskSummary;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.HtmlUtils;
import org.springframework.web.util.UriUtils;

/**
 * 试点业务工作台：服务端渲染，无内联脚本；写操作全部走表单 + CSRF。
 */
@Controller
public class WorkbenchController {

    private static final ObjectMapper ERROR_MAPPER = new ObjectMapper();
    private static final ObjectMapper RESULT_MAPPER = new ObjectMapper();
    private static final Set<String> TERMINAL = Set.of("COMPLETED", "FAILED", "CANCELLED", "TIMEOUT");
    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final List<Integer> PAGE_SIZES = List.of(10, 20, 50);
    private static final List<String> ACTIVE_STATES = List.of(
            "CREATED", "AUTHORIZED", "QUEUED", "RUNNING", "WAITING_APPROVAL");

    private static final String STYLE = """
            :root { color-scheme: light;
              --bg:#F5F6F8; --card:#FFFFFF; --line:#E2E7F0; --line2:#EEF0F3;
              --ink:#0F1115; --ink2:#61666B; --ink3:#81858C;
              --brand:#0F1115; --brand-strong:#43454A; --brandsoft:#EBEEF2;
              --accent:#4176E6;
              --teal:#178A4C; --tealsoft:#E6F7EE;
              --amber:#B26A00; --ambersoft:#FFF4E6;
              --red:#D13B55; --redsoft:#FEF2F2;
              --grays:#F1F3F5; --mono:ui-monospace,SFMono-Regular,"SF Mono",Menlo,Consolas,monospace;
              --shadow:0 1px 2px rgba(15,17,21,.04);
              --ring:0 0 0 3px rgba(15,17,21,.10);
            }
            * { box-sizing: border-box; }
            body { margin: 0; background: var(--bg); color: var(--ink);
              font-family: -apple-system,BlinkMacSystemFont,"Segoe UI","PingFang SC","Hiragino Sans GB","Microsoft YaHei","Helvetica Neue",Helvetica,Arial,sans-serif;
              font-size: 13px; line-height: 1.6; -webkit-font-smoothing: antialiased;
              font-feature-settings: "tnum" 1, "cv11" 1; }
            a { color: inherit; text-decoration: none; }
            b, strong { font-weight: 600; }
            :where(a,button,input,select,textarea,summary,[tabindex]):focus-visible { outline: 2px solid var(--brand);
              outline-offset: 2px; border-radius: 6px; }
            :where(button,a[href],label.check,summary,select) { cursor: pointer; }
            @media (prefers-reduced-motion: reduce) {
              *, *::before, *::after { animation-duration: .01ms !important; animation-iteration-count: 1 !important;
                transition-duration: .01ms !important; scroll-behavior: auto !important; }
            }
            ::-webkit-scrollbar { width: 9px; height: 9px; }
            ::-webkit-scrollbar-thumb { background: #CFD4DC; border-radius: 9px; }
            .app { display: flex; height: 100vh; overflow: hidden; }
            .sb { width: 252px; flex: 0 0 252px; border-right: 0; padding: 22px 12px 0;
              background: linear-gradient(165deg,#EBEEF2 0%,#F9FAFB 55%,#F1F3F5 100%);
              display: flex; flex-direction: column; overflow: hidden; position: relative; }
            .sb:after { content: ""; position: absolute; width: 300px; height: 300px; border-radius: 50%;
              background: rgba(255,255,255,.36); right: -180px; top: 90px; pointer-events: none; }
            .sb-brand { position: relative; z-index: 1; display: flex; gap: 12px; align-items: center;
              margin: 0 8px 28px; }
            .logo { width: 48px; height: 48px; border-radius: 14px; flex: 0 0 48px;
              background: linear-gradient(145deg,#0F1115,#0F1115); color: #fff; display: flex; align-items: center;
              justify-content: center; font-weight: 700; font-size: 15px; letter-spacing: .4px;
              box-shadow: 0 7px 16px rgba(15,17,21,.12); }
            .sb-brand b { color: #0F1115; font-size: 21px; font-weight: 700; letter-spacing: .5px; display: block; line-height: 1.15; }
            .sb-brand span { font-size: 11px; color: #81858C; display: block; margin-top: 2px; letter-spacing: .3px; }
            .new-task { position: relative; z-index: 1; display: flex; align-items: center; justify-content: center; gap: 7px;
              margin: 0 10px 24px; height: 44px; border-radius: 12px;
              background: var(--brand); color: #fff;
              font-size: 14px; font-weight: 600; box-shadow: 0 6px 14px rgba(15,17,21,.06);
              transition: transform .18s ease, box-shadow .18s ease, background-color .18s ease; }
            .new-task:hover { transform: translateY(-1px); background: var(--brand-strong); box-shadow: 0 8px 18px rgba(15,17,21,.08); }
            .new-task b { font-size: 17px; font-weight: 500; line-height: 1; margin-top: -1px; }
            .sb-proj { position: relative; z-index: 1; padding: 0 6px 10px; }
            .sb-proj .lbl { font-size: 11px; color: #9AA4B2; margin: 0 0 8px; padding-left: 8px; letter-spacing: .3px; }
            .proj-btn { width: 100%; text-align: left; background: rgba(255,255,255,.8); border: 1px solid #E2E7F0; color: #0F1115;
              border-radius: 12px; padding: 9px 12px; font-size: 12.5px; font-weight: 600; line-height: 1.4;
              display: block; word-break: break-all; }
            .role { font-size: 11px; color: #81858C; margin-top: 8px; padding-left: 8px; }
            .nav-label { position: relative; z-index: 1; font-size: 11px; color: #9AA4B2; padding: 0 12px;
              margin: 0 0 8px; letter-spacing: 1px; }
            .sb nav { position: relative; z-index: 1; flex: 1; overflow-y: auto; padding: 0 0 10px; }
            .nav-item { display: flex; align-items: center; gap: 13px; padding: 11px 14px; border-radius: 12px;
              font-size: 13.5px; color: #61666B; margin-bottom: 4px; position: relative; font-weight: 500;
              transition: background-color .18s ease, color .18s ease; }
            .nav-item:hover { background: rgba(255,255,255,.66); color: #0F1115; }
            .nav-item.on { background: #EBEEF2; color: #0F1115; font-weight: 600; box-shadow: inset 3px 0 var(--brand); }
            .nav-item .ni { width: 20px; height: 20px; flex: 0 0 20px; opacity: .62; }
            .nav-item.on .ni { opacity: 1; }
            .sb-bottom { margin-top: auto; position: relative; z-index: 1; padding-bottom: 14px; }
            .cityline { height: 86px; opacity: .5;
              background: linear-gradient(180deg,transparent,#E2E7F0);
              clip-path: polygon(0 100%,0 70%,8% 70%,13% 46%,18% 70%,24% 60%,30% 100%,36% 100%,42% 30%,48% 100%,55% 70%,62% 100%,70% 48%,76% 100%,84% 66%,90% 100%,100% 55%,100% 100%); }
            .sb-foot { border-top: 1px solid #E2E7F0; padding: 14px 8px 0; font-size: 11px; color: #9AA4B2;
              display: flex; justify-content: space-between; }
            .main { flex: 1; display: flex; flex-direction: column; min-width: 0; overflow: hidden; }
            .topbar { height: 54px; flex: 0 0 54px; background: transparent; border-bottom: 0;
              display: flex; align-items: center; gap: 14px; padding: 0 30px; }
            .crumb { font-size: 13px; color: var(--ink3); display: flex; align-items: center; gap: 10px; }
            .crumb b { color: #0F1115; font-weight: 600; font-size: 13px; }
            .crumb .sep { color: #C3C9D2; }
            .tb-right { margin-left: auto; display: flex; align-items: center; gap: 10px; }
            .tb-user { display: flex; align-items: center; gap: 9px; padding-left: 4px; }
            .tb-user b { font-size: 13px; font-weight: 600; color: #61666B; }
            .pillbtn { display: inline-flex; align-items: center; gap: 6px; border: 1px solid #E2E7F0; background: #fff;
              border-radius: 999px; padding: 5px 12px; font-size: 12px; color: var(--ink2); font-family: inherit; cursor: pointer;
              transition: border-color .16s ease, color .16s ease, background-color .16s ease; }
            .pillbtn:hover { border-color: #C3C9D2; color: var(--ink); background: #F9FAFB; }
            .pillbtn .dot { width: 6px; height: 6px; border-radius: 50%; background: #17A673;
              box-shadow: 0 0 0 3px rgba(23,166,115,.14); }
            .avatar { width: 34px; height: 34px; border-radius: 50%; background: linear-gradient(135deg,#F1F3F5,#E2E7F0); color: #3A3D42;
              display: flex; align-items: center; justify-content: center; font-size: 12px; font-weight: 600;
              border: 2px solid #fff; box-shadow: 0 0 0 1px #E2E7F0; }
            .topbar form { margin: 0; }
            .viewport { flex: 1; overflow-y: auto; padding: 18px 30px 48px; }
            .page-head { display: flex; align-items: flex-start; gap: 12px; margin-bottom: 20px; }
            .page-head h1 { margin: 0; font-size: 28px; font-weight: 600; letter-spacing: -.5px; color: #0F1115; line-height: 1.25; }
            .page-head .sub { margin: 7px 0 0; color: #81858C; font-size: 13px; font-weight: 400; max-width: 860px; line-height: 1.65; }
            .page-head .right { margin-left: auto; display: flex; gap: 8px; align-items: center; flex-wrap: wrap; }
            .hero { position: relative; overflow: hidden; border-radius: 18px; border: 0;
              background: linear-gradient(105deg,#EBEEF2 0%,#F1F3F5 55%,#F1F3F5 100%);
              min-height: 148px; display: flex; align-items: center; padding: 26px 30px; margin-bottom: 20px;
              box-shadow: var(--shadow); }
            .hero:before { content: ""; position: absolute; inset: 0; pointer-events: none;
              background: radial-gradient(circle at 80% 30%,rgba(255,255,255,.6) 0 3px,transparent 4px),
                radial-gradient(circle at 72% 72%,rgba(255,255,255,.55) 0 5px,transparent 6px),
                linear-gradient(90deg,transparent 40%,rgba(255,255,255,.14)); }
            .hero h1 { margin: 0; font-size: 30px; font-weight: 600; letter-spacing: -.4px; color: #0F1115; line-height: 1.25; }
            .hero .sub { margin: 8px 0 0; color: #64779D; font-size: 14px; font-weight: 400; max-width: 640px; line-height: 1.65; }
            .hero-body { position: relative; z-index: 1; }
            .hero-art { position: absolute; right: 5%; top: 14px; width: 230px; height: 140px;
              display: flex; align-items: center; justify-content: center; pointer-events: none; }
            .hero-art .orbit { position: absolute; width: 200px; height: 82px; border: 2px solid rgba(255,255,255,.6);
              border-radius: 50%; transform: rotate(-18deg); }
            .hero-art .clipboard { width: 96px; height: 116px; background: linear-gradient(145deg,#fff,#F1F3F5);
              border: 5px solid #D7DCE3; border-radius: 13px; transform: rotate(8deg); position: relative;
              padding: 25px 12px; box-shadow: 12px 15px 24px rgba(15,17,21,.10); }
            .hero-art .clipboard:before { content: ""; position: absolute; top: -8px; left: 28px; width: 34px; height: 14px;
              border-radius: 6px; background: var(--brand); box-shadow: 0 3px 6px rgba(15,17,21,.14); }
            .hero-art .clip-line { height: 7px; background: #E2E7F0; border-radius: 6px; margin: 9px 0; position: relative; }
            .hero-art .clip-line:before { content: "✓"; position: absolute; left: -15px; top: -5px;
              color: var(--brand); font-weight: 900; font-size: 11px; }
            .hero-art .cube { position: absolute; width: 30px; height: 30px; right: 25px; bottom: 23px;
              background: linear-gradient(135deg,#0F1115,#0F1115); transform: rotate(25deg);
              box-shadow: 8px 9px 16px rgba(15,17,21,.14); }
            .hero-body { position: relative; z-index: 1; }
            .stack { display: flex; flex-direction: column; gap: 18px; }
            .card { background: var(--card); border: 1px solid #E2E7F0; border-radius: 16px; box-shadow: 0 6px 22px rgba(15,17,21,.04); }
            .card-h { display: flex; align-items: center; gap: 8px; padding: 18px 22px 12px; border-bottom: 0; flex-wrap: wrap; }
            .card-h h2 { margin: 0; font-size: 15px; font-weight: 600; letter-spacing: -.1px; color: #0F1115; display: flex; align-items: center; gap: 9px; }
            .card-h h2:before { content: ""; width: 3px; height: 16px; border-radius: 3px; background: #D7DCE3; }
            .card-h .hint { font-size: 12px; color: var(--ink3); font-weight: 400; margin: 0; }
            .card-h .acts { margin-left: auto; display: flex; gap: 10px; align-items: center; }
            .card-b { padding: 4px 22px 20px; }
            .card-b.tight { padding: 0; }
            .grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16px 20px; }
            .grid3 { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 18px 24px; }
            label { display: block; font-size: 12.5px; color: #3A3D42; font-weight: 500; margin-bottom: 6px; }
            input[type=text], input[type=password], input[type=search], input[type=file], input[type=date], input[type=url], select, textarea { width: 100%; border: 1px solid #D7DEEA;
              border-radius: 11px; padding: 10px 13px; font-size: 13px; color: #3A3D42; background: #FFFFFF; outline: none; font-family: inherit;
              transition: border-color .16s ease, box-shadow .16s ease, background-color .16s ease; }
            input[type=text], input[type=password], input[type=search], input[type=date], input[type=url], select { height: 42px; }
            input[type=text]:hover, input[type=password]:hover, input[type=search]:hover, input[type=date]:hover, select:hover, textarea:hover { border-color: #C3C9D2; }
            input[type=text]:focus, input[type=password]:focus, input[type=search]:focus, input[type=date]:focus, input[type=url]:focus, select:focus, textarea:focus { border-color: #0F1115;
              background: #fff; box-shadow: var(--ring); }
            input:disabled { background: #F1F3F5; color: var(--ink2); }
            textarea { min-height: 70px; resize: vertical; }
            .check { display: flex; align-items: center; gap: 8px; margin-top: 0; font-size: 13px; color: #61666B; }
            .checkline { height: 42px; display: flex; align-items: center; gap: 9px; font-size: 13px; color: #61666B; }
            .grid > div:has(.check) .check + .check { margin-top: 8px; }
            .check input, .checkline input { width: 17px; height: 17px; accent-color: var(--brand); }
            .btn { display: inline-flex; align-items: center; justify-content: center; gap: 5px; border: 1px solid #E2E7F0; background: #fff;
              border-radius: 10px; padding: 8px 14px; font-size: 12.5px; font-weight: 500; color: #61666B; cursor: pointer;
              font-family: inherit; white-space: nowrap; transition: border-color .16s ease, color .16s ease, background-color .16s ease, box-shadow .16s ease; }
            .btn:hover { border-color: #C3C9D2; color: var(--ink); background: #F9FAFB; }
            .btn.primary { background: #0F1115; border-color: #0F1115; color: #fff; font-weight: 600;
              box-shadow: 0 4px 10px rgba(15,17,21,.06); }
            .btn.primary:hover { background: #43454A; border-color: #43454A; color: #fff; }
            .btn.ghost { background: transparent; border-color: transparent; color: var(--brand); font-weight: 500; }
            .btn.ghost:hover { background: var(--brandsoft); }
            .btn.danger { color: var(--red); border-color: #F3CFD6; font-weight: 500; }
            .btn.danger:hover { background: var(--redsoft); }
            .btn.sm, .btn.small { padding: 4px 10px; font-size: 11.5px; border-radius: 8px; }
            .btn.secondary { background: #F9FAFB; border-color: #E2E7F0; color: #61666B; }
            .btn.secondary:hover { background: #F1F3F5; border-color: #C3C9D2; color: var(--ink); }
            .actions { display: flex; gap: 8px; flex-wrap: wrap; margin-top: 14px; align-items: center; }
            .msg { padding: 10px 13px; border-radius: 10px; font-size: 12px; line-height: 1.5; border: 0; margin: 0 0 12px; }
            .msg.error { background: var(--redsoft); color: #8F2A20; }
            .msg.ok { background: var(--tealsoft); color: #0A6B5E; }
            .msg.warn { background: var(--ambersoft); color: #7A4E08; }
            .banner { border-radius: 10px; padding: 10px 13px; font-size: 12px; display: flex; gap: 9px; align-items: flex-start;
              border: 0; margin-bottom: 12px; }
            .banner.ok { background: var(--tealsoft); color: #0A6B5E; }
            .banner.bad { background: var(--redsoft); color: #8F2A20; }
            .banner.warn { background: var(--ambersoft); color: #7A4E08; }
            .banner.info { background: var(--brandsoft); color: #0F1115; }
            .banner b { font-weight: 600; }
            table { width: 100%; border-collapse: collapse; font-size: 13px; }
            th { text-align: left; font-weight: 500; color: #81858C; font-size: 11.5px; letter-spacing: .1px;
              padding: 11px 14px; background: #F5F6F8; border-bottom: 0; white-space: nowrap; }
            th:first-child { border-radius: 9px 0 0 9px; }
            th:last-child { border-radius: 0 9px 9px 0; }
            td { padding: 12px 14px; border-bottom: 1px solid #EEF0F3; vertical-align: middle; color: #3A3D42; font-size: 13px; line-height: 1.6; }
            tbody tr:last-child td { border-bottom: 0; }
            tbody tr:hover { background: #F9FAFB; }
            th:last-child, td:last-child { white-space: nowrap; }
            td:first-child { white-space: nowrap; }
            td a { color: #0F1115; font-weight: 500; }
            td a:hover { color: var(--brand); text-decoration: underline; }
            .empty { color: var(--ink3); text-align: center; padding: 26px 0; }
            .badge { display: inline-flex; align-items: center; gap: 4px; font-size: 11.5px; border-radius: 999px;
              padding: 3px 9px; line-height: 1.3; white-space: nowrap; border: 0; font-weight: 600;
              font-variant-numeric: tabular-nums; }
            .badge.ok { background: #E4F7F0; color: #15966B; }
            .badge.warn { background: #FFF4E6; color: #B26A00; }
            .badge.bad { background: #FFF0F0; color: #DC6262; }
            .badge.run { background: #EBEEF2; color: #3A3D42; }
            .badge.muted { background: var(--grays); color: #81858C; }
            dl { display: grid; grid-template-columns: 130px minmax(0, 1fr); gap: 8px 16px; margin: 0; font-size: 12.5px; }
            dt { color: var(--ink3); font-weight: 400; }
            dd { margin: 0; font-weight: 400; color: #3A3D42; word-break: break-all; }
            @media (min-width: 960px) {
              .card-b > dl { grid-template-columns: 116px minmax(0, 1fr) 116px minmax(0, 1fr); }
            }
            .tid { font-family: var(--mono); letter-spacing: 0; font-weight: 600; }
            .page-head h1 .tid { font-size: 16.5px; }
            input[type=file] { padding: 8px 10px; border: 1px dashed #D7DCE3; background: #F9FAFB; }
            input[type=file]:hover { border-color: #C3C9D2; background: #F9FAFB; }
            input[type=file]::file-selector-button { margin-right: 10px; border: 1px solid #E2E7F0;
              background: #fff; color: #3A3D42; border-radius: 8px; padding: 5px 12px; font-size: 12px; font-weight: 500;
              font-family: inherit; cursor: pointer; transition: border-color .16s ease, color .16s ease; }
            input[type=file]::file-selector-button:hover { border-color: #0F1115; color: var(--brand); }
            input[type=file]::-webkit-file-upload-button { margin-right: 10px; border: 1px solid #E2E7F0;
              background: #fff; color: #3A3D42; border-radius: 8px; padding: 5px 12px; font-size: 12px;
              font-family: inherit; cursor: pointer; }
            .hint { color: var(--ink3); font-size: 11.5px; line-height: 1.7; margin: 10px 0 0; }
            .card-b > .hint:first-child { margin-top: 0; }
            .event { padding: 8px 0; border-bottom: 1px solid var(--line2); font-size: 12px; }
            .event:last-child { border-bottom: 0; }
            .event .event-detail { margin: 2px 0 0 36px; color: var(--ink2); }
            .event .thinking-btn { margin: 6px 0 0 36px; }
            .event .thinking-text { margin: 6px 0 0 36px; max-height: 320px; overflow: auto; }
            .approval { border: 1px solid #EEF0F3; border-radius: 12px; padding: 13px 14px; margin-top: 10px; background: #F9FAFB; }
            .card-b > .approval:first-child { margin-top: 0; }
            .approval p { margin: 6px 0; font-size: 12px; }
            .approval > :last-child { margin-bottom: 0; }
            .approval-state { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
            .tag { display: inline-block; background: var(--grays); color: #61666B; border: 0;
              border-radius: 6px; padding: 0 8px; font-size: 11px; line-height: 18px; white-space: nowrap; }
            .tag + .hint, td b + .hint { display: block; }
            .analysis { display: grid; gap: 16px; }
            .analysis-summary { margin: 0; padding: 12px 14px; border-left: 3px solid var(--brand); border-radius: 0 10px 10px 0;
              background: #F9FAFB; font-size: 12.5px; line-height: 1.7; }
            .analysis h3 { margin: 0 0 9px; font-size: 13.5px; font-weight: 600; color: var(--ink); }
            .analysis-kv { grid-template-columns: 150px minmax(0, 1fr); }
            .analysis section p { margin: 0; font-size: 12.5px; line-height: 1.7; }
            .analysis section ul, .analysis section ol { margin: 0; padding-left: 20px; font-size: 12.5px; line-height: 1.8; }
            .table-wrap { overflow-x: auto; }
            .card .table-wrap { padding: 0 22px; }
            .org-toggle { display: inline-flex; align-items: center; justify-content: center; width: 20px; height: 20px;
              padding: 0; margin-right: 2px; border: 0; border-radius: 5px; background: none; color: #81858C;
              font-size: 11px; line-height: 1; cursor: pointer; flex: none; }
            .org-toggle:hover { background: #EDF3FC; color: var(--brand); }
            .org-leaf { display: inline-block; width: 22px; flex: none; }
            .org-name { display: inline-flex; align-items: center; }
            .card-h .acts input[type=search] { width: 200px; height: 32px; padding: 4px 10px; border-radius: 8px; font-size: 12px; }
            .card-b input.org-filter { margin-bottom: 8px; }
            .grid > .grid-wide { grid-column: 1 / -1; }
            .grant-chips { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; min-height: 42px;
              padding: 7px 9px; border: 1px solid #D7DEEA; border-radius: 11px; background: #FFFFFF; }
            .grant-chips:empty::before { content: attr(data-empty); color: #9AA4B2; font-size: 12px; padding: 2px 4px; }
            .grant-chip { display: inline-flex; align-items: center; gap: 6px; padding: 3px 4px 3px 10px;
              border-radius: 999px; background: #EBEEF2; color: #0F1115; font-size: 12px; font-weight: 600; }
            .grant-chip-code { color: #81858C; font-size: 11px; font-weight: 500; }
            .grant-remove { border: 0; background: none; color: #61666B; cursor: pointer; font-size: 15px;
              line-height: 1; padding: 2px 4px; border-radius: 999px; }
            .grant-remove:hover { background: #EBEEF2; color: #C4382D; }
            .grant-add { position: relative; margin-top: 8px; }
            .grant-results { position: absolute; z-index: 20; left: 0; right: 0; top: calc(100% + 4px);
              max-height: 240px; overflow-y: auto; padding: 6px; background: #fff; border: 1px solid #E2E7F0;
              border-radius: 11px; box-shadow: 0 14px 32px rgba(15, 23, 42, .14); }
            .grant-result { display: flex; align-items: center; justify-content: space-between; gap: 10px;
              width: 100%; padding: 7px 9px; border: 0; border-radius: 8px; background: none; font: inherit;
              font-size: 12.5px; color: #2B2E33; text-align: left; cursor: pointer; }
            .grant-result:hover, .grant-result:focus { background: #F1F3F5; color: var(--brand-strong); outline: none; }
            .grant-result .hint { font-size: 11px; flex: none; }
            .grant-empty { padding: 8px 10px; color: #9AA4B2; font-size: 12px; }
            .grant-chips.inline { gap: 4px; min-height: 0; padding: 0; border: 0; background: none; }
            .grant-chip.plain { padding: 3px 8px; background: #F1F3F5; color: #61666B; font-weight: 500; }
            .task-id, .seq { font-family: var(--mono); font-weight: 600; color: #2B2E33; letter-spacing: 0; }
            .count { font-size: 12px; color: #81858C; font-weight: 400; }
            .link-btn { display: inline-flex; align-items: center; border: 0; background: none; color: var(--brand);
              font: inherit; font-size: 12.5px; font-weight: 500; padding: 4px 0; cursor: pointer; }
            .link-btn:hover { color: var(--brand-strong); text-decoration: underline; }
            .table-bottom { display: flex; align-items: center; justify-content: space-between; gap: 12px;
              color: #81858C; font-size: 12px; padding: 4px 0 2px; flex-wrap: wrap; }
            .pagination { display: flex; gap: 7px; align-items: center; }
            .page { display: inline-flex; align-items: center; justify-content: center; min-width: 32px; height: 32px;
              padding: 0 6px; border: 1px solid #E2E7F0; background: #fff; color: #81858C; border-radius: 8px;
              font-size: 12px; font-weight: 500; }
            .page:hover { border-color: #C3C9D2; color: var(--brand); }
            .page.on { background: var(--brandsoft); border-color: #D7DCE3; color: var(--brand-strong); font-weight: 600; }
            .page.off { opacity: .45; pointer-events: none; }
            .page.gap { border: 0; background: none; min-width: 18px; color: #9AA4B2; }
            .form3 { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 18px 24px; }
            .form-note { margin: 0; max-width: 620px; }
            label .hint { font-weight: 400; }
            .checkline label { margin: 0; font-weight: 400; color: inherit; font-size: 13px; cursor: pointer; }
            .form-foot { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-top: 18px; flex-wrap: wrap; }
            .form-foot .actions { margin-top: 0; }
            details.more { margin-top: 16px; padding-top: 4px; border-top: 1px dashed #E2E7F0; }
            details.more > summary { list-style: none; display: inline-flex; align-items: center; gap: 6px;
              color: var(--brand); font-size: 12.5px; font-weight: 500; padding: 9px 0; cursor: pointer; }
            details.more > summary::-webkit-details-marker { display: none; }
            details.more > summary:after { content: "⌄"; font-size: 12px; transition: transform .16s ease; }
            details.more[open] > summary:after { transform: rotate(180deg); }
            details.more > summary .lbl-close { display: none; }
            details.more[open] > summary .lbl-close { display: inline; }
            details.more[open] > summary .lbl-open { display: none; }
            details.more .form3 { margin: 4px 0 2px; }
            .analysis table td { vertical-align: top; }
            .analysis table th:last-child, .analysis table td:last-child { white-space: normal; }
            .evidence { margin-top: 5px; color: var(--ink3); font-size: 11.5px; line-height: 1.6; }
            .evidence q { color: var(--ink2); quotes: "「" "」"; }
            .muted { color: #81858C; font-weight: 400; }
            .meta, time, .sub-note, .remark { color: #81858C; font-size: 11.5px; font-weight: 400; line-height: 1.55; }
            .amount { font-weight: 600; font-variant-numeric: tabular-nums; letter-spacing: -.2px; color: #0F1115; }
            .amount.accent, .metric .v.accent { color: var(--brand-strong); }
            .score-line { display: flex; gap: 8px; flex-wrap: wrap; margin: 0 0 12px; }
            .score-line span { background: var(--grays); border-radius: 999px; padding: 3px 10px; font-size: 11.5px; color: var(--ink2); }
            .score-line .btn { margin-left: auto; }
            .coverage-bar { height: 6px; background: var(--grays); border-radius: 3px; overflow: hidden; margin: 0 0 12px; }
            .coverage-bar span { display: block; height: 100%; background: var(--brand); }
            pre { background: #F9FAFB; border: 1px solid #EEF0F3; border-radius: 10px; padding: 12px; overflow: auto;
              font-family: var(--mono); font-size: 11.5px; line-height: 1.55; color: #3A3D42; white-space: pre-wrap; word-break: break-word; }
            .inline-form { display: inline; }
            .metric-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 20px; margin-bottom: 22px; }
            .metric { background: transparent; border: 0; border-left: 2px solid #E2E7F0; border-radius: 0; padding: 2px 0 2px 14px;
              box-shadow: none; position: relative; overflow: hidden; }
            .metric .k { font-size: 11.5px; font-weight: 500; color: #81858C; letter-spacing: .1px; }
            .metric .v { font-size: 28px; font-weight: 600; letter-spacing: -.7px; margin: 4px 0 2px; color: #0F1115;
              font-variant-numeric: tabular-nums; line-height: 1.15; }
            .metric .d { font-size: 11.5px; font-weight: 400; color: #81858C; line-height: 1.5; }
            .tabs { display: inline-flex; gap: 4px; flex-wrap: wrap; margin: 0 0 16px; padding: 4px;
              background: #F1F3F5; border: 0; border-radius: 999px; box-shadow: none; }
            .card-h .tabs { margin: 0; }
            .tab { display: inline-flex; align-items: center; padding: 6px 14px; font-size: 12px; font-weight: 500;
              color: #81858C; border-radius: 999px; border-bottom: 0; margin-bottom: 0;
              transition: color .16s ease, background-color .16s ease, box-shadow .16s ease; }
            .tab:hover { color: #0F1115; background: #E2E7F0; }
            .tab.on { color: var(--brand-strong); background: #fff; font-weight: 600; box-shadow: 0 1px 3px rgba(15,17,21,.08); }
            .matrix-table td, .matrix-table th { text-align: center; }
            .matrix-table td:first-child, .matrix-table th:first-child { text-align: left; }
            .matrix-table td.n { font-variant-numeric: tabular-nums; }
            .matrix-table td.nz { color: var(--brand); font-weight: 600; background: #F9FAFB; }
            .form-row { display: flex; gap: 6px; align-items: center; flex-wrap: wrap; }
            .form-row select, .form-row input[type=text] { width: auto; min-width: 90px; padding: 3px 7px; font-size: 11.5px; }
            .stack > * + * { margin-top: 14px; }
            .filters { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 12px 16px; align-items: end; margin: 0 0 14px; }
            .filters .filter-actions { display: flex; gap: 8px; align-items: center; }
            .pager { display: flex; gap: 8px; align-items: center; flex-wrap: wrap; margin-top: 14px; }
            .pager .hint { margin: 0; }
            .audit-detail { margin: 0; max-height: 160px; }
            .audit-actor { display: inline-block; max-width: 180px; overflow: hidden; text-overflow: ellipsis;
              white-space: nowrap; vertical-align: bottom; color: var(--ink2); font-variant-numeric: tabular-nums; }
            /* 流程模板画布（轻量可视化编排：固定五阶段 + 员工启停/超时 + 锁定人工确认关卡） */
            .flow-template-bar { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; margin-bottom: 12px; }
            .flow-template-bar select { width: auto; min-width: 240px; padding: 6px 10px; font-size: 12.5px; }
            .flow-template-meta { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; margin: 0 0 10px; }
            .flow-template-grid { display: grid; grid-template-columns: minmax(0, 1.1fr) minmax(0, 1.9fr) 130px;
              gap: 10px 14px; margin-bottom: 12px; align-items: end; }
            .flow-template-grid label { margin-bottom: 4px; }
            .flow-template-grid input, .flow-template-grid textarea { font-size: 12.5px; }
            .flow-canvas { display: flex; align-items: stretch; gap: 8px; overflow-x: auto; padding: 14px 12px;
              border: 1px solid #E2E7F0; border-radius: 14px;
              background-color: #F9FAFB;
              background-image: radial-gradient(#E2E7F0 1px, transparent 1px); background-size: 14px 14px; }
            .flow-stage { flex: 1 1 0; min-width: 176px; display: flex; flex-direction: column; gap: 8px;
              background: rgba(255,255,255,.96); border: 1px solid #E2E7F0; border-radius: 14px; padding: 10px;
              box-shadow: 0 4px 14px rgba(15,23,42,.05); }
            .flow-stage-h { display: flex; align-items: baseline; gap: 6px; }
            .flow-stage-no { flex: none; width: 20px; height: 20px; border-radius: 999px; background: var(--brand);
              color: #fff; font-size: 11px; font-weight: 600; display: inline-flex; align-items: center;
              justify-content: center; }
            .flow-stage-h b { font-size: 12.5px; color: #2B2E33; }
            .flow-stage-h .hint { font-size: 10.5px; }
            .flow-emp { border: 1px solid #E2E7F0; border-radius: 10px; padding: 8px 8px 7px; background: #fff;
              transition: opacity .16s ease, background-color .16s ease, border-color .16s ease; }
            .flow-emp:has(input[type=checkbox]:not(:checked)) { opacity: .5; background: #F1F3F5;
              border-style: dashed; }
            .flow-emp-head { display: flex; align-items: flex-start; gap: 6px; margin: 0; font-size: 12px;
              font-weight: 600; color: #2B2E33; line-height: 1.35; cursor: pointer; }
            .flow-emp-head input[type=checkbox] { margin: 1px 0 0; flex: none; accent-color: var(--brand); }
            .flow-emp-head input[type=checkbox]:disabled { cursor: default; }
            .flow-emp-meta { display: flex; align-items: center; gap: 5px; flex-wrap: wrap; margin-top: 6px;
              font-size: 10.5px; color: #81858C; }
            .flow-emp-meta input[type=number] { width: 66px; padding: 3px 6px; font-size: 11.5px;
              border: 1px solid #E2E7F0; border-radius: 6px; margin: 0; }
            .flow-emp-fb { margin-top: 5px; font-size: 10.5px; color: #81858C; line-height: 1.45; }
            .flow-badge { display: inline-flex; align-items: center; font-size: 10px; font-weight: 500;
              border-radius: 999px; padding: 1px 7px; background: #EBEEF2; color: #3A3D42; }
            .flow-badge.req { background: #E4F7F0; color: #15966B; }
            .flow-badge.lock { background: #FFF4E6; color: #B26A00; }
            .flow-gate { border: 1px dashed #E0C368; background: #FFFBEB; border-radius: 10px; padding: 8px;
              font-size: 11.5px; color: #7A5B00; line-height: 1.4; }
            .flow-gate b { display: block; font-size: 12px; margin-bottom: 3px; }
            .flow-local { border: 1px dashed #C3C9D2; background: #F9FAFB; border-radius: 10px; padding: 8px;
              font-size: 11.5px; color: #61666B; line-height: 1.4; }
            .flow-arrow { flex: 0 0 16px; align-self: center; text-align: center; color: #9AA4B2;
              font-size: 16px; font-weight: 500; user-select: none; }
            .flow-template-actions { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; margin-top: 12px; }
            .flow-template-actions .hint { margin: 0; }
            /* 标书撰写：聊天式工作台 */
            .writing-chat { max-width: 1040px; margin: 0 auto; display: flex; flex-direction: column; gap: 12px; }
            .writing-chat-head { display: flex; align-items: center; gap: 12px; padding: 14px 18px;
              border: 1px solid #E2E7F0; border-radius: 18px; background: linear-gradient(120deg,#fff,#F9FAFB);
              box-shadow: var(--shadow); }
            .writing-chat-avatar { width: 42px; height: 42px; border-radius: 14px; flex: none;
              background: linear-gradient(135deg,#0F1115,#43454A); color: #fff; display: flex;
              align-items: center; justify-content: center; font-size: 13px; font-weight: 600;
              letter-spacing: .5px; box-shadow: 0 8px 18px rgba(15,17,21,.08); }
            .writing-chat-head .title { font-size: 14px; font-weight: 600; color: #0F1115; display: flex;
              align-items: center; gap: 8px; flex-wrap: wrap; }
            .writing-chat-head .status { display: inline-flex; align-items: center; gap: 5px; font-size: 11px;
              font-weight: 500; color: #81858C; }
            .writing-chat-head .status:before { content: ""; width: 7px; height: 7px; border-radius: 999px;
              background: #18B37A; box-shadow: 0 0 0 3px rgba(24,179,122,.12); }
            .writing-chat-head .head-sub { margin-top: 3px; font-size: 12px; color: #81858C; }
            .writing-chat-head .head-right { margin-left: auto; display: flex; align-items: center; gap: 8px; }
            .writing-pick { position: relative; }
            .writing-pick summary { list-style: none; cursor: pointer; display: inline-flex; align-items: center;
              gap: 6px; border: 1px solid #E2E7F0; background: #fff; border-radius: 999px; padding: 7px 12px;
              font-size: 12px; font-weight: 500; color: #61666B; user-select: none; }
            .writing-pick summary::-webkit-details-marker { display: none; }
            .writing-pick summary:hover { border-color: #C3C9D2; color: var(--ink); }
            .writing-pick-body { position: absolute; right: 0; top: calc(100% + 8px); width: min(340px, 82vw);
              padding: 12px; border: 1px solid #E2E7F0; border-radius: 14px; background: #fff;
              box-shadow: 0 14px 34px rgba(15,17,21,.12); z-index: 30; }
            .writing-pick-body .filters { grid-template-columns: 1fr; margin: 0; }
            .writing-pick-body .filter-actions .btn { width: 100%; }
            .writing-chat-stream { display: flex; flex-direction: column; gap: 14px; padding: 18px 20px;
              border: 1px solid #E2E7F0; border-radius: 20px; background: var(--card);
              box-shadow: var(--shadow); min-height: 360px; }
            .writing-msg { display: flex; align-items: flex-start; gap: 10px; max-width: 94%; }
            .writing-msg.user { align-self: flex-end; flex-direction: row-reverse; max-width: 82%; }
            .writing-msg .avatar { width: 30px; height: 30px; border-radius: 10px; flex: none;
              background: #EBEEF2; color: #3A3D42; display: flex; align-items: center; justify-content: center;
              font-size: 11px; font-weight: 600; }
            .writing-msg .bubble { flex: 1; min-width: 0; padding: 12px 14px; border: 1px solid #E2E7F0;
              border-radius: 6px 16px 16px 16px; background: #F9FAFB; color: #3A3D42; font-size: 13px;
              line-height: 1.7; }
            .writing-msg.user .bubble { background: #EBEEF2; border-color: #E2E7F0; color: #0F1115;
              border-radius: 16px 6px 16px 16px; }
            .writing-msg .bubble p { margin: 0 0 8px; }
            .writing-msg .bubble p:last-child { margin-bottom: 0; }
            .writing-msg .bubble .banner { margin: 0; }
            .writing-tool { display: flex; align-items: center; gap: 8px; margin: 7px 0; padding: 7px 10px;
              border: 1px solid #E2E7F0; border-radius: 11px; background: #fff; font-size: 12px; color: #61666B; }
            .writing-tool .ico { width: 18px; height: 18px; border-radius: 999px; flex: none; display: inline-flex;
              align-items: center; justify-content: center; font-size: 10px; font-weight: 600; }
            .writing-tool.done .ico { background: #E4F7F0; color: #15966B; }
            .writing-tool.todo .ico { background: #FFF4E6; color: #B26A00; }
            .writing-tool b { color: #2B2E33; font-weight: 600; }
            .writing-tool .st { margin-left: auto; font-size: 11px; color: #81858C; white-space: nowrap; }
            .writing-stats { display: flex; flex-wrap: wrap; gap: 8px; margin: 10px 0; }
            .writing-stat { display: inline-flex; align-items: baseline; gap: 4px; padding: 5px 10px;
              border: 1px solid #E2E7F0; border-radius: 999px; background: #fff; font-size: 11.5px; color: #81858C; }
            .writing-stat b { font-size: 13px; color: #0F1115; font-variant-numeric: tabular-nums; }
            .writing-quick { display: flex; flex-wrap: wrap; gap: 8px; margin: 8px 0 2px; }
            .writing-quick .btn { border-radius: 999px; padding: 6px 12px; font-size: 12px; background: #fff; }
            .writing-fold { margin: 0; }
            .writing-fold > summary { cursor: pointer; font-size: 12.5px; font-weight: 600; color: #3A3D42;
              padding: 2px 0; user-select: none; }
            .writing-fold > summary:hover { color: var(--brand); }
            .writing-fold > .card { margin-top: 10px; }
            .writing-chat .card { border: 0; box-shadow: none; background: transparent; border-radius: 0; }
            .writing-chat .card-h { padding: 0 0 8px; }
            .writing-chat .card-h h2 { font-size: 14px; }
            .writing-chat .card-b { padding: 0; }
            .writing-chat .metric-grid { grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 10px; margin-bottom: 10px; }
            .writing-chat .metric { padding: 10px 12px; border-radius: 12px; box-shadow: none;
              border: 1px solid #E2E7F0; background: #fff; }
            .writing-chat .card-b[style] { border-top-color: #E2E7F0 !important; }
            .writing-quickbar { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; padding: 0 4px 8px; }
            .writing-quickbar:empty { display: none; }
            .writing-quickbar .btn { border-radius: 999px; padding: 6px 12px; font-size: 12px;
              box-shadow: 0 4px 12px rgba(15,17,21,.06); }
            .writing-composer-wrap { position: sticky; bottom: 12px; z-index: 20; }
            .writing-composer { display: flex; align-items: flex-end; gap: 10px; padding: 10px 12px;
              border: 1px solid #E2E7F0; border-radius: 18px; background: rgba(255,255,255,.97);
              box-shadow: 0 10px 28px rgba(15,17,21,.10); backdrop-filter: blur(8px); }
            .writing-composer textarea { flex: 1; min-height: 44px; max-height: 150px; resize: vertical;
              border-radius: 13px; background: #F9FAFB; margin: 0; }
            .writing-composer .btn { height: 44px; padding-left: 20px; padding-right: 20px; border-radius: 13px; }
            .writing-composer-hint { margin: 6px 4px 0; font-size: 11.5px; color: #81858C; }
            .writing-composer.is-disabled { background: #F9FAFB; }
            .writing-composer.is-disabled textarea { background: #F1F3F5; color: #81858C; cursor: not-allowed; }
            .writing-composer.is-disabled .btn { opacity: .45; box-shadow: none; cursor: not-allowed; }
            /* 采购方三阶段 AI 工作台 */
            .stage-tabs { margin-bottom: 8px; }
            .sub-tabs { display: flex; margin: 0 0 16px; background: transparent; padding: 0; gap: 6px; }
            .sub-tabs .tab { border: 1px solid var(--line); background: var(--card); color: var(--ink2); }
            .sub-tabs .tab:hover { border-color: #C3C9D2; color: var(--ink); background: var(--card); }
            .sub-tabs .tab.on { background: var(--brand); color: #fff; border-color: var(--brand); }
            .stage-rail { display: flex; gap: 10px; align-items: stretch; margin: 0 0 18px; }
            .stage-step { flex: 1 1 0; min-width: 0; display: flex; gap: 10px; align-items: flex-start;
              padding: 11px 13px; border: 1px solid var(--line); border-radius: 14px; background: var(--card);
              transition: border-color .16s ease, box-shadow .16s ease, transform .16s ease; }
            .stage-step:hover { border-color: #C3C9D2; transform: translateY(-1px); }
            .stage-step.on { border-color: var(--brand); box-shadow: 0 6px 18px rgba(15,17,21,.08); }
            .stage-step-no { flex: none; width: 24px; height: 24px; border-radius: 999px; background: var(--brandsoft);
              color: var(--ink); display: inline-flex; align-items: center; justify-content: center;
              font-size: 11.5px; font-weight: 600; }
            .stage-step.on .stage-step-no { background: var(--brand); color: #fff; }
            .stage-step-tx { min-width: 0; display: flex; flex-direction: column; gap: 1px; }
            .stage-step-tx b { font-size: 12.5px; color: var(--ink); }
            .stage-step-tx span { font-size: 11px; color: var(--ink3); line-height: 1.45; }
            .stage-grid { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 14px; margin-bottom: 20px; align-items: stretch; }
            .stage-card { display: flex; flex-direction: column; gap: 12px; padding: 16px; min-width: 0;
              border: 1px solid var(--line); border-radius: 16px; background: var(--card); box-shadow: var(--shadow); }
            .stage-head { display: flex; align-items: flex-start; gap: 9px; flex-wrap: wrap; }
            .stage-no { flex: none; width: 28px; height: 28px; border-radius: 999px; background: var(--brand);
              color: #fff; display: inline-flex; align-items: center; justify-content: center;
              font-size: 12px; font-weight: 600; }
            .stage-title { flex: 1 1 140px; min-width: 0; }
            .stage-title h2 { margin: 0; font-size: 15px; color: var(--ink); line-height: 1.35; }
            .stage-title p { margin: 3px 0 0; font-size: 11.5px; color: var(--ink3); line-height: 1.5; }
            .stage-ai { border: 1px solid var(--line2); background: #F9FAFB; border-radius: 12px;
              padding: 10px 12px; font-size: 12px; color: var(--ink2); line-height: 1.6; }
            .stage-ai .banner { margin: 0 0 8px; padding: 8px 10px; font-size: 11.5px; }
            .stage-ai .banner b { margin-right: 4px; }
            .stage-ai-h { font-size: 10.5px; font-weight: 600; letter-spacing: .5px; color: var(--ink3); margin-bottom: 6px; }
            .stage-ai p { margin: 0 0 6px; }
            .stage-ai p:last-child { margin-bottom: 0; }
            .stage-note { font-size: 11px; color: var(--ink3); line-height: 1.6; margin: 6px 0 0; }
            .stage-ai .tag, .stage-note .tag { margin: 0 4px 4px 0; }
            .stage-mini-list { display: flex; flex-direction: column; gap: 5px; margin: 6px 0; }
            .stage-mini { font-size: 11.5px; color: var(--ink2); line-height: 1.5; }
            .stage-kpis { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px 12px; }
            .stage-kpi { border-left: 2px solid var(--line); padding: 1px 0 1px 9px; min-width: 0; }
            .stage-kpi .k { font-size: 10.5px; color: var(--ink3); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
            .stage-kpi .v { font-size: 17px; font-weight: 600; line-height: 1.3; color: var(--ink); font-variant-numeric: tabular-nums; }
            .stage-kpi .d { font-size: 10.5px; color: var(--ink3); line-height: 1.4; }
            .stage-acts { display: flex; flex-wrap: wrap; gap: 6px 8px; align-items: center; }
            .stage-acts .hint { font-size: 11px; margin: 0; }
            .stage-links { margin-top: auto; padding-top: 10px; border-top: 1px solid var(--line2);
              display: flex; flex-wrap: wrap; gap: 6px 12px; font-size: 12px; }
            .stage-links a { color: var(--ink2); font-weight: 500; }
            .stage-links a:hover { color: var(--ink); text-decoration: underline; }
            .stage-signal-list { display: flex; flex-direction: column; gap: 8px; }
            .stage-signal { border: 1px solid var(--line); border-radius: 12px; padding: 10px 12px; background: var(--card); }
            .stage-signal-h { display: flex; align-items: center; gap: 5px; flex-wrap: wrap; font-size: 12px; margin-bottom: 5px; }
            .stage-signal p { margin: 0 0 5px; font-size: 12px; color: var(--ink2); line-height: 1.55; }
            .stage-signal .evidence { margin: 5px 0; }
            @media (max-width: 1080px) {
              .stage-grid { grid-template-columns: 1fr; }
              .stage-rail { flex-direction: column; }
            }
            @media (max-width: 640px) {
              .stage-tabs, .sub-tabs { display: flex; overflow-x: auto; flex-wrap: nowrap; }
              .stage-tabs .tab, .sub-tabs .tab { flex: none; }
              .stage-grid { gap: 10px; }
              .stage-card { padding: 13px; }
            }
            @media (prefers-color-scheme: dark) {
              .writing-chat-head, .writing-chat-stream { background: #fff; }
            }
            @media (max-width: 640px) {
              .writing-chat-head { align-items: flex-start; flex-wrap: wrap; padding: 12px 14px; }
              .writing-chat-head .head-right { margin-left: 0; width: 100%; justify-content: flex-end; }
              .writing-chat-stream { padding: 14px 12px; border-radius: 16px; }
              .writing-msg, .writing-msg.user { max-width: 100%; }
              .writing-tool .st { white-space: normal; text-align: right; }
              .writing-chat .metric-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
              .writing-composer { padding: 8px; }
              .writing-composer .btn { padding-left: 14px; padding-right: 14px; }
            }
            @media (max-width: 1080px) {
              .flow-template-grid { grid-template-columns: 1fr; }
              .flow-canvas { flex-direction: column; overflow-x: visible; }
              .flow-stage { min-width: 0; }
              .flow-arrow { transform: rotate(90deg); }
            }
            @media (max-height: 780px) {
              .sb-bottom .cityline { display: none; }
            }
            @media (max-width: 1080px) {
              .grid { grid-template-columns: minmax(0, 1fr); }
              .form3 { grid-template-columns: repeat(2, minmax(0, 1fr)); }
              .metric-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
              .filters { grid-template-columns: repeat(2, minmax(0, 1fr)); }
            }
            @media (max-width: 920px) {
              .app { flex-direction: column; height: auto; min-height: 100vh; overflow: visible; }
              .sb { width: 100%; flex: 0 0 auto; flex-direction: row; align-items: center; padding: 0;
                border-right: 0; border-bottom: 1px solid var(--line); overflow: hidden; }
              .sb:after { display: none; }
              .sb-brand { padding: 8px 12px; gap: 8px; margin: 0; }
              .sb-brand span { display: none; }
              .logo { width: 34px; height: 34px; flex-basis: 34px; border-radius: 10px; font-size: 12px; }
              .sb-brand b { font-size: 17px; }
              .new-task, .sb-proj, .sb-bottom, .nav-label { display: none; }
              .sb nav { display: flex; align-items: center; gap: 2px; padding: 0 8px; overflow-x: auto; }
              .nav-item { white-space: nowrap; padding: 7px 10px; margin: 0; }
              .main { overflow: visible; min-height: 0; }
              .topbar { position: sticky; top: 0; z-index: 30; height: 50px; flex: 0 0 50px; padding: 0 12px;
                background: var(--bg); }
              .viewport { overflow: visible; padding: 14px 14px 84px; }
              .page-head { flex-direction: column; }
              .page-head .right { margin-left: 0; }
              .hero { min-height: 140px; padding: 20px; }
              .hero h1 { font-size: 25px; }
              .hero .sub { font-size: 13px; max-width: 66%; }
              .hero-art { transform: scale(.72); transform-origin: right center; right: -10px; }
              .ask-panel { left: 8px; right: 8px; width: auto; bottom: 74px; height: min(620px, calc(100dvh - 110px)); }
              .ask-fab { right: 14px; bottom: 14px; padding: 10px 16px; }
              .table-wrap > table { min-width: 760px; }
            }
            @media (max-width: 640px) {
              .filters { grid-template-columns: 1fr; }
              .form3 { grid-template-columns: 1fr; }
              .tb-right > .pillbtn:first-child { display: none; }
              .crumb { font-size: 11.5px; }
              .page-head h1 { font-size: 17px; }
              .viewport { padding: 12px 10px 84px; }
              .card-h { padding-left: 14px; padding-right: 14px; }
              .card-b { padding: 12px 14px; }
              .card .table-wrap { padding: 0 8px; }
              .metric .v { font-size: 22px; }
              table { font-size: 11.5px; }
              th, td { padding: 8px 10px; }
              .hero-art { opacity: .5; }
              .form-foot { align-items: flex-start; flex-direction: column; }
              .form-foot .actions { width: 100%; }
              .form-foot .actions .btn { flex: 1; }
            }

            /* —— dsh web 风格：中性底色、黑白主色、统一圆角与阴影 —— */
            .sb { background: #F9FAFB; border-right: 1px solid var(--line); }
            .sb:after { display: none; }
            .logo { background: #0F1115; border-radius: 12px; box-shadow: none; }
            .sb-brand b { color: #0F1115; }
            .sb-brand span { color: #9AA4B2; }
            .new-task { background: var(--brand); border-radius: 10px; box-shadow: none; transition: background-color .16s ease; }
            .new-task:hover { background: var(--brand-strong); transform: none; box-shadow: none; }
            .sb-proj .lbl, .nav-label { color: #9AA4B2; }
            .proj-btn { background: #fff; border-color: var(--line); border-radius: 10px; color: var(--ink); }
            .role { color: #81858C; }
            .nav-item { color: #61666B; border-radius: 10px; }
            .nav-item:hover { background: rgba(15,17,21,.05); color: var(--ink); }
            .nav-item.on { background: #EBEEF2; color: var(--ink); box-shadow: none; }
            .cityline { display: none; }
            .sb-foot { border-top-color: var(--line); color: #9AA4B2; }
            .crumb b { color: var(--ink); }
            .tb-user b { color: #3A3D42; }
            .pillbtn { border-color: var(--line); border-radius: 8px; background: #fff; color: #61666B; }
            .pillbtn:hover { border-color: #D7DEEA; color: var(--ink); background: #F9FAFB; }
            .pillbtn .dot { background: #22C55E; box-shadow: 0 0 0 3px rgba(34,197,94,.16); }
            .avatar { background: #F1F3F5; color: var(--ink); border-color: #fff; box-shadow: 0 0 0 1px var(--line); }
            .page-head h1 { color: var(--ink); }
            .page-head .sub { color: #61666B; }
            .hero { background: #fff; border: 1px solid var(--line); border-radius: 20px; box-shadow: var(--shadow); min-height: 128px; }
            .hero:before, .hero-art { display: none; }
            .hero h1 { color: var(--ink); font-size: 26px; }
            .hero .sub { color: #61666B; }
            .card { border-color: var(--line); border-radius: 16px; box-shadow: var(--shadow); }
            .card-h h2 { color: var(--ink); }
            .card-h h2:before { background: #D7DCE3; }
            input[type=text], input[type=password], input[type=search], input[type=file], input[type=date], input[type=url], select, textarea { border-color: #D7DEEA; background: #fff; border-radius: 8px; }
            input[type=text]:hover, input[type=password]:hover, input[type=search]:hover, input[type=date]:hover, select:hover, textarea:hover { border-color: #C3CBD8; }
            input[type=text]:focus, input[type=password]:focus, input[type=search]:focus, input[type=date]:focus, input[type=url]:focus, select:focus, textarea:focus { border-color: var(--ink); background: #fff; box-shadow: var(--ring); }
            label { color: #3A3D42; }
            .btn { border-color: var(--line); border-radius: 9px; color: #3A3D42; background: #fff; }
            .btn:hover { border-color: #C3CBD8; color: var(--ink); background: #F9FAFB; }
            .btn.primary { background: var(--ink); border-color: var(--ink); color: #fff; box-shadow: none; font-weight: 600; }
            .btn.primary:hover { background: var(--brand-strong); border-color: var(--brand-strong); color: #fff; }
            .btn.ghost { color: var(--accent); }
            .btn.ghost:hover { background: var(--brandsoft); color: var(--accent); }
            .btn.danger { color: #D13B55; border-color: #F3CFD6; }
            .btn.danger:hover { background: #FEF2F2; }
            .btn.secondary { background: #F9FAFB; border-color: var(--line); color: #3A3D42; }
            .btn.secondary:hover { background: #F1F3F5; border-color: #D7DEEA; color: var(--ink); }
            .link-btn { color: var(--accent); }
            .link-btn:hover { color: #2F5FCB; }
            details.more > summary, .writing-fold > summary:hover { color: var(--accent); }
            td a:hover { color: var(--accent); }
            th { background: #F9FAFB; color: #81858C; border-radius: 8px 0 0 8px; }
            th:last-child { border-radius: 0 8px 8px 0; }
            td { border-bottom-color: #EEF0F3; color: #3A3D42; }
            tbody tr:hover { background: #F9FAFB; }
            td a { color: var(--ink); }
            .badge.run { background: #EBEEF2; color: #3A3D42; }
            .badge.ok { background: #E6F7EE; color: #178A4C; }
            .badge.bad { background: #FEF2F2; color: #D13B55; }
            .msg.error, .banner.bad { background: var(--redsoft); color: #A2263B; }
            .msg.ok, .banner.ok { background: var(--tealsoft); color: #146C3E; }
            .msg.warn, .banner.warn { background: var(--ambersoft); color: #8A5B0A; }
            .banner.info { background: #F1F3F5; color: #3A3D42; }
            .tabs { background: #F1F3F5; }
            .tab { color: #61666B; }
            .tab:hover { color: var(--ink); background: #E6E9EE; }
            .tab.on { color: var(--ink); background: #fff; box-shadow: 0 1px 2px rgba(15,17,21,.08); }
            .page.on { background: #EBEEF2; border-color: #D7DCE3; color: var(--ink); }
            .page:hover { border-color: #C3CBD8; color: var(--ink); }
            .flow-canvas { background-color: #F9FAFB; background-image: radial-gradient(#DDE1E7 1px, transparent 1px); border-color: var(--line); }
            .flow-stage { border-color: var(--line); box-shadow: var(--shadow); }
            .flow-badge { background: #EBEEF2; color: #3A3D42; }
            .writing-chat-head { background: #fff; border-color: var(--line); border-radius: 16px; }
            .writing-chat-avatar { background: #0F1115; box-shadow: none; }
            .writing-chat-stream { border-color: var(--line); border-radius: 16px; background: var(--card); }
            .writing-msg .avatar { background: #F1F3F5; color: var(--ink); }
            .writing-msg .bubble { background: #F9FAFB; border-color: var(--line); color: #3A3D42; }
            .writing-msg.user .bubble { background: #EBEEF2; border-color: #E2E7F0; color: var(--ink); }
            .writing-composer { border-color: var(--line); box-shadow: 0 8px 24px rgba(15,17,21,.10); }
            .writing-composer textarea { background: #F9FAFB; }
            .writing-quickbar .btn { box-shadow: none; }
            .ask-fab { border-color: var(--line); color: var(--ink); box-shadow: 0 8px 24px rgba(15,17,21,.12); }
            .ask-fab:hover { border-color: #C3CBD8; background: #F9FAFB; color: var(--ink); box-shadow: 0 10px 28px rgba(15,17,21,.14); }
            .ask-fab svg { color: var(--ink); }
            .ask-panel { border-color: var(--line); box-shadow: 0 24px 60px rgba(15,17,21,.16); }
            .ask-hd { border-bottom-color: var(--line); }
            .ask-body { background: #F9FAFB; }
            .ask-sug:hover { border-color: #C3CBD8; color: var(--ink); background: #F9FAFB; }
            .ask-cap { background: #F1F3F5; color: #61666B; border-color: #E2E7F0; }
            .ask-cap.on { background: #0F1115; color: #fff; border-color: #0F1115; }
            .ask-send { box-shadow: none; }
            .ask-msg.user .ask-bub { background: #EBEEF2; border-color: #E2E7F0; color: var(--ink); }
            .ask-action { background: #F1F3F5; border-color: #E2E7F0; color: var(--ink); }
            .ask-action:hover { background: #EBEEF2; border-color: #D7DCE3; color: var(--ink); }
            .ask-in textarea { background: #F9FAFB; }
            .grant-chip { background: #EBEEF2; color: #0F1115; }
            .grant-chip-code { color: #81858C; }
            .grant-remove { color: #61666B; }
            .grant-remove:hover { background: #E2E7F0; color: #D13B55; }
            .grant-result:hover, .grant-result:focus { background: #F1F3F5; color: var(--ink); }
            .metric .v, .amount { color: var(--ink); }
            .flow-stage-no, .hr-scene.on .hr-scene-no, .hr-flow-step.active .hr-flow-no { background: var(--ink); }
            details.more { border-top-color: var(--line); }
            """;

    private final TaskService tasks;
    private final TaskPersistence persistence;
    private final TaskLiveHub liveHub;
    private final ApprovalService approvals;
    private final ObjectMapper mapper;
    private final DocumentTextExtractor extractor;
    private final ModelProviderStore modelProviders;
    private final ModelProviderTester modelProviderTester;
    private final DataCredentialStore dataCredentials;
    private final OrgRepository orgs;
    private final UserAdminService userAdmin;
    private final BidEvalFlowService bidFlows;
    private final BidProjectRepository bidProjects;
    private final BidDocumentRepository bidDocuments;

    public WorkbenchController(
            TaskService tasks,
            TaskPersistence persistence,
            TaskLiveHub liveHub,
            ApprovalService approvals,
            ObjectMapper mapper,
            DocumentTextExtractor extractor,
            ModelProviderStore modelProviders,
            ModelProviderTester modelProviderTester,
            DataCredentialStore dataCredentials,
            OrgRepository orgs,
            UserAdminService userAdmin,
            BidEvalFlowService bidFlows,
            BidProjectRepository bidProjects,
            BidDocumentRepository bidDocuments) {
        this.tasks = tasks;
        this.persistence = persistence;
        this.liveHub = liveHub;
        this.approvals = approvals;
        this.mapper = mapper;
        this.extractor = extractor;
        this.modelProviders = modelProviders;
        this.modelProviderTester = modelProviderTester;
        this.dataCredentials = dataCredentials;
        this.orgs = orgs;
        this.userAdmin = userAdmin;
        this.bidFlows = bidFlows;
        this.bidProjects = bidProjects;
        this.bidDocuments = bidDocuments;
    }

    @GetMapping({"/", "/workbench/tasks"})
    public ResponseEntity<String> index(
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "size", required = false) Integer size,
            @RequestParam(value = "state", required = false) String state,
            @RequestParam(value = "projectId", required = false) String projectId,
            @RequestParam(value = "documentId", required = false) String documentId,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken csrfToken, Model model) {
        int pageNo = page == null ? 1 : page;
        int pageSize = size == null ? DEFAULT_PAGE_SIZE : size;
        String stateFilter = trimToNull(state);
        String projectFilter = "ADMIN".equals(user.role()) ? trimToNull(projectId) : null;
        TaskPage taskPage;
        String queryError = null;
        try {
            TaskListRequest request = TaskQueryParser.parse(
                    pageNo,
                    pageSize,
                    stateGroup(stateFilter),
                    projectFilter,
                    null,
                    null,
                    null);
            taskPage = tasks.list(request, user);
        } catch (TaskQueryParser.InvalidQueryException e) {
            queryError = e.getMessage();
            taskPage = new TaskPage(List.of(), 1, clampSize(pageSize), 0, false);
        } catch (AccessDeniedException e) {
            queryError = message(e);
            taskPage = new TaskPage(List.of(), 1, clampSize(pageSize), 0, false);
        }
        String scopeLabel = null;
        if (projectFilter != null) {
            String projectName = bidProjects.findName(user.tenantId(), projectFilter).orElse(projectFilter);
            scopeLabel = projectName + "（" + projectFilter + "）";
        }
        String html = page(shell(user, csrfToken, "tasks", "任务看板", """
                <section class="hero">
                  <div class="hero-body">
                    <h1>任务看板</h1>
                    <p class="sub">把复杂的工作，变成清晰的任务，让团队协作更高效。</p>
                  </div>
                  <div class="hero-art" aria-hidden="true">
                    <div class="orbit"></div>
                    <div class="clipboard">
                      <div class="clip-line"></div>
                      <div class="clip-line"></div>
                      <div class="clip-line"></div>
                    </div>
                    <div class="cube"></div>
                  </div>
                </section>
                __BANNERS__
                __QUERY_ERROR__
                <div class="stack">
                  __SUBMIT_CARD__
                  <section class="card">
                    <div class="card-h">
                      <h2>任务列表</h2><span class="hint count">共 __TOTAL__ 条</span>
                      <div class="acts">__TABS__<a class="link-btn" href="__REFRESH__">刷新</a></div>
                    </div>
                    <div class="card-b">__FILTERS__</div>
                    <div class="table-wrap">
                      <table>
                        <thead><tr><th>任务名称</th><th>项目 / 任务域</th><th>类型</th><th>状态</th><th>创建人</th><th>创建时间</th><th>操作</th></tr></thead>
                        <tbody>__TASK_ROWS__</tbody>
                      </table>
                    </div>
                    <div class="card-b">__PAGER__</div>
                  </section>
                </div>
                """, projectFilter, scopeLabel),
                values(
                        "__BANNERS__", banners(model),
                        "__QUERY_ERROR__", errorBanner(queryError),
                        "__SUBMIT_CARD__", submitCard(user, csrfToken, trimToNull(documentId), projectFilter),
                        "__TOTAL__", String.valueOf(taskPage.total()),
                        "__TABS__", taskTabs(stateFilter, taskPage.size(), projectFilter),
                        "__REFRESH__", boardUrl(taskPage.page(), taskPage.size(), stateFilter, projectFilter),
                        "__FILTERS__", taskFilters(user, taskPage.size(), projectFilter),
                        "__TASK_ROWS__", taskRows(taskPage.items()),
                        "__PAGER__", taskPager(taskPage, stateFilter, projectFilter)));
        return html(html);
    }

    @GetMapping("/workbench/approvals")
    public ResponseEntity<String> approvalsPage(
            @RequestParam(value = "limit", required = false) Integer limit,
            @RequestParam(value = "cursor", required = false) String cursor,
            @RequestParam(value = "projectId", required = false) String projectId,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken csrfToken, Model model) {
        if (!"APPROVER".equals(user.role()) && !"ADMIN".equals(user.role())) {
            return html(errorPage("无权限", "当前角色无权限查看审批待办：仅审批人与管理员可用。", user, csrfToken),
                    HttpServletResponse.SC_FORBIDDEN);
        }
        if ("APPROVER".equals(user.role()) && user.projectId() == null) {
            return html(errorPage("无权限", "账号未绑定项目，不能查看审批待办。", user, csrfToken),
                    HttpServletResponse.SC_FORBIDDEN);
        }
        int pageSize = clampSize(limit == null ? 20 : limit);
        String projectFilter = "ADMIN".equals(user.role()) ? trimToNull(projectId) : null;
        String cursorValue = trimToNull(cursor);
        String queryError = null;
        String gatewayError = null;
        List<Map<String, Object>> items = List.of();
        boolean hasMore = false;
        String nextCursor = null;
        try {
            ApprovalQuery query = ApprovalQueryParser.parse(pageSize, projectFilter, cursorValue, user);
            Map<String, Object> result = approvals.list(query, user);
            items = approvalItems(result);
            hasMore = Boolean.TRUE.equals(result.get("hasMore"));
            nextCursor = result.get("nextCursor") == null ? null : String.valueOf(result.get("nextCursor"));
        } catch (ApprovalQueryParser.InvalidQueryException e) {
            queryError = e.getMessage();
        } catch (AccessDeniedException e) {
            return html(errorPage("无权限", message(e), user, csrfToken), HttpServletResponse.SC_FORBIDDEN);
        } catch (RestClientException e) {
            gatewayError = "网关暂不可用，审批待办暂时无法加载，请稍后重试。";
        }
        String html = page(shell(user, csrfToken, "approvals", "审批待办", """
                <div class="page-head">
                  <div>
                    <h1>审批待办</h1>
                    <p class="sub">审批人仅查看本人项目且非本人创建的任务；管理员可查看本租户全部项目。点击任务进入详情完成审批。</p>
                  </div>
                  <div class="right"><a class="btn" href="/workbench/approvals">刷新</a></div>
                </div>
                __BANNERS__
                __QUERY_ERROR__
                __GATEWAY_ERROR__
                <section class="card">
                  <div class="card-h"><h2>待审批任务</h2><span class="hint">按申请时间倒序</span></div>
                  <div class="card-b">__FILTERS__</div>
                  <div class="table-wrap">
                    <table>
                      <thead><tr><th>任务</th><th>项目</th><th>工具 / 级别</th><th>申请原因</th><th>申请时间</th><th>已等待</th><th>操作</th></tr></thead>
                      <tbody>__APPROVAL_ROWS__</tbody>
                    </table>
                  </div>
                  <div class="card-b">__PAGER__</div>
                </section>
                """),
                values(
                        "__BANNERS__", banners(model),
                        "__QUERY_ERROR__", errorBanner(queryError),
                        "__GATEWAY_ERROR__", gatewayError == null ? "" : errorBanner(gatewayError),
                        "__FILTERS__", approvalFilters(user, pageSize, projectFilter),
                        "__APPROVAL_ROWS__", approvalRows(items),
                        "__PAGER__", approvalPager(cursorValue, hasMore, nextCursor, pageSize, projectFilter)));
        return html(html);
    }

    @GetMapping("/workbench/audit")
    public ResponseEntity<String> auditPage(
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "size", required = false) Integer size,
            @RequestParam(value = "actor", required = false) String actor,
            @RequestParam(value = "action", required = false) String action,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken csrfToken, Model model) {
        if (!"ADMIN".equals(user.role())) {
            return html(errorPage("无权限", "审计日志仅管理员可查看。", user, csrfToken),
                    HttpServletResponse.SC_FORBIDDEN);
        }
        int pageNo = page == null ? 1 : page;
        int pageSize = clampSize(size == null ? 20 : size);
        String actorFilter = trimToNull(actor);
        String actionFilter = trimToNull(action);
        String fromFilter = trimToNull(from);
        String toFilter = trimToNull(to);
        AuditPage auditPage;
        String queryError = null;
        String loadError = null;
        try {
            AuditQuery query = AuditQueryParser.parse(
                    pageNo, pageSize, actorFilter, actionFilter, null, fromFilter, toFilter, user);
            auditPage = persistence.queryAudit(query);
        } catch (AuditQueryParser.InvalidQueryException e) {
            queryError = e.getMessage();
            auditPage = new AuditPage(List.of(), 1, pageSize, 0);
        } catch (DataAccessException e) {
            loadError = "审计日志暂时无法加载，请稍后重试。";
            auditPage = new AuditPage(List.of(), 1, pageSize, 0);
        }
        String html = page(shell(user, csrfToken, "audit", "审计日志", """
                <div class="page-head">
                  <div>
                    <h1>审计日志</h1>
                    <p class="sub">仅管理员可查看本租户审计日志，只读；支持按操作者、动作与日期筛选。</p>
                  </div>
                  <div class="right"><a class="btn" href="/workbench/audit">刷新</a></div>
                </div>
                __BANNERS__
                __QUERY_ERROR__
                __LOAD_ERROR__
                <section class="card">
                  <div class="card-h"><h2>审计记录</h2><span class="hint">敏感字段已脱敏</span></div>
                  <div class="card-b">__FILTERS__</div>
                  <div class="table-wrap">
                    <table>
                      <thead><tr><th>时间</th><th>操作者</th><th>动作</th><th>对象</th><th>详情</th></tr></thead>
                      <tbody>__AUDIT_ROWS__</tbody>
                    </table>
                  </div>
                  <div class="card-b">__PAGER__</div>
                </section>
                """),
                values(
                        "__BANNERS__", banners(model),
                        "__QUERY_ERROR__", errorBanner(queryError),
                        "__LOAD_ERROR__", loadError == null ? "" : errorBanner(loadError),
                        "__FILTERS__", auditFilters(actorFilter, actionFilter, fromFilter, toFilter, auditPage.size()),
                        "__AUDIT_ROWS__", auditRows(auditPage.items()),
                        "__PAGER__", auditPager(auditPage, actorFilter, actionFilter, fromFilter, toFilter)));
        return html(html);
    }


    @GetMapping("/workbench/settings/flow-templates")
    public ResponseEntity<String> flowTemplatesPage(
            @RequestParam(value = "templateId", required = false) String templateId,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken csrfToken, Model model) {
        if (!"ADMIN".equals(user.role())) {
            return html(errorPage("无权限", "流程模板仅管理员可维护。", user, csrfToken),
                    HttpServletResponse.SC_FORBIDDEN);
        }
        List<Map<String, Object>> templates = new ArrayList<>();
        String loadError = null;
        try {
            Map<String, Object> response = bidFlows.listTemplates(user);
            templates = tplList(response == null ? null : response.get("templates"));
        } catch (RuntimeException e) {
            loadError = "流程模板加载失败：" + message(e);
        }
        String chosen = trimToNull(templateId);
        boolean exists = false;
        for (Map<String, Object> row : templates) {
            if (chosen != null && chosen.equals(str(row.get("templateId")))) {
                exists = true;
                break;
            }
        }
        if (!exists) {
            chosen = templates.isEmpty() ? null : str(templates.get(0).get("templateId"));
        }
        Map<String, Object> selected = null;
        if (chosen != null) {
            try {
                selected = bidFlows.getTemplate(user, chosen);
            } catch (RuntimeException ignored) {
                // 模板加载失败时回退列表项
            }
            if (selected == null) {
                for (Map<String, Object> row : templates) {
                    if (chosen.equals(str(row.get("templateId")))) {
                        selected = row;
                        break;
                    }
                }
            }
        }
        String body = """
                <div class="page-head">
                  <div>
                    <h1>流程模板</h1>
                    <p class="sub">管理端维护评标流程模板：固定五阶段骨架，可启停数字员工、设置单步超时与评分项上限；人工确认评分表关卡锁定不可关闭。保存后供招标工作台发起评标流程选用，已创建流程使用创建时快照、不受模板后续修改影响。</p>
                  </div>
                  <div class="right"><a class="btn secondary" href="/workbench/bid/workflow">前往招标工作台</a></div>
                </div>
                __BANNERS__
                __LOAD_ERROR__
                __CANVAS__
                __TEMPLATE_LIST__
                """;
        String html = page(shell(user, csrfToken, "flow-templates", "流程模板", body),
                values(
                        "__BANNERS__", banners(model),
                        "__LOAD_ERROR__", loadError == null ? "" : errorBanner(loadError),
                        "__CANVAS__", selected == null ? "<div class=\"empty\">暂无可用流程模板。</div>"
                                : flowTemplateCanvas(templates, selected),
                        "__TEMPLATE_LIST__", flowTemplateList(templates,
                                selected == null ? null : str(selected.get("templateId")))));
        html = html
                .replace("__CSRF_PARAM__", esc(csrfToken.getParameterName()))
                .replace("__CSRF_TOKEN__", esc(csrfToken.getToken()));
        return html(html);
    }

    @PostMapping("/workbench/settings/flow-templates")
    public String saveFlowTemplate(@RequestParam Map<String, String> form,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        String templateId = trimToNull(form.get("templateId"));
        String back = templateId == null ? ""
                : "?templateId=" + UriUtils.encodeQueryParam(templateId, StandardCharsets.UTF_8);
        if (!"ADMIN".equals(user.role())) {
            redirect.addFlashAttribute("error", "流程模板仅管理员可维护。");
            return "redirect:/workbench/settings/flow-templates" + back;
        }
        try {
            String name = trimToNull(form.get("name"));
            String description = trimToNull(form.get("description"));
            Integer maxItems = null;
            String maxText = trimToNull(form.get("maxItems"));
            if (maxText != null) {
                try {
                    maxItems = Integer.valueOf(maxText);
                } catch (NumberFormatException e) {
                    throw BidEvalFlowException.badRequest("FLOW_TEMPLATE_INVALID", "评分项上限须为 1-30 的整数");
                }
            }
            List<StepInput> steps = new ArrayList<>();
            for (Map<String, Object> emp : BidEvalFlowDefinition.employeeDefinitions()) {
                String profile = str(emp.get("agentProfile"));
                boolean required = Boolean.TRUE.equals(emp.get("required"));
                boolean enabled = required || form.containsKey("enabled_" + profile);
                Integer timeout = null;
                String timeoutText = trimToNull(form.get("timeout_" + profile));
                if (timeoutText != null) {
                    try {
                        timeout = Integer.valueOf(timeoutText);
                    } catch (NumberFormatException e) {
                        throw BidEvalFlowException.badRequest("FLOW_TEMPLATE_INVALID",
                                "「" + str(emp.get("label")) + "」单步超时须为 5-1800 的整数");
                    }
                }
                steps.add(new StepInput(profile, enabled, timeout));
            }
            Map<String, Object> saved = bidFlows.saveTemplate(user,
                    new SaveTemplateRequest(templateId, name, description, maxItems, steps));
            String savedId = saved == null ? null : str(saved.get("templateId"));
            redirect.addFlashAttribute("notice", "流程模板已保存：" + (saved == null ? ""
                    : str(saved.get("name"))) + (templateId == null ? "（新自定义模板）" : ""));
            return "redirect:/workbench/settings/flow-templates?templateId="
                    + UriUtils.encodeQueryParam(savedId == null ? "" : savedId, StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            redirect.addFlashAttribute("error", message(e));
            return "redirect:/workbench/settings/flow-templates" + back;
        }
    }

    private static String flowTemplateCanvas(List<Map<String, Object>> templates, Map<String, Object> tpl) {
        String templateId = str(tpl.get("templateId"));
        boolean builtIn = Boolean.TRUE.equals(tpl.get("builtIn")) || "default".equals(templateId);
        String name = str(tpl.get("name"));
        String description = str(tpl.get("description"));
        int maxItems = tplNum(tpl.get("maxItems"));
        if (maxItems <= 0) {
            maxItems = 10;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("<section class=\"card\" id=\"flow-template-canvas\"><div class=\"card-h\"><h2>流程模板画布</h2>")
                .append("<span class=\"hint\">固定五阶段骨架：可启停数字员工、设置单步超时与评分项上限；人工确认评分表关卡锁定不可关闭。</span>")
                .append("<div class=\"acts\"><span class=\"badge ").append(builtIn ? "muted" : "run").append("\">")
                .append(builtIn ? "内置默认" : "自定义模板").append("</span></div></div><div class=\"card-b\">");

        sb.append("<form class=\"flow-template-bar\" method=\"get\" action=\"/workbench/settings/flow-templates\">")
                .append("<label for=\"flow-template-select\" style=\"margin:0;font-size:12px\">切换模板</label>")
                .append("<select id=\"flow-template-select\" name=\"templateId\">");
        for (Map<String, Object> row : templates) {
            String id = str(row.get("templateId"));
            boolean rowBuiltIn = Boolean.TRUE.equals(row.get("builtIn")) || "default".equals(id);
            sb.append("<option value=\"").append(esc(id)).append("\"")
                    .append(id.equals(templateId) ? " selected" : "").append(">")
                    .append(esc(str(row.get("name"))))
                    .append(rowBuiltIn ? "（内置）" : "")
                    .append("</option>");
        }
        String updatedBy = trimToNull(str(tpl.get("updatedByName")));
        String updatedAt = trimToNull(str(tpl.get("updatedAt")));
        sb.append("</select><button class=\"btn secondary small\" type=\"submit\">切换模板</button>")
                .append("<span class=\"hint\">模板 ID：").append(esc(templateId));
        if (!builtIn && (updatedBy != null || updatedAt != null)) {
            sb.append(" · 最近更新：").append(esc(updatedBy == null ? "—" : updatedBy)).append(" ")
                    .append(esc(updatedAt == null ? "" : updatedAt));
        }
        sb.append("</span></form>");

        sb.append("<form method=\"post\" action=\"/workbench/settings/flow-templates\" id=\"flow-template-form\">")
                .append("<input type=\"hidden\" name=\"__CSRF_PARAM__\" value=\"__CSRF_TOKEN__\">")
                .append("<input type=\"hidden\" name=\"templateId\" value=\"")
                .append(esc(builtIn ? "" : templateId)).append("\">");
        String editableName = builtIn ? name + "（副本）" : name;
        sb.append("<div class=\"flow-template-grid\">")
                .append("<div><label for=\"flow-tpl-name\">模板名称</label>")
                .append("<input id=\"flow-tpl-name\" type=\"text\" name=\"name\" maxlength=\"120\" value=\"")
                .append(esc(editableName)).append("\"></div>")
                .append("<div><label for=\"flow-tpl-desc\">模板说明</label>")
                .append("<input id=\"flow-tpl-desc\" type=\"text\" name=\"description\" maxlength=\"500\" value=\"")
                .append(esc(description)).append("\"></div>")
                .append("<div><label for=\"flow-tpl-max\">评分项上限</label>")
                .append("<input id=\"flow-tpl-max\" type=\"number\" name=\"maxItems\" min=\"1\" max=\"30\" value=\"")
                .append(maxItems).append("\"></div></div>");

        Map<String, Map<String, Object>> stepByProfile = new LinkedHashMap<>();
        for (Map<String, Object> step : tplList(tpl.get("steps"))) {
            stepByProfile.put(str(step.get("agentProfile")), step);
        }
        Map<String, Object> humanGate = tplMap(tpl.get("humanGate"));
        List<Map<String, Object>> stageDefs = tplList(BidEvalFlowDefinition.definition().get("stages"));
        sb.append("<div class=\"flow-canvas\">");
        int stageNo = 0;
        for (Map<String, Object> stage : stageDefs) {
            if (stageNo > 0) {
                sb.append("<div class=\"flow-arrow\" aria-hidden=\"true\">→</div>");
            }
            stageNo++;
            String stageKey = str(stage.get("key"));
            sb.append("<div class=\"flow-stage\" data-stage=\"").append(esc(stageKey)).append("\">")
                    .append("<div class=\"flow-stage-h\"><span class=\"flow-stage-no\">").append(stageNo).append("</span>")
                    .append("<b>").append(esc(str(stage.get("label")))).append("</b></div>");
            List<?> profiles = stage.get("employees") instanceof List<?> l ? l : List.of();
            for (Object po : profiles) {
                String profile = str(po);
                Map<String, Object> step = stepByProfile.get(profile);
                if (step == null) {
                    continue;
                }
                boolean required = Boolean.TRUE.equals(step.get("required"));
                boolean enabled = required || Boolean.TRUE.equals(step.get("enabled"));
                int timeout = tplNum(step.get("timeoutSeconds"));
                if (timeout <= 0) {
                    timeout = 300;
                }
                int timeoutMin = tplNum(step.get("timeoutMin"));
                int timeoutMax = tplNum(step.get("timeoutMax"));
                sb.append("<div class=\"flow-emp\" data-profile=\"").append(esc(profile)).append("\">")
                        .append("<label class=\"flow-emp-head\">");
                if (required) {
                    sb.append("<span class=\"flow-badge req\">必选</span>");
                } else {
                    sb.append("<input type=\"checkbox\" name=\"enabled_").append(esc(profile))
                            .append("\" value=\"true\"").append(enabled ? " checked" : "").append(">");
                }
                sb.append("<span>").append(esc(str(step.get("label")))).append("</span></label>");
                sb.append("<div class=\"flow-emp-meta\"><span>单步超时</span><input type=\"number\" name=\"timeout_")
                        .append(esc(profile)).append("\" min=\"").append(timeoutMin > 0 ? timeoutMin : 5)
                        .append("\" max=\"").append(timeoutMax > 0 ? timeoutMax : 1800)
                        .append("\" value=\"").append(timeout).append("\">")
                        .append("<span>秒</span>")
                        .append(required ? "<span class=\"flow-badge req\">核心必选</span>" : "")
                        .append("</div>");
                sb.append("<div class=\"flow-emp-fb\">").append(esc(str(step.get("fallback")))).append("</div>")
                        .append("</div>");
            }
            if (BidEvalFlowDefinition.STAGE_TENDER.equals(stageKey)) {
                String gateNote = trimToNull(str(humanGate.get("note")));
                Object gateStatus = humanGate.get("status");
                sb.append("<div class=\"flow-gate locked\"><b><span class=\"flow-badge lock\">锁定</span> 人工确认评分表</b>")
                        .append("状态：").append(esc(gateStatus == null ? BidEvalFlow.AWAITING_RUBRIC : str(gateStatus)))
                        .append(" · 合规关卡不可关闭")
                        .append(gateNote == null ? "" : "<div class=\"flow-emp-fb\">" + esc(gateNote) + "</div>")
                        .append("</div>");
            }
            if (BidEvalFlowDefinition.STAGE_REPORT.equals(stageKey)) {
                sb.append("<div class=\"flow-local\"><b>评标报告汇总</b><div class=\"flow-emp-fb\">本地聚合评分与待复核项，不调用数字员工</div></div>");
            }
            sb.append("</div>");
        }
        sb.append("</div>");
        sb.append("<div class=\"flow-template-actions\">")
                .append("<button class=\"btn primary\" type=\"submit\">")
                .append(builtIn ? "保存为自定义模板" : "保存模板修改").append("</button>")
                .append("<span class=\"hint\">").append(builtIn
                        ? "内置默认模板不可直接修改；保存后生成新的自定义模板。"
                        : "修改仅影响之后用该模板新建的流程，已创建流程使用创建时快照。")
                .append("</span></div></form>")
                .append("<p class=\"hint\">模板按租户保存，仅管理员可维护；停用数字员工时流程引擎使用本地兜底或转人工复核，核心员工“评分项逐项判分”不可停用。</p>")
                .append("</div></section>");
        return sb.toString();
    }

    private static String flowTemplateList(List<Map<String, Object>> templates, String selectedId) {
        if (templates.isEmpty()) {
            return "";
        }
        StringBuilder rows = new StringBuilder();
        for (Map<String, Object> row : templates) {
            String id = str(row.get("templateId"));
            boolean builtIn = Boolean.TRUE.equals(row.get("builtIn")) || "default".equals(id);
            List<Map<String, Object>> steps = tplList(row.get("steps"));
            int enabled = 0;
            for (Map<String, Object> step : steps) {
                if (Boolean.TRUE.equals(step.get("enabled"))) {
                    enabled++;
                }
            }
            String updated = trimToNull(str(row.get("updatedAt")));
            String updatedBy = trimToNull(str(row.get("updatedByName")));
            String updatedText = updated == null ? "—"
                    : (updatedBy == null ? "" : updatedBy + " · ") + updated;
            rows.append("<tr><td><b>").append(esc(str(row.get("name")))).append("</b>")
                    .append("<div class=\"hint\">").append(esc(id)).append("</div></td>")
                    .append("<td><span class=\"badge ").append(builtIn ? "muted" : "run").append("\">")
                    .append(builtIn ? "内置默认" : "自定义").append("</span></td>")
                    .append("<td>").append(tplNum(row.get("maxItems"))).append("</td>")
                    .append("<td>").append(enabled).append(" / ").append(steps.size()).append("</td>")
                    .append("<td>").append(esc(updatedText)).append("</td>")
                    .append("<td><a class=\"link-btn\" href=\"/workbench/settings/flow-templates?templateId=")
                    .append(UriUtils.encodeQueryParam(id, StandardCharsets.UTF_8)).append("\">")
                    .append(id.equals(selectedId) ? "当前查看" : (builtIn ? "查看 / 另存" : "编辑"))
                    .append("</a></td></tr>");
        }
        return "<section class=\"card\"><div class=\"card-h\"><h2>模板清单</h2><span class=\"hint\">共 "
                + templates.size() + " 个（内置模板固定置顶，自定义模板按更新时间倒序）</span></div>"
                + "<div class=\"table-wrap\"><table><thead><tr><th>模板</th><th>类型</th><th>评分项上限</th>"
                + "<th>启用员工</th><th>最近更新</th><th>操作</th></tr></thead><tbody>"
                + rows + "</tbody></table></div></section>";
    }

    private static Map<String, Object> tplMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                out.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            return out;
        }
        return Map.of();
    }

    private static List<Map<String, Object>> tplList(Object value) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?>) {
                    out.add(tplMap(item));
                }
            }
        }
        return out;
    }

    private static int tplNum(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(str(value).trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    @GetMapping("/workbench/settings/models")
    public ResponseEntity<String> modelSettingsPage() {
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create("/models"))
                .build();
    }

    @PostMapping("/workbench/settings/models")
    public String saveModelProvider(@RequestParam Map<String, String> form,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        return "redirect:/models";
    }

    @PostMapping("/workbench/settings/data-credential")
    public String saveDataCredential(@RequestParam Map<String, String> form,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        return "redirect:/models";
    }

    @GetMapping("/workbench/settings/orgs")
    public ResponseEntity<String> orgSettingsPage(
            @RequestParam(value = "edit", required = false) String edit,
            @RequestParam(value = "dataOrg", required = false) String dataOrg,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken csrfToken, Model model) {
        if (!"ADMIN".equals(user.role())) {
            return html(errorPage("无权限", "组织机构仅管理员可维护。", user, csrfToken),
                    HttpServletResponse.SC_FORBIDDEN);
        }
        List<Org> list = List.of();
        String loadError = null;
        try {
            orgs.ensureRoot(user.tenantId());
            list = orgs.list(user.tenantId());
        } catch (RuntimeException e) {
            loadError = "组织加载失败：" + message(e);
        }
        Org editing = null;
        String editId = trimToNull(edit);
        if (editId != null) {
            for (Org org : list) {
                if (org.orgId().equals(editId)) {
                    editing = org;
                    break;
                }
            }
        }
        String dataOrgId = trimToNull(dataOrg);
        Map<String, Object> dataCredential = null;
        String dataCredentialError = null;
        if (dataOrgId != null) {
            try {
                dataCredential = dataCredentials.orgView(user.tenantId(), dataOrgId).orElse(null);
            } catch (RuntimeException e) {
                dataCredentialError = "组织数据配置加载失败：" + message(e);
            }
        }
        boolean dataHasToken = dataCredential != null
                && Boolean.TRUE.equals(dataCredential.get("hasToken"));
        String dataTokenHint = dataHasToken
                ? "已保存 " + str(dataCredential.get("tokenSuffix")) + "，留空保持不变"
                : "未配置时回退企业级令牌；首次配置必须填写组织只读令牌";
        String dataMeta = dataOrgId == null
                ? "在上方选择组织后可单独维护该组织的数仓凭据。"
                : dataCredential == null
                        ? "该组织未单独配置，数据查询回退到企业级数仓令牌。"
                        : "当前企业：" + str(dataCredential.get("companyName"))
                                + " · 更新 " + str(dataCredential.get("updatedBy"))
                                + " · " + str(dataCredential.get("updatedAt"));
        String parentField;
        if (editing == null) {
            parentField = """
                    <div>
                      <label for="orgParent">上级组织</label>
                      <input class="org-filter" type="search" data-org-filter="orgParent"
                        placeholder="输入名称或编码筛选" aria-label="筛选上级组织">
                      <select id="orgParent" name="parentId">__PARENT_OPTIONS__</select>
                    </div>
                    """;
        } else if (editing.parentId() == null) {
            parentField = """
                    <div>
                      <label>上级组织</label>
                      <input type="text" value="根组织（无上级）" disabled>
                      <input type="hidden" name="parentId" value="">
                    </div>
                    """;
        } else {
            parentField = """
                    <div>
                      <label for="orgParent">上级组织</label>
                      <input class="org-filter" type="search" data-org-filter="orgParent"
                        placeholder="输入名称或编码筛选" aria-label="筛选上级组织">
                      <select id="orgParent" name="parentId">__PARENT_OPTIONS__</select>
                    </div>
                    """;
        }
        String codeField = editing == null
                ? """
                  <div>
                    <label for="orgCode">组织编码</label>
                    <input id="orgCode" name="code" type="text" placeholder="如 TSDZ" required>
                  </div>
                  """
                : """
                  <div>
                    <label>组织编码</label>
                    <input type="text" value="__ORG_CODE__" disabled>
                  </div>
                  """;
        String statusField = editing == null ? "" : """
                <div>
                  <label for="orgStatus">状态</label>
                  <select id="orgStatus" name="status">
                    <option value="ACTIVE" __ORG_STATUS_ACTIVE__>启用</option>
                    <option value="DISABLED" __ORG_STATUS_DISABLED__>停用</option>
                  </select>
                </div>
                """;
        List<Map<String, Object>> orgCredentials = configuredOrgCredentials(user.tenantId(), list);
        String html = page(shell(user, csrfToken, "orgs", "组织机构", """
                <div class="page-head">
                  <div>
                    <h1>组织机构</h1>
                    <p class="sub">数据可见范围按组织树判定：上级组织可查看本级及全部下级组织的数据；例外授权在用户管理里按人追加。租户仍是企业边界，历史数据统一归属根组织。</p>
                  </div>
                </div>
                __BANNERS__
                __LOAD_ERROR__
                <div class="stack">
                  <section class="card">
                    <div class="card-h"><h2>__ORG_FORM_TITLE__</h2><span class="hint">组织编码创建后不可修改</span></div>
                    <div class="card-b">
                      <form method="post" action="__ORG_FORM_ACTION__">
                        <input type="hidden" name="__CSRF_PARAM__" value="__CSRF_TOKEN__">
                        <div class="grid">
                          __PARENT_FIELD__
                          __CODE_FIELD__
                          <div>
                            <label for="orgName">组织名称</label>
                            <input id="orgName" name="name" type="text" value="__ORG_NAME__"
                              placeholder="如 盾石信息" required>
                          </div>
                          <div>
                            <label for="orgSort">排序号</label>
                            <input id="orgSort" name="sortNo" type="number" min="0" max="9999" value="__ORG_SORT__">
                          </div>
                          __STATUS_FIELD__
                        </div>
                        <div class="actions">
                          <button class="btn primary" type="submit">__ORG_FORM_SUBMIT__</button>
                          __CANCEL_EDIT__
                        </div>
                      </form>
                      <p class="hint">用户只能看到所属组织及下级组织的数据；上级组织名称调整不影响下级归属。</p>
                    </div>
                  </section>
                  <section class="card">
                    <div class="card-h"><h2>组织树</h2><span class="hint">共 __ORG_COUNT__ 个组织 · 点箭头展开/收起</span>
                      <div class="acts">
                        <input type="search" id="org-tree-search" placeholder="搜索组织名称或编码" aria-label="搜索组织">
                        <button class="btn secondary small" type="button" id="org-expand-all">展开全部</button>
                        <button class="btn secondary small" type="button" id="org-collapse-all">折叠全部</button>
                      </div>
                    </div>
                    <div class="table-wrap">
                      <table data-org-tree>
                        <thead><tr><th>组织</th><th>编码</th><th>层级</th><th>用户数</th><th>状态</th><th>创建日期</th><th>操作</th></tr></thead>
                        <tbody>__ORG_ROWS__</tbody>
                      </table>
                    </div>
                  </section>
                  <section class="card">
                    <div class="card-h"><h2>组织数仓凭据</h2><span class="hint">组织 → 数仓企业只读令牌（加密入库，未配置回退企业级）</span></div>
                    <div class="card-b">
                      __DATA_CRED_ERROR__
                      <form method="post" action="/workbench/settings/orgs/data-credential">
                        <input type="hidden" name="__CSRF_PARAM__" value="__CSRF_TOKEN__">
                        <div class="grid">
                          <div>
                            <label for="credOrg">组织</label>
                            <input class="org-filter" type="search" data-org-filter="credOrg"
                              placeholder="输入名称或编码筛选" aria-label="筛选组织">
                            <select id="credOrg" name="orgId" required>__CRED_ORG_OPTIONS__</select>
                          </div>
                          <div>
                            <label for="credCompany">企业名称（数仓采购单位全称）</label>
                            <input id="credCompany" name="companyName" type="text" value="__DATA_COMPANY__"
                              placeholder="如 唐山市盾石信息技术有限公司" required>
                          </div>
                          <div>
                            <label for="credCode">企业编码（可选）</label>
                            <input id="credCode" name="companyCode" type="text" value="__DATA_CODE__">
                          </div>
                          <div>
                            <label for="credToken">组织只读令牌</label>
                            <input id="credToken" name="token" type="password" value=""
                              autocomplete="new-password" placeholder="__DATA_TOKEN_HINT__">
                          </div>
                          <div>
                            <label for="credBaseUrl">数仓 MCP 地址（可选）</label>
                            <input id="credBaseUrl" name="baseUrl" type="text" value="__DATA_BASE_URL__"
                              placeholder="默认使用企业级或全局数仓地址">
                          </div>
                          <div>
                            <label class="check"><input type="checkbox" name="enabled" __DATA_ENABLED__> 启用该组织的数仓访问</label>
                            <label class="check"><input type="checkbox" name="clearToken"> 清除已保存的令牌</label>
                          </div>
                        </div>
                        <div class="actions">
                          <button class="btn primary" type="submit">保存组织数据配置</button>
                        </div>
                      </form>
                      <p class="hint">__DATA_META__</p>
                    </div>
                  </section>
                  <section class="card">
                    <div class="card-h"><h2>已配置的组织凭据</h2><span class="hint">共 __CRED_COUNT__ 个组织</span></div>
                    <div class="table-wrap">
                      <table>
                        <thead><tr><th>组织</th><th>数仓企业</th><th>令牌</th><th>状态</th><th>更新时间</th><th>操作</th></tr></thead>
                        <tbody>__CRED_ROWS__</tbody>
                      </table>
                    </div>
                  </section>
                </div>
                <script src="/workbench-org.js" defer></script>
                """),
                values(
                        "__BANNERS__", banners(model),
                        "__LOAD_ERROR__", loadError == null ? "" : errorBanner(loadError),
                        "__ORG_FORM_TITLE__", editing == null ? "新增组织" : "编辑组织",
                        "__ORG_FORM_ACTION__", editing == null
                                ? "/workbench/settings/orgs"
                                : "/workbench/settings/orgs/" + esc(editing.orgId()),
                        "__ORG_FORM_SUBMIT__", editing == null ? "创建组织" : "保存修改",
                        "__PARENT_FIELD__", parentField.replace("__PARENT_OPTIONS__",
                                orgParentOptions(list, editing == null ? null : editing.orgId(),
                                        editing == null
                                                ? (list.isEmpty() ? null : list.get(0).orgId())
                                                : editing.parentId())),
                        "__CODE_FIELD__", codeField.replace("__ORG_CODE__",
                                editing == null ? "" : esc(editing.code())),
                        "__ORG_NAME__", editing == null ? "" : esc(editing.name()),
                        "__ORG_SORT__", editing == null ? "0" : String.valueOf(editing.sortNo()),
                        "__STATUS_FIELD__", statusField
                                .replace("__ORG_STATUS_ACTIVE__", editing != null && editing.active()
                                        ? "selected" : "")
                                .replace("__ORG_STATUS_DISABLED__", editing != null && !editing.active()
                                        ? "selected" : ""),
                        "__CANCEL_EDIT__", editing == null ? ""
                                : "<a class=\"btn secondary small\" href=\"/workbench/settings/orgs\">取消编辑</a>",
                        "__ORG_COUNT__", String.valueOf(list.size()),
                        "__ORG_ROWS__", orgRows(user.tenantId(), list),
                        "__CRED_ORG_OPTIONS__", orgOptions(list, dataOrgId),
                        "__DATA_CRED_ERROR__", dataCredentialError == null
                                ? "" : errorBanner(dataCredentialError),
                        "__DATA_COMPANY__", esc(dataCredential == null
                                ? dataCredentials.defaultCompanyName()
                                : str(dataCredential.get("companyName"))),
                        "__DATA_CODE__", esc(dataCredential == null ? "" : str(dataCredential.get("companyCode"))),
                        "__DATA_BASE_URL__", esc(dataCredential == null ? "" : str(dataCredential.get("baseUrl"))),
                        "__DATA_TOKEN_HINT__", esc(dataTokenHint),
                        "__DATA_ENABLED__", dataCredential == null
                                || Boolean.TRUE.equals(dataCredential.get("enabled")) ? "checked" : "",
                        "__DATA_META__", esc(dataMeta),
                        "__CRED_COUNT__", String.valueOf(orgCredentials.size()),
                        "__CRED_ROWS__", orgCredentialRows(orgCredentials)));
        html = html
                .replace("__CSRF_PARAM__", esc(csrfToken.getParameterName()))
                .replace("__CSRF_TOKEN__", esc(csrfToken.getToken()));
        return html(html);
    }

    @PostMapping("/workbench/settings/orgs")
    public String createOrg(@RequestParam Map<String, String> form,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        if (!"ADMIN".equals(user.role())) {
            redirect.addFlashAttribute("error", "组织机构仅管理员可维护。");
            return "redirect:/workbench/tasks";
        }
        try {
            String name = requiredText(form.get("name"), "组织名称", 128);
            String code = requiredText(form.get("code"), "组织编码", 64);
            Org created = orgs.create(user.tenantId(), trimToNull(form.get("parentId")), code, name,
                    parseSort(form.get("sortNo")));
            audit(user, "ORG_CREATED", created.orgId(), Map.of(
                    "name", created.name(), "code", created.code(),
                    "parentId", created.parentId() == null ? "" : created.parentId()));
            redirect.addFlashAttribute("notice", "已创建组织 " + created.name());
        } catch (OrgException e) {
            redirect.addFlashAttribute("error", e.getMessage());
        } catch (DataAccessException e) {
            redirect.addFlashAttribute("error", "组织写入失败，请确认编码未重复");
        }
        return "redirect:/workbench/settings/orgs";
    }

    @PostMapping("/workbench/settings/orgs/{orgId}")
    public String updateOrg(@PathVariable String orgId, @RequestParam Map<String, String> form,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        if (!"ADMIN".equals(user.role())) {
            redirect.addFlashAttribute("error", "组织机构仅管理员可维护。");
            return "redirect:/workbench/tasks";
        }
        try {
            String name = requiredText(form.get("name"), "组织名称", 128);
            String status = trimToNull(form.get("status"));
            orgs.update(user.tenantId(), orgId, trimToNull(form.get("parentId")), name,
                    parseSort(form.get("sortNo")), status == null ? "ACTIVE" : status.toUpperCase());
            audit(user, "ORG_UPDATED", orgId, Map.of("name", name, "status", status == null ? "ACTIVE" : status));
            redirect.addFlashAttribute("notice", "已保存组织 " + name);
        } catch (OrgException e) {
            redirect.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:/workbench/settings/orgs" + editQuery("edit", orgId);
    }

    @PostMapping("/workbench/settings/orgs/{orgId}/delete")
    public String deleteOrg(@PathVariable String orgId,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        if (!"ADMIN".equals(user.role())) {
            redirect.addFlashAttribute("error", "组织机构仅管理员可维护。");
            return "redirect:/workbench/tasks";
        }
        try {
            orgs.delete(user.tenantId(), orgId);
            audit(user, "ORG_DELETED", orgId, Map.of());
            redirect.addFlashAttribute("notice", "已删除组织");
        } catch (OrgException e) {
            redirect.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:/workbench/settings/orgs";
    }

    @PostMapping("/workbench/settings/orgs/data-credential")
    public String saveOrgDataCredential(@RequestParam Map<String, String> form,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        if (!"ADMIN".equals(user.role())) {
            redirect.addFlashAttribute("error", "组织数据配置仅管理员可维护。");
            return "redirect:/workbench/tasks";
        }
        String orgId = trimToNull(form.get("orgId"));
        try {
            if (orgId == null) {
                throw new OrgException("请选择组织");
            }
            orgs.find(user.tenantId(), orgId).orElseThrow(() -> new OrgException("组织不存在"));
            Map<String, Object> view = dataCredentials.saveOrg(user.tenantId(), orgId, user.userId(),
                    new DataCredentialStore.SaveRequest(
                            form.get("companyName"),
                            trimToNull(form.get("companyCode")),
                            trimToNull(form.get("token")),
                            trimToNull(form.get("baseUrl")),
                            form.containsKey("clearToken"),
                            form.containsKey("enabled")));
            audit(user, "ORG_DATA_CREDENTIAL_SAVED", orgId, Map.of(
                    "companyName", String.valueOf(view.get("companyName")),
                    "hasToken", Boolean.TRUE.equals(view.get("hasToken")),
                    "enabled", Boolean.TRUE.equals(view.get("enabled"))));
            redirect.addFlashAttribute("notice", "已保存组织数据配置：" + view.get("companyName"));
        } catch (OrgException | DataCredentialException e) {
            redirect.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:/workbench/settings/orgs" + editQuery("dataOrg", orgId);
    }

    @GetMapping("/workbench/settings/users")
    public ResponseEntity<String> userSettingsPage(
            @RequestParam(value = "edit", required = false) String edit,
            @AuthenticationPrincipal PilotUserPrincipal user, CsrfToken csrfToken, Model model) {
        if (!"ADMIN".equals(user.role())) {
            return html(errorPage("无权限", "用户管理仅管理员可维护。", user, csrfToken),
                    HttpServletResponse.SC_FORBIDDEN);
        }
        List<Org> list = List.of();
        List<UserAdminService.UserView> rows = List.of();
        List<BidProjectSummary> projectList = List.of();
        String loadError = null;
        try {
            orgs.ensureRoot(user.tenantId());
            list = orgs.list(user.tenantId());
            rows = userAdmin.list(user.tenantId());
            List<BidProjectSummary> loaded = bidProjects.listSummaries(user.tenantId(), 200);
            projectList = loaded == null ? List.of() : loaded;
        } catch (RuntimeException e) {
            loadError = "用户加载失败：" + message(e);
        }
        UserAdminService.UserView editing = null;
        String editId = trimToNull(edit);
        if (editId != null) {
            for (UserAdminService.UserView row : rows) {
                if (row.userId().equals(editId)) {
                    editing = row;
                    break;
                }
            }
        }
        String defaultOrg = editing != null ? editing.orgId()
                : (user.orgId() != null ? user.orgId() : (list.isEmpty() ? null : list.get(0).orgId()));
        String editCard;
        if (editing == null) {
            editCard = """
                    <p class="hint">选择表格中的“编辑”可为用户调整角色、组织、状态、重置口令或追加例外授权。</p>
                    """;
        } else {
            editCard = """
                    <form method="post" action="/workbench/settings/users/__EDIT_USER_ID__">
                      <input type="hidden" name="__CSRF_PARAM__" value="__CSRF_TOKEN__">
                      <div class="grid">
                        <div>
                          <label>用户名</label>
                          <input type="text" value="__EDIT_USERNAME__" disabled>
                        </div>
                        <div>
                          <label for="editDisplay">显示名称</label>
                          <input id="editDisplay" name="displayName" type="text" value="__EDIT_DISPLAY__" required>
                        </div>
                        <div>
                          <label for="editRole">角色</label>
                          <select id="editRole" name="role">__ROLE_OPTIONS__</select>
                        </div>
                        <div>
                          <label for="editOrg">所属组织</label>
                          <input class="org-filter" type="search" data-org-filter="editOrg"
                            placeholder="输入名称或编码筛选" aria-label="筛选所属组织">
                          <select id="editOrg" name="orgId" required>__ORG_OPTIONS__</select>
                        </div>
                        <div>
                          <label for="editStatus">状态</label>
                          <select id="editStatus" name="status">
                            <option value="ACTIVE" __USER_ACTIVE__>启用</option>
                            <option value="DISABLED" __USER_DISABLED__>停用</option>
                          </select>
                        </div>
                        <div>
                          <label for="editProject">绑定投标项目 <span class="hint">供应商角色必填</span></label>
                          <select id="editProject" name="projectId">__PROJECT_OPTIONS__</select>
                        </div>
                        <div>
                          <label for="editPassword">重置口令 <span class="hint">可选</span></label>
                          <input id="editPassword" name="newPassword" type="password" value=""
                            autocomplete="new-password" placeholder="留空保持不变，至少 10 位">
                        </div>
                        <div class="grid-wide">
                          <label for="grantSearch">例外授权 <span class="hint">默认可见所属组织及下级；这里追加其他可见组织，标签内可直接移除</span></label>
                          <div class="grant-chips" id="grantChips" data-empty="暂无例外授权">__GRANT_CHIPS__</div>
                          <div class="grant-add">
                            <input type="search" id="grantSearch" placeholder="搜索组织名称或编码，点击结果添加" autocomplete="off" aria-label="搜索要追加授权的组织">
                            <div class="grant-results" id="grantResults" role="listbox" aria-label="组织搜索结果" hidden></div>
                          </div>
                          <div id="grantHidden" hidden>__GRANT_HIDDEN__</div>
                          <select id="grantPool" hidden>__GRANT_POOL__</select>
                        </div>
                      </div>
                      <div class="actions">
                        <button class="btn primary" type="submit">保存用户</button>
                        <a class="btn secondary small" href="/workbench/settings/users">取消编辑</a>
                      </div>
                    </form>
                    """;
        }
        String html = page(shell(user, csrfToken, "users", "用户管理", """
                <div class="page-head">
                  <div>
                    <h1>用户管理</h1>
                    <p class="sub">账号归属组织决定数据可见范围：默认可见所属组织及全部下级组织，例外授权可再追加其他组织。历史数据归属根组织，仅根组织用户与管理员可见。</p>
                  </div>
                </div>
                __BANNERS__
                __LOAD_ERROR__
                <div class="stack">
                  <section class="card">
                    <div class="card-h"><h2>新增用户</h2><span class="hint">口令一次性加密入库，至少 10 位</span></div>
                    <div class="card-b">
                      <form method="post" action="/workbench/settings/users">
                        <input type="hidden" name="__CSRF_PARAM__" value="__CSRF_TOKEN__">
                        <div class="grid">
                          <div>
                            <label for="newUsername">用户名</label>
                            <input id="newUsername" name="username" type="text"
                              placeholder="字母/数字/下划线/点/@/-，3-64 位" required>
                          </div>
                          <div>
                            <label for="newDisplay">显示名称</label>
                            <input id="newDisplay" name="displayName" type="text" required>
                          </div>
                          <div>
                            <label for="newPassword">初始口令</label>
                            <input id="newPassword" name="password" type="password" value=""
                              autocomplete="new-password" placeholder="至少 10 位" required>
                          </div>
                          <div>
                            <label for="newRole">角色</label>
                            <select id="newRole" name="role">__NEW_ROLE_OPTIONS__</select>
                          </div>
                          <div>
                            <label for="newOrg">所属组织</label>
                            <input class="org-filter" type="search" data-org-filter="newOrg"
                              placeholder="输入名称或编码筛选" aria-label="筛选所属组织">
                            <select id="newOrg" name="orgId" required>__NEW_ORG_OPTIONS__</select>
                          </div>
                          <div>
                            <label for="newProject">绑定投标项目 <span class="hint">供应商角色必填</span></label>
                            <select id="newProject" name="projectId">__NEW_PROJECT_OPTIONS__</select>
                          </div>
                        </div>
                        <div class="actions">
                          <button class="btn primary" type="submit">创建用户</button>
                        </div>
                      </form>
                    </div>
                  </section>
                  <section class="card">
                    <div class="card-h"><h2>__EDIT_TITLE__</h2><span class="hint">__EDIT_HINT__</span></div>
                    <div class="card-b">__EDIT_CARD__</div>
                  </section>
                  <section class="card">
                    <div class="card-h"><h2>用户列表</h2><span class="hint">共 __USER_COUNT__ 个账号</span></div>
                    <div class="table-wrap">
                      <table>
                        <thead><tr><th>用户</th><th>角色</th><th>所属组织</th><th>状态</th><th>例外授权</th><th>最近登录</th><th>操作</th></tr></thead>
                        <tbody>__USER_ROWS__</tbody>
                      </table>
                    </div>
                  </section>
                </div>
                <script src="/workbench-org.js" defer></script>
                """),
                values(
                        "__BANNERS__", banners(model),
                        "__LOAD_ERROR__", loadError == null ? "" : errorBanner(loadError),
                        "__EDIT_TITLE__", editing == null ? "编辑用户" : "编辑用户：" + editing.username(),
                        "__EDIT_HINT__", editing == null
                                ? "从下方列表选择用户" : "例外授权保存后立即生效",
                        "__EDIT_CARD__", editCard
                                .replace("__EDIT_USER_ID__", editing == null ? "" : esc(editing.userId()))
                                .replace("__EDIT_USERNAME__", editing == null ? "" : esc(editing.username()))
                                .replace("__EDIT_DISPLAY__", editing == null ? "" : esc(editing.displayName()))
                                .replace("__ROLE_OPTIONS__", roleOptions(editing == null ? null : editing.role()))
                                .replace("__ORG_OPTIONS__", orgOptions(list, defaultOrg))
                                .replace("__PROJECT_OPTIONS__", projectOptions(projectList,
                                        editing == null ? null : editing.projectId()))
                                .replace("__GRANT_CHIPS__", grantChips(list,
                                        editing == null ? List.of() : editing.grants()))
                                .replace("__GRANT_HIDDEN__", grantHiddenInputs(
                                        editing == null ? List.of() : editing.grants()))
                                .replace("__GRANT_POOL__", orgPoolOptions(list))
                                .replace("__USER_ACTIVE__", editing != null && "ACTIVE".equals(editing.status())
                                        ? "selected" : "")
                                .replace("__USER_DISABLED__", editing != null && "DISABLED".equals(editing.status())
                                        ? "selected" : ""),
                        "__NEW_ROLE_OPTIONS__", roleOptions("SUBMITTER"),
                        "__NEW_ORG_OPTIONS__", orgOptions(list,
                                list.isEmpty() ? null : list.get(0).orgId()),
                        "__NEW_PROJECT_OPTIONS__", projectOptions(projectList, null),
                        "__USER_COUNT__", String.valueOf(rows.size()),
                        "__USER_ROWS__", userRows(rows, user, list)));
        html = html
                .replace("__CSRF_PARAM__", esc(csrfToken.getParameterName()))
                .replace("__CSRF_TOKEN__", esc(csrfToken.getToken()));
        return html(html);
    }

    @PostMapping("/workbench/settings/users")
    public String createUser(@RequestParam Map<String, String> form,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        if (!"ADMIN".equals(user.role())) {
            redirect.addFlashAttribute("error", "用户管理仅管理员可维护。");
            return "redirect:/workbench/tasks";
        }
        try {
            String userId = userAdmin.create(user.tenantId(), new UserAdminService.CreateRequest(
                    form.get("username"), form.get("password"), form.get("displayName"),
                    form.get("role"), form.get("orgId"), form.get("projectId")));
            audit(user, "USER_CREATED", userId, Map.of(
                    "username", String.valueOf(form.get("username")),
                    "role", String.valueOf(form.get("role")),
                    "orgId", String.valueOf(form.get("orgId"))));
            redirect.addFlashAttribute("notice", "已创建用户 " + form.get("username"));
        } catch (OrgException e) {
            redirect.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:/workbench/settings/users";
    }

    @PostMapping("/workbench/settings/users/{userId}")
    public String updateUser(@PathVariable String userId, @RequestParam Map<String, String> form,
            @RequestParam(value = "grants", required = false) List<String> grants,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        if (!"ADMIN".equals(user.role())) {
            redirect.addFlashAttribute("error", "用户管理仅管理员可维护。");
            return "redirect:/workbench/tasks";
        }
        try {
            userAdmin.update(user.tenantId(), user.userId(), userId, new UserAdminService.UpdateRequest(
                    form.get("displayName"), form.get("role"), form.get("orgId"), form.get("status"),
                    form.get("newPassword"), grants, form.get("projectId")));
            audit(user, "USER_UPDATED", userId, Map.of(
                    "role", String.valueOf(form.get("role")),
                    "orgId", String.valueOf(form.get("orgId")),
                    "status", String.valueOf(form.get("status")),
                    "grants", grants == null ? 0 : grants.size(),
                    "passwordReset", form.get("newPassword") != null
                            && !form.get("newPassword").isBlank()));
            redirect.addFlashAttribute("notice", "已保存用户 " + userId);
        } catch (OrgException e) {
            redirect.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:/workbench/settings/users" + editQuery("edit", userId);
    }

    @PostMapping("/workbench/settings/users/{userId}/status")
    public String toggleUserStatus(@PathVariable String userId, @RequestParam Map<String, String> form,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        if (!"ADMIN".equals(user.role())) {
            redirect.addFlashAttribute("error", "用户管理仅管理员可维护。");
            return "redirect:/workbench/tasks";
        }
        String status = "ACTIVE".equalsIgnoreCase(str(form.get("status"))) ? "DISABLED" : "ACTIVE";
        try {
            userAdmin.setStatus(user.tenantId(), user.userId(), userId, status);
            audit(user, "USER_STATUS_CHANGED", userId, Map.of("status", status));
            redirect.addFlashAttribute("notice", "已" + ("ACTIVE".equals(status) ? "启用" : "停用") + "用户 " + userId);
        } catch (OrgException e) {
            redirect.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:/workbench/settings/users";
    }

    @PostMapping("/workbench/settings/models/{providerId}/default")
    public String defaultModelProvider(@PathVariable String providerId,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        return "redirect:/models";
    }

    @PostMapping("/workbench/settings/models/{providerId}/fallback")
    public String fallbackModelProvider(@PathVariable String providerId,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        return "redirect:/models";
    }

    @PostMapping("/workbench/settings/models/{providerId}/delete")
    public String deleteModelProvider(@PathVariable String providerId,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        return "redirect:/models";
    }

    @PostMapping("/workbench/settings/models/{providerId}/test")
    public String testModelProvider(@PathVariable String providerId,
            @AuthenticationPrincipal PilotUserPrincipal user, RedirectAttributes redirect) {
        return "redirect:/models";
    }

    private String modelProviderRows(List<Map<String, Object>> items) {
        if (items.isEmpty()) {
            return "<tr><td colspan=\"7\" class=\"empty\">尚未配置服务商，未指定模型的任务将使用环境变量中的默认模型</td></tr>";
        }
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> item : items) {
            String providerId = str(item.get("providerId"));
            String encodedId = UriUtils.encodeQueryParam(providerId, StandardCharsets.UTF_8);
            String protocol = "deepseek-official".equals(str(item.get("apiProtocol")))
                    ? "DeepSeek 官方" : "OpenAI 兼容";
            String endpoint = item.get("baseUrl") == null || str(item.get("baseUrl")).isEmpty()
                    ? "<span class=\"hint\">使用官方默认地址</span>" : esc(str(item.get("baseUrl")));
            String keyView = Boolean.TRUE.equals(item.get("hasApiKey"))
                    ? esc(item.get("keySuffix") == null ? "已保存" : str(item.get("keySuffix")))
                    : "<span class=\"hint\">未配置</span>";
            boolean enabled = Boolean.TRUE.equals(item.get("enabled"));
            boolean isDefault = Boolean.TRUE.equals(item.get("isDefault"));
            boolean isFallback = Boolean.TRUE.equals(item.get("isFallback"));
            sb.append("<tr><td><b>").append(esc(str(item.get("displayName")))).append("</b>")
                    .append(isDefault ? " <span class=\"badge\">默认</span>" : "")
                    .append(isFallback ? " <span class=\"badge\">备用</span>" : "")
                    .append("<br><span class=\"hint\">").append(esc(providerId)).append("</span></td>")
                    .append("<td>").append(protocol).append("<br>").append(endpoint).append("</td>")
                    .append("<td>").append(esc(str(item.get("defaultModel"))))
                    .append("<br><span class=\"hint\">共 ").append(joinModels(item.get("models")).isEmpty()
                            ? "0" : String.valueOf(joinModels(item.get("models")).split(", ?").length))
                    .append(" 个模型</span></td>")
                    .append("<td>").append(keyView).append("</td>")
                    .append("<td>").append(enabled
                            ? "<span class=\"badge\">启用</span>" : "<span class=\"hint\">停用</span>")
                    .append("</td>")
                    .append("<td>").append(esc(formatTime(item.get("updatedAt")))).append("</td>")
                    .append("<td><div class=\"acts\">")
                    .append("<a class=\"btn secondary small\" href=\"/workbench/settings/models?edit=")
                    .append(encodedId).append("\">编辑</a>")
                    .append(isDefault || !enabled ? "" : formButton(
                            "/workbench/settings/models/" + encodedId + "/default", "设为默认"))
                    .append(!enabled ? "" : formButton(
                            "/workbench/settings/models/" + encodedId + "/fallback",
                            isFallback ? "取消备用" : "设为备用"))
                    .append(formButton("/workbench/settings/models/" + encodedId + "/test", "测试"))
                    .append(formButton("/workbench/settings/models/" + encodedId + "/delete", "删除"))
                    .append("</div></td></tr>");
        }
        return sb.toString();
    }

    private String formButton(String action, String label) {
        return "<form class=\"inline-form\" method=\"post\" action=\"" + esc(action) + "\">"
                + "<input type=\"hidden\" name=\"__CSRF_PARAM__\" value=\"__CSRF_TOKEN__\">"
                + "<button class=\"btn secondary small\" type=\"submit\">" + esc(label) + "</button></form>";
    }

    private static String formatTime(Object value) {
        String text = str(value);
        if (text.isEmpty()) {
            return "-";
        }
        try {
            return java.time.Instant.parse(text)
                    .atZone(java.time.ZoneId.systemDefault())
                    .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        } catch (RuntimeException e) {
            return text;
        }
    }

    static String formatTimeSeconds(Object value) {
        String text = str(value);
        if (text.isEmpty()) {
            return "-";
        }
        java.time.format.DateTimeFormatter fmt =
                java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
        try {
            return java.time.Instant.parse(text)
                    .atZone(java.time.ZoneId.systemDefault())
                    .format(fmt);
        } catch (RuntimeException e) {
            try {
                return java.time.LocalDateTime.parse(text).format(fmt);
            } catch (RuntimeException ignored) {
                try {
                    return java.time.Instant.ofEpochMilli(Long.parseLong(text))
                            .atZone(java.time.ZoneId.systemDefault())
                            .format(fmt);
                } catch (RuntimeException ignoredToo) {
                    return text;
                }
            }
        }
    }

    private static String taskTypeLabel(String type) {
        if (type == null || type.isBlank()) {
            return "—";
        }
        return switch (type) {
            case "BID_DOCUMENT_ANALYSIS", "bid-document-analysis" -> "招标文件分析";
            case "BID_TENDER_CHECK" -> "招标文件发布前检查";
            case "BID_DOMAIN_REVIEW", "bid-domain-review" -> "招采域复核";
            case "BID_ASK", "bid-ask" -> "招采问数";
            case "sol-ecommerce-after-sales-assistant" -> "电商售后客服助手";
            case "sol-education-course-consultant-assistant" -> "教育培训课程顾问助手";
            case "sol-finance-tax-compliance-assistant" -> "财税合规助手";
            case "sol-hr-employee-service-assistant" -> "HR 员工服务与人才数据助手";
            case "sol-legal-contract-assistant" -> "企业法律合同审查助手";
            case "sol-manufacturing-quality-assistant" -> "制造质量管理助手";
            case "sol-medical-in-hospital-service-assistant" -> "医疗院内服务助手";
            case "sol-park-government-service-assistant" -> "政企园区办事助手";
            case "sol-property-service-assistant" -> "物业服务助手";
            case "sol-sales-enablement-assistant" -> "销售作战助手";
            case "sol-info-company-ops-manager-assistant" -> "数科/信息公司经理经营分析助手";
            default -> type.startsWith("sol-") ? "行业方案数字员工" : type;
        };
    }
    private static String joinModels(Object models) {
        if (!(models instanceof List<?> list)) {
            return "";
        }
        return String.join(", ", list.stream().map(String::valueOf).toList());
    }

    private static List<String> splitModels(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<String> models = new ArrayList<>();
        for (String part : raw.split("[,，\\n]")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                models.add(trimmed);
            }
        }
        return models;
    }

    @PostMapping("/workbench/tasks")
    public String create(
            @RequestParam(value = "documentId", required = false) String documentId,
            @RequestParam(value = "requirements", required = false) String requirements,
            @RequestParam(value = "approvalRequired", required = false) String approvalRequired,
            @RequestParam(value = "modelProviderId", required = false) String modelProviderId,
            @RequestParam(value = "model", required = false) String model,
            @AuthenticationPrincipal PilotUserPrincipal user,
            RedirectAttributes redirect) {
        try {
            if (!"SUBMITTER".equals(user.role()) && !"ADMIN".equals(user.role())) {
                throw new AccessDeniedException("当前角色不能创建分析任务");
            }
            String docId = trimToNull(documentId);
            if (docId == null) {
                throw new IllegalArgumentException("请选择已解析的项目文件");
            }
            BidDocumentView document = bidDocuments.findInTenant(user.tenantId(), docId)
                    .orElseThrow(() -> new IllegalArgumentException("项目文件不存在或不属于当前租户"));
            if (!"ADMIN".equals(user.role())
                    && (user.projectId() == null || !user.projectId().equals(document.projectId()))) {
                throw new AccessDeniedException("只能选择当前项目的文件");
            }
            if (!"READY".equals(document.status()) || !"PARSED".equals(document.parseStatus())) {
                throw new IllegalArgumentException("请选择招标工作台中已解析完成的项目文件");
            }
            if (document.filename() != null && document.filename().toLowerCase().endsWith(".xlsx")) {
                throw new IllegalArgumentException("Excel 文件暂不支持 AI 分析，请转为 PDF / DOCX 后重新上传");
            }
            ApiDtos.CreateTaskRequest request = new ApiDtos.CreateTaskRequest(
                    user.tenantId(),
                    document.projectId(),
                    "BID_DOCUMENT_ANALYSIS",
                    "bid-analysis",
                    "web-" + UUID.randomUUID().toString().replace("-", "").substring(0, 20),
                    new ApiDtos.CreateTaskRequest.Input(List.of(document.documentId()),
                            trimToNull(requirements), document.documentId(), null),
                    new ApiDtos.CreateTaskRequest.Context("project", approvalRequired != null,
                            null, null, null, null, null, trimToNull(modelProviderId), trimToNull(model),
                            null, null, null));
            Map<String, Object> response = tasks.create(request, user);
            redirect.addFlashAttribute("notice", "AI 分析任务已提交：" + response.get("taskId"));
            return "redirect:/workbench/tasks/" + safeTaskId(String.valueOf(response.get("taskId")));
        } catch (Exception e) {
            redirect.addFlashAttribute("error", message(e));
            return "redirect:/workbench/tasks";
        }
    }

    @GetMapping("/workbench/tasks/{taskId}")
    public ResponseEntity<String> detail(
            @PathVariable String taskId,
            @AuthenticationPrincipal PilotUserPrincipal user,
            CsrfToken csrfToken,
            Model model) {
        Map<String, Object> snapshot;
        TaskAccess access;
        try {
            snapshot = tasks.get(taskId, user);
            access = persistence.findTaskAccess(taskId).orElse(null);
        } catch (TaskNotFoundException e) {
            return html(errorPage("任务不存在", message(e), user, csrfToken), HttpServletResponse.SC_NOT_FOUND);
        } catch (Exception e) {
            return html(errorPage("任务详情加载失败", message(e), user, csrfToken), HttpServletResponse.SC_OK);
        }
        String snapshotProject = str(snapshot.get("projectId"));
        String snapshotProfile = str(snapshot.get("agentProfile"));
        String snapshotTaskType = str(snapshot.get("taskType"));
        boolean generalTask = TaskDomains.GENERAL.equals(str(snapshot.get("domain")))
                || TaskDomains.isGeneralTask(snapshotProject, snapshotProfile)
                || TaskDomains.isGeneralTask(snapshotProject, snapshotTaskType);
        String scopeLine = generalTask
                ? "通用任务（不绑定招采项目）"
                : "项目 " + (snapshotProject.isBlank() ? "—" : snapshotProject);
        String scopeLabel = generalTask ? "任务域" : "项目";
        String scopeValue = generalTask ? "通用任务（不绑定招采项目）" : blankToDash(snapshotProject);
        String html = page(shell(user, csrfToken, "tasks", "任务详情", """
                <div class="page-head">
                  <div>
                    <h1><span class="tid">__TASK_ID__</span> <span class="badge __STATE_CLASS__">__STATE__</span></h1>
                    <p class="sub">__TASK_SCOPE_LINE__ · 类型 __TASK_TYPE__</p>
                  </div>
                  <div class="right">
                    <a class="btn" href="/workbench/tasks">返回看板</a>
                    __RETRY_FORM__
                    __CANCEL_FORM__
                  </div>
                </div>
                __BANNERS__
                <div class="stack">
                  <section class="card">
                    <div class="card-h">
                      <h2>任务概况</h2>
                      <div class="acts"><a class="btn" href="/workbench/tasks/__TASK_ID__">刷新状态</a></div>
                    </div>
                    <div class="card-b">
                      <dl>
                        <dt>__TASK_SCOPE_LABEL__</dt><dd>__TASK_SCOPE_VALUE__</dd>
                        <dt>任务类型</dt><dd>__TASK_TYPE__</dd>
                        <dt>当前活动</dt><dd id="live-activity">__ACTIVITY__</dd>
                        <dt>审批要求</dt><dd>__APPROVAL_REQUIRED__</dd>
                        <dt>工具调用</dt><dd id="live-tools">__TOOL_CALLS__</dd>
                        <dt>最后事件</dt><dd id="live-last-event">__LAST_EVENT__</dd>
                        <dt>错误码</dt><dd id="live-error">__ERROR_CODE__</dd>
                      </dl>
                      __DETAIL_MESSAGE__
                    </div>
                  </section>
                  <section class="card">
                    <div class="card-h"><h2>审批</h2><span class="hint">结果写入前需审批通过</span></div>
                    <div class="card-b">__APPROVALS__</div>
                  </section>
                  <section class="card">
                    <div class="card-h"><h2>最近事件</h2><span class="hint">最新在上</span></div>
                    <div class="card-b" id="events-body">__EVENTS__</div>
                  </section>
                  <section class="card">
                    <div class="card-h"><h2>分析结果</h2><span class="hint">__RESULT_HINT__</span></div>
                    <div class="card-b">__RESULT__</div>
                  </section>
                </div>
                <div id="live" data-task-id="__TASK_ID__" data-state="__STATE_RAW__" hidden></div>
                <script src="/workbench-live.js" defer></script>
                """),
                values(
                        "__TASK_SCOPE_LINE__", esc(scopeLine),
                        "__TASK_SCOPE_LABEL__", esc(scopeLabel),
                        "__TASK_SCOPE_VALUE__", esc(scopeValue),
                        "__RESULT_HINT__", esc(resultHint(snapshot)),
                        "__BANNERS__", banners(model),
                        "__TASK_ID__", esc(taskId),
                        "__STATE_RAW__", esc(str(snapshot.get("state"))),
                        "__STATE_CLASS__", stateClass(str(snapshot.get("state"))),
                        "__STATE__", esc(stateLabel(str(snapshot.get("state")))),
                        "__TASK_TYPE__", esc(taskTypeLabel(str(snapshot.get("taskType")))),
                        "__ACTIVITY__", esc(activityText(snapshot)),
                        "__APPROVAL_REQUIRED__", Boolean.TRUE.equals(snapshot.get("approvalRequired")) ? "是" : "否",
                        "__TOOL_CALLS__", esc(str(snapshot.get("toolCallCount"))),
                        "__LAST_EVENT__", esc(lastEventText(snapshot)),
                        "__ERROR_CODE__", esc(blankToDash(str(snapshot.get("errorCode")))),
                        "__CANCEL_FORM__", cancelForm(taskId, snapshot, access, user, csrfToken),
                        "__RETRY_FORM__", retryForm(taskId, snapshot, access, user, csrfToken),
                        "__DETAIL_MESSAGE__", detailNotice(snapshot),
                        "__APPROVALS__", approvals(taskId, snapshot, access, user, csrfToken),
                        "__EVENTS__", events(snapshot),
                        "__RESULT__", result(snapshot)));
        return html(html);
    }

    /** 任务详情实时刷新：落库事件触发更新，浏览器只接收轻量状态快照。 */
    @GetMapping(value = "/workbench/tasks/{taskId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@PathVariable String taskId, @AuthenticationPrincipal PilotUserPrincipal user) {
        String id = safeTaskId(taskId);
        tasks.get(id, user);
        SseEmitter emitter = new SseEmitter(0L);
        liveHub.register(id, emitter);
        liveHub.publish(id);
        return emitter;
    }

    /** 思考原文按需加载：事件只带元信息，正文由网关从任务目录读取。 */
    @GetMapping("/workbench/tasks/{taskId}/thinking")
    @ResponseBody
    public Map<String, Object> thinking(
            @PathVariable String taskId,
            @AuthenticationPrincipal PilotUserPrincipal user) {
        return tasks.thinking(safeTaskId(taskId), user);
    }

    @PostMapping("/workbench/tasks/{taskId}/approve")
    public String approve(
            @PathVariable String taskId,
            @RequestParam("approvalId") String approvalId,
            @RequestParam("decision") String decision,
            @RequestParam(value = "reason", required = false) String reason,
            @AuthenticationPrincipal PilotUserPrincipal user,
            RedirectAttributes redirect) {
        String id = safeTaskId(taskId);
        try {
            if (!"approve".equals(decision) && !"reject".equals(decision)) {
                throw new IllegalArgumentException("审批结论不合法");
            }
            tasks.approve(taskId, new ApiDtos.ApprovalRequest(approvalId, decision, null, reason), user);
            redirect.addFlashAttribute("notice", "approve".equals(decision) ? "已通过审批" : "已拒绝");
        } catch (Exception e) {
            redirect.addFlashAttribute("error", message(e));
        }
        return "redirect:/workbench/tasks/" + id;
    }

    @PostMapping("/workbench/tasks/{taskId}/retry")
    public String retry(
            @PathVariable String taskId,
            @AuthenticationPrincipal PilotUserPrincipal user,
            RedirectAttributes redirect) {
        String id = safeTaskId(taskId);
        try {
            Map<String, Object> response = tasks.retry(taskId, user);
            redirect.addFlashAttribute("notice", "已重新提交：" + response.get("taskId"));
            return "redirect:/workbench/tasks/" + safeTaskId(String.valueOf(response.get("taskId")));
        } catch (Exception e) {
            redirect.addFlashAttribute("error", message(e));
            return "redirect:/workbench/tasks/" + id;
        }
    }

    @PostMapping("/workbench/tasks/{taskId}/cancel")
    public String cancel(
            @PathVariable String taskId,
            @AuthenticationPrincipal PilotUserPrincipal user,
            RedirectAttributes redirect) {
        String id = safeTaskId(taskId);
        try {
            tasks.cancel(taskId, user);
            redirect.addFlashAttribute("notice", "任务已取消");
        } catch (Exception e) {
            redirect.addFlashAttribute("error", message(e));
        }
        return "redirect:/workbench/tasks/" + id;
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public String tooLarge(RedirectAttributes redirect) {
        redirect.addFlashAttribute("error", "文件过大，单文件上限 10MB");
        return "redirect:/workbench/tasks";
    }

    private static List<String> stateGroup(String state) {
        if (state == null) {
            return List.of();
        }
        return switch (state) {
            case "ACTIVE" -> ACTIVE_STATES;
            case "DONE" -> List.of("COMPLETED");
            case "ERROR" -> List.of("FAILED", "TIMEOUT");
            default -> List.of(state);
        };
    }

    private static String tabKey(String state) {
        if (state == null) {
            return "all";
        }
        if (ACTIVE_STATES.contains(state) || "ACTIVE".equals(state)) {
            return "active";
        }
        if ("COMPLETED".equals(state) || "DONE".equals(state)) {
            return "done";
        }
        if ("FAILED".equals(state) || "TIMEOUT".equals(state) || "ERROR".equals(state)) {
            return "error";
        }
        return "all";
    }

    private static String taskTabs(String state, int size, String projectId) {
        String active = tabKey(state);
        StringBuilder sb = new StringBuilder("<div class=\"tabs\">");
        sb.append(tabLink("全部", null, "all".equals(active), size, projectId));
        sb.append(tabLink("进行中", "ACTIVE", "active".equals(active), size, projectId));
        sb.append(tabLink("已完成", "DONE", "done".equals(active), size, projectId));
        sb.append(tabLink("异常", "ERROR", "error".equals(active), size, projectId));
        sb.append("</div>");
        return sb.toString();
    }

    private static String tabLink(String label, String state, boolean on, int size, String projectId) {
        return "<a class=\"tab" + (on ? " on" : "") + "\" href=\""
                + esc(boardUrl(1, size, state, projectId)) + "\""
                + (on ? " aria-current=\"page\"" : "") + ">" + esc(label) + "</a>";
    }

    private static String taskFilters(PilotUserPrincipal user, int size, String projectId) {
        StringBuilder sb = new StringBuilder(
                "<form class=\"filters\" method=\"get\" action=\"/workbench/tasks\">");
        if ("ADMIN".equals(user.role())) {
            sb.append("<div><label for=\"projectId\">项目编号</label>")
                    .append("<input id=\"projectId\" name=\"projectId\" type=\"text\" value=\"")
                    .append(esc(projectId == null ? "" : projectId))
                    .append("\" placeholder=\"留空看全部项目\"></div>");
        } else {
            sb.append("<div><label>项目</label><input type=\"text\" value=\"")
                    .append(esc(projectLabel(user)))
                    .append("\" disabled></div>");
        }
        sb.append("<div><label for=\"size\">每页</label><select id=\"size\" name=\"size\">");
        for (int option : PAGE_SIZES) {
            sb.append("<option value=\"").append(option).append("\"")
                    .append(option == size ? " selected" : "")
                    .append(">").append(option).append(" 条</option>");
        }
        sb.append("</select></div>");
        sb.append("<div class=\"filter-actions\"><button class=\"btn small\" type=\"submit\">筛选</button>")
                .append("<a class=\"btn secondary small\" href=\"/workbench/tasks\">重置</a></div>");
        sb.append("</form>");
        return sb.toString();
    }

    private static String taskPager(TaskPage page, String state, String projectId) {
        if (page.total() == 0) {
            return "";
        }
        long totalPages = Math.max(1, (page.total() + page.size() - 1) / page.size());
        if (page.hasMore()) {
            totalPages = Math.max(totalPages, page.page() + 1L);
        }
        StringBuilder sb = new StringBuilder("<div class=\"table-bottom\"><span>共 ")
                .append(page.total())
                .append(" 条 · 第 ")
                .append(page.page())
                .append(" / ")
                .append(totalPages)
                .append(" 页</span><div class=\"pagination\">");
        sb.append(pageLink("‹", page.page() > 1 ? page.page() - 1 : 0, page.size(), state, projectId, false));
        long previous = 0;
        for (long candidate : pageWindow(page.page(), totalPages)) {
            if (candidate == 0) {
                sb.append("<span class=\"page gap\">…</span>");
                continue;
            }
            if (previous > 0 && candidate > previous + 1) {
                sb.append("<span class=\"page gap\">…</span>");
            }
            sb.append(pageLink(String.valueOf(candidate), candidate, page.size(), state, projectId,
                    candidate == page.page()));
            previous = candidate;
        }
        sb.append(pageLink("›", page.page() < totalPages ? page.page() + 1 : 0, page.size(), state, projectId,
                false));
        sb.append("</div></div>");
        return sb.toString();
    }

    /** 返回要展示的页码窗口；0 表示省略号。 */
    private static List<Long> pageWindow(int current, long totalPages) {
        List<Long> pages = new ArrayList<>();
        if (totalPages <= 7) {
            for (long i = 1; i <= totalPages; i++) {
                pages.add(i);
            }
            return pages;
        }
        pages.add(1L);
        long start = Math.max(2, current - 1);
        long end = Math.min(totalPages - 1, current + 1);
        if (start > 2) {
            pages.add(0L);
        }
        for (long i = start; i <= end; i++) {
            pages.add(i);
        }
        if (end < totalPages - 1) {
            pages.add(0L);
        }
        pages.add(totalPages);
        return pages;
    }

    private static String pageLink(
            String label, long page, int size, String state, String projectId, boolean current) {
        if (page <= 0) {
            return "<span class=\"page off\">" + esc(label) + "</span>";
        }
        if (current) {
            return "<span class=\"page on\" aria-current=\"page\">" + esc(label) + "</span>";
        }
        return "<a class=\"page\" href=\""
                + esc(boardUrl((int) page, size, state, projectId)) + "\">" + esc(label) + "</a>";
    }

    private static String boardUrl(int page, int size, String state, String projectId) {
        StringBuilder url = new StringBuilder("/workbench/tasks?page=").append(page).append("&size=").append(size);
        if (state != null) {
            url.append("&state=").append(UriUtils.encodeQueryParam(state, StandardCharsets.UTF_8));
        }
        if (projectId != null) {
            url.append("&projectId=").append(UriUtils.encodeQueryParam(projectId, StandardCharsets.UTF_8));
        }
        return url.toString();
    }

    private static String approvalFilters(PilotUserPrincipal user, int limit, String projectId) {
        StringBuilder sb = new StringBuilder(
                "<form class=\"filters\" method=\"get\" action=\"/workbench/approvals\">");
        if ("ADMIN".equals(user.role())) {
            sb.append("<div><label for=\"projectId\">项目编号</label>")
                    .append("<input id=\"projectId\" name=\"projectId\" type=\"text\" value=\"")
                    .append(esc(projectId == null ? "" : projectId))
                    .append("\" placeholder=\"留空看全部项目\"></div>");
        } else {
            sb.append("<div><label>审批范围</label><input type=\"text\" value=\"")
                    .append(esc(user.projectId()))
                    .append("\" disabled></div>");
        }
        sb.append("<div><label for=\"limit\">每页</label><select id=\"limit\" name=\"limit\">");
        for (int option : PAGE_SIZES) {
            sb.append("<option value=\"").append(option).append("\"")
                    .append(option == limit ? " selected" : "")
                    .append(">").append(option).append(" 条</option>");
        }
        sb.append("</select></div>");
        sb.append("<div class=\"filter-actions\"><button class=\"btn small\" type=\"submit\">筛选</button>")
                .append("<a class=\"btn secondary small\" href=\"/workbench/approvals\">重置</a></div>");
        sb.append("</form>");
        return sb.toString();
    }

    private static List<Map<String, Object>> approvalItems(Map<String, Object> result) {
        List<Map<String, Object>> items = new ArrayList<>();
        if (!(result.get("items") instanceof List<?> list)) {
            return items;
        }
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                Map<String, Object> copy = new LinkedHashMap<>();
                map.forEach((key, value) -> copy.put(String.valueOf(key), value));
                items.add(copy);
            }
        }
        return items;
    }

    private static String approvalRows(List<Map<String, Object>> items) {
        if (items.isEmpty()) {
            return "<tr><td colspan=\"7\" class=\"empty\">暂无待审批项</td></tr>";
        }
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> item : items) {
            String taskId = safeTaskId(str(item.get("taskId")));
            sb.append("<tr><td><a href=\"/workbench/tasks/")
                    .append(esc(taskId))
                    .append("\">")
                    .append(esc(str(item.get("taskId"))))
                    .append("</a></td><td>")
                    .append(esc(str(item.get("projectId"))))
                    .append("</td><td>")
                    .append(esc(str(item.get("tool"))))
                    .append(" <span class=\"tag\">")
                    .append(esc(str(item.get("level"))))
                    .append("</span></td><td>")
                    .append(esc(str(item.get("reason"))))
                    .append("</td><td>")
                    .append(esc(formatTimeSeconds(item.get("requestedAt"))))
                    .append("</td><td>")
                    .append(esc(str(item.get("waitingMinutes"))))
                    .append(" 分钟</td><td><a class=\"btn secondary small\" href=\"/workbench/tasks/")
                    .append(esc(taskId))
                    .append("\">进入审批</a></td></tr>");
        }
        return sb.toString();
    }

    private static String approvalPager(
            String cursor, boolean hasMore, String nextCursor, int limit, String projectId) {
        StringBuilder sb = new StringBuilder("<div class=\"pager\">");
        if (cursor != null) {
            sb.append(pagerLink("第一页", approvalUrl(null, limit, projectId)));
        }
        if (hasMore && nextCursor != null) {
            sb.append(pagerLink("下一页", approvalUrl(nextCursor, limit, projectId)));
            sb.append("<span class=\"hint\">还有更多待办，按申请时间顺序翻页。</span>");
        } else {
            sb.append("<span class=\"hint\">已到最后一页。</span>");
        }
        sb.append("</div>");
        return sb.toString();
    }

    private static String approvalUrl(String cursor, int limit, String projectId) {
        StringBuilder url = new StringBuilder("/workbench/approvals?limit=").append(limit);
        if (cursor != null) {
            url.append("&cursor=").append(UriUtils.encodeQueryParam(cursor, StandardCharsets.UTF_8));
        }
        if (projectId != null) {
            url.append("&projectId=").append(UriUtils.encodeQueryParam(projectId, StandardCharsets.UTF_8));
        }
        return url.toString();
    }

    private static String auditFilters(
            String actor, String action, String from, String to, int size) {
        StringBuilder sb = new StringBuilder(
                "<form class=\"filters\" method=\"get\" action=\"/workbench/audit\">");
        sb.append("<div><label for=\"actor\">操作者</label><input id=\"actor\" name=\"actor\" type=\"text\" value=\"")
                .append(esc(actor == null ? "" : actor))
                .append("\" placeholder=\"用户 ID 或 SYSTEM\"></div>");
        sb.append("<div><label for=\"action\">动作</label><input id=\"action\" name=\"action\" type=\"text\" value=\"")
                .append(esc(action == null ? "" : action))
                .append("\" placeholder=\"如 TASK_CREATED\"></div>");
        sb.append("<div><label for=\"from\">开始日期</label><input id=\"from\" name=\"from\" type=\"date\" value=\"")
                .append(esc(from == null ? "" : from)).append("\"></div>");
        sb.append("<div><label for=\"to\">结束日期</label><input id=\"to\" name=\"to\" type=\"date\" value=\"")
                .append(esc(to == null ? "" : to)).append("\"></div>");
        sb.append("<div><label for=\"size\">每页</label><select id=\"size\" name=\"size\">");
        for (int option : PAGE_SIZES) {
            sb.append("<option value=\"").append(option).append("\"")
                    .append(option == size ? " selected" : "")
                    .append(">").append(option).append(" 条</option>");
        }
        sb.append("</select></div>");
        sb.append("<div class=\"filter-actions\"><button class=\"btn small\" type=\"submit\">筛选</button>")
                .append("<a class=\"btn secondary small\" href=\"/workbench/audit\">重置</a></div>");
        sb.append("</form>");
        return sb.toString();
    }

    private String auditRows(List<AuditEntry> items) {
        if (items.isEmpty()) {
            return "<tr><td colspan=\"5\" class=\"empty\">暂无审计记录</td></tr>";
        }
        StringBuilder sb = new StringBuilder();
        for (AuditEntry entry : items) {
            sb.append("<tr><td>")
                    .append(esc(entry.at() == null ? "" : formatTimeSeconds(entry.at())))
                    .append("</td><td><span class=\"audit-actor\" title=\"")
                    .append(esc(entry.actor()))
                    .append("\">")
                    .append(esc(entry.actor()))
                    .append("</span> <span class=\"tag\">")
                    .append(esc(entry.actorType()))
                    .append("</span></td><td>")
                    .append(esc(entry.action()))
                    .append("</td><td>")
                    .append(esc(entry.object()))
                    .append("</td><td><pre class=\"audit-detail\">")
                    .append(esc(detailJson(entry)))
                    .append("</pre></td></tr>");
        }
        return sb.toString();
    }

    private String detailJson(AuditEntry entry) {
        if (entry.detail() == null || entry.detail().isEmpty()) {
            return "{}";
        }
        try {
            return mapper.writeValueAsString(entry.detail());
        } catch (Exception e) {
            return String.valueOf(entry.detail());
        }
    }

    private static String auditPager(
            AuditPage page, String actor, String action, String from, String to) {
        if (page.total() == 0) {
            return "";
        }
        long totalPages = Math.max(1, (page.total() + page.size() - 1) / page.size());
        StringBuilder sb = new StringBuilder("<div class=\"pager\"><span class=\"hint\">共 ")
                .append(page.total())
                .append(" 条 · 第 ")
                .append(page.page())
                .append(" / ")
                .append(totalPages)
                .append(" 页</span>");
        if (page.page() > 1) {
            sb.append(pagerLink("上一页",
                    auditUrl(page.page() - 1, page.size(), actor, action, from, to)));
        }
        if ((long) page.page() * page.size() < page.total()) {
            sb.append(pagerLink("下一页",
                    auditUrl(page.page() + 1, page.size(), actor, action, from, to)));
        }
        sb.append("</div>");
        return sb.toString();
    }

    private static String auditUrl(
            int page, int size, String actor, String action, String from, String to) {
        StringBuilder url = new StringBuilder("/workbench/audit?page=")
                .append(page).append("&size=").append(size);
        if (actor != null) {
            url.append("&actor=").append(UriUtils.encodeQueryParam(actor, StandardCharsets.UTF_8));
        }
        if (action != null) {
            url.append("&action=").append(UriUtils.encodeQueryParam(action, StandardCharsets.UTF_8));
        }
        if (from != null) {
            url.append("&from=").append(UriUtils.encodeQueryParam(from, StandardCharsets.UTF_8));
        }
        if (to != null) {
            url.append("&to=").append(UriUtils.encodeQueryParam(to, StandardCharsets.UTF_8));
        }
        return url.toString();
    }

    private static String pagerLink(String label, String url) {
        return "<a class=\"btn secondary small\" href=\"" + esc(url) + "\">" + esc(label) + "</a>";
    }

    private static String editQuery(String name, String value) {
        return value == null ? "" : "?" + name + "=" + UriUtils.encodeQueryParam(value, StandardCharsets.UTF_8);
    }

    private static String requiredText(String value, String label, int max) {
        String text = value == null ? "" : value.trim();
        if (text.isEmpty()) {
            throw new OrgException(label + "不能为空");
        }
        if (text.length() > max) {
            throw new OrgException(label + "过长（最多 " + max + " 字符）");
        }
        return text;
    }

    private static int parseSort(String value) {
        String text = value == null ? "" : value.trim();
        if (text.isEmpty()) {
            return 0;
        }
        try {
            return Math.min(9999, Math.max(0, Integer.parseInt(text)));
        } catch (NumberFormatException e) {
            throw new OrgException("排序号需为 0-9999 的整数");
        }
    }

    private static String projectOptions(List<BidProjectSummary> list, String selected) {
        StringBuilder sb = new StringBuilder("<option value=\"\">不绑定（供应商不可访问）</option>");
        for (BidProjectSummary summary : list) {
            String id = summary.project().projectId();
            String name = summary.project().name() == null ? id : summary.project().name();
            sb.append("<option value=\"").append(esc(id)).append("\"")
                    .append(id.equals(selected) ? " selected" : "").append(">")
                    .append(esc(name)).append("（").append(esc(id)).append("）</option>");
        }
        return sb.toString();
    }

    private static String orgOptions(List<Org> list, String selected) {
        StringBuilder sb = new StringBuilder();
        for (Org org : list) {
            appendOrgOption(sb, org, selected);
        }
        return sb.toString();
    }

    private static String grantChips(List<Org> list, List<String> granted) {
        Map<String, Org> byId = new LinkedHashMap<>();
        for (Org org : list) {
            byId.put(org.orgId(), org);
        }
        StringBuilder sb = new StringBuilder();
        for (String id : granted) {
            Org org = byId.get(id);
            String name = org == null ? id : org.name();
            sb.append("<span class=\"grant-chip\" data-org-id=\"").append(esc(id)).append("\">")
                    .append("<span class=\"grant-chip-name\">").append(esc(name)).append("</span>");
            if (org != null) {
                sb.append("<span class=\"grant-chip-code\">").append(esc(org.code())).append("</span>");
            }
            sb.append("<button type=\"button\" class=\"grant-remove\" aria-label=\"移除 ")
                    .append(esc(name)).append("\">×</button></span>");
        }
        return sb.toString();
    }

    private static String grantHiddenInputs(List<String> granted) {
        StringBuilder sb = new StringBuilder();
        for (String id : granted) {
            sb.append("<input type=\"hidden\" name=\"grants\" value=\"").append(esc(id)).append("\">");
        }
        return sb.toString();
    }

    private static String orgPoolOptions(List<Org> list) {
        StringBuilder sb = new StringBuilder();
        for (Org org : list) {
            String label = "· ".repeat(Math.max(0, org.depth() - 1)) + org.name();
            sb.append("<option value=\"").append(esc(org.orgId())).append("\" data-code=\"")
                    .append(esc(org.code())).append("\">").append(esc(label)).append("</option>");
        }
        return sb.toString();
    }

    private static void appendOrgOption(StringBuilder sb, Org org, String selected) {
        String label = "· ".repeat(Math.max(0, org.depth() - 1)) + org.name();
        sb.append("<option value=\"").append(esc(org.orgId())).append("\"")
                .append(org.orgId().equals(selected) ? " selected" : "").append(">")
                .append(esc(label)).append("</option>");
    }

    private static String orgParentOptions(List<Org> list, String excludeId, String selected) {
        StringBuilder sb = new StringBuilder("<option value=\"\">（作为顶级/根组织）</option>");
        for (Org org : list) {
            if (org.orgId().equals(excludeId)) {
                continue;
            }
            appendOrgOption(sb, org, selected);
        }
        return sb.toString();
    }

    private static String roleOptions(String selected) {
        StringBuilder sb = new StringBuilder();
        for (String role : List.of("SUBMITTER", "APPROVER", "ANALYST", "SUPPLIER", "ADMIN")) {
            sb.append("<option value=\"").append(role).append("\"")
                    .append(role.equals(selected) ? " selected" : "").append(">")
                    .append(esc(roleLabel(role))).append("（").append(role).append("）</option>");
        }
        return sb.toString();
    }

    private String orgRows(String tenantId, List<Org> list) {
        if (list.isEmpty()) {
            return "<tr><td colspan=\"7\" class=\"hint\">暂无组织，请先创建根组织。</td></tr>";
        }
        Set<String> parentIds = new HashSet<>();
        for (Org org : list) {
            if (org.parentId() != null) {
                parentIds.add(org.parentId());
            }
        }
        StringBuilder sb = new StringBuilder();
        for (Org org : list) {
            boolean root = org.parentId() == null;
            boolean hasChildren = parentIds.contains(org.orgId()) || parentIds.contains(org.code());
            long userCount = orgs.userCount(tenantId, org.orgId());
            sb.append("<tr data-org-row data-org-id=\"").append(esc(org.orgId()))
                    .append("\" data-org-parent=\"").append(esc(org.parentId() == null ? "" : org.parentId()))
                    .append("\" data-org-name=\"").append(esc(org.name()))
                    .append("\" data-org-code=\"").append(esc(org.code())).append("\">")
                    .append("<td><span class=\"org-name\" style=\"padding-left:")
                    .append(Math.max(0, org.depth() - 1) * 16).append("px\">");
            if (hasChildren) {
                sb.append("<button type=\"button\" class=\"org-toggle\" data-org-toggle=\"")
                        .append(esc(org.orgId()))
                        .append("\" aria-expanded=\"true\" aria-label=\"展开或收起下级组织\">")
                        .append("<span class=\"org-caret\">▾</span></button>");
            } else {
                sb.append("<span class=\"org-leaf\"></span>");
            }
            sb.append(root ? "<b>" : "").append(esc(org.name())).append(root ? "</b>" : "")
                    .append("</span></td>")
                    .append("<td><span class=\"tag\">").append(esc(org.code())).append("</span></td>")
                    .append("<td>").append(org.depth()).append("</td>")
                    .append("<td>").append(userCount).append("</td>")
                    .append("<td>").append(org.active()
                            ? "<span class=\"badge ok\">启用</span>"
                            : "<span class=\"badge muted\">停用</span>")
                    .append("</td>")
                    .append("<td>").append(org.createdAt() == null ? ""
                            : esc(String.valueOf(org.createdAt().toLocalDate()))).append("</td>")
                    .append("<td><div class=\"actions\">")
                    .append("<a class=\"btn secondary small\" href=\"/workbench/settings/orgs")
                    .append(editQuery("edit", org.orgId())).append("\">编辑</a>")
                    .append("<form method=\"post\" action=\"/workbench/settings/orgs/")
                    .append(esc(org.orgId())).append("\">")
                    .append("<input type=\"hidden\" name=\"__CSRF_PARAM__\" value=\"__CSRF_TOKEN__\">")
                    .append("<input type=\"hidden\" name=\"name\" value=\"").append(esc(org.name())).append("\">")
                    .append("<input type=\"hidden\" name=\"parentId\" value=\"")
                    .append(esc(org.parentId() == null ? "" : org.parentId())).append("\">")
                    .append("<input type=\"hidden\" name=\"sortNo\" value=\"").append(org.sortNo()).append("\">")
                    .append("<input type=\"hidden\" name=\"status\" value=\"")
                    .append(org.active() ? "DISABLED" : "ACTIVE").append("\">")
                    .append("<button class=\"btn secondary small\" type=\"submit\">")
                    .append(org.active() ? "停用" : "启用").append("</button></form>");
            if (!root) {
                sb.append("<form method=\"post\" action=\"/workbench/settings/orgs/")
                        .append(esc(org.orgId())).append("/delete\">")
                        .append("<input type=\"hidden\" name=\"__CSRF_PARAM__\" value=\"__CSRF_TOKEN__\">")
                        .append("<button class=\"btn secondary small\" type=\"submit\">删除</button></form>");
            }
            sb.append("</div></td></tr>");
        }
        return sb.toString();
    }

    private List<Map<String, Object>> configuredOrgCredentials(String tenantId, List<Org> list) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Org org : list) {
            try {
                dataCredentials.orgView(tenantId, org.orgId()).ifPresent(view -> {
                    Map<String, Object> row = new LinkedHashMap<>(view);
                    row.put("orgName", org.name());
                    result.add(row);
                });
            } catch (RuntimeException ignored) {
                // 单个组织凭据读取失败不影响整页展示
            }
        }
        return result;
    }

    private static String orgCredentialRows(List<Map<String, Object>> rows) {
        if (rows.isEmpty()) {
            return "<tr><td colspan=\"6\" class=\"hint\">暂无组织单独配置，数据查询全部回退企业级令牌。</td></tr>";
        }
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> row : rows) {
            sb.append("<tr><td>").append(esc(str(row.get("orgName")))).append("</td>")
                    .append("<td>").append(esc(str(row.get("companyName")))).append("</td>")
                    .append("<td>").append(Boolean.TRUE.equals(row.get("hasToken"))
                            ? "已保存 " + esc(str(row.get("tokenSuffix"))) : "<span class=\"hint\">未保存</span>")
                    .append("</td>")
                    .append("<td>").append(Boolean.TRUE.equals(row.get("enabled"))
                            ? "<span class=\"badge ok\">启用</span>"
                            : "<span class=\"badge muted\">停用</span>")
                    .append("</td>")
                    .append("<td>").append(esc(blankToDash(str(row.get("updatedAt"))))).append("</td>")
                    .append("<td><a class=\"btn secondary small\" href=\"/workbench/settings/orgs")
                    .append(editQuery("dataOrg", str(row.get("orgId")))).append("\">配置</a></td></tr>");
        }
        return sb.toString();
    }

    private static String grantCell(List<String> grants, Map<String, Org> orgById) {
        if (grants.isEmpty()) {
            return "<span class=\"hint\">无</span>";
        }
        List<String> names = new ArrayList<>();
        StringBuilder sb = new StringBuilder("<div class=\"grant-chips inline\">");
        int shown = 0;
        for (String id : grants) {
            Org org = orgById.get(id);
            String name = org == null ? id : org.name();
            names.add(name);
            if (shown < 4) {
                sb.append("<span class=\"grant-chip plain\">").append(esc(name)).append("</span>");
                shown++;
            }
        }
        if (names.size() > shown) {
            sb.append("<span class=\"hint\" title=\"").append(esc(String.join("、", names)))
                    .append("\">+").append(names.size() - shown).append("</span>");
        }
        return sb.append("</div>").toString();
    }

    private static String userRows(List<UserAdminService.UserView> rows, PilotUserPrincipal actor,
            List<Org> orgList) {
        if (rows.isEmpty()) {
            return "<tr><td colspan=\"7\" class=\"hint\">暂无用户。</td></tr>";
        }
        Map<String, Org> orgById = new LinkedHashMap<>();
        for (Org org : orgList) {
            orgById.put(org.orgId(), org);
        }
        StringBuilder sb = new StringBuilder();
        for (UserAdminService.UserView row : rows) {
            boolean active = "ACTIVE".equalsIgnoreCase(row.status());
            sb.append("<tr><td><b>").append(esc(row.username())).append("</b><span class=\"hint\">")
                    .append(esc(row.displayName())).append("</span></td>")
                    .append("<td>").append(esc(roleLabel(row.role()))).append("</td>")
                    .append("<td>").append(esc(row.orgName() == null ? "未分配" : row.orgName())).append("</td>")
                    .append("<td>").append(active
                            ? "<span class=\"badge ok\">启用</span>"
                            : "<span class=\"badge muted\">停用</span>")
                    .append("</td>")
                    .append("<td>").append(grantCell(row.grants(), orgById)).append("</td>")
                    .append("<td>").append(esc(blankToDash(row.lastLoginAt()))).append("</td>")
                    .append("<td><div class=\"actions\">")
                    .append("<a class=\"btn secondary small\" href=\"/workbench/settings/users")
                    .append(editQuery("edit", row.userId())).append("\">编辑</a>");
            if (!row.userId().equals(actor.userId())) {
                sb.append("<form method=\"post\" action=\"/workbench/settings/users/")
                        .append(esc(row.userId())).append("/status\">")
                        .append("<input type=\"hidden\" name=\"__CSRF_PARAM__\" value=\"__CSRF_TOKEN__\">")
                        .append("<input type=\"hidden\" name=\"status\" value=\"")
                        .append(active ? "ACTIVE" : "DISABLED").append("\">")
                        .append("<button class=\"btn secondary small\" type=\"submit\">")
                        .append(active ? "停用" : "启用").append("</button></form>");
            }
            sb.append("</div></td></tr>");
        }
        return sb.toString();
    }

    private static String nav(PilotUserPrincipal user, String active) {
        return nav(user, active, null);
    }

    private static String nav(PilotUserPrincipal user, String active, String projectId) {
        StringBuilder sb = new StringBuilder();
        if (!"SUPPLIER".equals(user.role())) {
            sb.append(navItem(projectScopedPath("/workbench/tasks", user, projectId),
                    "tasks", "任务看板", active));
        }
        sb.append(navItem(projectScopedPath("/workbench/bid", user, projectId), "bid",
                "SUPPLIER".equals(user.role()) ? "投标工作台" : "招标工作台", active));
        if (canUseMaterials(user)) {
            sb.append(navItem("/workbench/materials", "materials", "企业资料维护", active));
        }
        if (canUseHrWorkbench(user)) {
            sb.append(navItem("/workbench/hr", "hr", "人资工作台", active));
        }
        if ("APPROVER".equals(user.role()) || "ADMIN".equals(user.role())) {
            sb.append(navItem("/workbench/approvals", "approvals", "审批待办", active));
        }
        if ("ADMIN".equals(user.role())) {
            sb.append(navItem("/workbench/audit", "audit", "审计日志", active));
            sb.append(navItem("/workbench/settings/users", "users", "用户管理", active));
            sb.append(navItem("/workbench/settings/orgs", "orgs", "组织机构", active));
            sb.append(navItem("/workbench/settings/flow-templates", "flow-templates", "流程模板", active));
            sb.append(navItem("/models", "models", "模型配置", active));
        }
        return sb.toString();
    }

    private static String projectScopedPath(String path, PilotUserPrincipal user, String projectId) {
        if (projectId == null || projectId.isBlank() || user == null) {
            return path;
        }
        String bound = user.projectId();
        boolean needProject = "ADMIN".equals(user.role()) || bound == null || bound.isBlank()
                || !bound.equals(projectId);
        return needProject
                ? path + "?projectId=" + UriUtils.encodeQueryParam(projectId, StandardCharsets.UTF_8)
                : path;
    }

    private static String navItem(String href, String icon, String label, String active) {
        boolean on = icon.equals(active);
        return "<a class=\"nav-item" + (on ? " on" : "") + "\" href=\"" + esc(href) + "\""
                + (on ? " aria-current=\"page\"" : "") + ">"
                + icon(icon) + esc(label) + "</a>";
    }

    /** 内联 16px 线性图标，避免依赖外部图标包并保证深浅底一致。 */
    private static String icon(String name) {
        String path = switch (name) {
            case "tasks" -> "<rect x=\"3.5\" y=\"4.5\" width=\"17\" height=\"15\" rx=\"2.5\"/>"
                    + "<path d=\"M8 9h8M8 12.5h8M8 16h5\"/>";
            case "bid" -> "<path d=\"M4 7a2 2 0 0 1 2-2h3.5l2 2H18a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2z\"/>"
                    + "<path d=\"M9 13.5l2 2 4-4\"/>";
            case "materials" -> "<path d=\"M6.5 3.5h7l4 4V20a1.5 1.5 0 0 1-1.5 1.5H6.5A1.5 1.5 0 0 1 5 20V5a1.5 1.5 0 0 1 1.5-1.5z\"/>"
                    + "<path d=\"M13.5 3.5V8h4\"/>"
                    + "<path d=\"M8.5 13h7M8.5 16.5h4\"/>";
            case "hr" -> "<circle cx=\"9\" cy=\"8\" r=\"3.2\"/>"
                    + "<path d=\"M3.5 20c0-3.2 2.4-5.3 5.5-5.3s5.5 2.1 5.5 5.3\"/>"
                    + "<path d=\"M16.5 14.5l2 2 3-3\"/>";
            case "approvals" -> "<path d=\"M9 5H7a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V7a2 2 0 0 0-2-2h-2\"/>"
                    + "<rect x=\"9\" y=\"3\" width=\"6\" height=\"4\" rx=\"1.2\"/>"
                    + "<path d=\"M9 14l2 2 4-4\"/>";
            case "audit" -> "<path d=\"M5 5h14M5 10h14M5 15h9M5 20h6\"/>";
            case "flow-templates" -> "<rect x=\"3.5\" y=\"4\" width=\"6\" height=\"5\" rx=\"1.2\"/>"
                    + "<rect x=\"14.5\" y=\"4\" width=\"6\" height=\"5\" rx=\"1.2\"/>"
                    + "<rect x=\"9\" y=\"15\" width=\"6\" height=\"5\" rx=\"1.2\"/>"
                    + "<path d=\"M6.5 9v2.5h11V9M12 11.5V15\"/>";
            case "models" -> "<rect x=\"4\" y=\"4\" width=\"16\" height=\"16\" rx=\"3\"/>"
                    + "<rect x=\"9\" y=\"9\" width=\"6\" height=\"6\" rx=\"1.2\"/>"
                    + "<path d=\"M9.5 2v2M14.5 2v2M9.5 20v2M14.5 20v2M2 9.5h2M2 14.5h2M20 9.5h2M20 14.5h2\"/>";
            case "users" -> "<circle cx=\"12\" cy=\"8\" r=\"3.5\"/>"
                    + "<path d=\"M5 20c0-3.6 3.1-6 7-6s7 2.4 7 6\"/>";
            case "orgs" -> "<rect x=\"9\" y=\"3\" width=\"6\" height=\"4.5\" rx=\"1.2\"/>"
                    + "<rect x=\"3\" y=\"16.5\" width=\"6\" height=\"4.5\" rx=\"1.2\"/>"
                    + "<rect x=\"15\" y=\"16.5\" width=\"6\" height=\"4.5\" rx=\"1.2\"/>"
                    + "<path d=\"M12 7.5v4.5M6 16.5V12h12v4.5\"/>";
            default -> "";
        };
        return "<svg class=\"ni\" viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"1.7\""
                + " stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\">" + path + "</svg>";
    }

    static String shell(
            PilotUserPrincipal user, CsrfToken token, String active, String crumb, String body) {
        return shell(user, token, active, crumb, body, null, null);
    }

    static String shell(
            PilotUserPrincipal user, CsrfToken token, String active, String crumb, String body,
            String projectId, String scopeLabel) {
        String html = """
                <div class="app">
                  <aside class="sb">
                    <div class="sb-brand">
                      <div class="logo">INL</div>
                      <div><b>INLOE</b><span>知识 · 连接 · 成长</span></div>
                    </div>
                    __NEW_TASK__
                    <div class="sb-proj">
                      <div class="lbl">__SCOPE_LABEL__</div>
                      <div class="proj-btn">__SCOPE_VALUE__</div>
                      <div class="role">__DISPLAY__ · __ROLE__</div>
                    </div>
                    <div class="nav-label">工作空间</div>
                    <nav>__NAV__</nav>
                    <div class="sb-bottom">
                      <div class="cityline" aria-hidden="true"></div>
                      <div class="sb-foot"><span>DSH 试点环境</span><span>v1.0</span></div>
                    </div>
                  </aside>
                  <div class="main">
                    <div class="topbar">
                      <div class="crumb">工作台 <span class="sep">›</span> <b>__CRUMB__</b></div>
                      <div class="tb-right">
                        <span class="pillbtn"><span class="dot"></span>试点环境</span>
                        <span class="tb-user"><span class="avatar" title="__DISPLAY__">__INITIAL__</span><b>__DISPLAY__</b></span>
                        <form method="post" action="/logout">
                          <input type="hidden" name="__CSRF_PARAM__" value="__CSRF_TOKEN__">
                          <button class="pillbtn" type="submit">退出登录</button>
                        </form>
                      </div>
                    </div>
                    <div class="viewport">
                    __BODY__
                    </div>
                  </div>
                </div>
                """;
        boolean analyst = "ANALYST".equals(user.role());
        String newTaskHref = projectScopedPath("/workbench/tasks", user, projectId) + "#submit";
        String resolvedScope = scopeLabel != null && !scopeLabel.isBlank()
                ? scopeLabel
                : (analyst ? orgLabel(user) : projectLabel(user));
        return html
                .replace("__NEW_TASK__", "SUPPLIER".equals(user.role()) ? ""
                        : "<a class=\"new-task\" href=\"" + esc(newTaskHref)
                        + "\"><b>+</b>新建任务</a>")
                .replace("__NAV__", nav(user, active, projectId))
                .replace("__SCOPE_LABEL__", analyst ? "所属组织" : "当前项目")
                .replace("__SCOPE_VALUE__", esc(resolvedScope))
                .replace("__DISPLAY__", esc(user.displayName()))
                .replace("__ROLE__", esc(roleLabel(user.role())))
                .replace("__INITIAL__", esc(initial(user)))
                .replace("__CRUMB__", esc(crumb))
                .replace("__BODY__", body)
                .replace("__CSRF_PARAM__", esc(token.getParameterName()))
                .replace("__CSRF_TOKEN__", esc(token.getToken()))
                + (canAsk(user) ? askAssistant(active) : "");
    }

    private static boolean canAsk(PilotUserPrincipal user) {
        return user != null && com.inloe.poc.ask.AskAssistantPolicy.canUse(user.role());
    }

    static boolean canUseHrWorkbench(PilotUserPrincipal user) {
        return user != null && ("ADMIN".equals(user.role()) || "ANALYST".equals(user.role()));
    }

    static boolean canUseMaterials(PilotUserPrincipal user) {
        return user != null && ("ADMIN".equals(user.role()) || "SUPPLIER".equals(user.role()));
    }

    /** 全局悬浮智能助手：会话列表、多轮消息与引用/口径展示，所有页面共用。 */
    private static String askAssistant(String active) {
        return """
                <style>
                .ask-fab{position:fixed;right:24px;bottom:24px;z-index:60;border:1px solid #E2E7F0;border-radius:999px;padding:11px 18px;
                  background:#fff;color:var(--ink);font:inherit;font-weight:500;cursor:pointer;
                  box-shadow:0 8px 22px rgba(15,17,21,.10);display:flex;align-items:center;gap:7px;transition:border-color .16s ease,color .16s ease,box-shadow .16s ease}
                .ask-fab:hover{border-color:#D7DCE3;background:#F9FAFB;color:var(--brand-strong);box-shadow:0 10px 26px rgba(15,17,21,.12)}
                .ask-fab svg{color:var(--brand)}
                .ask-fab .sp{font-size:15px}
                .ask-panel{position:fixed;right:24px;bottom:86px;z-index:61;width:400px;height:min(660px,calc(100vh - 120px));
                  background:#fff;border:1px solid var(--line);border-radius:16px;box-shadow:0 24px 60px rgba(15,17,21,.14);
                  display:none;flex-direction:column;overflow:hidden}
                .ask-panel.on{display:flex}
                .ask-hd{display:flex;align-items:center;gap:8px;padding:12px 14px;border-bottom:1px solid var(--line2);background:#fff}
                .ask-hd b{font-size:13.5px;font-weight:600}
                .ask-hd .sub{font-size:10.5px;color:var(--ink3)}
                .ask-hd .grow{flex:1;min-width:0}
                .ask-hd select{max-width:150px;border:1px solid var(--line);border-radius:7px;padding:4px 6px;font:inherit;font-size:11px;color:var(--ink2);background:#fff}
                .ask-ic{width:26px;height:26px;border-radius:7px;border:1px solid var(--line);background:#fff;color:var(--ink2);
                  cursor:pointer;font-size:13px;line-height:1;padding:0}
                .ask-ic:hover{color:var(--ink);border-color:#C3C9D2}
                .ask-body{flex:1;overflow-y:auto;padding:14px;background:#F9FAFB;display:flex;flex-direction:column;gap:10px}
                .ask-empty{color:var(--ink3);font-size:12px;text-align:center;margin:auto;line-height:1.8;width:100%;max-width:330px}
                .ask-empty b{display:block;color:var(--ink2);font-size:13px;font-weight:600;margin-bottom:6px}
                .ask-sugs{display:flex;flex-direction:column;gap:6px;margin:8px 0 2px;text-align:left}
                .ask-sug{border:1px solid var(--line);background:#fff;color:var(--ink2);border-radius:9px;padding:7px 10px;
                  font:inherit;font-size:11.5px;line-height:1.4;cursor:pointer;text-align:left}
                .ask-sug:hover{border-color:#D7DCE3;color:var(--ink);background:#F9FAFB}
                .ask-empty .ask-hint{font-size:10.5px;color:var(--ink3);margin-top:8px}
                .ask-conv-caps{display:none;align-items:center;gap:5px;padding:7px 14px 0;background:#fff;flex-wrap:wrap}
                .ask-conv-caps.on{display:flex}
                .ask-caps-label{font-size:10px;color:var(--ink3);margin-right:2px}
                .ask-cap{display:inline-flex;align-items:center;border:1px solid #E2E7F0;background:#F9FAFB;color:#61666B;
                  border-radius:999px;padding:1px 7px;font-size:10px;line-height:1.5}
                .ask-cap.on{border-color:#D7DCE3;background:#EBEEF2;color:#0F1115}
                .ask-empty .ask-caps{display:flex;flex-wrap:wrap;gap:5px;justify-content:center;margin:8px 0 0}
                .ask-followups{margin:2px 0 4px;display:flex;flex-wrap:wrap;gap:6px}
                .ask-followups>span{font-size:10.5px;color:var(--ink3);width:100%}
                .ask-followups .ask-sug{font-size:11px;padding:5px 9px}
                .ask-msg{display:flex}
                .ask-msg.user{justify-content:flex-end}
                .ask-bub{max-width:88%;background:#fff;border:1px solid var(--line2);border-radius:12px;padding:9px 11px;
                  font-size:12.5px;font-weight:400;line-height:1.65;color:#3A3D42;word-break:break-word;box-shadow:0 1px 2px rgba(15,17,21,.03)}
                .ask-msg.user .ask-bub{background:var(--brandsoft);border-color:#EBEEF2;color:#0F1115}
                .ask-bub h3{margin:9px 0 4px;font-size:13.5px;font-weight:600;color:#0F1115}
                .ask-bub h4{margin:8px 0 4px;font-size:13px;font-weight:600;color:#0F1115}
                .ask-bub b,.ask-bub strong{font-weight:600;color:#0F1115}
                .ask-bub p{margin:0 0 6px}
                .ask-bub ul{margin:2px 0 6px;padding-left:18px}
                .ask-bub li{margin:2px 0}
                .ask-bub code{font-family:var(--mono);background:#F1F3F5;padding:0 4px;border-radius:4px;font-size:11.5px}
                .ask-tbl{width:100%;border-collapse:collapse;margin:6px 0;font-size:11.5px}
                .ask-tbl th,.ask-tbl td{border:1px solid var(--line);padding:4px 6px;text-align:left}
                .ask-tbl th{background:#F1F3F5;color:var(--ink2);font-weight:600}
                .ask-cites{margin-top:8px;border-top:1px dashed var(--line);padding-top:6px;display:flex;flex-direction:column;gap:4px}
                .ask-cite{font-size:11px;color:var(--ink2);line-height:1.5}
                .ask-cite .k{display:inline-block;background:#F1F3F5;color:#61666B;border-radius:4px;padding:0 4px;margin-right:4px;font-size:10px;font-weight:500}
                .ask-cite .loc{display:block;color:var(--ink3);font-size:10.5px}
                .ask-cite.unv .k{background:var(--ambersoft);color:var(--amber)}
                .ask-cite em{color:var(--amber);font-style:normal;font-size:10px}
                .ask-limits{margin-top:6px;font-size:11px;color:var(--ink2)}
                .ask-limits summary{cursor:pointer;color:var(--ink3);font-size:10.5px}
                .ask-limits ul{margin:4px 0 0;padding-left:16px}
                .ask-meta,.ask-tools{margin-top:5px;font-size:10.5px;color:var(--ink3)}
                .ask-actions{margin-top:8px;display:flex;flex-wrap:wrap;gap:6px}
                .ask-action{display:inline-flex;align-items:center;gap:4px;padding:5px 10px;border-radius:8px;
                  background:#EBEEF2;border:1px solid #D7DCE3;color:var(--brand-strong);font-size:11.5px;font-weight:500;text-decoration:none;line-height:1.4}
                .ask-action:hover{background:#EBEEF2;border-color:#D7DCE3;color:#0F1115}
                .ask-bub.err{background:var(--redsoft);border-color:#F3CFD6;color:#8A231A}
                .ask-bub.think{color:var(--ink2);display:flex;align-items:center;gap:7px}
                .ask-dot{width:7px;height:7px;border-radius:50%;background:var(--brand);animation:askp 1.1s infinite}
                @keyframes askp{0%,100%{opacity:.25}50%{opacity:1}}
                .ask-ft{border-top:1px solid var(--line2);padding:10px 12px;background:#fff}
                .ask-in{display:flex;gap:8px;align-items:flex-end}
                .ask-in textarea{flex:1;resize:none;height:38px;max-height:110px;border:1px solid var(--line);border-radius:10px;
                  padding:9px 10px;font:inherit;font-size:12.5px;color:var(--ink);outline:none;background:#F9FAFB}
                .ask-in textarea:focus{border-color:#D7DCE3;background:#fff}
                .ask-send{border:0;border-radius:9px;background:var(--brand);color:#fff;font:inherit;font-size:12px;
                  padding:9px 14px;cursor:pointer;font-weight:600;box-shadow:0 3px 8px rgba(15,17,21,.06)}
                .ask-send:hover{background:var(--brand-strong)}
                .ask-send:disabled{opacity:.45;cursor:default}
                .ask-note{font-size:10px;color:var(--ink3);margin-top:5px;display:flex;justify-content:space-between;gap:8px}
                .ask-err{color:var(--red);font-size:11px;margin-top:4px;display:none}
                .ask-err.on{display:block}
                @media (max-width:640px){.ask-panel{right:8px;left:8px;width:auto;bottom:78px}.ask-fab{right:14px;bottom:14px}}
                </style>
                <button class="ask-fab" id="askFab" type="button" aria-label="打开智能助手">
                  <svg viewBox="0 0 24 24" width="15" height="15" fill="currentColor" aria-hidden="true">
                    <path d="M12 3l1.8 5.2L19 10l-5.2 1.8L12 17l-1.8-5.2L5 10l5.2-1.8z"/>
                    <path d="M18.5 15.5l.8 2.2 2.2.8-2.2.8-.8 2.2-.8-2.2-2.2-.8 2.2-.8z"/>
                  </svg>智能助手</button>
                <section class="ask-panel" id="askPanel" data-page="__ASK_PAGE__" aria-label="INLOE 智能助手">
                  <div class="ask-hd">
                    <div class="grow"><b>INLOE 智能助手</b><div class="sub" id="askScope">招采 · 企业资料 · 人资 · 知识（按权限）</div></div>
                    <select id="askConvSel" aria-label="选择会话"></select>
                    <button class="ask-ic" id="askNew" type="button" title="新对话" aria-label="新对话">＋</button>
                    <button class="ask-ic" id="askClose" type="button" title="收起" aria-label="收起智能助手面板">×</button>
                  </div>
                  <div class="ask-conv-caps" id="askConvCaps" aria-label="当前会话能力标签"></div>
                  <div class="ask-body" id="askBody">
                    <div class="ask-empty"><b>可以直接问我</b>例如：本公司近一年中标金额最高的供应商是谁？<br>也可以让我打开项目文件、人资工作台等页面</div>
                  </div>
                  <div class="ask-ft">
                    <div class="ask-in">
                      <textarea id="askInput" rows="1" placeholder="问数据、文件或制度，也可让助手打开对应页面，Enter 发送"></textarea>
                      <button class="ask-send" id="askSend" type="button">发送</button>
                    </div>
                    <div class="ask-note"><span>答案带引用与口径；查不到会如实说明</span><span id="askState">就绪</span></div>
                    <div class="ask-err" id="askErr"></div>
                  </div>
                </section>
                <script src="/ask-widget.js" defer></script>
                """.replace("__ASK_PAGE__", esc(active == null ? "" : active));
    }

    private static String initial(PilotUserPrincipal user) {
        String name = user.displayName() == null ? "" : user.displayName().trim();
        return name.isEmpty() ? "U" : name.substring(0, 1).toUpperCase();
    }

    private static String errorBanner(String message) {
        return message == null ? "" : "<div class=\"banner bad\">" + esc(message) + "</div>";
    }

    private static int clampSize(int size) {
        return Math.min(100, Math.max(1, size));
    }

    private String submitCard(PilotUserPrincipal user, CsrfToken token, String selectedDocumentId,
            String projectId) {
        if (!"SUBMITTER".equals(user.role()) && !"ADMIN".equals(user.role())) {
            return """
                    <section class="card">
                      <div class="card-h"><h2>创建分析任务</h2></div>
                      <div class="card-b"><p class="hint">当前角色为审批人，提交任务请使用提交人账号。</p></div>
                    </section>
                    """;
        }
        String scopeProject = "ADMIN".equals(user.role()) ? trimToNull(projectId) : user.projectId();
        String docsHref = "/workbench/bid/documents" + (scopeProject == null ? ""
                : "?projectId=" + UriUtils.encodeQueryParam(scopeProject, StandardCharsets.UTF_8));
        String resetHref = "/workbench/tasks" + (scopeProject == null ? ""
                : "?projectId=" + UriUtils.encodeQueryParam(scopeProject, StandardCharsets.UTF_8)) + "#submit";
        List<Map<String, Object>> docs = List.of();
        String loadError = null;
        if ("ADMIN".equals(user.role()) || scopeProject != null) {
            try {
                docs = bidDocuments.listParsedForAnalysis(user.tenantId(), scopeProject, 200);
            } catch (RuntimeException e) {
                loadError = message(e);
            }
        }
        if (docs.isEmpty()) {
            String hint = loadError != null
                    ? "项目文件加载失败：" + loadError
                    : "ADMIN".equals(user.role()) && scopeProject == null
                    ? "当前租户暂无已解析的项目文件，请先在招标工作台「项目文件」上传并解析。"
                    : "当前项目暂无已解析的项目文件，请先在招标工作台「项目文件」上传并解析。";
            return """
                    <section class="card" id="submit">
                      <div class="card-h"><h2>创建分析任务</h2><span class="hint">选择招标工作台已解析的项目文件</span></div>
                      <div class="card-b">
                        <div class="banner warn">__HINT__</div>
                        <div class="actions"><a class="btn primary" href="__DOCS_HREF__">前往招标工作台 · 项目文件</a></div>
                      </div>
                    </section>
                    """
                    .replace("__HINT__", esc(hint))
                    .replace("__DOCS_HREF__", esc(docsHref));
        }
        String options = analysisDocumentOptions(docs, selectedDocumentId, "ADMIN".equals(user.role()));
        return """
                <section class="card" id="submit">
                  <div class="card-h"><h2>创建分析任务</h2><span class="hint">选择招标工作台已解析的项目文件 · 无需重复上传</span></div>
                  <div class="card-b">
                    <form method="post" action="/workbench/tasks">
                      <input type="hidden" name="__CSRF_PARAM__" value="__CSRF_TOKEN__">
                      <div class="form3">
                        <div>
                          <label for="documentId">项目文件 <span class="hint">已解析：READY / PARSED</span></label>
                          <select id="documentId" name="documentId" required>__DOC_OPTIONS__</select>
                        </div>
                        <div>
                          <label for="requirements">分析要求 <span class="hint">可选</span></label>
                          <input id="requirements" name="requirements" type="text" placeholder="如：重点识别资格条件和评分标准">
                        </div>
                        <div class="checkline">
                          <input type="checkbox" id="approvalRequired" name="approvalRequired" checked>
                          <label for="approvalRequired">结果写入前需要审批</label>
                        </div>
                      </div>
                      <details class="more">
                        <summary><span class="lbl-open">展开更多选项</span><span class="lbl-close">收起更多选项</span></summary>
                        <div class="form3">
                          <div>
                            <label for="modelProviderId">模型服务商 <span class="hint">可选</span></label>
                            <select id="modelProviderId" name="modelProviderId">__MODEL_OPTIONS__</select>
                          </div>
                          <div>
                            <label for="model">模型名称 <span class="hint">可选，覆盖服务商默认</span></label>
                            <input id="model" name="model" type="text" placeholder="如：deepseek-chat">
                          </div>
                        </div>
                      </details>
                      <div class="form-foot">
                        <p class="hint form-note">仅列出招标工作台已上传并解析完成的 PDF / Word / 文本文件；Excel 文件请先转为 PDF / DOCX 后重新上传。</p>
                        <div class="actions">
                          <a class="btn secondary" href="__RESET_HREF__">重置</a>
                          <button class="btn primary" type="submit">提交分析任务</button>
                        </div>
                      </div>
                    </form>
                  </div>
                </section>
                """
                .replace("__CSRF_PARAM__", esc(token.getParameterName()))
                .replace("__CSRF_TOKEN__", esc(token.getToken()))
                .replace("__DOC_OPTIONS__", options)
                .replace("__MODEL_OPTIONS__", modelProviderOptions(user))
                .replace("__RESET_HREF__", esc(resetHref));
    }

    private static String analysisDocumentOptions(List<Map<String, Object>> docs, String selected,
            boolean groupByProject) {
        if (!groupByProject) {
            StringBuilder sb = new StringBuilder();
            for (Map<String, Object> doc : docs) {
                sb.append(analysisDocumentOption(doc, selected));
            }
            return sb.toString();
        }
        Map<String, List<Map<String, Object>>> groups = new LinkedHashMap<>();
        for (Map<String, Object> doc : docs) {
            String projectId = str(doc.get("projectId"));
            groups.computeIfAbsent(projectId, key -> new ArrayList<>()).add(doc);
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, List<Map<String, Object>>> entry : groups.entrySet()) {
            Map<String, Object> first = entry.getValue().get(0);
            String projectName = str(first.get("projectName")).trim();
            String label = projectName.isEmpty() ? entry.getKey() : projectName + "（" + entry.getKey() + "）";
            sb.append("<optgroup label=\"").append(esc(label)).append("\">");
            for (Map<String, Object> doc : entry.getValue()) {
                sb.append(analysisDocumentOption(doc, selected));
            }
            sb.append("</optgroup>");
        }
        return sb.toString();
    }

    private static String analysisDocumentOption(Map<String, Object> doc, String selected) {
        String documentId = str(doc.get("documentId"));
        StringBuilder label = new StringBuilder(str(doc.get("filename")));
        label.append(" · ").append(bidKindLabel(str(doc.get("kind"))));
        String subject = str(doc.get("subject")).trim();
        if (!subject.isEmpty()) {
            label.append(" · ").append(subject);
        }
        String version = str(doc.get("version")).trim();
        if (!version.isEmpty()) {
            label.append(" · ").append(version);
        }
        return "<option value=\"" + esc(documentId) + "\""
                + (documentId.equals(selected == null ? "" : selected) ? " selected" : "") + ">"
                + esc(label.toString()) + "</option>";
    }

    private static String bidKindLabel(String kind) {
        if (kind == null || kind.isBlank()) {
            return "文件";
        }
        int index = BidConstants.DOC_KINDS.indexOf(kind);
        return index >= 0 && index < BidConstants.DOC_KIND_LABELS.size()
                ? BidConstants.DOC_KIND_LABELS.get(index) : kind;
    }

    private String modelProviderOptions(PilotUserPrincipal user) {
        List<Map<String, Object>> items;
        try {
            items = modelProviders.list(user.tenantId());
        } catch (RuntimeException e) {
            items = List.of();
        }
        StringBuilder sb = new StringBuilder("<option value=\"\">跟随全局默认</option>");
        for (Map<String, Object> item : items) {
            if (!Boolean.TRUE.equals(item.get("enabled"))) {
                continue;
            }
            String label = String.valueOf(item.get("displayName")) + " · " + item.get("defaultModel")
                    + (Boolean.TRUE.equals(item.get("isDefault")) ? "（默认）" : "");
            sb.append("<option value=\"").append(esc(String.valueOf(item.get("providerId")))).append("\">")
                    .append(esc(label)).append("</option>");
        }
        return sb.toString();
    }

    private static String taskRows(List<TaskSummary> rows) {
        if (rows.isEmpty()) {
            return "<tr><td colspan=\"7\" class=\"empty\">暂无任务</td></tr>";
        }
        StringBuilder sb = new StringBuilder();
        for (TaskSummary row : rows) {
            String href = "/workbench/tasks/" + esc(safeTaskId(row.taskId()));
            boolean generalTask = TaskDomains.isGeneralTask(row.projectId(), row.taskType())
                    || TaskDomains.isGeneralTask(row.projectId(), row.agentId());
            sb.append("<tr><td><a class=\"task-id\" href=\"")
                    .append(href)
                    .append("\">")
                    .append(esc(row.taskId()))
                    .append("</a></td><td>")
                    .append(esc(generalTask ? "通用任务" : blankToDash(row.projectId())))
                    .append("</td><td>")
                    .append(esc(taskTypeLabel(row.taskType())))
                    .append("</td><td><span class=\"badge ")
                    .append(stateClass(row.state()))
                    .append("\">")
                    .append(esc(stateLabel(row.state())))
                    .append("</span></td><td>")
                    .append(esc(row.creator() == null ? "—" : row.creator()))
                    .append("</td><td class=\"meta\">")
                    .append(esc(formatTimeSeconds(row.createdAt())))
                    .append("</td><td><a class=\"link-btn\" href=\"")
                    .append(href)
                    .append("\">查看</a></td></tr>");
        }
        return sb.toString();
    }

    private static String retryForm(
            String taskId, Map<String, Object> snapshot, TaskAccess access,
            PilotUserPrincipal user, CsrfToken token) {
        String state = str(snapshot.get("state"));
        if (!"FAILED".equals(state) && !"TIMEOUT".equals(state)) {
            return "";
        }
        boolean owner = access != null && user.userId().equals(access.createdBy());
        if (!owner && !"ADMIN".equals(user.role())) {
            return "";
        }
        return """
                <form class="inline-form" method="post" action="/workbench/tasks/__TASK_ID__/retry">
                  <input type="hidden" name="__CSRF_PARAM__" value="__CSRF_TOKEN__">
                  <button class="btn secondary small" type="submit">重试任务</button>
                </form>
                """
                .replace("__TASK_ID__", esc(safeTaskId(taskId)))
                .replace("__CSRF_PARAM__", esc(token.getParameterName()))
                .replace("__CSRF_TOKEN__", esc(token.getToken()));
    }

    /** 当前活动：运行中取最新事件的文案，供页面与 SSE 实时展示“正在做什么”。 */
    private static String activityText(Map<String, Object> snapshot) {
        String state = str(snapshot.get("state"));
        if ("WAITING_APPROVAL".equals(state)) {
            return "等待人工审批";
        }
        if (TERMINAL.contains(state)) {
            return "—";
        }
        if (snapshot.get("events") instanceof List<?> list && !list.isEmpty()
                && list.get(list.size() - 1) instanceof Map<?, ?> raw) {
            Map<String, Object> event = EventDescriptions.view(raw);
            String label = str(event.get("label"));
            String detail = str(event.get("detail"));
            return detail.isEmpty() ? label : label + " · " + detail;
        }
        return stateLabel(state);
    }

    private static String cancelForm(
            String taskId, Map<String, Object> snapshot, TaskAccess access,
            PilotUserPrincipal user, CsrfToken token) {
        if (TERMINAL.contains(str(snapshot.get("state")))) {
            return "";
        }
        boolean owner = access != null && user.userId().equals(access.createdBy());
        if (!owner && !"ADMIN".equals(user.role())) {
            return "";
        }
        return """
                <form class="inline-form" method="post" action="/workbench/tasks/__TASK_ID__/cancel">
                  <input type="hidden" name="__CSRF_PARAM__" value="__CSRF_TOKEN__">
                  <button class="btn danger small" type="submit">取消任务</button>
                </form>
                """
                .replace("__TASK_ID__", esc(safeTaskId(taskId)))
                .replace("__CSRF_PARAM__", esc(token.getParameterName()))
                .replace("__CSRF_TOKEN__", esc(token.getToken()));
    }

    private static String detailNotice(Map<String, Object> snapshot) {
        if (!Boolean.TRUE.equals(snapshot.get("degraded"))) {
            return "";
        }
        String reason = str(snapshot.get("degradedReason"));
        String label = "GATEWAY_UNREACHABLE".equals(reason) ? "网关不可达" : "网关暂不可用";
        return "<p class=\"msg warn\">" + esc(label)
                + "，当前展示本地最近投影；待审批明细暂不可查，可稍后刷新。</p>";
    }

    private static String events(Map<String, Object> snapshot) {
        if (!(snapshot.get("events") instanceof List<?> list) || list.isEmpty()) {
            return "<p class=\"hint\">暂无本地事件。</p>";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = list.size() - 1; i >= 0; i--) {
            if (!(list.get(i) instanceof Map<?, ?> raw)) {
                continue;
            }
            Map<String, Object> event = EventDescriptions.view(raw);
            sb.append(eventRow(event));
        }
        return sb.toString();
    }

    private static String eventRow(Map<String, Object> event) {
        String detail = str(event.get("detail"));
        String thinking = "";
        if ("AGENT_THINKING".equals(str(event.get("type")))) {
            thinking = "<button class=\"btn secondary small thinking-btn\" type=\"button\" data-turn=\""
                    + esc(str(event.get("turn")))
                    + "\" data-step=\""
                    + esc(str(event.get("step")))
                    + "\">查看思考</button><pre class=\"thinking-text\" hidden></pre>";
        }
        return "<div class=\"event\"><span class=\"tag\">#"
                + esc(str(event.get("seq")))
                + "</span> <strong>"
                + esc(str(event.get("label")))
                + "</strong> <span class=\"hint\">"
                + esc(formatEventTime(event.get("at")))
                + "</span>"
                + (detail.isEmpty() ? "" : "<p class=\"event-detail\">" + esc(detail) + "</p>")
                + thinking
                + "</div>";
    }

    private static String lastEventText(Map<String, Object> snapshot) {
        if (snapshot.get("events") instanceof List<?> list && !list.isEmpty()
                && list.get(list.size() - 1) instanceof Map<?, ?> raw) {
            Map<String, Object> event = EventDescriptions.view(raw);
            return "#" + str(event.get("seq")) + " " + str(event.get("label"));
        }
        return str(snapshot.get("lastEventId"));
    }

    private static String formatEventTime(Object value) {
        String text = str(value);
        if (text.isEmpty()) {
            return "";
        }
        try {
            return java.time.Instant.parse(text)
                    .atZone(java.time.ZoneId.systemDefault())
                    .format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm:ss"));
        } catch (RuntimeException e) {
            return text;
        }
    }

    private static String approvals(
            String taskId, Map<String, Object> snapshot, TaskAccess access,
            PilotUserPrincipal user, CsrfToken token) {
        if (!(snapshot.get("approvals") instanceof List<?> list) || list.isEmpty()) {
            boolean available = !Boolean.FALSE.equals(snapshot.get("approvalsAvailable"));
            return available
                    ? "<p class=\"hint\">暂无审批记录。</p>"
                    : "<p class=\"hint\">网关暂不可用，待审批明细暂不可查。</p>";
        }
        boolean approver = "APPROVER".equals(user.role()) || "ADMIN".equals(user.role());
        boolean notCreator = access == null || access.createdBy() == null
                || !user.userId().equals(access.createdBy());
        boolean canApprove = approver && notCreator;
        StringBuilder sb = new StringBuilder();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> approval)) {
                continue;
            }
            boolean resolved = Boolean.TRUE.equals(approval.get("resolved"));
            String decision = str(approval.get("decision"));
            String tool = str(approval.get("tool"));
            String level = str(approval.get("level"));
            String reason = str(approval.get("reason"));
            sb.append("<div class=\"approval\">");
            if (!tool.isBlank() || !level.isBlank()) {
                sb.append("<p>");
                if (!tool.isBlank()) {
                    sb.append("<strong>").append(esc(tool)).append("</strong> ");
                }
                if (!level.isBlank()) {
                    sb.append("<span class=\"tag\">").append(esc(level)).append("</span>");
                }
                sb.append("</p>");
            }
            if (!reason.isBlank()) {
                sb.append("<p class=\"hint\">").append(esc(reason)).append("</p>");
            }
            if (!resolved) {
                sb.append("<p>待审批 · 申请时间 ").append(esc(formatEventTime(approval.get("requestedAt")))).append("</p>");
                if (canApprove) {
                    sb.append("""
                            <form method="post" action="/workbench/tasks/__TASK_ID__/approve">
                              <input type="hidden" name="__CSRF_PARAM__" value="__CSRF_TOKEN__">
                              <input type="hidden" name="approvalId" value="__APPROVAL_ID__">
                              <label for="reason-__APPROVAL_ID__">审批意见（可选）</label>
                              <textarea id="reason-__APPROVAL_ID__" name="reason" placeholder="填写通过或拒绝的依据"></textarea>
                              <div class="actions">
                                <button class="btn primary small" type="submit" name="decision" value="approve">通过</button>
                                <button class="btn danger small" type="submit" name="decision" value="reject">拒绝</button>
                              </div>
                            </form>
                            """
                            .replace("__TASK_ID__", esc(safeTaskId(taskId)))
                            .replace("__CSRF_PARAM__", esc(token.getParameterName()))
                            .replace("__CSRF_TOKEN__", esc(token.getToken()))
                            .replace("__APPROVAL_ID__", esc(str(approval.get("approvalId")))));
                } else {
                    sb.append("<p class=\"hint\">当前账号不能审批该任务（需审批人角色，且不能审批自己创建的任务）。</p>");
                }
            } else {
                boolean approved = "approve".equals(decision);
                String reviewer = str(approval.get("reviewerId"));
                sb.append("<p class=\"approval-state\"><span class=\"badge ")
                        .append(approved ? "ok" : "bad")
                        .append("\">")
                        .append(approved ? "已通过" : "已拒绝")
                        .append("</span><span class=\"muted\">审批人</span><span class=\"tag\" title=\"")
                        .append(esc(reviewer))
                        .append("\">")
                        .append(esc(shortActor(reviewer)))
                        .append("</span><span class=\"muted\">")
                        .append(esc(formatEventTime(approval.get("resolvedAt"))))
                        .append("</span></p>");
            }
            sb.append("</div>");
        }
        return sb.toString();
    }

    private static String shortActor(String id) {
        if (id == null || id.length() <= 14) {
            return id == null ? "" : id;
        }
        return id.substring(0, 8) + "…" + id.substring(id.length() - 4);
    }

    private static String resultHint(Map<String, Object> snapshot) {
        Object result = snapshot.get("result");
        if (result instanceof Map<?, ?> map) {
            if (isTenderAnalysis(map)) {
                return "tender-analysis/v1.1";
            }
            if (isSolutionEnvelope(map)) {
                return "结构化结果信封";
            }
            return "JSON 结果";
        }
        String project = str(snapshot.get("projectId"));
        boolean general = TaskDomains.GENERAL.equals(str(snapshot.get("domain")))
                || TaskDomains.isGeneralTask(project, str(snapshot.get("agentProfile")))
                || TaskDomains.isGeneralTask(project, str(snapshot.get("taskType")));
        return general ? "结构化结果信封" : "tender-analysis/v1.1";
    }

    private String result(Map<String, Object> snapshot) {
        return renderResultHtml(snapshot.get("result"));
    }

    /** 任务结果结构化渲染，供任务详情与招标工作台项目文件页共用。 */
    public static String renderResultHtml(Object result) {
        if (result == null) {
            return "<p class=\"empty\">任务尚未产出结果。</p>";
        }
        if (result instanceof Map<?, ?> map && isTenderAnalysis(map)) {
            return tenderAnalysis(map);
        }
        if (result instanceof Map<?, ?> map && isSolutionEnvelope(map)) {
            return solutionEnvelope(map);
        }
        try {
            return "<pre data-result-ready=\"true\">"
                    + esc(RESULT_MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(result)) + "</pre>";
        } catch (Exception e) {
            return "<p class=\"msg error\" data-result-ready=\"true\">结果无法序列化："
                    + esc(e.getMessage()) + "</p>";
        }
    }

    private static boolean isTenderAnalysis(Map<?, ?> map) {
        return map.containsKey("schemaVersion")
                || map.containsKey("overview")
                || map.containsKey("qualifications")
                || map.containsKey("scoring");
    }

    private static boolean isSolutionEnvelope(Map<?, ?> map) {
        if (!(map.get("data") instanceof Map<?, ?> data)) {
            return false;
        }
        return data.containsKey("summary")
                || data.containsKey("decision")
                || data.containsKey("next_steps")
                || data.containsKey("risk_notes")
                || data.containsKey("citations");
    }

    /** 行业方案/通用域结果信封（summary/decision/next_steps/risk_notes/citations/issues）可读化渲染。 */
    private static String solutionEnvelope(Map<?, ?> map) {
        Map<?, ?> data = asMap(map.get("data"));
        StringBuilder sb = new StringBuilder("<div class=\"analysis solution-result\" data-result-ready=\"true\">");
        String status = str(map.get("status")).trim();
        if (!status.isEmpty()) {
            String label = switch (status) {
                case "ok" -> "正常完成";
                case "uncertain" -> "信息不足";
                case "error" -> "执行异常";
                default -> status;
            };
            String cls = "ok".equals(status) ? "msg ok" : "error".equals(status) ? "msg error" : "msg warn";
            sb.append("<p class=\"").append(cls).append("\">结果状态：").append(esc(label)).append("</p>");
        }
        String summary = str(data.get("summary")).trim();
        if (!summary.isEmpty()) {
            sb.append("<p class=\"analysis-summary\">").append(esc(summary)).append("</p>");
        }
        String decision = str(data.get("decision")).trim();
        if (!decision.isEmpty()) {
            sb.append("<section><h3>建议结论</h3><p>").append(esc(decision)).append("</p></section>");
        }
        appendSolutionList(sb, "下一步", data.get("next_steps"), true);
        appendSolutionList(sb, "风险提示", data.get("risk_notes"), false);
        appendSolutionList(sb, "引用来源", data.get("citations"), false);
        appendSolutionIssues(sb, map.get("issues"));
        sb.append(analysisMeta(map));
        sb.append("</div>");
        return sb.toString();
    }

    private static void appendSolutionList(StringBuilder sb, String title, Object raw, boolean ordered) {
        List<String> items = new ArrayList<>();
        for (Object entry : asList(raw)) {
            String text = solutionItemText(entry);
            if (!text.isEmpty()) {
                items.add(text);
            }
        }
        if (items.isEmpty()) {
            return;
        }
        sb.append("<section><h3>").append(esc(title)).append("</h3><")
                .append(ordered ? "ol" : "ul").append(">");
        for (String item : items) {
            sb.append("<li>").append(esc(item)).append("</li>");
        }
        sb.append("</").append(ordered ? "ol" : "ul").append("></section>");
    }

    private static void appendSolutionIssues(StringBuilder sb, Object raw) {
        List<String> items = new ArrayList<>();
        for (Object entry : asList(raw)) {
            if (entry instanceof Map<?, ?> issue) {
                String code = str(issue.get("code")).trim();
                String message = str(issue.get("message")).trim();
                if (!code.isEmpty() || !message.isEmpty()) {
                    items.add((code.isEmpty() ? "" : "[" + code + "] ") + message);
                }
            } else {
                String text = str(entry).trim();
                if (!text.isEmpty()) {
                    items.add(text);
                }
            }
        }
        if (items.isEmpty()) {
            return;
        }
        sb.append("<section><h3>问题与不确定项</h3><ul>");
        for (String item : items) {
            sb.append("<li>").append(esc(item)).append("</li>");
        }
        sb.append("</ul></section>");
    }

    private static String solutionItemText(Object entry) {
        if (entry == null) {
            return "";
        }
        if (entry instanceof String text) {
            return text.trim();
        }
        if (entry instanceof Map<?, ?> map) {
            for (String key : List.of("title", "name", "documentName", "label", "text")) {
                String value = str(map.get(key)).trim();
                if (!value.isEmpty()) {
                    return value;
                }
            }
            return "";
        }
        return String.valueOf(entry).trim();
    }

    private static String tenderAnalysis(Map<?, ?> map) {
        StringBuilder sb = new StringBuilder("<div class=\"analysis\" data-result-ready=\"true\">");
        String summary = str(map.get("summary")).trim();
        if (!summary.isEmpty()) {
            sb.append("<p class=\"analysis-summary\">").append(esc(summary)).append("</p>");
        }
        if ("failed".equals(str(map.get("status")))) {
            String errorCode = str(map.get("errorCode")).trim();
            sb.append("<p class=\"msg error\">解析失败")
                    .append(errorCode.isEmpty() ? "" : "（" + esc(errorCode) + "）")
                    .append("</p>");
        }
        sb.append(checklistSection(asMap(map.get("checklist")), asList(map.get("risks")), str(map.get("taskId"))));
        sb.append(overviewSection(asMap(map.get("overview"))));
        sb.append(qualificationsSection(asList(map.get("qualifications"))));
        sb.append(scoringSection(asMap(map.get("scoring"))));
        sb.append(keyTermsSection(asList(map.get("keyTerms"))));
        sb.append(risksSection(asList(map.get("risks"))));
        sb.append(clarificationsSection(asList(map.get("clarifications"))));
        sb.append(analysisMeta(map));
        sb.append("</div>");
        return sb.toString();
    }

    /** 清单覆盖率卡片：覆盖/总数、未命中与未判定条目下钻、清单外新增计数、CSV 导出。 */
    private static String checklistSection(Map<?, ?> checklist, List<?> risks, String taskId) {
        List<?> findings = asList(checklist.get("findings"));
        if (findings.isEmpty()) {
            return "";
        }
        int total = intValue(checklist.get("total"));
        int covered = intValue(checklist.get("covered"));
        int missed = intValue(checklist.get("missed"));
        int notApplicable = intValue(checklist.get("notApplicable"));
        int unjudged = intValue(checklist.get("unjudged"));
        Double rate = numberValue(checklist.get("coverageRate"));
        Double threshold = numberValue(checklist.get("threshold"));
        if (threshold == null) {
            threshold = 0.9;
        }
        boolean manual = Boolean.TRUE.equals(checklist.get("needsManualReview"));
        int extras = 0;
        for (Object raw : risks) {
            if (str(asMap(raw).get("checklistItemId")).trim().isEmpty()) {
                extras++;
            }
        }
        String profileId = str(checklist.get("profileId")).trim();
        String version = str(checklist.get("version")).trim();
        double percent = rate == null ? 0 : rate * 100;
        StringBuilder sb = new StringBuilder("<section><h3>清单覆盖率</h3>");
        sb.append("<div class=\"score-line\">");
        if (!profileId.isEmpty()) {
            sb.append("<span>清单 ").append(esc(profileId))
                    .append(version.isEmpty() ? "" : " · v" + esc(version)).append("</span>");
        }
        sb.append("<span>覆盖 ").append(covered).append(" / ").append(total)
                .append("（").append(percentText(percent)).append("）</span>");
        sb.append("<span>未命中 ").append(missed).append("</span>");
        sb.append("<span>不适用 ").append(notApplicable).append("</span>");
        sb.append("<span>未判定 ").append(unjudged).append("</span>");
        sb.append("<span>清单外新增 ").append(extras).append("</span>");
        if (!taskId.isBlank()) {
            sb.append("<a class=\"btn\" href=\"/api/tasks/").append(esc(taskId))
                    .append("/result/coverage.csv\">导出覆盖率 CSV</a>");
        }
        sb.append("</div>");
        sb.append("<div class=\"coverage-bar\"><span style=\"width:")
                .append(percentText(percent)).append("\"></span></div>");
        if (manual) {
            sb.append("<p class=\"msg warn\">覆盖率 ").append(percentText(percent))
                    .append(" 低于阈值 ").append(percentText(threshold * 100))
                    .append("%，需人工复核；未命中与未判定条目见下表。</p>");
        }
        int shown = 0;
        StringBuilder rows = new StringBuilder();
        for (Object raw : findings) {
            Map<?, ?> item = asMap(raw);
            String verdict = str(item.get("verdict"));
            if ("hit".equals(verdict) || "na".equals(verdict)) {
                continue;
            }
            if (shown >= 100) {
                break;
            }
            shown++;
            rows.append("<tr><td>").append(esc(str(item.get("group")))).append("</td>")
                    .append("<td>").append(esc(str(item.get("clause")))).append("</td>")
                    .append("<td>").append(esc(str(item.get("content")))).append("</td>")
                    .append("<td>").append(checklistVerdictBadge(verdict)).append("</td>")
                    .append("<td>").append(esc(str(item.get("note")))).append("</td>")
                    .append("<td>").append(evidenceHtml(item.get("evidence"))).append("</td></tr>");
        }
        if (rows.isEmpty()) {
            sb.append("<p class=\"empty\">清单条目全部命中或标记为不适用。</p>");
        } else {
            sb.append("<div class=\"table-wrap\"><table><thead><tr><th>分组</th><th>条款号</th>")
                    .append("<th>条目内容</th><th>判定</th><th>理由</th><th>原文定位</th></tr></thead><tbody>")
                    .append(rows).append("</tbody></table></div>");
            int expected = missed + unjudged;
            if (expected > shown) {
                sb.append("<p class=\"hint\">另有 ").append(expected - shown)
                        .append(" 条未展示，完整清单请导出覆盖率 CSV。</p>");
            }
        }
        return sb.append("</section>").toString();
    }

    private static String checklistVerdictBadge(String verdict) {
        return switch (verdict) {
            case "miss" -> "<span class=\"badge bad\">未命中</span>";
            case "unjudged" -> "<span class=\"badge warn\">未判定</span>";
            case "na" -> "<span class=\"badge muted\">不适用</span>";
            default -> "<span class=\"badge ok\">命中</span>";
        };
    }

    private static String percentText(double percent) {
        return new java.text.DecimalFormat("0.0").format(percent) + "%";
    }

    private static int intValue(Object value) {
        Double number = numberValue(value);
        return number == null ? 0 : number.intValue();
    }

    private static String overviewSection(Map<?, ?> overview) {
        String[][] labels = {
                {"projectName", "项目名称"},
                {"tenderer", "招标人 / 采购人"},
                {"budget", "项目预算"},
                {"controlPrice", "最高限价 / 控制价"},
                {"locations", "项目地点"},
                {"scope", "采购 / 招标范围"},
                {"duration", "服务期 / 工期"},
                {"bidDeadline", "投标截止"},
                {"bidBond", "投标保证金"},
                {"paymentTerms", "付款方式"},
        };
        StringBuilder rows = new StringBuilder();
        for (String[] label : labels) {
            String value = str(overview.get(label[0])).trim();
            if (!value.isEmpty()) {
                rows.append("<dt>").append(esc(label[1])).append("</dt><dd>").append(esc(value)).append("</dd>");
            }
        }
        if (rows.isEmpty()) {
            return "";
        }
        return "<section><h3>项目概况</h3><dl class=\"analysis-kv\">" + rows + "</dl></section>";
    }

    private static String qualificationsSection(List<?> items) {
        StringBuilder sb = new StringBuilder("<section><h3>资格条件</h3>");
        if (items.isEmpty()) {
            return sb.append("<p class=\"empty\">未识别到资格条件。</p></section>").toString();
        }
        sb.append("<div class=\"table-wrap\"><table><thead><tr><th>#</th><th>类别</th><th>资格条件</th>")
                .append("<th>属性</th><th>原文定位</th><th>置信度</th></tr></thead><tbody>");
        int index = 1;
        for (Object raw : items) {
            Map<?, ?> item = asMap(raw);
            String requirement = str(item.get("requirement")).trim();
            if (requirement.isEmpty()) {
                requirement = str(asMap(item.get("evidence")).get("quote")).trim();
            }
            sb.append("<tr><td>").append(index++).append("</td>")
                    .append("<td>").append(esc(str(item.get("category")))).append("</td>")
                    .append("<td>").append(esc(requirement)).append("</td>")
                    .append("<td>").append(qualificationBadges(item)).append("</td>")
                    .append("<td>").append(evidenceHtml(item.get("evidence"))).append("</td>")
                    .append("<td>").append(confidenceText(item.get("confidence"))).append("</td></tr>");
        }
        return sb.append("</tbody></table></div></section>").toString();
    }

    private static String qualificationBadges(Map<?, ?> item) {
        Boolean disqualifying = boolValue(item.get("disqualifying"));
        Boolean mandatory = boolValue(item.get("mandatory"));
        if (Boolean.TRUE.equals(disqualifying)) {
            return "<span class=\"badge bad\">不满足即废标</span>";
        }
        if (Boolean.TRUE.equals(mandatory)) {
            return "<span class=\"badge warn\">强制</span>";
        }
        if (Boolean.FALSE.equals(mandatory)) {
            return "<span class=\"badge muted\">参考</span>";
        }
        return "<span class=\"badge muted\">未标注</span>";
    }

    private static String scoringSection(Map<?, ?> scoring) {
        List<?> items = asList(scoring.get("items"));
        StringBuilder sb = new StringBuilder("<section><h3>评分办法与分值</h3>");
        String method = str(scoring.get("method")).trim();
        Double total = numberValue(scoring.get("totalScore"));
        Double price = numberValue(scoring.get("priceWeight"));
        if (!method.isEmpty() || total != null || price != null) {
            sb.append("<div class=\"score-line\">");
            if (!method.isEmpty()) {
                sb.append("<span>评标方法：").append(esc(method)).append("</span>");
            }
            if (total != null) {
                sb.append("<span>总分：").append(numberText(total)).append("</span>");
            }
            if (price != null) {
                sb.append("<span>价格权重：").append(numberText(price)).append("</span>");
            }
            sb.append("</div>");
        }
        if (items.isEmpty()) {
            return sb.append("<p class=\"empty\">未识别到明确分值的评分项。</p></section>").toString();
        }
        double sum = 0;
        int scored = 0;
        sb.append("<div class=\"table-wrap\"><table><thead><tr><th>类别</th><th>评分项</th><th>分值</th>")
                .append("<th>评分标准</th><th>原文定位</th></tr></thead><tbody>");
        for (Object raw : items) {
            Map<?, ?> item = asMap(raw);
            Double maxScore = numberValue(item.get("maxScore"));
            if (maxScore != null) {
                sum += maxScore;
                scored++;
            }
            sb.append("<tr><td>").append(esc(str(item.get("category")))).append("</td>")
                    .append("<td>").append(esc(str(item.get("item")))).append("</td>")
                    .append("<td>").append(maxScore == null ? "—" : numberText(maxScore)).append("</td>")
                    .append("<td>").append(esc(str(item.get("criteria"))))
                    .append(evidenceHtml(item.get("evidence"))).append("</td>")
                    .append("<td>").append(confidenceText(item.get("confidence"))).append("</td></tr>");
        }
        sb.append("</tbody></table></div>");
        if (total != null && scored == items.size() && Math.abs(sum - total) > 0.01) {
            sb.append("<p class=\"msg warn\">分项合计 ").append(numberText(sum))
                    .append(" 分，与总分 ").append(numberText(total))
                    .append(" 分不一致，请复核原文。</p>");
        }
        return sb.append("</section>").toString();
    }

    private static String keyTermsSection(List<?> items) {
        if (items.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("<section><h3>关键商务条款</h3>")
                .append("<div class=\"table-wrap\"><table><thead><tr><th>条款</th><th>内容</th><th>原文定位</th>")
                .append("</tr></thead><tbody>");
        for (Object raw : items) {
            Map<?, ?> item = asMap(raw);
            sb.append("<tr><td>").append(esc(str(item.get("term")))).append("</td>")
                    .append("<td>").append(esc(str(item.get("value")))).append("</td>")
                    .append("<td>").append(evidenceHtml(item.get("evidence"))).append("</td></tr>");
        }
        return sb.append("</tbody></table></div></section>").toString();
    }

    private static String risksSection(List<?> items) {
        StringBuilder sb = new StringBuilder("<section><h3>废标与合规风险</h3>");
        if (items.isEmpty()) {
            return sb.append("<p class=\"empty\">未识别到废标或合规风险。</p></section>").toString();
        }
        sb.append("<div class=\"table-wrap\"><table><thead><tr><th>类型</th><th>风险描述</th><th>后果</th>")
                .append("<th>原文定位</th><th>置信度</th></tr></thead><tbody>");
        for (Object raw : items) {
            Map<?, ?> item = asMap(raw);
            sb.append("<tr><td>").append(esc(str(item.get("type")))).append("</td>")
                    .append("<td>").append(esc(str(item.get("description")))).append("</td>")
                    .append("<td>").append(esc(str(item.get("consequence")))).append("</td>")
                    .append("<td>").append(evidenceHtml(item.get("evidence"))).append("</td>")
                    .append("<td>").append(confidenceText(item.get("confidence"))).append("</td></tr>");
        }
        return sb.append("</tbody></table></div></section>").toString();
    }

    private static String clarificationsSection(List<?> items) {
        StringBuilder sb = new StringBuilder("<section><h3>需澄清问题</h3>");
        if (items.isEmpty()) {
            return sb.append("<p class=\"empty\">暂无需要澄清的问题。</p></section>").toString();
        }
        sb.append("<div class=\"table-wrap\"><table><thead><tr><th>问题</th><th>原因 / 影响</th><th>原文定位</th>")
                .append("</tr></thead><tbody>");
        for (Object raw : items) {
            Map<?, ?> item = asMap(raw);
            sb.append("<tr><td>").append(esc(str(item.get("question")))).append("</td>")
                    .append("<td>").append(esc(str(item.get("reason")))).append("</td>")
                    .append("<td>").append(evidenceHtml(item.get("evidence"))).append("</td></tr>");
        }
        return sb.append("</tbody></table></div></section>").toString();
    }

    private static String analysisMeta(Map<?, ?> map) {
        Map<?, ?> generatedBy = asMap(map.get("generatedBy"));
        List<String> parts = new ArrayList<>();
        String model = str(generatedBy.get("model")).trim();
        String provider = str(generatedBy.get("provider")).trim();
        String runtime = str(generatedBy.get("runtime")).trim();
        String promptVersion = str(map.get("promptVersion")).trim();
        String schemaVersion = str(map.get("schemaVersion")).trim();
        if (!model.isEmpty()) {
            parts.add("模型 " + model);
        }
        if (!provider.isEmpty()) {
            parts.add("服务商 " + provider);
        }
        if (!runtime.isEmpty()) {
            parts.add("运行时 " + runtime);
        }
        if (!promptVersion.isEmpty()) {
            parts.add("提示词 " + promptVersion);
        }
        if (!schemaVersion.isEmpty()) {
            parts.add("结果版本 " + schemaVersion);
        }
        Double elapsed = numberValue(map.get("elapsedMs"));
        if (elapsed != null) {
            parts.add("耗时 " + numberText(elapsed) + "ms");
        }
        return parts.isEmpty() ? "" : "<p class=\"hint\">" + esc(String.join(" · ", parts)) + "</p>";
    }

    private static String evidenceHtml(Object raw) {
        Map<?, ?> evidence = asMap(raw);
        String section = str(evidence.get("section")).trim();
        String page = str(evidence.get("page")).trim();
        String quote = str(evidence.get("quote")).trim();
        if (section.isEmpty() && page.isEmpty() && quote.isEmpty()) {
            return "<span class=\"muted\">未提供</span>";
        }
        StringBuilder sb = new StringBuilder("<div class=\"evidence\">");
        if (!section.isEmpty()) {
            sb.append("<span class=\"tag\">").append(esc(section)).append("</span> ");
        }
        if (!page.isEmpty()) {
            sb.append("<span class=\"muted\">")
                    .append(page.matches("\\d+") ? "第 " + esc(page) + " 页" : esc(page))
                    .append("</span> ");
        }
        if (!quote.isEmpty()) {
            sb.append("<q>").append(esc(quote)).append("</q>");
        }
        return sb.append("</div>").toString();
    }

    private static String confidenceText(Object value) {
        Double number = numberValue(value);
        if (number != null) {
            double normalized = number > 1 && number <= 100 ? number / 100 : number;
            return Math.round(Math.max(0, Math.min(1, normalized)) * 100) + "%";
        }
        String text = str(value).trim();
        return text.isEmpty() ? "—" : esc(text);
    }

    private static Map<?, ?> asMap(Object value) {
        return value instanceof Map<?, ?> map ? map : Map.of();
    }

    private static List<?> asList(Object value) {
        return value instanceof List<?> list ? list : List.of();
    }

    private static Boolean boolValue(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof Number number) {
            return number.intValue() != 0;
        }
        String text = str(value).trim().toLowerCase();
        if (Set.of("true", "yes", "1", "是", "必须", "强制").contains(text)) {
            return true;
        }
        if (Set.of("false", "no", "0", "否", "非", "不属于").contains(text)) {
            return false;
        }
        return null;
    }

    private static Double numberValue(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        String text = str(value).replace(",", "").trim();
        if (text.isEmpty()) {
            return null;
        }
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("-?\\d+(?:\\.\\d+)?")
                .matcher(text);
        return matcher.find() ? Double.valueOf(matcher.group()) : null;
    }

    private static String numberText(Double value) {
        if (value == null) {
            return "—";
        }
        return value == Math.rint(value) ? String.valueOf(value.longValue()) : String.valueOf(value);
    }

    static String errorPage(String title, String message, PilotUserPrincipal user, CsrfToken token) {
        String body = """
                <div class="page-head">
                  <div><h1>__TITLE__</h1><p class="sub">请求未能完成</p></div>
                </div>
                <div class="banner bad">__MESSAGE__</div>
                <div class="actions"><a class="btn primary" href="/workbench/tasks">返回任务看板</a></div>
                """;
        return page(shell(user, token, "tasks", title, body),
                values(
                        "__TITLE__", esc(title),
                        "__MESSAGE__", esc(message)));
    }

    static String banners(Model model) {
        Object error = model.getAttribute("error");
        Object notice = model.getAttribute("notice");
        StringBuilder sb = new StringBuilder();
        if (notice != null) {
            sb.append("<div class=\"banner ok\">").append(esc(String.valueOf(notice))).append("</div>");
        }
        if (error != null) {
            sb.append("<div class=\"banner bad\">").append(esc(String.valueOf(error))).append("</div>");
        }
        return sb.toString();
    }

    static String page(String body, Map<String, String> values) {
        String html = """
                <!doctype html>
                <html lang="zh-CN">
                <head>
                  <meta charset="utf-8">
                  <meta name="viewport" content="width=device-width, initial-scale=1">
                  <link rel="icon" href="data:,">
                  <title>业务工作台 · INLOE 试点</title>
                  __HEAD__
                  <style>__STYLE__</style>
                </head>
                <body>
                __BODY__
                </body>
                </html>
                """
                .replace("__STYLE__", STYLE)
                .replace("__BODY__", body);
        for (Map.Entry<String, String> entry : values.entrySet()) {
            html = html.replace(entry.getKey(), entry.getValue() == null ? "" : entry.getValue());
        }
        return html.replace("__HEAD__", "");
    }

    static Map<String, String> values(String... pairs) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put(pairs[i], pairs[i + 1]);
        }
        return map;
    }

    static ResponseEntity<String> html(String body) {
        return ResponseEntity.ok().contentType(new MediaType("text", "html", StandardCharsets.UTF_8)).body(body);
    }

    static ResponseEntity<String> html(String body, int status) {
        return ResponseEntity.status(status)
                .contentType(new MediaType("text", "html", StandardCharsets.UTF_8))
                .body(body);
    }

    private static String filename(MultipartFile file) {
        String original = file.getOriginalFilename();
        if (original == null || original.isBlank()) {
            return "招标文件.txt";
        }
        String normalized = original.replace('\\', '/');
        return normalized.substring(normalized.lastIndexOf('/') + 1);
    }

    static String message(Throwable error) {
        if (error instanceof AccessDeniedException) {
            return "无权执行该操作";
        }
        if (error instanceof RestClientResponseException response) {
            String body = response.getResponseBodyAsString();
            try {
                Map<?, ?> parsed = ERROR_MAPPER.readValue(body, Map.class);
                if (parsed.get("error") instanceof Map<?, ?> detail && detail.get("message") != null) {
                    return String.valueOf(detail.get("message"));
                }
            } catch (Exception ignored) {
                // 非标准错误体，退回状态码
            }
            return "网关返回 " + response.getStatusCode().value();
        }
        if (error instanceof RestClientException) {
            return "网关暂不可用，请稍后重试";
        }
        String text = error.getMessage();
        return text == null || text.isBlank() ? "操作失败" : text;
    }

    private static String roleLabel(String role) {
        return switch (role) {
            case "ADMIN" -> "管理员";
            case "SUBMITTER" -> "提交人";
            case "APPROVER" -> "审批人";
            case "ANALYST" -> "分析员";
            case "SUPPLIER" -> "供应商";
            default -> role;
        };
    }

    private static String projectLabel(PilotUserPrincipal user) {
        return user.projectId() == null ? "全部项目" : user.projectId();
    }

    private static String orgLabel(PilotUserPrincipal user) {
        if (user.orgName() != null && !user.orgName().isBlank()) {
            return user.orgName();
        }
        return user.orgId() == null || user.orgId().isBlank() ? "未分配组织" : user.orgId();
    }

    private static String stateLabel(String state) {
        return EventDescriptions.stateLabel(state);
    }

    private static String stateClass(String state) {
        return switch (state) {
            case "COMPLETED" -> "ok";
            case "FAILED", "TIMEOUT" -> "bad";
            case "CANCELLED" -> "muted";
            case "WAITING_APPROVAL" -> "warn";
            case "RUNNING", "QUEUED", "AUTHORIZED", "CREATED" -> "run";
            default -> "muted";
        };
    }

    private static String safeTaskId(String taskId) {
        return taskId == null ? "" : taskId.replaceAll("[^A-Za-z0-9_-]", "");
    }

    private void audit(PilotUserPrincipal user, String action, String object, Map<String, Object> detail) {
        persistence.recordAudit(user.tenantId(), user.userId(), "HUMAN", action, object, detail);
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String blankToDash(String value) {
        return value == null || value.isBlank() ? "—" : value;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    static String esc(String value) {
        return HtmlUtils.htmlEscape(value == null ? "" : value);
    }
}
