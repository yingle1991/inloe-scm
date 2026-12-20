package com.inloe.poc.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.inloe.poc.bid.tools.BidToolException;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LedgerQueryParsingTest {

    @Test
    void queryParsingValidatesEnumsRangesAndDates() {
        LedgerQuery query = LedgerQuery.from(Map.of(
                "company", "信息公司",
                "status", "履约延期，履约延期完成 履约延期",
                "signingType", "销售合同",
                "incomeExpenseType", "收入",
                "openClosedType", "闭口合同"));
        assertThat(query.statuses()).containsExactly("履约延期", "履约延期完成");
        assertThat(query.limit()).isEqualTo(20);
        assertThat(query.offset()).isZero();
        assertThat(query.sortBy()).isEqualTo("contractNo");
        assertThat(query.sortOrder()).isEqualTo("asc");
        assertThat(query.activeFilterKeys()).contains("company", "status", "signingType");

        assertThatThrownBy(() -> LedgerQuery.from(Map.of()))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> assertThat(e.code()).isEqualTo("BID_TOOL_PARAM_INVALID"));
        assertThatThrownBy(() -> LedgerQuery.from(Map.of("company", "不存在")))
                .isInstanceOfSatisfying(BidToolException.class, e -> assertThat(e.status()).isEqualTo(400));
        assertThatThrownBy(() -> LedgerQuery.from(Map.of("company", "信息公司", "status", "异常")))
                .isInstanceOf(BidToolException.class).hasMessageContaining("status");
        assertThatThrownBy(() -> LedgerQuery.from(Map.of("company", "信息公司", "startDateFrom", "2026/01/01")))
                .isInstanceOf(BidToolException.class).hasMessageContaining("YYYY-MM-DD");
        assertThatThrownBy(() -> LedgerQuery.from(Map.of("company", "信息公司",
                "startDateFrom", "2026-02-01", "startDateTo", "2026-01-01")))
                .isInstanceOf(BidToolException.class).hasMessageContaining("不能晚于");
        assertThatThrownBy(() -> LedgerQuery.from(Map.of("company", "信息公司",
                "minTotalAmount", 100, "maxTotalAmount", 50)))
                .isInstanceOf(BidToolException.class).hasMessageContaining("minTotalAmount");
        assertThatThrownBy(() -> LedgerQuery.from(Map.of("company", "信息公司", "relatedTransaction", "true")))
                .isInstanceOf(BidToolException.class).hasMessageContaining("relatedTransaction");
        assertThatThrownBy(() -> LedgerQuery.from(Map.of("company", "信息公司", "limit", 0)))
                .isInstanceOf(BidToolException.class).hasMessageContaining("limit");
        assertThatThrownBy(() -> LedgerQuery.from(Map.of("company", "信息公司", "limit", 101)))
                .isInstanceOf(BidToolException.class).hasMessageContaining("limit");
        assertThatThrownBy(() -> LedgerQuery.from(Map.of("company", "信息公司", "offset", -1)))
                .isInstanceOf(BidToolException.class).hasMessageContaining("offset");
        assertThatThrownBy(() -> LedgerQuery.from(Map.of("company", "信息公司", "sortBy", "contract_no")))
                .isInstanceOf(BidToolException.class).hasMessageContaining("sortBy");
    }
}
