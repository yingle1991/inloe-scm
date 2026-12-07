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
}
