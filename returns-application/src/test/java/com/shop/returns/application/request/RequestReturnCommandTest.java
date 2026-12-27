package com.shop.returns.application.request;

import static com.shop.returns.application.request.TestData.ORDER_ID;
import static com.shop.returns.application.request.TestData.SHOES;
import static com.shop.returns.application.request.TestData.line;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import com.shop.returns.application.policy.ReturnPolicy;
import com.shop.returns.application.view.ReturnView;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnLine;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.model.ReturnStatus;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Command, política y vista: datos de entrada y salida del caso de uso. */
class RequestReturnCommandTest {

    @Test
    void command_rejects_empty_lines() {
        assertThatIllegalArgumentException().isThrownBy(() -> new RequestReturnCommand(ORDER_ID, List.of()));
    }

    @Test
    void command_rejects_null_order_and_lines() {
        assertThatNullPointerException().isThrownBy(() -> new RequestReturnCommand(null, List.of(line(SHOES, 1))));
        assertThatNullPointerException().isThrownBy(() -> new RequestReturnCommand(ORDER_ID, null));
    }

    @Test
    void command_rejects_repeated_product() {
        // La capa de aplicación se defiende aunque el command no venga de la API (§9)
        assertThatIllegalArgumentException().isThrownBy(() -> new RequestReturnCommand(ORDER_ID,
                List.of(line(SHOES, 1), line(SHOES, 2))));
    }

    @Test
    void command_copies_lines() {
        List<ReturnLine> lines = new ArrayList<>(List.of(line(SHOES, 1)));
        RequestReturnCommand command = new RequestReturnCommand(ORDER_ID, lines);

        lines.clear();

        assertThat(command.lines()).hasSize(1);
    }

    @Test
    void policy_says_which_categories_are_excluded() {
        Set<String> categories = new HashSet<>(Set.of("HYGIENE"));
        ReturnPolicy policy = new ReturnPolicy(categories);
        categories.add("FOOTWEAR");

        assertThat(policy.isExcluded("HYGIENE")).isTrue();
        assertThat(policy.isExcluded("FOOTWEAR")).isFalse();
    }

    @Test
    void policy_rejects_null_categories() {
        assertThatNullPointerException().isThrownBy(() -> new ReturnPolicy(null));
    }

    @Test
    void view_is_a_copy_of_the_return_without_version() {
        ReturnRequest request = new ReturnRequest(ReturnId.newId(), ORDER_ID, List.of(line(SHOES, 1)),
                ReturnStatus.REQUESTED, Money.euros("59.90"), null, null, TestData.NOW, 4L);

        ReturnView view = ReturnView.from(request);

        assertThat(view.id()).isEqualTo(request.id());
        assertThat(view.orderId()).isEqualTo(ORDER_ID);
        assertThat(view.status()).isEqualTo(ReturnStatus.REQUESTED);
        assertThat(view.lines()).isEqualTo(request.lines());
        assertThat(view.refundAmount()).isEqualTo(Money.euros("59.90"));
        assertThat(view.requestedAt()).isEqualTo(TestData.NOW);
    }
}
