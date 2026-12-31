package com.inloe.poc.notice;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class NoticeSiteRepositoryKeywordTest {

    @Test
    void keywordTermsSplitWhitespaceAndPunctuationAndDeduplicate() {
        assertThat(NoticeSiteRepository.keywordTerms("智能工厂 梯度培育"))
                .containsExactly("智能工厂", "梯度培育");
        assertThat(NoticeSiteRepository.keywordTerms(" 智能工厂，梯度培育、智能工厂 / 工信部 "))
                .containsExactly("智能工厂", "梯度培育", "工信部");
        assertThat(NoticeSiteRepository.keywordTerms("光伏")).containsExactly("光伏");
        assertThat(NoticeSiteRepository.keywordTerms("   ")).isEmpty();
        assertThat(NoticeSiteRepository.keywordTerms(null)).isEmpty();
    }

    @Test
    void searchRequiresEveryWhitespaceKeywordTerm() {
        CapturingJdbcTemplate jdbc = new CapturingJdbcTemplate();
        NoticeSiteRepository repository = new NoticeSiteRepository(jdbc);

        repository.searchArticles(new NoticeSiteRepository.ArticleQuery(
                null, "智能工厂 梯度培育", null, null, null, null, null,
                null, List.of(), false, 10, 0));

        assertThat(jdbc.countSql).contains("AND (");
        assertThat(count(jdbc.countSql, "a.title LIKE ?")).isEqualTo(2);
        assertThat(count(jdbc.countSql, "AND (")).isEqualTo(2);
        assertThat(jdbc.countArgs).hasSize(14)
                .contains("%智能工厂%", "%梯度培育%");
        assertThat(jdbc.listArgs).hasSize(16);
        assertThat(jdbc.listArgs).endsWith(10, 0);
    }

    private static int count(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }

    private static class CapturingJdbcTemplate extends JdbcTemplate {
        private String countSql;
        private Object[] countArgs;
        private String listSql;
        private Object[] listArgs;

        @Override
        public <T> T queryForObject(String sql, Class<T> requiredType, Object... args) {
            this.countSql = sql;
            this.countArgs = args;
            return requiredType.cast(0L);
        }

        @Override
        public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
            this.listSql = sql;
            this.listArgs = args;
            return List.of();
        }
    }
}
