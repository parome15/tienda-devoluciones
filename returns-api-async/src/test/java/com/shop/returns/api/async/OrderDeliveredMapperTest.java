package com.shop.returns.api.async;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.shop.returns.api.async.OrderDeliveredMessage.Line;
import com.shop.returns.api.async.OrderDeliveredMessage.Price;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.OrderLine;
import com.shop.returns.domain.model.OrderStatus;
import com.shop.returns.domain.model.PaymentMethod;
import com.shop.returns.domain.model.ProductId;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Spec etapa 4 §2 y §4: del mensaje de {@code orders.delivered} a un {@link Order} (o un error). */
class OrderDeliveredMapperTest {

    private static final Instant DELIVERED_AT = Instant.parse("2026-12-27T10:15:30Z");

    private final OrderDeliveredMapper mapper = new OrderDeliveredMapper();

    private static Line line(String productId, Integer quantity, String amount) {
        return new Line(productId, "Zapatillas de running", "FOOTWEAR", quantity, new Price(amount, "EUR"));
    }

    private static OrderDeliveredMessage message(List<Line> lines) {
        return new OrderDeliveredMessage("order-2001", "customer-010", lines, "CARD", DELIVERED_AT);
    }

    private static OrderDeliveredMessage withAmount(String amount) {
        return message(List.of(line("sku-shoes-42", 1, amount)));
    }

    // --- caso feliz ---

    @Test
    void maps_a_valid_message_to_a_delivered_order_without_version() {
        Order order = mapper.toOrder(message(List.of(line("sku-shoes-42", 1, "59.90"))));

        assertThat(order).isEqualTo(new Order(new OrderId("order-2001"), "customer-010",
                List.of(new OrderLine(new ProductId("sku-shoes-42"), "Zapatillas de running", "FOOTWEAR", 1,
                        Money.euros("59.90"))),
                OrderStatus.DELIVERED, DELIVERED_AT, PaymentMethod.CARD, null));
    }

    @Test
    void keeps_several_lines_in_order() {
        Order order = mapper.toOrder(message(List.of(line("sku-a", 1, "1.00"), line("sku-b", 2, "2.00"))));

        assertThat(order.lines()).extracting(l -> l.productId().value()).containsExactly("sku-a", "sku-b");
    }

    @Test
    void accepts_another_real_currency() {
        Order order = mapper.toOrder(new OrderDeliveredMessage("order-2001", "customer-010",
                List.of(new Line("sku-a", "Algo", "HOME", 1, new Price("10.00", "USD"))), "WALLET", DELIVERED_AT));

        assertThat(order.currency()).isEqualTo(Currency.getInstance("USD"));
        assertThat(order.paymentMethod()).isEqualTo(PaymentMethod.WALLET);
    }

    // --- category en mayúsculas (§2), para que R4 no se salte con "hygiene" ---

    private static OrderDeliveredMessage withCategory(String category) {
        return message(List.of(new Line("sku-a", "Algo", category, 1, new Price("1.00", "EUR"))));
    }

    @ParameterizedTest
    @CsvSource({"hygiene, HYGIENE", "Hygiene, HYGIENE", "dIgItAl, DIGITAL", "HYGIENE, HYGIENE",
            "home & garden, HOME & GARDEN"})
    void the_category_is_stored_in_upper_case(String category, String expected) {
        assertThat(mapper.toOrder(withCategory(category)).lines().getFirst().category()).isEqualTo(expected);
    }

