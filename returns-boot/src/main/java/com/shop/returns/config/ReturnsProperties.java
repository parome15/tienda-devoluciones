package com.shop.returns.config;

import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Propiedades {@code returns.*} de {@code application.yml}.
 *
 * @param excludedCategories categorías que no se pueden devolver (por defecto HYGIENE y DIGITAL)
 */
@ConfigurationProperties(prefix = "returns")
public record ReturnsProperties(@DefaultValue({"HYGIENE", "DIGITAL"}) Set<String> excludedCategories) {
}
