package com.inloe.poc.bid.tools;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BidToolValidatorTest {

    private final BidToolValidator validator = new BidToolValidator();
    private final BidToolSpec spec = new BidToolSpec("demo_tool", "示例", BidToolLevel.T1, "测试用",
            List.of(
                    BidToolParam.string("query", true, "关键词"),
                    BidToolParam.integer("limit", false, "条数"),
                    BidToolParam.enumOf("kind", false, "类型", List.of("tender", "bid"))));

    @Test
    void acceptsDeclaredParams() {
        assertThatCode(() -> validator.validate(spec,
                Map.of("query", "保证金", "limit", 10, "kind", "tender"))).doesNotThrowAnyException();
    }

    @Test
    void rejectsUnknownParam() {
        assertThatThrownBy(() -> validator.validate(spec, Map.of("query", "x", "sql", "drop")))
                .isInstanceOfSatisfying(BidToolException.class, e -> {
                    org.assertj.core.api.Assertions.assertThat(e.code())
                            .isEqualTo(BidToolException.PARAM_UNKNOWN);
                    org.assertj.core.api.Assertions.assertThat(e.status()).isEqualTo(400);
                });
    }

    @Test
    void rejectsMissingRequiredParam() {
        assertThatThrownBy(() -> validator.validate(spec, Map.of()))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> org.assertj.core.api.Assertions.assertThat(e.code())
                                .isEqualTo(BidToolException.PARAM_INVALID));
        assertThatThrownBy(() -> validator.validate(spec, Map.of("query", "  ")))
                .isInstanceOf(BidToolException.class);
    }

    @Test
    void rejectsWrongTypes() {
        assertThatThrownBy(() -> validator.validate(spec, Map.of("query", 42)))
                .isInstanceOf(BidToolException.class);
        assertThatThrownBy(() -> validator.validate(spec, Map.of("query", "x", "limit", "ten")))
                .isInstanceOf(BidToolException.class);
        assertThatThrownBy(() -> validator.validate(spec, Map.of("query", "x", "kind", "other")))
                .isInstanceOf(BidToolException.class);
    }

    @Test
    void validatesObjectAndArrayParams() {
        BidToolSpec structured = new BidToolSpec("data_tool", "结构化", BidToolLevel.T1, "测试用",
                List.of(BidToolParam.string("dataset", true, "数据集"),
                        BidToolParam.object("filters", false, "筛选对象"),
                        BidToolParam.array("metrics", false, "指标数组")));
        assertThatCode(() -> validator.validate(structured,
                Map.of("dataset", "ledger_contract",
                        "filters", Map.of("company", Map.of("op", "eq", "value", "信息公司")),
                        "metrics", List.of("totalCount")))).doesNotThrowAnyException();
        assertThatThrownBy(() -> validator.validate(structured, Map.of("dataset", "ledger_contract",
                "filters", "company = 信息公司")))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> org.assertj.core.api.Assertions.assertThat(e.code())
                                .isEqualTo(BidToolException.PARAM_INVALID));
        assertThatThrownBy(() -> validator.validate(structured, Map.of("dataset", "ledger_contract",
                "metrics", "totalCount")))
                .isInstanceOfSatisfying(BidToolException.class,
                        e -> org.assertj.core.api.Assertions.assertThat(e.code())
                                .isEqualTo(BidToolException.PARAM_INVALID));
    }
}
