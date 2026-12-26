package com.shop.returns.application.request.validation;

import static com.shop.returns.application.request.TestData.CLOCK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.shop.returns.application.policy.ReturnPolicy;
import com.shop.returns.domain.port.ReturnRepositoryPort;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;

/**
 * El orden de la cadena (§3 de la spec): R2, R3, R4 y al final R5/R6.
 * Se ordena con el mismo comparador que usa Spring al inyectar una {@code List} de beans.
 */
class ValidationOrderTest {

    @Test
    void validators_are_sorted_from_cheapest_to_the_one_that_reads_the_database() {
        List<ReturnRequestValidator> validators = new ArrayList<>(List.of(
                new ReturnableQuantityValidator(mock(ReturnRepositoryPort.class)),
                new ExcludedCategoryValidator(new ReturnPolicy(Set.of())),
                new OrderDeliveredValidator(),
                new ReturnWindowValidator(CLOCK)));

        AnnotationAwareOrderComparator.sort(validators);

        assertThat(validators).extracting(Object::getClass).containsExactly(
                OrderDeliveredValidator.class,
                ReturnWindowValidator.class,
                ExcludedCategoryValidator.class,
                ReturnableQuantityValidator.class);
    }
}
