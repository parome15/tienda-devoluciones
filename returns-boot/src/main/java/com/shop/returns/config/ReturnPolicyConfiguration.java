package com.shop.returns.config;

import com.shop.returns.application.policy.ReturnPolicy;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Convierte las propiedades de Spring Boot en la {@link ReturnPolicy} que usa la capa de
 * aplicación. Así {@code returns-application} no depende de Spring Boot ni lee la configuración.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ReturnsProperties.class)
public class ReturnPolicyConfiguration {

    @Bean
    ReturnPolicy returnPolicy(ReturnsProperties properties) {
        return new ReturnPolicy(properties.excludedCategories());
    }
}
