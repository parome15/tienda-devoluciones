package com.shop.returns;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Punto de arranque del servicio de devoluciones.
 *
 * <p>Está en el paquete raíz {@code com.shop.returns}, así que Spring encuentra
 * los beans de todos los módulos (application, infrastructure, api-rest, api-async).
 */
@SpringBootApplication
public class ReturnsApplication {

    public static void main(String[] args) {
        SpringApplication.run(ReturnsApplication.class, args);
    }
}
