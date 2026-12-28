package com.shop.returns.api.async;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Registra (y valida al arrancar) las propiedades {@code orders.consumer.*}. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(OrderConsumerProperties.class)
public class OrderConsumerConfiguration {
}
