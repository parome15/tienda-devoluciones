package com.shop.returns.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** R6: qué estados gastan cantidad devolvible. */
class ReturnStatusTest {

    @ParameterizedTest
    @EnumSource(value = ReturnStatus.class, names = {"REQUESTED", "APPROVED", "REFUNDED"})
    void active_statuses_consume_returnable_quantity(ReturnStatus status) {
        assertThat(status.consumesReturnableQuantity()).isTrue();
    }

    @Test
    void rejected_does_not_consume_returnable_quantity() {
        assertThat(ReturnStatus.REJECTED.consumesReturnableQuantity()).isFalse();
    }
}
