package com.shop.returns.application.request.validation;

/**
 * Orden de la cadena: primero lo barato y al final lo que necesita leer otras devoluciones.
 * Los valores se usan en {@code @Order} de cada validador.
 */
final class ValidationOrder {

    static final int ORDER_DELIVERED = 10;
    static final int RETURN_WINDOW = 20;
    static final int EXCLUDED_CATEGORY = 30;
    static final int RETURNABLE_QUANTITY = 40;

    private ValidationOrder() {
    }
}
