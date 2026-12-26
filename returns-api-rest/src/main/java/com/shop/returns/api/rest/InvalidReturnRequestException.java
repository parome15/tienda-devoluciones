package com.shop.returns.api.rest;

/**
 * La petición es inválida por algo que el contrato OpenAPI no puede expresar
 * (por ejemplo, el mismo producto dos veces, o un motivo de rechazo hecho solo de espacios
 * Unicode que el {@code @Pattern} no detecta). Se responde con un 400.
 *
 * <p>No es una regla de negocio: es un error de formato de la petición, por eso vive en la
 * capa de API y no en el dominio.
 */
public class InvalidReturnRequestException extends RuntimeException {

    public InvalidReturnRequestException(String message) {
        super(message);
    }
}
