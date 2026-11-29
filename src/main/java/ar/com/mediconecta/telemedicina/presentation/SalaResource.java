package ar.com.mediconecta.telemedicina.presentation;

import ar.com.mediconecta.config.ApiError;
import ar.com.mediconecta.pagos.business.PagoService;
import ar.com.mediconecta.pagos.model.Pago;
import ar.com.mediconecta.seguridad.UsuarioActual;
import ar.com.mediconecta.telemedicina.business.ITelemedicinaService;
import ar.com.mediconecta.telemedicina.model.SalaVirtual;
import ar.com.mediconecta.turnos.business.ITurnoService;
import ar.com.mediconecta.turnos.model.Turno;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.math.BigDecimal;
import java.util.List;

/**
 * La sala es un sub-recurso del turno: GET /api/turnos/{turnoId}/sala. Solo la ven el
 * paciente y el profesional del turno (el usuario sale del token).
 *
 * En una teleconsulta no hay consultorio donde cobrar: si el turno tiene un importe a cargo del
 * paciente, el paciente recibe el link recién cuando lo pagó (D-26). Responde 402 con el motivo;
 * el profesional entra siempre.
 */
@Path("/turnos/{turnoId}/sala")
public class SalaResource {

    static final String PAGO_PENDIENTE = "Para entrar a la teleconsulta primero pagá la consulta desde «Mis Citas».";

    @Inject
    private ITelemedicinaService telemedicinaService;

    @Inject
    private ITurnoService turnoService;

    @Inject
    private PagoService pagoService;

    @Inject
    private UsuarioActual usuarioActual;

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public Response obtener(@PathParam("turnoId") Long turnoId) {
        Long usuarioId = usuarioActual.id();
        // Primero la titularidad (404 igual que si no existiera); recién después el pago.
        SalaVirtual sala = telemedicinaService.obtenerSala(turnoId, usuarioId);
        if (usuarioId.equals(sala.getPacienteId()) && debePagar(turnoId)) {
            return ApiError.respuesta(Response.Status.PAYMENT_REQUIRED, PAGO_PENDIENTE);
        }
        return Response.ok(SalaResponse.from(sala, usuarioId)).build();
    }

    private boolean debePagar(Long turnoId) {
        Turno turno = turnoService.buscarTurno(turnoId);
        BigDecimal importe = turno == null ? null : turno.getImporteCopago();
        if (importe == null || importe.signum() <= 0) {
            return false; // sin importe a cargo (por ejemplo, PAMI): no hay nada que pagar
        }
        Pago pago = pagoService.vigentesDe(List.of(turnoId)).get(turnoId);
        return pago == null || pago.getEstado() != Pago.Estado.APROBADO;
    }
}