    @Test
    void the_upper_case_does_not_depend_on_the_server_language() {
        // En turco, "i".toUpperCase() da "İ" (con punto) y "digital" no sería DIGITAL
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));

            assertThat(mapper.toOrder(withCategory("digital")).lines().getFirst().category()).isEqualTo("DIGITAL");
        } finally {
            Locale.setDefault(original);
        }
    }

    @Test
    void rejects_a_null_category() {
        assertThatNullPointerException().isThrownBy(() -> mapper.toOrder(withCategory(null)));
    }

    // --- deliveredAt recortada a milisegundos (§2) ---

    @Test
    void truncates_microseconds_of_delivered_at_to_milliseconds() {
        Order order = mapper.toOrder(new OrderDeliveredMessage("order-2001", "customer-010",
                List.of(line("sku-a", 1, "1.00")), "CARD", Instant.parse("2026-12-27T10:15:30.123456Z")));

        assertThat(order.deliveredAt()).isEqualTo(Instant.parse("2026-12-27T10:15:30.123Z"));
    }

    @Test
    void truncates_nanoseconds_of_delivered_at_to_milliseconds_without_rounding_up() {
        Order order = mapper.toOrder(new OrderDeliveredMessage("order-2001", "customer-010",
                List.of(line("sku-a", 1, "1.00")), "CARD", Instant.parse("2026-12-27T10:15:30.999999999Z")));

        assertThat(order.deliveredAt()).isEqualTo(Instant.parse("2026-12-27T10:15:30.999Z"));
    }

    @Test
    void leaves_a_delivered_at_with_milliseconds_as_it_is() {
        Instant millis = Instant.parse("2026-12-27T10:15:30.120Z");
        Order order = mapper.toOrder(new OrderDeliveredMessage("order-2001", "customer-010",
                List.of(line("sku-a", 1, "1.00")), "CARD", millis));

        assertThat(order.deliveredAt()).isEqualTo(millis);
    }

    // --- importes ---

    @ParameterizedTest
    @ValueSource(strings = {"59.9", "59.900", " 59.90 ", "5.990E1"})
    void accepts_equivalent_amounts_with_two_decimals_at_most(String amount) {
        assertThat(mapper.toOrder(withAmount(amount)).lines().getFirst().unitPrice()).isEqualTo(Money.euros("59.90"));
    }

    /**
     * Sin límites extra (decisión de Pau, §2): el mapper acepta importes enormes con 2 decimales
     * como mucho. Límite conocido de §8. (No se prueban exponentes como {@code 1E999999999}: es
     * justo el límite conocido que puede agotar la memoria.)
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "999999999999999.99",                         // 15 dígitos enteros
            "1000000000000000",                           // 16 dígitos enteros
            "123456789012345678901234567890",             // 30 dígitos
            "12345678901234567890123456789012345678901",  // 41 caracteres
            "1e400",                                      // notación científica grande
            "0.0000000000"})                              // 10 decimales, todos cero
    void accepts_huge_amounts_because_there_are_no_extra_limits(String amount) {
        assertThat(mapper.toOrder(withAmount(amount)).lines().getFirst().unitPrice().amount())
                .isEqualByComparingTo(new BigDecimal(amount));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "-1.00",                                // negativo
            "59.901",                               // 3 decimales
            "1e-400",                               // demasiados decimales (Money: como mucho 2)
            "0.00000000001",                        // 11 decimales
            "",                                     // vacío
            "   ",
            "NaN",
            "Infinity",
            "59,90",                                // coma decimal
            "abc"})
    void rejects_an_impossible_amount(String amount) {
        assertThatIllegalArgumentException().isThrownBy(() -> mapper.toOrder(withAmount(amount)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"XXX1", "", "eur", "EURO", "ZZZ"})
    void rejects_an_invented_currency(String currency) {
        OrderDeliveredMessage message = message(List.of(
                new Line("sku-a", "Algo", "HOME", 1, new Price("10.00", currency))));

        assertThatIllegalArgumentException().isThrownBy(() -> mapper.toOrder(message));
    }

    @Test
    void rejects_lines_in_different_currencies() {
        OrderDeliveredMessage message = message(List.of(
                new Line("sku-a", "Algo", "HOME", 1, new Price("10.00", "EUR")),
                new Line("sku-b", "Otro", "HOME", 1, new Price("10.00", "USD"))));

        assertThatIllegalArgumentException().isThrownBy(() -> mapper.toOrder(message));
    }

    // --- cantidades ---

    @ParameterizedTest
    @ValueSource(ints = {0, -1, Integer.MIN_VALUE})
    void rejects_a_quantity_below_one(int quantity) {
        assertThatIllegalArgumentException().isThrownBy(
                () -> mapper.toOrder(message(List.of(line("sku-a", quantity, "1.00")))));
    }

    @Test
    void accepts_integer_max_value_as_quantity_because_the_spec_sets_no_upper_limit() {
        Order order = mapper.toOrder(message(List.of(line("sku-a", Integer.MAX_VALUE, "1.00"))));

        assertThat(order.lines().getFirst().quantity()).isEqualTo(Integer.MAX_VALUE);
    }

    // --- líneas ---

    @Test
    void rejects_an_order_without_lines() {
        assertThatIllegalArgumentException().isThrownBy(() -> mapper.toOrder(message(List.of())));
    }

    @Test
    void rejects_a_repeated_product() {
        assertThatIllegalArgumentException().isThrownBy(
                () -> mapper.toOrder(message(List.of(line("sku-a", 1, "1.00"), line("sku-a", 2, "1.00")))));
    }

    @Test
    void rejects_a_null_line() {
        assertThatNullPointerException().isThrownBy(
                () -> mapper.toOrder(message(Arrays.asList(line("sku-a", 1, "1.00"), null))));
    }

    @Test
    void rejects_a_line_with_blank_texts() {
        assertThatIllegalArgumentException().isThrownBy(() -> mapper.toOrder(message(List.of(
                new Line("sku-a", "", "HOME", 1, new Price("1.00", "EUR"))))));
        assertThatIllegalArgumentException().isThrownBy(() -> mapper.toOrder(message(List.of(
                new Line("sku-a", "Algo", " ", 1, new Price("1.00", "EUR"))))));
        assertThatIllegalArgumentException().isThrownBy(() -> mapper.toOrder(message(List.of(
                new Line("", "Algo", "HOME", 1, new Price("1.00", "EUR"))))));
    }

    // --- campos nulos o vacíos ---

    @Test
    void rejects_a_null_message() {
        assertThatNullPointerException().isThrownBy(() -> mapper.toOrder(null));
    }

    @Test
    void rejects_null_lines() {
        assertThatNullPointerException().isThrownBy(() -> mapper.toOrder(message(null)));
    }

    @Test
    void rejects_a_null_delivered_at() {
        assertThatNullPointerException().isThrownBy(() -> mapper.toOrder(new OrderDeliveredMessage(
                "order-2001", "customer-010", List.of(line("sku-a", 1, "1.00")), "CARD", null)));
    }

    @Test
    void rejects_null_or_blank_ids() {
        List<Line> lines = List.of(line("sku-a", 1, "1.00"));
        assertThatNullPointerException().isThrownBy(
                () -> mapper.toOrder(new OrderDeliveredMessage(null, "customer-010", lines, "CARD", DELIVERED_AT)));
        assertThatIllegalArgumentException().isThrownBy(
                () -> mapper.toOrder(new OrderDeliveredMessage("", "customer-010", lines, "CARD", DELIVERED_AT)));
        assertThatNullPointerException().isThrownBy(
                () -> mapper.toOrder(new OrderDeliveredMessage("order-1", null, lines, "CARD", DELIVERED_AT)));
        assertThatIllegalArgumentException().isThrownBy(
                () -> mapper.toOrder(new OrderDeliveredMessage("order-1", "  ", lines, "CARD", DELIVERED_AT)));
    }

    @Test
    void rejects_a_null_quantity_price_amount_or_currency() {
        assertThatNullPointerException().isThrownBy(() -> mapper.toOrder(message(List.of(line("sku-a", null, "1.00")))));
        assertThatNullPointerException().isThrownBy(() -> mapper.toOrder(message(List.of(
                new Line("sku-a", "Algo", "HOME", 1, null)))));
        assertThatNullPointerException().isThrownBy(() -> mapper.toOrder(message(List.of(line("sku-a", 1, null)))));
        assertThatNullPointerException().isThrownBy(() -> mapper.toOrder(message(List.of(
                new Line("sku-a", "Algo", "HOME", 1, new Price("1.00", null))))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "card", "CASH", " CARD"})
    void rejects_an_unknown_payment_method(String paymentMethod) {
        assertThatIllegalArgumentException().isThrownBy(() -> mapper.toOrder(new OrderDeliveredMessage(
                "order-2001", "customer-010", List.of(line("sku-a", 1, "1.00")), paymentMethod, DELIVERED_AT)));
    }

    @Test
    void rejects_a_null_payment_method() {
        assertThatThrownBy(() -> mapper.toOrder(new OrderDeliveredMessage(
                "order-2001", "customer-010", List.of(line("sku-a", 1, "1.00")), null, DELIVERED_AT)))
                .isInstanceOf(NullPointerException.class);
    }
}
