package ar.com.mediconecta.idempotencia.data;

import ar.com.mediconecta.idempotencia.model.RegistroIdempotencia;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.LocalDateTime;

@ApplicationScoped
public class IdempotenciaRepository {

    @PersistenceContext(unitName = "mediconectaPU")
    private EntityManager em;

    /** Registro vigente (creado despues de "desde") para esa clave y ese usuario, o null. */
    public RegistroIdempotencia buscar(String clave, Long usuarioId, LocalDateTime desde) {
        return em.createQuery(
                        "SELECT r FROM RegistroIdempotencia r WHERE r.clave = :clave AND r.usuarioId = :usuarioId AND r.creadoEn >= :desde",
                        RegistroIdempotencia.class)
                .setParameter("clave", clave)
                .setParameter("usuarioId", usuarioId)
                .setParameter("desde", desde)
                .getResultStream()
                .findFirst()
                .orElse(null);
    }

    /**
     * Borra el registro VENCIDO (creado antes de "antesDe") de esa clave y ese usuario. Sin esto,
     * la fila vieja seguia ocupando la restriccion unica y una clave vencida respondia para
     * siempre "pedido en curso" (D-28). Devuelve cuantos borro (0 o 1).
     */
    public int borrarVencido(String clave, Long usuarioId, LocalDateTime antesDe) {
        return em.createQuery(
                        "DELETE FROM RegistroIdempotencia r WHERE r.clave = :clave AND r.usuarioId = :usuarioId AND r.creadoEn < :antesDe")
                .setParameter("clave", clave)
                .setParameter("usuarioId", usuarioId)
                .setParameter("antesDe", antesDe)
                .executeUpdate();
    }

    public void guardar(RegistroIdempotencia registro) {
        em.persist(registro);
        // flush: si otro pedido con la misma clave se guardo primero, el choque aparece aca.
        em.flush();
    }
}
