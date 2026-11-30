package ar.com.mediconecta.turnos.presentation;

import ar.com.mediconecta.turnos.model.Turno;
import java.math.BigDecimal;
import java.time.LocalDateTime;

public class TurnoResponse {
    public Long id;
    public Long profesionalId;
    public String profesionalNombre;
    public Long pacienteId;
    public String pacienteNombre;
    public LocalDateTime fechaHora;
    public String estado;
    public LocalDateTime holdExpiraEn;
    public boolean urgente;
    public String modalidad;
    public String obraSocial;
    public String codigoAutorizacion;
    public BigDecimal importeCopago;
    /** Version del turno; el ETag es este numero entre comillas (para If-Match). */
    public Long version;
    /** Parte que paga la obra social (null si es particular). */
    public BigDecimal importeObraSocial;
    public String profesionalEspecialidad;
    /** Pago aprobado con tarjeta (null si no se pago online). */
    public PagoTurno pago;

    /** estado: APROBADO, o REEMBOLSADO si el turno se cancelo y se devolvio el pago. */
    public record PagoTurno(String estado, String marca, String ultimos4, String codigoAutorizacion, LocalDateTime pagadoEn,
                            LocalDateTime reembolsadoEn) {}

    /**
     * Para los horarios que se muestran a cualquier paciente (disponibilidad y asistente de
     * agendamiento): un horario con una reserva vencida todavia conserva al paciente anterior,
     * y no se muestra nada de el ni del pago (D-30, D-33).
     */
    public TurnoResponse sinDatosDelPaciente() {
        pacienteId = null;
        pacienteNombre = null;
        obraSocial = null;
        codigoAutorizacion = null;
        importeCopago = null;
        importeObraSocial = null;
        pago = null;
        return this;
    }

    public static TurnoResponse from(Turno t, String profesionalNombre, String pacienteNombre) {
        TurnoResponse r = new TurnoResponse();
        r.id = t.getId();
        r.profesionalId = t.getProfesionalId();
        r.profesionalNombre = profesionalNombre;
        r.pacienteId = t.getPacienteId();
        r.pacienteNombre = pacienteNombre;
        r.fechaHora = t.getFechaHora();
        r.estado = t.isFinalizado() ? "FINALIZADO" : (t.getEstado() != null ? t.getEstado().name() : null);
        r.holdExpiraEn = t.getHoldExpiraEn();
        r.urgente = t.isUrgente();
        r.modalidad = t.getModalidad().name();
        r.obraSocial = t.getObraSocial();
        r.codigoAutorizacion = t.getCodigoAutorizacion();
        r.importeCopago = t.getImporteCopago();
        r.version = t.getVersion();
        r.importeObraSocial = t.getImporteObraSocial();
        return r;
    }
}
