package ar.com.mediconecta.config;

import jakarta.ejb.ApplicationException;

/**
 * El recurso no existe, o existe pero no es del usuario: la API responde 404 con el mismo cuerpo
 * en los dos casos, para no confirmar que el id existe (BOLA, SEC-04). Antes, algunas
 * operaciones respondían 400 o 409 con mensajes que lo delataban (D-29).
 */
@ApplicationException(rollback = true)
public class RecursoNoEncontradoException extends RuntimeException {

    public RecursoNoEncontradoException() {
        super("No encontrado");
    }
}
