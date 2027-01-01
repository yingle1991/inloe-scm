package com.inloe.poc.pricematch;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 百度表格V2网格还原与字段映射单测（构造样本，不调云端）。 */
class BaiduOcrClientTest {
    @Test
    void gridAndRows() throws Exception {
        String json = """
            {"tables_result":[{"body":[
              {"row_start":0,"row_end":1,"col_start":0,"col_end":1,"words":"品名"},
              {"row_start":0,"row_end":1,"col_start":1,"col_end":2,"words":"规格型号"},
              {"row_start":0,"row_end":1,"col_start":2,"col_end":3,"words":"单位"},
              {"row_start":0,"row_end":1,"col_start":3,"col_end":4,"words":"数量"},
              {"row_start":0,"row_end":1,"col_start":4,"col_end":5,"words":"不含税单价"},
              {"row_start":0,"row_end":1,"col_start":5,"col_end":6,"words":"金额"},
              {"row_start":1,"row_end":2,"col_start":0,"col_end":1,"words":"LED筒灯"},
              {"row_start":1,"row_end":2,"col_start":1,"col_end":2,"words":"9W 4000K"},
              {"row_start":1,"row_end":2,"col_start":2,"col_end":3,"words":"套"},
              {"row_start":1,"row_end":2,"col_start":3,"col_end":4,"words":"10"},
              {"row_start":1,"row_end":2,"col_start":4,"col_end":5,"words":"25.50"},
              {"row_start":1,"row_end":2,"col_start":5,"col_end":6,"words":"255.00"},
              {"row_start":2,"row_end":3,"col_start":0,"col_end":1,"words":"合计"},
              {"row_start":2,"row_end":3,"col_start":5,"col_end":6,"words":"255.00"}
            ]}]}
            """;
        List<List<String>> grid = BaiduOcrClient.grid(new ObjectMapper().readTree(json));
        assertEquals(3, grid.size());
        var rows = BaiduOcrClient.rowsFromGrid(grid, 1);
        assertEquals(1, rows.size());
        assertEquals("LED筒灯", rows.get(0).name());
        assertEquals(0, rows.get(0).priceExTax().compareTo(new java.math.BigDecimal("25.50")));
        assertTrue(rows.get(0).anomaly().startsWith("云OCR识别"));
    }

    @Test
    void amountMismatchFlagged() {
        var rows = BaiduOcrClient.rowsFromGrid(List.of(
                List.of("品名", "单位", "数量", "单价", "金额"),
                List.of("桥架", "米", "10", "50", "9999")), 2);
        assertEquals(1, rows.size());
        assertTrue(rows.get(0).anomaly().contains("金额勾稽不过"));
    }
}
