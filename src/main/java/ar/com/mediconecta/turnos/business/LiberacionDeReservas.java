package ar.com.mediconecta.turnos.business;

import ar.com.mediconecta.turnos.data.TurnoRepository;
import ar.com.mediconecta.turnos.model.Turno;
import jakarta.ejb.Schedule;
import jakarta.ejb.Singleton;
import jakarta.inject.Inject;
import java.time.LocalDateTime;
import java.util.List;
import java.util.logging.Logger;

/**
 * Cada minuto libera las reservas temporales vencidas (más de 5 minutos sin confirmar): el turno
 * vuelve a DISPONIBLE y deja de conservar al paciente que lo había reservado (D-30). Antes solo se
 * liberaban cuando alguien intentaba reservarlas o confirmarlas, y mientras tanto la
 * disponibilidad las mostraba con el nombre de ese paciente.
 */
@Singleton
public class LiberacionDeReservas {

    private static final Logger LOG = Logger.getLogger(LiberacionDeReservas.class.getName());

    @Inject
    private TurnoRepository turnoRepository;

    @Schedule(hour = "*", minute = "*", persistent = false, info = "Liberación de reservas vencidas")
    public void liberarVencidas() {
        List<Turno> vencidas = turnoRepository.listarReservasVencidas(LocalDateTime.now());
        for (Turno turno : vencidas) {
            turno.liberar(); // el State decide: ReservadoTemporal → DISPONIBLE, sin paciente
            turnoRepository.actualizar(turno);
        }
        if (!vencidas.isEmpty()) {
            LOG.info("[Timer @Schedule] reservas vencidas liberadas: " + vencidas.size());
        }
    }
}
