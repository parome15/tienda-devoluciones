package com.shop.returns.simulator;

/** Cómo se comporta el simulador del proveedor de pagos. */
public enum FailureMode {
    /** Funciona bien. */
    NONE,
    /** Responde 500 a cada reembolso. */
    ERROR,
    /** Tarda más que el timeout del cliente ({@code payments.simulator.slow-delay}). */
    SLOW
}
