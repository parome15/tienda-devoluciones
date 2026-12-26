package com.shop.returns.infrastructure.persistence;

import java.math.BigDecimal;
import org.springframework.data.mongodb.core.mapping.Field;
import org.springframework.data.mongodb.core.mapping.FieldType;

/** Importe tal y como se guarda en MongoDB: {@code Decimal128} (exacto) y el código ISO de la moneda. */
public record MoneyDocument(
        @Field(targetType = FieldType.DECIMAL128) BigDecimal amount,
        String currency) {
}
