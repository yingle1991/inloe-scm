package com.inloe.poc.bid.export;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

class BidPlanWorkbookTest {

    @Test
    void buildsOverviewDispatchCategorySheetsAndMatrix() throws Exception {
        List<Map<String, Object>> clauses = new ArrayList<>();
        clauses.add(clause("clc_3", "disqualify", "evaluation", "1.1", "未盖章视为无效", 3, "manual"));
        clauses.add(clause("clc_1", "qualification", "license", "1.0", "须提供营业执照", 1, "rule"));
        clauses.add(clause("clc_2", "scoring", "evaluation", "2.1", "分值 10 分", 2, "llm_assist"));
        Map<String, Map<String, Object>> findings = new LinkedHashMap<>();
        findings.put("clc_3", Map.of("verdict", "violated"));
        Map<String, Object> matrix = matrix();
        List<Map<String, Object>> summary = List.of(
                Map.of("category", "qualification", "label", "资格要求", "count", 1),
                Map.of("category", "disqualify", "label", "废标红线", "count", 1));

        byte[] raw = BidPlanWorkbook.build("滨江项目", "project_001", clauses, findings, matrix, summary);

        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(raw))) {
            assertThat(workbook.getNumberOfSheets()).isEqualTo(9);
            assertThat(workbook.getSheet("概览")).isNotNull();
            assertThat(workbook.getSheet("废标红线")).isNotNull();
            assertThat(workbook.getSheet("双维矩阵")).isNotNull();

            Sheet all = workbook.getSheet("分派清单");
            assertThat(all.getRow(0).getCell(5).getStringCellValue()).isEqualTo("要求摘要");
            assertThat(all.getLastRowNum()).isEqualTo(3);
            Row first = all.getRow(1);
            assertThat(first.getCell(1).getStringCellValue()).isEqualTo("1.0");
            assertThat(first.getCell(4).getStringCellValue()).isEqualTo("规则");
            Row third = all.getRow(3);
            assertThat(third.getCell(1).getStringCellValue()).isEqualTo("1.1");
            assertThat(third.getCell(4).getStringCellValue()).isEqualTo("人工改判");
            assertThat(third.getCell(10).getStringCellValue()).isEqualTo("已验证不满足");
            assertThat(third.getCell(9).getStringCellValue()).isEmpty();
            assertThat(third.getCell(13).getStringCellValue()).hasSize(10);

            Sheet matrixSheet = workbook.getSheet("双维矩阵");
            assertThat(matrixSheet.getRow(0).getCell(0).getStringCellValue()).isEqualTo("主题 \\ 类别");
            assertThat(matrixSheet.getRow(1).getCell(0).getStringCellValue()).isEqualTo("资质与证照");
            assertThat(matrixSheet.getRow(1).getCell(1).getNumericCellValue()).isEqualTo(2);
        }
    }

    private static Map<String, Object> matrix() {
        List<Map<String, Object>> categories = List.of(
                Map.of("category", "qualification", "label", "资格要求", "total", 2),
                Map.of("category", "disqualify", "label", "废标红线", "total", 1));
        List<Map<String, Object>> themes = List.of(
                Map.of("theme", "license", "label", "资质与证照", "total", 2,
                        "cells", Map.of("qualification", 2, "disqualify", 0)));
        return Map.of("categories", categories, "themes", themes, "grandTotal", 3);
    }

    private static Map<String, Object> clause(String id, String category, String theme, String code,
            String title, int seq, String method) {
        Map<String, Object> clause = new LinkedHashMap<>();
        clause.put("clauseId", id);
        clause.put("category", category);
        clause.put("theme", theme);
        clause.put("code", code);
        clause.put("title", title);
        clause.put("body", title + "，正文");
        clause.put("chapter", "第一章");
        clause.put("section", "须知");
        clause.put("page", 2);
        clause.put("locator", "第2页第3段");
        clause.put("sourceHash", "abcdef0123456789");
        clause.put("seq", seq);
        clause.put("method", method);
        return clause;
    }
}
