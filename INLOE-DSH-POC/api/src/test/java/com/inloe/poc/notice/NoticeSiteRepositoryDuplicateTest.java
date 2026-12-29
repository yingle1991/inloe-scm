package com.inloe.poc.notice;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class NoticeSiteRepositoryDuplicateTest {

    @Test
    void skipsInsertWhenSameUrlAndTitleExistsInAnotherEnabledSite() {
        ScriptedJdbcTemplate jdbc = new ScriptedJdbcTemplate(0, 1);
        NoticeSiteRepository repository = new NoticeSiteRepository(jdbc);

        boolean saved = repository.insertArticleIfNotDuplicate(1L, " HTTP://Example.com/a.html/ ",
                " 关于 组织申报的通知 ", LocalDate.of(2026, 12, 20), "来源", "正文", false, "国家");

        assertThat(saved).isFalse();
        assertThat(jdbc.updateCount).isZero();
        assertThat(jdbc.queries).hasSize(2);
        DuplicateQuery duplicate = jdbc.queries.get(1);
        assertThat(duplicate.sql).contains("s.enabled = 1", "a.site_id <> ?", "https://", "CHAR(13)");
        assertThat(duplicate.args).containsExactly(1L, "https://example.com/a.html", "关于组织申报的通知");
    }

    @Test
    void insertsWhenNoOtherEnabledSiteHasSameUrlAndTitle() {
        ScriptedJdbcTemplate jdbc = new ScriptedJdbcTemplate(0, 0);
        NoticeSiteRepository repository = new NoticeSiteRepository(jdbc);

        boolean saved = repository.insertArticleIfNotDuplicate(1L, "https://example.com/a.html",
                "关于组织申报的通知", LocalDate.of(2026, 12, 20), "来源", "正文", false, "国家");

        assertThat(saved).isTrue();
        assertThat(jdbc.updateCount).isEqualTo(1);
    }

    @Test
    void updatesExistingArticleWithoutDuplicateCheck() {
        ScriptedJdbcTemplate jdbc = new ScriptedJdbcTemplate(1);
        NoticeSiteRepository repository = new NoticeSiteRepository(jdbc);

        boolean saved = repository.insertArticleIfNotDuplicate(1L, "https://example.com/a.html",
                "关于组织申报的通知", LocalDate.of(2026, 12, 20), "来源", "正文", false, "国家");

        assertThat(saved).isTrue();
        assertThat(jdbc.queries).hasSize(1);
        assertThat(jdbc.updateCount).isEqualTo(1);
    }

    @Test
    void blankTitleIsNotTreatedAsDuplicate() {
        ScriptedJdbcTemplate jdbc = new ScriptedJdbcTemplate(0);
        NoticeSiteRepository repository = new NoticeSiteRepository(jdbc);

        boolean saved = repository.insertArticleIfNotDuplicate(1L, "https://example.com/a.html",
                "   ", LocalDate.of(2026, 12, 20), "来源", "正文", false, "国家");

        assertThat(saved).isTrue();
        assertThat(jdbc.queries).hasSize(1);
        assertThat(jdbc.updateCount).isEqualTo(1);
    }

    private record DuplicateQuery(String sql, Object[] args) {
    }

    private static class ScriptedJdbcTemplate extends JdbcTemplate {
        private final Deque<Integer> counts = new ArrayDeque<>();
        private final List<DuplicateQuery> queries = new ArrayList<>();
        private int updateCount;

        ScriptedJdbcTemplate(Integer... results) {
            for (Integer result : results) {
                counts.add(result);
            }
        }

        @Override
        public <T> T queryForObject(String sql, Class<T> requiredType, Object... args) {
            queries.add(new DuplicateQuery(sql, args));
            Integer result = counts.isEmpty() ? 0 : counts.poll();
            return requiredType.cast(result);
        }

        @Override
        public int update(String sql, Object... args) {
            updateCount++;
            return 1;
        }
    }
}
