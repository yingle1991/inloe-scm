package com.inloe.poc.notice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class NoticeSiteCrawlServiceTest {

    @Test
    void defaultsToMostRecentOctoberFirst() {
        assertEquals(LocalDate.of(2026, 10, 1),
                NoticeSiteCrawlService.resolvePublishSince(null, null, LocalDate.of(2026, 12, 25)));
        assertEquals(LocalDate.of(2026, 10, 1),
                NoticeSiteCrawlService.resolvePublishSince(null, null, LocalDate.of(2027, 1, 15)));
        assertEquals(LocalDate.of(2027, 10, 1),
                NoticeSiteCrawlService.resolvePublishSince(null, null, LocalDate.of(2027, 10, 1)));
    }

    @Test
    void siteSettingAndRequestOverrideTakePrecedence() {
        LocalDate today = LocalDate.of(2026, 12, 25);
        assertEquals(LocalDate.of(2026, 9, 1),
                NoticeSiteCrawlService.resolvePublishSince(LocalDate.of(2026, 9, 1), null, today));
        assertEquals(LocalDate.of(2026, 11, 1),
                NoticeSiteCrawlService.resolvePublishSince(LocalDate.of(2026, 9, 1),
                        LocalDate.of(2026, 11, 1), today));
    }

    @Test
    void cutoffIsInclusiveAndSkipsUnknownDates() {
        LocalDate cutoff = LocalDate.of(2026, 10, 1);
        assertTrue(NoticeSiteCrawlService.beforePublishSince(LocalDate.of(2026, 9, 30), cutoff));
        assertFalse(NoticeSiteCrawlService.beforePublishSince(LocalDate.of(2026, 10, 1), cutoff));
        assertFalse(NoticeSiteCrawlService.beforePublishSince(LocalDate.of(2026, 10, 2), cutoff));
        assertFalse(NoticeSiteCrawlService.beforePublishSince(null, cutoff));
    }

    @Test
    void autoPushTriggersIncrementalPushOnlyWhenCrawlChangedArticles() {
        NoticeArticlePushService pushService = mock(NoticeArticlePushService.class);
        when(pushService.start(anyBoolean(), isNull(), isNull(), isNull(), isNull(), any()))
                .thenReturn(true);
        NoticeSiteCrawlService service = crawlService(pushService);

        service.triggerAutoPush("BATCH", "batchId=B1", 0);
        verify(pushService, never()).start(anyBoolean(), isNull(), isNull(), isNull(), isNull(), any());

        service.triggerAutoPush("BATCH", "batchId=B1", 3);
        verify(pushService).start(false, null, null, null, null, "AUTO_BATCH");

        when(pushService.start(anyBoolean(), isNull(), isNull(), isNull(), isNull(), any()))
                .thenThrow(new IllegalArgumentException("未配置资讯推送令牌"));
        service.triggerAutoPush("SINGLE", "siteId=1", 1);
    }

    private static NoticeSiteCrawlService crawlService(NoticeArticlePushService pushService) {
        NoticeSiteProperties props = mock(NoticeSiteProperties.class);
        when(props.workers()).thenReturn(2);
        return new NoticeSiteCrawlService(mock(NoticeSiteRepository.class), mock(NoticeSiteCrawler.class),
                mock(MostNoticeCrawler.class), props,
                mock(NoticeArticleAiClassifier.class), pushService);
    }
}
