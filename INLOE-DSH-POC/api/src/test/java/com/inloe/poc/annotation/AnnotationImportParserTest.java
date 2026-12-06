package com.inloe.poc.annotation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class AnnotationImportParserTest {

    @Test
    void parsesMarkdownGroupsAndSkipsTableChrome() {
        String md = """
                # 招标风险清单

                ## 第 1 组：禁止情形
                | # | 条款 | 原文 | 后果类型 |
                |---|---|---|---|
                | 1 | 1.4.3（1）| 与招标人存在利害关系 | 禁止投标 |
                | 2 | **1.4.3（2）** | **同一单位负责人** | 禁止投标 |

                ## 第 2 组：符合性审查
                | # | 条款 | 原文 | 后果类型 |
                |---|---|---|---|
                | 3 | 符合性审查（1）| 缺少公章 | 否决投标 |
                """;

        List<AnnotationDtos.Item> items = AnnotationImportParser.parseMarkdown(md);

        assertThat(items).hasSize(3);
        assertThat(items.get(0).group()).isEqualTo("禁止情形");
        assertThat(items.get(0).clause()).isEqualTo("1.4.3（1）");
        assertThat(items.get(0).content()).isEqualTo("与招标人存在利害关系");
        assertThat(items.get(0).consequence()).isEqualTo("禁止投标");
        assertThat(items.get(0).sortOrder()).isEqualTo(1);
        assertThat(items.get(1).clause()).isEqualTo("1.4.3（2）");
        assertThat(items.get(1).content()).isEqualTo("同一单位负责人");
        assertThat(items.get(2).group()).isEqualTo("符合性审查");
        assertThat(items.get(2).sortOrder()).isEqualTo(3);
    }

    @Test
    void parsesCsvWithBomQuotesAndChineseHeader() {
        String csv = "\uFEFF组,条款,原文,后果,关键词\r\n"
                + "禁止情形,1.4.3（1）,\"利害关系,可能影响公正\",禁止投标,\"利害,公正\"\r\n"
                + "符合性审查,（1）,缺少公章,否决投标,\r\n";

        List<AnnotationDtos.Item> items = AnnotationImportParser.parseCsv(csv);

        assertThat(items).hasSize(2);
        assertThat(items.get(0).group()).isEqualTo("禁止情形");
        assertThat(items.get(0).content()).isEqualTo("利害关系,可能影响公正");
        assertThat(items.get(0).keywords()).isEqualTo("利害,公正");
        assertThat(items.get(1).group()).isEqualTo("符合性审查");
        assertThat(items.get(1).sortOrder()).isEqualTo(2);
    }

    @Test
    void returnsEmptyWhenNoRows() {
        assertThat(AnnotationImportParser.parseMarkdown("# 空清单")).isEmpty();
        assertThat(AnnotationImportParser.parseCsv("group,clause,content")).isEmpty();
    }
}
