package com.shop.returns.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * El reloj de la aplicación, en UTC. Validadores y handler lo reciben inyectado en vez de
 * llamar a {@code Instant.now()}, así un test puede fijar la hora.
 *
 * <p>En un test de integración se sustituye declarando otro {@code Clock} con {@code @Primary}
 * (por ejemplo, en una {@code @TestConfiguration} con otro nombre de bean): Spring inyecta el
 * {@code @Primary} cuando hay dos del mismo tipo.
 */
@Configuration(proxyBeanMethods = false)
public class ClockConfiguration {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
