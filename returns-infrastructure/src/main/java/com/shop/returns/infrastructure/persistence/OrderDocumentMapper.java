package com.shop.returns.infrastructure.persistence;

import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.OrderLine;
import org.mapstruct.Mapper;

/** MapStruct genera en la compilación el código que copia campo a campo entre dominio y documento. */
@Mapper(uses = ValueObjectMapper.class)
public interface OrderDocumentMapper {

    OrderDocument toDocument(Order order);

    Order toDomain(OrderDocument document);

    OrderLineDocument toDocument(OrderLine line);

    OrderLine toDomain(OrderLineDocument document);
}
