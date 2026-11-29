package ar.com.mediconecta.turnos.data;

import ar.com.mediconecta.turnos.model.EstadoTurno;
import ar.com.mediconecta.turnos.model.Turno;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.LocalDateTime;
import java.util.List;

@ApplicationScoped
public class TurnoRepository {

    @PersistenceContext(unitName = "mediconectaPU")
    private EntityManager em;

    public Turno guardar(Turno turno) {
        em.persist(turno);
        return turno;
    }

    public Turno buscarPorId(Long id) {
        return em.find(Turno.class, id);
    }

    /** El turno con bloqueo de escritura (SELECT ... FOR UPDATE) hasta que termine la transaccion. */
    public Turno buscarPorIdBloqueado(Long id) {
        return em.find(Turno.class, id, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
    }

    public List<Turno> listarDisponiblesPorProfesional(Long profesionalId) {
        return em.createQuery(
                        "SELECT t FROM Turno t WHERE t.profesionalId = :profesionalId AND t.fechaHora > :ahora"
                                + " AND (t.estado = :disponible OR (t.estado = :reservado AND t.holdExpiraEn < :ahora))"
                                + " ORDER BY t.fechaHora",
                        Turno.class)
                .setParameter("profesionalId", profesionalId)
                .setParameter("disponible", EstadoTurno.DISPONIBLE)
                .setParameter("reservado", EstadoTurno.RESERVADO_TEMPORAL)
                .setParameter("ahora", LocalDateTime.now())
                .getResultList();
    }

    public List<Turno> listarPorPaciente(Long pacienteId) {
        return em.createQuery(
                        "SELECT t FROM Turno t WHERE t.pacienteId = :pacienteId ORDER BY t.fechaHora",
                        Turno.class)
                .setParameter("pacienteId", pacienteId)
                .getResultList();
    }

    public List<Turno> listarPorProfesional(Long profesionalId) {
        return em.createQuery(
                        "SELECT t FROM Turno t WHERE t.profesionalId = :profesionalId ORDER BY t.fechaHora",
                        Turno.class)
                .setParameter("profesionalId", profesionalId)
                .getResultList();
    }

    /** Si el profesional ya tiene otro turno (no cancelado) en ese horario, sin contar excluirId. */
    public boolean existeTurnoEnHorario(Long profesionalId, LocalDateTime fechaHora, Long excluirId) {
        return em.createQuery(
                        "SELECT COUNT(t) FROM Turno t WHERE t.profesionalId = :profesionalId AND t.fechaHora = :fechaHora"
                                + " AND t.estado <> :cancelado AND t.id <> :excluirId",
                        Long.class)
                .setParameter("profesionalId", profesionalId)
                .setParameter("fechaHora", fechaHora)
                .setParameter("cancelado", EstadoTurno.CANCELADO)
                .setParameter("excluirId", excluirId)
                .getSingleResult() > 0;
    }

    /** Turnos confirmados que empiezan entre desde y hasta y todavia no tienen recordatorio para esa fecha. */
    /** Reservas temporales vigentes del paciente, salvo la del turno indicado (D-32). */
    public List<Turno> listarReservasActivasDe(Long pacienteId, Long salvoTurnoId, LocalDateTime ahora) {
        return em.createQuery("SELECT t FROM Turno t WHERE t.pacienteId = :paciente AND t.id <> :turno"
                        + " AND t.estado = :reservado AND t.holdExpiraEn >= :ahora", Turno.class)
                .setParameter("paciente", pacienteId)
                .setParameter("turno", salvoTurnoId)
                .setParameter("reservado", EstadoTurno.RESERVADO_TEMPORAL)
                .setParameter("ahora", ahora)
                .getResultList();
    }

    /** Reservas temporales que ya vencieron y todavía conservan al paciente (D-30). */
    public List<Turno> listarReservasVencidas(LocalDateTime ahora) {
        return em.createQuery("SELECT t FROM Turno t WHERE t.estado = :reservado AND t.holdExpiraEn < :ahora", Turno.class)
                .setParameter("reservado", EstadoTurno.RESERVADO_TEMPORAL)
                .setParameter("ahora", ahora)
                .getResultList();
    }

    public List<Turno> listarParaRecordatorio(LocalDateTime desde, LocalDateTime hasta) {
        return em.createQuery(
                        "SELECT t FROM Turno t WHERE t.estado = :confirmado AND t.fechaHora > :desde AND t.fechaHora <= :hasta"
                                + " AND (t.recordatorioEnviadoPara IS NULL OR t.recordatorioEnviadoPara <> t.fechaHora)"
                                + " ORDER BY t.fechaHora",
                        Turno.class)
                .setParameter("confirmado", EstadoTurno.CONFIRMADO)
                .setParameter("desde", desde)
                .setParameter("hasta", hasta)
                .getResultList();
    }

    public Turno actualizar(Turno turno) {
        return em.merge(turno);
    }
}
