package com.shop.returns.infrastructure.persistence;

import com.shop.returns.domain.model.RefundReceipt;
import com.shop.returns.domain.model.ReturnLine;
import com.shop.returns.domain.model.ReturnRequest;
import org.mapstruct.Mapper;

/** MapStruct genera en la compilación el código que copia campo a campo entre dominio y documento. */
@Mapper(uses = ValueObjectMapper.class)
public interface ReturnDocumentMapper {

    ReturnDocument toDocument(ReturnRequest returnRequest);

    ReturnRequest toDomain(ReturnDocument document);

    ReturnLineDocument toDocument(ReturnLine line);

    ReturnLine toDomain(ReturnLineDocument document);

    /** El justificante del reembolso; {@code null} si la devolución no está reembolsada. */
    RefundReceiptDocument toDocument(RefundReceipt receipt);

    RefundReceipt toDomain(RefundReceiptDocument document);
}
