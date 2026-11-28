package ar.com.mediconecta.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ResourceInfo;
import jakarta.ws.rs.core.Response;
import java.io.ByteArrayInputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** D-17: un cuerpo vacío o "null" llegaba al recurso como objeto nulo y respondía 500. */
class CuerpoObligatorioFilterTest {

    /** Métodos de ejemplo con y sin cuerpo, como los recursos reales. */
    static class Recurso {
        public void conCuerpo(@PathParam("id") Long id, Object cuerpo) { }
        public void sinCuerpo(@PathParam("id") Long id, @QueryParam("x") String x, @HeaderParam("h") String h) { }
    }

    private static Method metodo(String nombre) throws Exception {
        for (Method m : Recurso.class.getMethods()) {
            if (m.getName().equals(nombre)) {
                return m;
            }
        }
        throw new IllegalStateException(nombre);
    }

    private ContainerRequestContext ejecutar(String metodo, String cuerpo) throws Exception {
        CuerpoObligatorioFilter filtro = new CuerpoObligatorioFilter();
        ResourceInfo info = mock(ResourceInfo.class);
        Method m = metodo(metodo);
        when(info.getResourceMethod()).thenReturn(m);
        Field campo = CuerpoObligatorioFilter.class.getDeclaredField("recurso");
        campo.setAccessible(true);
        campo.set(filtro, info);
        ContainerRequestContext r = mock(ContainerRequestContext.class);
        when(r.hasEntity()).thenReturn(cuerpo != null);
        if (cuerpo != null) {
            when(r.getEntityStream()).thenReturn(new ByteArrayInputStream(cuerpo.getBytes(StandardCharsets.UTF_8)));
        }
        filtro.filter(r);
        return r;
    }

    @Test
    void reconoceCuandoUnMetodoEsperaCuerpo() throws Exception {
        assertTrue(CuerpoObligatorioFilter.esperaCuerpo(metodo("conCuerpo")));
        assertFalse(CuerpoObligatorioFilter.esperaCuerpo(metodo("sinCuerpo")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", " null \n", "", "   "})
    void sinCuerpoONullResponde400(String cuerpo) throws Exception {
        ContainerRequestContext r = ejecutar("conCuerpo", cuerpo);
        ArgumentCaptor<Response> c = ArgumentCaptor.forClass(Response.class);
        verify(r).abortWith(c.capture());
        assertEquals(400, c.getValue().getStatus());
    }

    @Test
    void sinEntidadDelTodoTambienResponde400() throws Exception {
        ContainerRequestContext r = ejecutar("conCuerpo", null);
        verify(r).abortWith(any());
    }

    @Test
    void unCuerpoNormalSigueYSePuedeLeerOtraVez() throws Exception {
        ContainerRequestContext r = ejecutar("conCuerpo", "{\"a\":1}");
        verify(r, never()).abortWith(any());
        ArgumentCaptor<java.io.InputStream> c = ArgumentCaptor.forClass(java.io.InputStream.class);
        verify(r).setEntityStream(c.capture());
        assertEquals("{\"a\":1}", new String(c.getValue().readAllBytes(), StandardCharsets.UTF_8));
    }

    @Test
    void unMetodoSinCuerpoNoSeToca() throws Exception {
        ContainerRequestContext r = ejecutar("sinCuerpo", null);
        verify(r, never()).abortWith(any());
        verify(r, never()).getEntityStream();
    }
}
