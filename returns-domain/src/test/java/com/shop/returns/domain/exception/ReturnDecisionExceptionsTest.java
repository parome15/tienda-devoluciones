package com.shop.returns.domain.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnStatus;
import org.junit.jupiter.api.Test;

/** Excepciones de dominio de la etapa 2. */
class ReturnDecisionExceptionsTest {

    private static final ReturnId ID = ReturnId.of("3f0c8a52-6d0b-4c6e-9a4e-2f1b7f5d9a10");

    @Test
    void return_not_found_carries_the_id() {
        ReturnNotFoundException ex = new ReturnNotFoundException(ID);

        assertThat(ex).isInstanceOf(DomainException.class);
        assertThat(ex.returnId()).isEqualTo(ID);
        assertThat(ex.getMessage()).isEqualTo("No existe la devolución " + ID);
    }

    @Test
    void invalid_transition_carries_id_current_and_target_status() {
        InvalidReturnTransitionException ex =
                new InvalidReturnTransitionException(ID, ReturnStatus.APPROVED, ReturnStatus.REJECTED);

        assertThat(ex).isInstanceOf(DomainException.class);
        assertThat(ex.returnId()).isEqualTo(ID);
        assertThat(ex.currentStatus()).isEqualTo(ReturnStatus.APPROVED);
        assertThat(ex.targetStatus()).isEqualTo(ReturnStatus.REJECTED);
        assertThat(ex.getMessage()).isEqualTo("La devolución " + ID + " está en APPROVED y no se puede pasar a REJECTED");
    }

    @Test
    void invalid_transition_requires_all_its_fields() {
        assertThatNullPointerException().isThrownBy(
                () -> new InvalidReturnTransitionException(null, ReturnStatus.APPROVED, ReturnStatus.REJECTED));
        assertThatNullPointerException().isThrownBy(
                () -> new InvalidReturnTransitionException(ID, null, ReturnStatus.REJECTED));
        assertThatNullPointerException().isThrownBy(
                () -> new InvalidReturnTransitionException(ID, ReturnStatus.APPROVED, null));
    }

    @Test
    void concurrent_update_keeps_id_and_original_cause() {
        RuntimeException cause = new RuntimeException("versión 0 ya no es la guardada");

        ConcurrentReturnUpdateException ex = new ConcurrentReturnUpdateException(ID, cause);

        assertThat(ex).isInstanceOf(DomainException.class);
        assertThat(ex.returnId()).isEqualTo(ID);
        assertThat(ex.getCause()).isSameAs(cause);
        assertThat(ex.getMessage()).isEqualTo("Otra petición ha modificado la devolución " + ID + "; vuelve a consultarla");
    }
}
