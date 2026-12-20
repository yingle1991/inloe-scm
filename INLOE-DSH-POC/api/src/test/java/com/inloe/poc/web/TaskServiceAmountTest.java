package com.inloe.poc.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class TaskServiceAmountTest {

    @Test
    void amountPriorityIsControlPriceThenBudgetThenQuote() {
        assertThat(TaskService.taskAmount(context(
                new BigDecimal("300"), new BigDecimal("200"), new BigDecimal("100"))))
                .isEqualByComparingTo("300");
        assertThat(TaskService.taskAmount(context(
                null, new BigDecimal("200"), new BigDecimal("100"))))
                .isEqualByComparingTo("200");
        assertThat(TaskService.taskAmount(context(
                null, null, new BigDecimal("100"))))
                .isEqualByComparingTo("100");
        assertThat(TaskService.taskAmount(context(null, null, null))).isNull();
        assertThat(TaskService.taskAmount(null)).isNull();
    }

    private ApiDtos.CreateTaskRequest.Context context(BigDecimal controlPrice, BigDecimal budget,
            BigDecimal quote) {
        return new ApiDtos.CreateTaskRequest.Context(null, null, null, null, null, null, null,
                null, null, budget, controlPrice, quote);
    }
}
