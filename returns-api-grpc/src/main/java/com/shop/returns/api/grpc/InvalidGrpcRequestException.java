package com.shop.returns.api.grpc;

/**
 * La petición gRPC no es válida (un {@code return_id} que no es un UUID, un {@code order_id}
 * vacío...). {@link ReturnGrpcErrorMapper} la traduce a {@code INVALID_ARGUMENT}.
 *
 * <p>El mensaje se manda al cliente tal cual: explica qué está mal <b>sin repetir</b> el valor
 * recibido, así no acaba en la respuesta ni en los logs nada que haya escrito el cliente.
 */
public class InvalidGrpcRequestException extends RuntimeException {

    public InvalidGrpcRequestException(String message) {
        super(message);
    }

    public InvalidGrpcRequestException(String message, Throwable cause) {
        super(message, cause);
    }
}
