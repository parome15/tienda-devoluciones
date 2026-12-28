package com.shop.returns.api.grpc;

import static org.assertj.core.api.Assertions.assertThat;

import com.shop.returns.domain.exception.ReturnNotFoundException;
import com.shop.returns.domain.model.ReturnId;
import io.grpc.Status;
import org.junit.jupiter.api.Test;

/**
 * Spec etapa 5 §3.2: excepción → {@link Status}. {@code NOT_FOUND} e {@code INVALID_ARGUMENT} para
 * los errores del cliente; cualquier otra, {@code INTERNAL} sin el mensaje interno ni la causa.
 */
class ReturnGrpcErrorMapperTest {

    private static final String RETURN_ID = "3f2a0c52-6d0b-4c6e-9a4e-2f1b7f5d9a10";

    private final ReturnGrpcErrorMapper errorMapper = new ReturnGrpcErrorMapper();

    @Test
    void return_not_found_is_not_found_without_the_id() {
        Status status = errorMapper.toStatus(new ReturnNotFoundException(ReturnId.of(RETURN_ID)));

        assertThat(status.getCode()).isEqualTo(Status.Code.NOT_FOUND);
        assertThat(status.getDescription()).isEqualTo("La devolución no existe").doesNotContain(RETURN_ID);
        assertThat(status.getCause()).isNull();
    }

    @Test
    void invalid_request_is_invalid_argument_with_its_message() {
        Status status = errorMapper.toStatus(new InvalidGrpcRequestException("El id del pedido es obligatorio"));

        assertThat(status.getCode()).isEqualTo(Status.Code.INVALID_ARGUMENT);
        assertThat(status.getDescription()).isEqualTo("El id del pedido es obligatorio");
    }

    @Test
    void invalid_request_with_a_cause_does_not_send_the_cause() {
        Status status = errorMapper.toStatus(new InvalidGrpcRequestException("El id de la devolución tiene que ser un UUID",
                new IllegalArgumentException("Invalid UUID string: secreto")));

        assertThat(status.getCode()).isEqualTo(Status.Code.INVALID_ARGUMENT);
        assertThat(status.getDescription()).doesNotContain("secreto");
        assertThat(status.getCause()).isNull();
    }

    @Test
    void any_other_error_is_internal_without_the_internal_message() {
        Status status = errorMapper.toStatus(
                new IllegalStateException("Timeout connecting to mongodb://db-prod-7:27017"));

        assertThat(status.getCode()).isEqualTo(Status.Code.INTERNAL);
        assertThat(status.getDescription())
                .isEqualTo("Se ha producido un error inesperado. Inténtalo de nuevo más tarde.")
                .doesNotContain("mongodb").doesNotContain("db-prod-7");
        assertThat(status.getCause()).isNull();
    }

    /** Un {@code IllegalArgumentException} (por ejemplo del dominio) no es un error del cliente gRPC. */
    @Test
    void an_illegal_argument_that_is_not_ours_is_internal() {
        Status status = errorMapper.toStatus(new IllegalArgumentException("El id del pedido no puede estar vacío"));

        assertThat(status.getCode()).isEqualTo(Status.Code.INTERNAL);
    }

    @Test
    void an_error_is_internal_too() {
        Status status = errorMapper.toStatus(new OutOfMemoryError("heap"));

        assertThat(status.getCode()).isEqualTo(Status.Code.INTERNAL);
        assertThat(status.getDescription()).doesNotContain("heap");
    }
}
