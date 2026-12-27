package com.shop.returns.infrastructure.payment;

import com.shop.returns.domain.port.PaymentProviderPort;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * Monta el cliente de pagos con sus tres capas, de fuera a dentro:
 * {@link PaymentProviderMetricsDecorator} → {@link PaymentProviderResilienceDecorator} →
 * {@link PaymentProviderWebClientAdapter}. Solo la de fuera es un bean, así hay una única
 * {@link PaymentProviderPort} en el contexto y nadie puede saltarse la resiliencia o las métricas.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PaymentProviderProperties.class)
public class PaymentProviderConfiguration {

    /**
     * Si Spring Boot ofrece un {@code WebClient.Builder} (con sus códecs y su observabilidad) se
     * usa ese; si no, uno nuevo con la configuración por defecto. Se hace {@code clone()} para no
     * cambiar el builder que puedan usar otros.
     */
    @Bean
    PaymentProviderPort paymentProvider(
            PaymentProviderProperties properties,
            ObjectProvider<WebClient.Builder> webClientBuilders,
            MeterRegistry meterRegistry) {
        WebClient webClient = webClientBuilders.getIfAvailable(WebClient::builder)
                .clone()
                .baseUrl(properties.baseUrl())
                .build();
        PaymentProviderPort http = new PaymentProviderWebClientAdapter(webClient);
        PaymentProviderPort resilient = new PaymentProviderResilienceDecorator(http, properties);
        return new PaymentProviderMetricsDecorator(resilient, meterRegistry);
    }
}
