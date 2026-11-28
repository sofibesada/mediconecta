package ar.com.mediconecta.obrassociales.presentation;

import ar.com.mediconecta.obrassociales.business.IObraSocialService;
import ar.com.mediconecta.obrassociales.business.IObraSocialService.CoberturaVerificada;
import ar.com.mediconecta.obrassociales.business.IObraSocialService.ObraSocialDisponible;
import ar.com.mediconecta.seguridad.UsuarioActual;
import ar.com.mediconecta.usuarios.business.IUsuarioService;
import ar.com.mediconecta.usuarios.presentation.UsuarioResponse;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import java.util.List;

/**
 * Cobertura medica del paciente (obra social o prepaga).
 *
 *   GET    /cobertura/obras-sociales  obras sociales con las que opera el sistema legado
 *   PUT    /cobertura                 verifica la cobertura por SOAP y, si esta vigente, la guarda
 *   DELETE /cobertura                 vuelve a atenderse como particular
 *
 * La verificacion es SINCRONICA: el paciente necesita saber en el momento si esta cubierto.
 */
@Path("/cobertura")
@Produces(MediaType.APPLICATION_JSON)
public class CoberturaResource {

    public static class CoberturaRequest {
        public String obraSocial;
        public String numeroAfiliado;
    }

    @Inject
    private IObraSocialService obraSocialService;

    @Inject
    private IUsuarioService usuarioService;

    @Inject
    private UsuarioActual usuarioActual;

    @GET
    @Path("/obras-sociales")
    public List<ObraSocialDisponible> obrasSociales() {
        return obraSocialService.listarObrasSociales();
    }

    @PUT
    @Consumes(MediaType.APPLICATION_JSON)
    public UsuarioResponse guardar(CoberturaRequest req) {
        if (req == null || req.obraSocial == null || req.obraSocial.isBlank()
                || req.numeroAfiliado == null || req.numeroAfiliado.isBlank()) {
            throw new IllegalArgumentException("Elegí la obra social y completá el número de afiliado");
        }
        String afiliado = req.numeroAfiliado.trim();
        validarFormato(req.obraSocial, afiliado);
        CoberturaVerificada c = obraSocialService.verificarCobertura(req.obraSocial, afiliado);
        if (!c.cubierta()) {
            throw new IllegalArgumentException("La obra social informó: " + c.motivo());
        }
        return UsuarioResponse.from(usuarioService.guardarCobertura(
                usuarioActual.id(), req.obraSocial, afiliado, c.plan(), c.copagoPorcentaje()));
    }

    private static final java.util.regex.Pattern CODIGO_OBRA_SOCIAL = java.util.regex.Pattern.compile("[A-Z0-9_]{2,20}");
    private static final java.util.regex.Pattern NUMERO_AFILIADO = java.util.regex.Pattern.compile("\\d{1,20}");

    /**
     * El código de obra social (como los de la cartilla) y el número de afiliado (solo dígitos,
     * igual que en la pantalla) se validan ANTES de consultar al legado: un texto con caracteres
     * de control rompía el XML del pedido SOAP y se informaba como "el sistema no responde" (503)
     * en lugar de un dato inválido (400). D-17, lo encontró Schemathesis.
     */
    static void validarFormato(String obraSocial, String numeroAfiliado) {
        if (!CODIGO_OBRA_SOCIAL.matcher(obraSocial).matches()) {
            throw new IllegalArgumentException("La obra social no es válida");
        }
        if (!NUMERO_AFILIADO.matcher(numeroAfiliado).matches()) {
            throw new IllegalArgumentException("El número de afiliado tiene que tener solo números (hasta 20)");
        }
    }

    @DELETE
    public UsuarioResponse quitar() {
        return UsuarioResponse.from(usuarioService.quitarCobertura(usuarioActual.id()));
    }
}
