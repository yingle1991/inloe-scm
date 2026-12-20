package com.inloe.poc.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class HrMarkdownRendererTest {

    @Test
    void escapesRawHtmlAndRendersInlineMarkup() {
        String html = HrMarkdownRenderer.render(
                "## 标题\n> 引用 **重点**\n- 项一 `code`\n<script>alert(1)</script>",
                "_csrf", "tok", true);

        assertThat(html)
                .contains("<h3 class=\"hr-md-h2\">标题</h3>")
                .contains("<blockquote class=\"hr-quote\">引用 <strong>重点</strong></blockquote>")
                .contains("<ul class=\"hr-list\"><li>项一 <code>code</code></li></ul>")
                .contains("&lt;script&gt;alert(1)&lt;/script&gt;")
                .doesNotContain("<script>alert(1)</script>");
    }

    @Test
    void rendersTableWithProfileActionOnlyForValidEmployeeIdAndCsrf() {
        String markdown = """
                | 排名 | EMPLID | NAME |
                | --- | --- | --- |
                | 1 | 10830003 | 候选人甲 |
                | 2 | -bad | 候选人乙 |
                """;
        String html = HrMarkdownRenderer.render(markdown, "_csrf", "tok", true);

        assertThat(html)
                .contains("<table class=\"hr-md-table\">")
                .contains("<th>下一步</th>")
                .contains("<td>10830003</td>")
                .contains("data-scene=\"profile\"")
                .contains("name=\"_csrf\" value=\"tok\"")
                .contains("name=\"key\" value=\"10830003\"")
                .contains("<td>候选人甲</td>")
                .doesNotContain("name=\"key\" value=\"-bad\"");
        assertThat(count(html, "人才画像</button>")).isEqualTo(1);
    }

    @Test
    void profileActionRequiresFlagAndCsrfToken() {
        String markdown = """
                | EMPLID | NAME |
                | --- | --- |
                | 10830003 | 候选人甲 |
                """;

        assertThat(HrMarkdownRenderer.render(markdown, "_csrf", "tok", false)).doesNotContain("下一步");
        assertThat(HrMarkdownRenderer.render(markdown, null, null, true)).doesNotContain("下一步");
        assertThat(HrMarkdownRenderer.render(markdown, "_csrf", "", true)).doesNotContain("下一步");
    }

    private static int count(String haystack, String needle) {
        int count = 0;
        int index = haystack.indexOf(needle);
        while (index >= 0) {
            count++;
            index = haystack.indexOf(needle, index + needle.length());
        }
        return count;
    }
}
