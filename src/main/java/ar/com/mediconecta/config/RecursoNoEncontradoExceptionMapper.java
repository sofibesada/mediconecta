package ar.com.mediconecta.config;

import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;

/** Inexistente o ajeno: 404 "No encontrado", igual que UsuarioActual.noEncontrado(). */
@Provider
public class RecursoNoEncontradoExceptionMapper implements ExceptionMapper<RecursoNoEncontradoException> {

    @Override
    public Response toResponse(RecursoNoEncontradoException ex) {
        return ApiError.respuesta(Response.Status.NOT_FOUND, "No encontrado");
    }
}
