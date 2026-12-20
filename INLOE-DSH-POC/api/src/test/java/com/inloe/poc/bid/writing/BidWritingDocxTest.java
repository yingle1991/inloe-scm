package com.inloe.poc.bid.writing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.Test;

class BidWritingDocxTest {

    @Test
    void buildsWordWithCoverMarkdownHeadingsListsTablesAndCodeBlocks() throws Exception {
        String content = """
                ## 技术方案

                **本公司**承诺按要求实施。

                - 第一项措施
                1. 第二项措施

                | 项目 | 内容 |
                | --- | --- |
                | 响应时间 | 2 小时 |

                ```text
                flowchart TD
                A --> B
                ```
                """;
        byte[] bytes = BidWritingDocx.build("金隅试点项目 投标文件", "北京示例科技有限公司",
                "金隅试点项目", List.of(new BidWritingDocx.ChapterDoc("技术方案", content)));

        assertTrue(bytes.length > 1000);
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            List<String> paragraphs = new ArrayList<>();
            doc.getParagraphs().forEach(p -> paragraphs.add(p.getText()));
            String all = String.join("\n", paragraphs);
            assertTrue(all.contains("金隅试点项目 投标文件"));
            assertTrue(all.contains("投标人：北京示例科技有限公司"));
            assertTrue(all.contains("技术方案"));
            assertTrue(all.contains("本公司承诺按要求实施"));
            assertFalse(all.contains("**"));
            assertTrue(all.contains("• 第一项措施"));
            assertTrue(all.contains("• 第二项措施"));
            assertTrue(all.contains("flowchart TD"));
            List<XWPFTable> tables = doc.getTables();
            assertEquals(1, tables.size());
            String tableText = tables.get(0).getText();
            assertTrue(tableText.contains("项目"));
            assertTrue(tableText.contains("响应时间"));
            assertTrue(tableText.contains("2 小时"));
        }
    }

    @Test
    void handlesNullContentAndEmptyChapters() throws Exception {
        byte[] bytes = BidWritingDocx.build(null, null, null,
                List.of(new BidWritingDocx.ChapterDoc("空章", null)));
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            String all = String.join("\n", doc.getParagraphs().stream().map(p -> p.getText()).toList());
            assertTrue(all.contains("投标文件"));
            assertTrue(all.contains("投标人："));
        }
    }
}
