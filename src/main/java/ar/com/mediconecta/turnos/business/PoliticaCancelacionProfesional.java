package ar.com.mediconecta.turnos.business;

import ar.com.mediconecta.turnos.model.Turno;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * Cuando cancela el profesional (por ejemplo, porque se enfermó) no se exige la anticipación de
 * 24 horas: el paciente no tiene la culpa, se le avisa y se le devuelve el pago completo. Lo que
 * no se puede es cancelar un turno que ya empezó o pasó (ADR 0002, D-25).
 */
public class PoliticaCancelacionProfesional implements PoliticaCancelacion {
    @Override
    public boolean puedeCancelarse(Turno turno) {
        ZoneId zona = ZoneId.systemDefault();
        return turno.getFechaHora().atZone(zona).isAfter(ZonedDateTime.now(zona));
    }
}
