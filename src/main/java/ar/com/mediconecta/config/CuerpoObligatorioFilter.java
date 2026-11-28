package ar.com.mediconecta.config;

import jakarta.ws.rs.BeanParam;
import jakarta.ws.rs.CookieParam;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.MatrixParam;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.ResourceInfo;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.Provider;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Set;

/**
 * Si el endpoint espera un cuerpo JSON y llega vacío o con el literal {@code null}, responde 400.
 *
 * Sin esto el recurso recibía un objeto nulo y respondía 500 (D-17, lo encontraron las pruebas de
 * contrato con Schemathesis). Se decide mirando la firma del método: un parámetro sin anotaciones
 * de JAX-RS es el cuerpo del pedido.
 */
@Provider
public class CuerpoObligatorioFilter implements ContainerRequestFilter {

    static final String MENSAJE = "Falta el cuerpo del pedido.";

    private static final Set<Class<? extends Annotation>> NO_SON_CUERPO = Set.of(PathParam.class, QueryParam.class,
            HeaderParam.class, CookieParam.class, FormParam.class, MatrixParam.class, BeanParam.class, Context.class);

    @Context
    private ResourceInfo recurso;

    @Override
    public void filter(ContainerRequestContext request) throws IOException {
        Method metodo = recurso == null ? null : recurso.getResourceMethod();
        if (metodo == null || !esperaCuerpo(metodo)) {
            return;
        }
        byte[] cuerpo = request.hasEntity() ? request.getEntityStream().readAllBytes() : new byte[0];
        if (vacioONulo(cuerpo)) {
            request.abortWith(ApiError.respuesta(Response.Status.BAD_REQUEST, MENSAJE));
            return;
        }
        request.setEntityStream(new ByteArrayInputStream(cuerpo));
    }

    /** Algún parámetro del método no tiene anotaciones de JAX-RS: es el cuerpo. */
    static boolean esperaCuerpo(Method metodo) {
        for (Annotation[] anotaciones : metodo.getParameterAnnotations()) {
            boolean esCuerpo = true;
            for (Annotation a : anotaciones) {
                if (NO_SON_CUERPO.contains(a.annotationType())) {
                    esCuerpo = false;
                    break;
                }
            }
            if (esCuerpo) {
                return true;
            }
        }
        return false;
    }

    static boolean vacioONulo(byte[] cuerpo) {
        String texto = new String(cuerpo, StandardCharsets.UTF_8).strip();
        return texto.isEmpty() || "null".equals(texto);
    }
}
