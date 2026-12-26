package com.shop.returns.infrastructure.persistence;

import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ProductId;
import com.shop.returns.domain.model.ReturnId;
import java.util.Currency;
import org.mapstruct.Mapper;

/**
 * Conversiones de los value objects del dominio a tipos simples de MongoDB y al revés.
 * MapStruct las usa solas en los demás mappers ({@code uses = ValueObjectMapper.class}).
 */
@Mapper
public interface ValueObjectMapper {

    default String toValue(OrderId id) {
        return id == null ? null : id.value();
    }

    default OrderId toOrderId(String value) {
        return value == null ? null : new OrderId(value);
    }

    default String toValue(ProductId id) {
        return id == null ? null : id.value();
    }

    default ProductId toProductId(String value) {
        return value == null ? null : new ProductId(value);
    }

    default String toValue(ReturnId id) {
        return id == null ? null : id.toString();
    }

    default ReturnId toReturnId(String value) {
        return value == null ? null : ReturnId.of(value);
    }

    default MoneyDocument toDocument(Money money) {
        return money == null ? null : new MoneyDocument(money.amount(), money.currency().getCurrencyCode());
    }

    default Money toDomain(MoneyDocument document) {
        return document == null ? null : Money.of(document.amount(), Currency.getInstance(document.currency()));
    }
}
