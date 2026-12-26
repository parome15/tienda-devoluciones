package com.shop.returns.domain.event;

import com.shop.returns.domain.model.ReturnId;
import java.time.Instant;

/**
 * Eventos de dominio de una devolución. Es {@code sealed}: un {@code switch} con patrones
 * sobre {@code ReturnEvent} sin {@code default} avisa al compilar si falta un caso.
 * {@code ReturnRefunded} llega en la etapa 3.
 */
public sealed interface ReturnEvent permits ReturnRequested, ReturnApproved, ReturnRejected {

    ReturnId returnId();

    Instant occurredAt();
}
