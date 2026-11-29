package ar.com.mediconecta.pagos.data;

import ar.com.mediconecta.pagos.model.Pago;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@ApplicationScoped
public class PagoRepository {

    @PersistenceContext(unitName = "mediconectaPU")
    private EntityManager em;

    public Pago guardar(Pago pago) {
        em.persist(pago);
        return pago;
    }

    /** Todos los intentos de pago de un turno, del mas nuevo al mas viejo. */
    public List<Pago> listarDeTurno(Long turnoId) {
        return em.createQuery("SELECT p FROM Pago p WHERE p.turnoId = :turno ORDER BY p.creadoEn DESC", Pago.class)
                .setParameter("turno", turnoId)
                .getResultList();
    }

    /** Pagos aprobados de varios turnos en una sola consulta (para los listados). */
    public List<Pago> aprobadosDe(Collection<Long> turnoIds) {
        if (turnoIds.isEmpty()) {
            return List.of();
        }
        return em.createQuery("SELECT p FROM Pago p WHERE p.turnoId IN :turnos AND p.estado = :estado", Pago.class)
                .setParameter("turnos", turnoIds)
                .setParameter("estado", Pago.Estado.APROBADO)
                .getResultList();
    }

    /** Pagos aprobados o devueltos de varios turnos (lo que se muestra en cada turno). */
    public List<Pago> vigentesDe(Collection<Long> turnoIds) {
        if (turnoIds.isEmpty()) {
            return List.of();
        }
        return em.createQuery("SELECT p FROM Pago p WHERE p.turnoId IN :turnos AND p.estado IN :estados", Pago.class)
                .setParameter("turnos", turnoIds)
                .setParameter("estados", List.of(Pago.Estado.APROBADO, Pago.Estado.REEMBOLSADO))
                .getResultList();
    }

    public Pago buscarPorId(Long id) {
        return em.find(Pago.class, id);
    }

    /** Ids de los intentos con resultado incierto (de todos los turnos o de uno). */
    public List<Long> idsPendientes() {
        return em.createQuery("SELECT p.id FROM Pago p WHERE p.estado = :estado ORDER BY p.creadoEn", Long.class)
                .setParameter("estado", Pago.Estado.PENDIENTE)
                .getResultList();
    }

    public List<Long> idsPendientesDe(Long turnoId) {
        return em.createQuery("SELECT p.id FROM Pago p WHERE p.turnoId = :turno AND p.estado = :estado", Long.class)
                .setParameter("turno", turnoId)
                .setParameter("estado", Pago.Estado.PENDIENTE)
                .getResultList();
    }

    /** Turnos con un pago aprobado o devuelto desde esa fecha (para buscar cobros duplicados). */
    public List<Long> turnosPagadosDesde(LocalDateTime desde) {
        return em.createQuery("SELECT DISTINCT p.turnoId FROM Pago p WHERE p.creadoEn >= :desde AND p.estado IN :estados", Long.class)
                .setParameter("desde", desde)
                .setParameter("estados", List.of(Pago.Estado.APROBADO, Pago.Estado.REEMBOLSADO))
                .getResultList();
    }

    /**
     * Turnos con algún intento de la versión anterior (sin clave externa), sin importar su
     * antigüedad: son los que pueden recibir tarde un cobro que no se puede anular (D-27).
     */
    public List<Long> turnosConIntentosHeredados() {
        return em.createQuery("SELECT DISTINCT p.turnoId FROM Pago p WHERE p.claveExterna IS NULL", Long.class)
                .getResultList();
    }

    /** Tanda de turnos pagados (aprobados o devueltos) con id mayor que "despuesDe", en orden. */
    public List<Long> turnosPagadosDespuesDe(Long despuesDe, int maximo) {
        return em.createQuery("SELECT DISTINCT p.turnoId FROM Pago p WHERE p.turnoId > :despuesDe AND p.estado IN :estados ORDER BY p.turnoId", Long.class)
                .setParameter("despuesDe", despuesDe)
                .setParameter("estados", List.of(Pago.Estado.APROBADO, Pago.Estado.REEMBOLSADO))
                .setMaxResults(maximo)
                .getResultList();
    }

    /** Ids de la pasarela que MediConecta ya tiene registrados para el turno (en cualquier estado). */
    public Set<String> idsExternosDe(Long turnoId) {
        return new HashSet<>(em.createQuery("SELECT p.idExterno FROM Pago p WHERE p.turnoId = :turno AND p.idExterno IS NOT NULL", String.class)
                .setParameter("turno", turnoId)
                .getResultList());
    }

    public boolean existeConIdExterno(String idExterno) {
        return !em.createQuery("SELECT p.id FROM Pago p WHERE p.idExterno = :id AND p.estado <> :pendiente", Long.class)
                .setParameter("id", idExterno)
                .setParameter("pendiente", Pago.Estado.PENDIENTE)
                .setMaxResults(1)
                .getResultList().isEmpty();
    }

    public Pago actualizar(Pago pago) {
        return em.merge(pago);
    }

    public List<Pago> listarRecientes(int maximo) {
        return em.createQuery("SELECT p FROM Pago p ORDER BY p.creadoEn DESC", Pago.class)
                .setMaxResults(maximo)
                .getResultList();
    }
}
