package com.inloe.poc.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inloe.poc.auth.PilotUserPrincipal;
import com.inloe.poc.notice.NoticeArticleAiClassifier;
import com.inloe.poc.notice.NoticeArticlePushService;
import com.inloe.poc.notice.NoticeSiteCrawlService;
import com.inloe.poc.notice.NoticeSiteRepository;
import com.inloe.poc.persistence.TaskPersistence;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;

class NoticeSiteControllerTest {

    @Test
    void normalizesManualCategoriesByAliasKeyAndTaxonomyOrder() {
        assertEquals("发改部门,新材料",
                NoticeSiteController.normalizeManualAiCategories(List.of("BA", "发改委，NDRC")));
        assertEquals("发改部门,工信部门",
                NoticeSiteController.normalizeManualAiCategories(List.of("发改部门", "工信部门")));
    }

    @Test
    void rejectsUnknownEmptyOrMissingManualCategories() {
        assertThrows(IllegalArgumentException.class,
                () -> NoticeSiteController.normalizeManualAiCategories(null));
        assertThrows(IllegalArgumentException.class,
                () -> NoticeSiteController.normalizeManualAiCategories(List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> NoticeSiteController.normalizeManualAiCategories(List.of(" , ")));
        assertThrows(IllegalArgumentException.class,
                () -> NoticeSiteController.normalizeManualAiCategories(List.of("不存在的分类")));
    }

    @Test
    void rejectsNonAdminAndMissingArticleWithoutWriting() {
        NoticeSiteRepository repository = mock(NoticeSiteRepository.class);
        TaskPersistence persistence = mock(TaskPersistence.class);
        NoticeSiteController controller = controller(repository, persistence);
        NoticeSiteRepository.ArticleDetail existing = detail(9L, "其它");
        when(repository.findArticle(9L)).thenReturn(Optional.of(existing));

        PilotUserPrincipal analyst = principal("ANALYST");
        assertThrows(AccessDeniedException.class, () -> controller.updateArticleAiCategory(9L,
                new NoticeSiteController.UpdateArticleAiCategoryRequest(List.of("新材料")), analyst));
        verify(repository, never()).updateArticleClassification(9L, "新材料");

        PilotUserPrincipal admin = principal("ADMIN");
        NoticeSiteRepository.ArticleDetail missing = detail(404L, "");
        ResponseEntity<Map<String, Object>> notFound = controller.updateArticleAiCategory(404L,
                new NoticeSiteController.UpdateArticleAiCategoryRequest(List.of("新材料")), admin);
        assertEquals(HttpStatus.NOT_FOUND, notFound.getStatusCode());
        assertTrue(notFound.getBody() != null);
        verify(repository, never()).updateArticleClassification(404L, "新材料");
    }

    @Test
    void adminUpdatesNormalizedCategoryAndRecordsAudit() {
        NoticeSiteRepository repository = mock(NoticeSiteRepository.class);
        TaskPersistence persistence = mock(TaskPersistence.class);
        NoticeSiteController controller = controller(repository, persistence);
        NoticeSiteRepository.ArticleDetail before = detail(7L, "其它");
        NoticeSiteRepository.ArticleDetail after = detail(7L, "发改部门,新材料");
        when(repository.findArticle(7L)).thenReturn(Optional.of(before), Optional.of(after));

        ResponseEntity<Map<String, Object>> response = controller.updateArticleAiCategory(7L,
                new NoticeSiteController.UpdateArticleAiCategoryRequest(List.of("BA", "发改部门")),
                principal("ADMIN"));

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertTrue(response.getBody() != null);
        assertEquals("发改部门,新材料", response.getBody().get("aiCategory"));
        verify(repository).updateArticleClassification(7L, "发改部门,新材料");
        @SuppressWarnings("unchecked")
        var detailCaptor = org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(persistence).recordAudit(eq("tenant_001"), eq("usr_admin"), eq("HUMAN"),
                eq("NOTICE_ARTICLE_AI_CATEGORY_UPDATED"), eq("inloe_notice_article"), detailCaptor.capture());
        assertEquals(7L, detailCaptor.getValue().get("articleId"));
        assertEquals("其它", detailCaptor.getValue().get("before"));
        assertEquals("发改部门,新材料", detailCaptor.getValue().get("after"));
    }

    @Test
    void unknownCategoryFailsBeforeRepositoryUpdate() {
        NoticeSiteRepository repository = mock(NoticeSiteRepository.class);
        TaskPersistence persistence = mock(TaskPersistence.class);
        NoticeSiteController controller = controller(repository, persistence);
        when(repository.findArticle(7L)).thenReturn(Optional.of(detail(7L, "其它")));

        assertThrows(IllegalArgumentException.class, () -> controller.updateArticleAiCategory(7L,
                new NoticeSiteController.UpdateArticleAiCategoryRequest(List.of("未知分类")),
                principal("ADMIN")));
        verify(repository, never()).updateArticleClassification(eq(7L), org.mockito.ArgumentMatchers.anyString());
        verify(persistence, never()).recordAudit(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any());
    }

    private static NoticeSiteController controller(NoticeSiteRepository repository, TaskPersistence persistence) {
        return new NoticeSiteController(repository, mock(NoticeSiteCrawlService.class),
                mock(NoticeArticleAiClassifier.class), mock(NoticeArticlePushService.class), persistence);
    }

    private static PilotUserPrincipal principal(String role) {
        return new PilotUserPrincipal("usr_" + role.toLowerCase(), "tester", "hash", "测试用户",
                "tenant_001", "project_001", role, true, null);
    }

    private static NoticeSiteRepository.ArticleDetail detail(long id, String aiCategory) {
        return new NoticeSiteRepository.ArticleDetail(id, 1L, "站点", "机构", "国家", aiCategory,
                LocalDateTime.of(2026, 12, 29, 10, 0), "科技项目", "https://example.com/list",
                "https://example.com", "标题", "https://example.com/a", LocalDate.of(2026, 12, 28),
                "来源", "正文", 2, false, LocalDateTime.of(2026, 12, 29, 9, 0),
                LocalDateTime.of(2026, 12, 29, 9, 30));
    }
}
