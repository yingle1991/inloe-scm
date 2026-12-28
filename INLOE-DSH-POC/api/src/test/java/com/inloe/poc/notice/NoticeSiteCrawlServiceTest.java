package com.inloe.poc.notice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
}
