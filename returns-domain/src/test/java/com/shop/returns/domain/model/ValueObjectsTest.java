package com.shop.returns.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import org.junit.jupiter.api.Test;

/** Ids y líneas: los constructores rechazan datos vacíos, nulos o fuera de rango. */
class ValueObjectsTest {

    private static final ProductId PRODUCT = new ProductId("sku-1");

    @Test
    void order_id_keeps_its_value() {
        assertThat(new OrderId("order-1").value()).isEqualTo("order-1");
        assertThat(new OrderId("order-1")).hasToString("order-1");
    }

    @Test
    void order_id_rejects_blank() {
        assertThatIllegalArgumentException().isThrownBy(() -> new OrderId("  "));
        assertThatIllegalArgumentException().isThrownBy(() -> new OrderId(""));
    }

    @Test
    void order_id_rejects_null() {
        assertThatNullPointerException().isThrownBy(() -> new OrderId(null));
    }

    @Test
    void product_id_rejects_blank_and_null() {
        assertThatIllegalArgumentException().isThrownBy(() -> new ProductId(" "));
        assertThatNullPointerException().isThrownBy(() -> new ProductId(null));
    }

    @Test
    void return_id_is_random_and_round_trips_as_text() {
        ReturnId id = ReturnId.newId();

        assertThat(id).isNotEqualTo(ReturnId.newId());
        assertThat(ReturnId.of(id.toString())).isEqualTo(id);
    }

    @Test
    void return_id_rejects_text_that_is_not_a_uuid() {
        assertThatIllegalArgumentException().isThrownBy(() -> ReturnId.of("no-es-un-uuid"));
        assertThatNullPointerException().isThrownBy(() -> ReturnId.of(null));
    }

    @Test
    void return_line_accepts_quantity_one() {
        assertThat(new ReturnLine(PRODUCT, 1, ReturnReason.DAMAGED).quantity()).isEqualTo(1);
    }

    @Test
    void return_line_rejects_quantity_zero() {
        assertThatIllegalArgumentException().isThrownBy(() -> new ReturnLine(PRODUCT, 0, ReturnReason.DAMAGED));
    }

    @Test
    void return_line_rejects_null_reason_and_product() {
        assertThatNullPointerException().isThrownBy(() -> new ReturnLine(PRODUCT, 1, null));
        assertThatNullPointerException().isThrownBy(() -> new ReturnLine(null, 1, ReturnReason.OTHER));
    }

    @Test
    void order_line_rejects_quantity_zero() {
        assertThatIllegalArgumentException().isThrownBy(
                () -> new OrderLine(PRODUCT, "Taza", "HOME", 0, Money.euros("1.00")));
    }

    @Test
    void order_line_rejects_blank_name_and_category() {
        assertThatIllegalArgumentException().isThrownBy(
                () -> new OrderLine(PRODUCT, " ", "HOME", 1, Money.euros("1.00")));
        assertThatIllegalArgumentException().isThrownBy(
                () -> new OrderLine(PRODUCT, "Taza", "", 1, Money.euros("1.00")));
    }

    @Test
    void order_line_rejects_null_price() {
        assertThatNullPointerException().isThrownBy(() -> new OrderLine(PRODUCT, "Taza", "HOME", 1, null));
    }
}
