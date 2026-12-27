package com.shop.returns.application.refund.strategy;

import com.shop.returns.domain.model.PaymentMethod;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;

/**
 * Patrón Factory: elige la {@link RefundStrategy} de un método de pago.
 *
 * <p>Recibe todas las estrategias que hay en el contexto de Spring y las guarda en un
 * {@link EnumMap}. <b>Al crearse</b> (es decir, al arrancar la aplicación) comprueba que hay
 * exactamente una estrategia por cada {@link PaymentMethod}: si falta alguna o hay dos para el
 * mismo, lanza {@link IllegalStateException} y la aplicación no arranca. Mejor no arrancar que
 * fallar con el primer cliente que pagó de esa forma.
 *
 * <p>El mapa se rellena una sola vez en el constructor y después solo se lee: el bean no tiene
 * estado que cambie entre peticiones.
 */
@Component
public class RefundStrategyFactory {

    private final Map<PaymentMethod, RefundStrategy> strategies;

    public RefundStrategyFactory(List<RefundStrategy> strategies) {
        Objects.requireNonNull(strategies, "La lista de estrategias es obligatoria");
        Map<PaymentMethod, RefundStrategy> byMethod = new EnumMap<>(PaymentMethod.class);
        for (RefundStrategy strategy : strategies) {
            RefundStrategy previous = byMethod.putIfAbsent(strategy.method(), strategy);
            if (previous != null) {
                throw new IllegalStateException("Hay dos estrategias de reembolso para %s: %s y %s".formatted(
                        strategy.method(), previous.getClass().getSimpleName(), strategy.getClass().getSimpleName()));
            }
        }
        List<PaymentMethod> missing = Arrays.stream(PaymentMethod.values())
                .filter(method -> !byMethod.containsKey(method))
                .toList();
        if (!missing.isEmpty()) {
            throw new IllegalStateException("Faltan estrategias de reembolso para " + missing);
        }
        this.strategies = byMethod;
    }

    /** La estrategia del método de pago; siempre existe (se ha comprobado al crear la fábrica). */
    public RefundStrategy strategyFor(PaymentMethod method) {
        Objects.requireNonNull(method, "El método de pago es obligatorio");
        return strategies.get(method);
    }
}
