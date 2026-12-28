package com.shop.returns.api.grpc;

import com.shop.returns.api.grpc.generated.PaymentMethodCode;
import com.shop.returns.api.grpc.generated.RefundResponse;
import com.shop.returns.api.grpc.generated.ReturnLineResponse;
import com.shop.returns.api.grpc.generated.ReturnReasonCode;
import com.shop.returns.api.grpc.generated.ReturnResponse;
import com.shop.returns.api.grpc.generated.ReturnStatusCode;
import com.shop.returns.application.query.GetReturnQuery;
import com.shop.returns.application.query.ListOrderReturnsQuery;
import com.shop.returns.application.view.ReturnView;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.PaymentMethod;
import com.shop.returns.domain.model.RefundReceipt;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnLine;
import com.shop.returns.domain.model.ReturnReason;
import com.shop.returns.domain.model.ReturnStatus;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Traduce entre los mensajes protobuf generados de {@code returns.proto} y las queries y la view
 * de la aplicación. Es el equivalente gRPC de {@code ReturnRestMapper}.
 *
 * <p>Los enums se traducen con {@code switch} sin {@code default}: si el dominio gana un estado,
 * un motivo o un método de pago, esto no compila hasta que se añada al contrato.
 */
@Component
public class ReturnGrpcMapper {

    /** Longitud de un UUID en su forma canónica ({@code 8-4-4-4-12} caracteres hexadecimales). */
    private static final int UUID_LENGTH = 36;

    /**
     * El id tiene que ser un UUID en su forma canónica. {@link UUID#fromString(String)} acepta
     * formas raras como {@code "1-2-3-4-5"}; por eso, además de leerlo, se comprueba que al volver
     * a escribirlo sale lo mismo.
     *
     * @throws InvalidGrpcRequestException si está vacío o no es un UUID
     */
    public GetReturnQuery toGetQuery(String returnId) {
        if (returnId.isBlank()) {
            throw new InvalidGrpcRequestException("El id de la devolución es obligatorio");
        }
        if (returnId.length() != UUID_LENGTH) {
            throw new InvalidGrpcRequestException("El id de la devolución tiene que ser un UUID");
        }
        UUID uuid;
        try {
            uuid = UUID.fromString(returnId);
        } catch (IllegalArgumentException notUuid) {
            throw new InvalidGrpcRequestException("El id de la devolución tiene que ser un UUID", notUuid);
        }
        if (!uuid.toString().equalsIgnoreCase(returnId)) {
            throw new InvalidGrpcRequestException("El id de la devolución tiene que ser un UUID");
        }
        return new GetReturnQuery(new ReturnId(uuid));
    }

    /**
     * En proto3 un campo de texto que no se envía llega como {@code ""}; un id vacío (o solo con
     * espacios, que {@code OrderId} tampoco acepta) no puede ser un pedido.
     *
     * @throws InvalidGrpcRequestException si está vacío o en blanco
     */
    public ListOrderReturnsQuery toListOrderReturnsQuery(String orderId) {
        if (orderId.isBlank()) {
            throw new InvalidGrpcRequestException("El id del pedido es obligatorio");
        }
        return new ListOrderReturnsQuery(new OrderId(orderId));
    }

    /**
     * Los campos que no aplican quedan vacíos: {@code rejection_reason} es {@code ""} si no está
     * rechazada y {@code refund} no se pone si no está reembolsada ({@code hasRefund()} es
     * {@code false}). Protobuf no admite {@code null}: por eso no se llama al setter.
     */
    public ReturnResponse toResponse(ReturnView view) {
        ReturnResponse.Builder response = ReturnResponse.newBuilder()
                .setId(view.id().toString())
                .setOrderId(view.orderId().value())
                .setStatus(toStatusCode(view.status()))
                .setRefundAmount(view.refundAmount().amount().toPlainString())
                .setCurrency(view.refundAmount().currency().getCurrencyCode())
                .setRequestedAt(view.requestedAt().toString());
        view.lines().forEach(line -> response.addLines(toResponse(line)));
        if (view.rejectionReason() != null) {
            response.setRejectionReason(view.rejectionReason());
        }
        if (view.refund() != null) {
            response.setRefund(toResponse(view.refund()));
        }
        return response.build();
    }

    private ReturnLineResponse toResponse(ReturnLine line) {
        return ReturnLineResponse.newBuilder()
                .setProductId(line.productId().value())
                .setQuantity(line.quantity())
                .setReason(toReasonCode(line.reason()))
                .build();
    }

    private RefundResponse toResponse(RefundReceipt receipt) {
        return RefundResponse.newBuilder()
                .setMethod(toMethodCode(receipt.method()))
                .setReference(receipt.reference())
                .setRefundedAt(receipt.refundedAt().toString())
                .build();
    }

    private static ReturnStatusCode toStatusCode(ReturnStatus status) {
        return switch (status) {
            case REQUESTED -> ReturnStatusCode.RETURN_STATUS_REQUESTED;
            case APPROVED -> ReturnStatusCode.RETURN_STATUS_APPROVED;
            case REJECTED -> ReturnStatusCode.RETURN_STATUS_REJECTED;
            case REFUNDED -> ReturnStatusCode.RETURN_STATUS_REFUNDED;
        };
    }

    private static ReturnReasonCode toReasonCode(ReturnReason reason) {
        return switch (reason) {
            case DAMAGED -> ReturnReasonCode.RETURN_REASON_DAMAGED;
            case WRONG_ITEM -> ReturnReasonCode.RETURN_REASON_WRONG_ITEM;
            case NOT_AS_DESCRIBED -> ReturnReasonCode.RETURN_REASON_NOT_AS_DESCRIBED;
            case NO_LONGER_NEEDED -> ReturnReasonCode.RETURN_REASON_NO_LONGER_NEEDED;
            case OTHER -> ReturnReasonCode.RETURN_REASON_OTHER;
        };
    }

    private static PaymentMethodCode toMethodCode(PaymentMethod method) {
        return switch (method) {
            case CARD -> PaymentMethodCode.PAYMENT_METHOD_CARD;
            case GIFT_CARD -> PaymentMethodCode.PAYMENT_METHOD_GIFT_CARD;
            case WALLET -> PaymentMethodCode.PAYMENT_METHOD_WALLET;
        };
    }
}
