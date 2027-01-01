package com.inloe.poc.pricematch;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/** 知识库纯逻辑断言：品类归一/时效标示/金额勾稽/去重键。脱敏构造样本。 */
class PriceKbLogicTest {
    @Test void categoryClassify() {
        assertEquals("桥架", PriceKbService.classifyCategory("热镀锌槽式桥架", "200*100"));
        assertEquals("桥架", PriceKbService.classifyCategory("镀锌桥架盖板", "宽200"));
        assertEquals("灯具", PriceKbService.classifyCategory("LED吸顶灯", "24W 4000K"));
        assertEquals("其他", PriceKbService.classifyCategory("不锈钢水管", "DN50"));
    }

    @Test void presetCategoryOverridesAutoClassify() {
        // 整批阀门：自动识别会碎片化，预定后全部归阀门
        assertEquals("阀门", PriceKbService.resolveIngestCategory("阀门", "球阀", "DN50"));
        assertEquals("阀门", PriceKbService.resolveIngestCategory(" 阀门 ", "开关", ""));
        assertEquals("桥架", PriceKbService.resolveIngestCategory("", "热镀锌槽式桥架", "200*100"));
        assertEquals("桥架", PriceKbService.resolveIngestCategory(null, "热镀锌槽式桥架", "200*100"));
    }

    @Test void contractDateAutoDetect() {
        var d1 = ContractExtractor.detectContractDate("本合同签订日期：2026年1月5日，交货日期2026年3月1日");
        assertEquals(LocalDate.of(2026,1,5), d1.date());
        assertTrue(d1.source().contains("签订日期"));
        // 生效优先于签订
        var d2 = ContractExtractor.detectContractDate("签署日期 2025-12-20 本合同自2026年2月1日起生效");
        assertEquals(LocalDate.of(2026,2,1), d2.date());
        var d3 = ContractExtractor.detectContractDate("合同期限：2026/3/1 至 2027/2/28");
        assertEquals(LocalDate.of(2026,3,1), d3.date());
        // 只有交货/付款日期不误认
        assertNull(ContractExtractor.detectContractDate("交货日期：2026年3月1日 付款日期：2026年4月1日"));
        assertNull(ContractExtractor.detectContractDate("无日期文本"));
    }

    @Test void expiryLabelTwelveMonths() {
        LocalDate today = LocalDate.of(2026, 12, 31);
        assertTrue(PriceKbService.priceLabel(null, true, today).contains("日期缺失"));
        assertTrue(PriceKbService.priceLabel(LocalDate.of(2025, 1, 1), false, today)
                .contains("已过期"));
        assertTrue(PriceKbService.priceLabel(LocalDate.of(2026, 6, 1), false, today)
                .contains("生效中"));
        assertTrue(PriceKbService.isExpired(LocalDate.of(2025, 12, 30), false, today));
        assertFalse(PriceKbService.isExpired(null, true, today));
    }

    @Test void amountCheckBothTaxBases() {
        BigDecimal tax = new BigDecimal("0.13");
        // 不含税口径: 10*100=1000
        assertNull(ContractExtractor.amountCheck(BigDecimal.TEN, new BigDecimal("100"), tax,
                new BigDecimal("1000")));
        // 含税口径: 10*100*1.13=1130
        assertNull(ContractExtractor.amountCheck(BigDecimal.TEN, new BigDecimal("100"), tax,
                new BigDecimal("1130")));
        // 勾稽不过
        assertNotNull(ContractExtractor.amountCheck(BigDecimal.TEN, new BigDecimal("100"), tax,
                new BigDecimal("2000")));
        // 缺数量无法勾稽,靠人工预览
        assertNull(ContractExtractor.amountCheck(null, new BigDecimal("100"), tax,
                new BigDecimal("1000")));
    }

    @Test void dedupeKeyStableAndDistinct() {
        String a = PriceKbService.itemKey("桥架", "热镀锌槽式桥架", "200*100", "", "米");
        String b = PriceKbService.itemKey("桥架", " 热镀锌槽式桥架 ", "200*100", "", "米");
        String c = PriceKbService.itemKey("桥架", "热镀锌槽式桥架", "300*100", "", "米");
        assertEquals(a, b);
        assertNotEquals(a, c);
    }

    @Test void editRowLogAndAmountRecheck() {
        // #69 预览纠错留痕：只记变化字段，数值等值不记假变化
        StringBuilder log = new StringBuilder();
        PriceKbService.logChange(log, "品名", "球阀", "不锈钢球阀");
        PriceKbService.logChange(log, "税前单价", new BigDecimal("100.00"), new BigDecimal("100.0"));
        PriceKbService.logChange(log, "数量", new BigDecimal("2"), new BigDecimal("3"));
        assertTrue(log.toString().contains("品名:球阀→不锈钢球阀"));
        assertTrue(log.toString().contains("数量:2→3"));
        assertFalse(log.toString().contains("税前单价"));
        // 勾稽重算：修正单价后与原金额对不上标异常，对得上清除
        assertNotNull(ContractExtractor.amountCheck(new BigDecimal("2"),
                new BigDecimal("60"), new BigDecimal("0.13"), new BigDecimal("113.00")));
        assertNull(ContractExtractor.amountCheck(new BigDecimal("2"),
                new BigDecimal("50"), new BigDecimal("0.13"), new BigDecimal("113.00")));
    }
}
