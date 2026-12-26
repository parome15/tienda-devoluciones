package com.shop.returns.application.policy;

import java.util.Objects;
import java.util.Set;

/**
 * Parámetros de la política de devoluciones que se pueden configurar.
 *
 * <p>Es un record sin Spring: el bean lo crea {@code returns-boot} a partir de la propiedad
 * {@code returns.excluded-categories}. Así los validadores no leen la configuración
 * directamente y en los tests basta con {@code new ReturnPolicy(Set.of("HYGIENE"))}.
 *
 * @param excludedCategories categorías que no admiten devoluciones (R4)
 */
public record ReturnPolicy(Set<String> excludedCategories) {

    public ReturnPolicy {
        Objects.requireNonNull(excludedCategories, "La lista de categorías excluidas es obligatoria");
        excludedCategories = Set.copyOf(excludedCategories);
    }

    public boolean isExcluded(String category) {
        return excludedCategories.contains(category);
    }
}
