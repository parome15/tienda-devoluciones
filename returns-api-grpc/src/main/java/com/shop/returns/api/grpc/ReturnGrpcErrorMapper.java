package com.shop.returns.api.grpc;

import com.shop.returns.domain.exception.ReturnNotFoundException;
import io.grpc.Status;
import org.springframework.stereotype.Component;

/**
 * Traduce las excepciones a códigos de estado de gRPC ({@link Status}), igual que
 * {@code ApiExceptionHandler} las traduce a códigos HTTP:
 * <ul>
 *   <li>{@link InvalidGrpcRequestException} → {@code INVALID_ARGUMENT} (el 400 de REST), con su mensaje;</li>
 *   <li>{@link ReturnNotFoundException} → {@code NOT_FOUND} (el 404);</li>
 *   <li>cualquier otra → {@code INTERNAL} (el 500) con un mensaje genérico, <b>sin</b> el mensaje
 *       interno ni la causa: podrían revelar detalles de la implementación. La traza la deja en
 *       el log {@link ReturnQueryGrpcService}.</li>
 * </ul>
 *
 * <p>Ningún mensaje lleva datos que haya mandado el cliente.
 */
@Component
public class ReturnGrpcErrorMapper {

    static final String NOT_FOUND_DESCRIPTION = "La devolución no existe";
    static final String INTERNAL_DESCRIPTION = "Se ha producido un error inesperado. Inténtalo de nuevo más tarde.";

    public Status toStatus(Throwable error) {
        return switch (error) {
            case InvalidGrpcRequestException invalid -> Status.INVALID_ARGUMENT.withDescription(invalid.getMessage());
            case ReturnNotFoundException _ -> Status.NOT_FOUND.withDescription(NOT_FOUND_DESCRIPTION);
            default -> Status.INTERNAL.withDescription(INTERNAL_DESCRIPTION);
        };
    }
}
