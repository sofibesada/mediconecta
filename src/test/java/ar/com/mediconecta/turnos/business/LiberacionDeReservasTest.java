package ar.com.mediconecta.turnos.business;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ar.com.mediconecta.turnos.data.TurnoRepository;
import ar.com.mediconecta.turnos.model.EstadoTurno;
import ar.com.mediconecta.turnos.model.Turno;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class LiberacionDeReservasTest {

    @Mock private TurnoRepository turnoRepository;
    @InjectMocks private LiberacionDeReservas liberacion;

    @Test
    void unaReservaVencidaVuelveADisponibleYNoConservaAlPaciente() {
        Turno t = new Turno();
        t.setEstado(EstadoTurno.RESERVADO_TEMPORAL);
        t.setPacienteId(7L);
        t.setFechaHora(LocalDateTime.now().plusDays(2));
        t.setHoldExpiraEn(LocalDateTime.now().minusMinutes(1));
        when(turnoRepository.listarReservasVencidas(any())).thenReturn(List.of(t));

        liberacion.liberarVencidas();

        assertEquals(EstadoTurno.DISPONIBLE, t.getEstado());
        assertNull(t.getPacienteId(), "el horario no tiene que conservar al paciente anterior (D-30)");
        verify(turnoRepository).actualizar(t);
    }

    @Test
    void sinReservasVencidasNoTocaNada() {
        when(turnoRepository.listarReservasVencidas(any())).thenReturn(List.of());
        liberacion.liberarVencidas();
        verify(turnoRepository, never()).actualizar(any());
    }
}
