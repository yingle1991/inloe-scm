package com.inloe.poc.pricematch;
import static org.junit.jupiter.api.Assertions.*;
import java.io.ByteArrayOutputStream;
import org.apache.poi.xwpf.usermodel.*;
import org.junit.jupiter.api.Test;
class ContractExtractorDocxTest {
  byte[] docx(String[][] data) throws Exception {
    try (XWPFDocument d = new XWPFDocument(); ByteArrayOutputStream o = new ByteArrayOutputStream()) {
      XWPFTable t = d.createTable(data.length, data[0].length);
      for (int i=0;i<data.length;i++) for(int j=0;j<data[i].length;j++) t.getRow(i).getCell(j).setText(data[i][j]);
      d.write(o); return o.toByteArray();
    }
  }
  @Test void wuliaoHeaderExtracts() throws Exception {
    var rows = ContractExtractor.extractDocx(docx(new String[][]{
      {"序号","物料","规格型号","单位","品牌","数量","税前单价（元）","税率","含税单价（元）","含税合价（元）"},
      {"1","开关","250V 10A","个","某牌","270","4.10","13%","4.63","1250.91"}}));
    assertEquals(1, rows.size()); assertEquals("开关", rows.get(0).name());
    assertEquals(0, new java.math.BigDecimal("4.10").compareTo(rows.get(0).priceExTax()));
    assertNull(rows.get(0).anomaly());
  }
  @Test void noPriceTableDiagnosticNotSilent() throws Exception {
    var rows = ContractExtractor.extractDocx(docx(new String[][]{{"甲方","乙方"},{"盖章","盖章"}}));
    assertEquals(1, rows.size()); assertTrue(rows.get(0).anomaly().contains("未识别到价格行"));
  }
}
