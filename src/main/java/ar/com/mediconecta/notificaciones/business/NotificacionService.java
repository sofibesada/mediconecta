package ar.com.mediconecta.notificaciones.business;

import ar.com.mediconecta.notificaciones.data.NotificacionRepository;
import ar.com.mediconecta.notificaciones.model.Notificacion;
import ar.com.mediconecta.turnos.eventos.TurnoEvento;
import ar.com.mediconecta.usuarios.business.IUsuarioService;
import jakarta.ejb.Stateless;
import jakarta.inject.Inject;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.logging.Logger;

@Stateless
public class NotificacionService implements INotificacionService {

    private static final Logger LOG = Logger.getLogger(NotificacionService.class.getName());
    private static final DateTimeFormatter FORMATO = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    private static final int MAX_LISTADO = 50;

    @Inject
    private NotificacionRepository repository;

    @Inject
    private IUsuarioService usuarioService;

    @Override
    public void procesarEventoTurno(TurnoEvento e) {
        String profesional = usuarioService.nombreDe(e.getProfesionalId());
        String paciente = usuarioService.nombreDe(e.getPacienteId());
        String fecha = formatear(e.getFechaHora());

        switch (e.getTipo()) {
            case TURNO_CONFIRMADO -> {
                crear(e, e.getPacienteId(), "Turno confirmado",
                        "Tu turno con " + profesional + " el " + fecha + " quedó confirmado."
                                + (e.esVirtual() ? " Es una teleconsulta: el link para entrar va a estar en Mis Citas." : ""));
                crear(e, e.getProfesionalId(), "Nuevo turno",
                        paciente + " confirmó un turno para el " + fecha + ".");
            }
            case TURNO_CANCELADO -> {
                crear(e, e.getPacienteId(), "Turno cancelado",
                        "Tu turno con " + profesional + " del " + fecha + " fue cancelado.");
                crear(e, e.getProfesionalId(), "Turno cancelado",
                        "Se canceló el turno de " + paciente + " del " + fecha + ".");
            }
            case TURNO_REPROGRAMADO -> {
                String anterior = formatear(e.getFechaHoraAnterior());
                crear(e, e.getPacienteId(), "Turno reprogramado",
                        "Tu turno con " + profesional + " pasó del " + anterior + " al " + fecha + ".");
                crear(e, e.getProfesionalId(), "Turno reprogramado",
                        "El turno de " + paciente + " pasó del " + anterior + " al " + fecha + ".");
            }
            case PAGO_ACREDITADO -> {
                crear(e, e.getPacienteId(), "Pago acreditado",
                        "Recibimos el pago de tu turno con " + profesional + " del " + fecha + ". No tenés que pagar nada en el consultorio.");
                crear(e, e.getProfesionalId(), "Turno pagado",
                        paciente + " pagó online el turno del " + fecha + ".");
            }
            case PAGO_REEMBOLSADO -> {
                crear(e, e.getPacienteId(), "Te devolvimos el pago",
                        "Como se canceló tu turno con " + profesional + " del " + fecha + ", te devolvimos el pago a la misma tarjeta.");
                crear(e, e.getProfesionalId(), "Pago devuelto",
                        "Se le devolvió a " + paciente + " el pago del turno cancelado del " + fecha + ".");
            }
            case TURNO_RECORDATORIO -> {
                crear(e, e.getPacienteId(), "Recordatorio de turno",
                        "Te recordamos tu turno con " + profesional + " el " + fecha + "."
                                + (e.esVirtual() ? " Es una teleconsulta: entrá desde Mis Citas con el botón Unirse a la videollamada." : ""));
                crear(e, e.getProfesionalId(), "Recordatorio de turno",
                        "Tenés un turno con " + paciente + " el " + fecha + ".");
            }
        }
    }

    /**
     * Idempotencia: JMS garantiza entrega "al menos una vez", asi que el mismo
     * evento puede llegar dos veces. Si ya existe la notificacion de ese evento
     * para ese usuario, no se crea otra.
     */
    private void crear(TurnoEvento e, Long usuarioId, String titulo, String mensaje) {
        if (usuarioId == null) {
            return;
        }
        if (repository.existe(e.getEventoId(), usuarioId)) {
            LOG.info("[Notificaciones] evento " + e.getEventoId() + " ya procesado para usuario #" + usuarioId + ", se ignora");
            return;
        }
        Notificacion n = new Notificacion();
        n.setEventoId(e.getEventoId());
        n.setUsuarioId(usuarioId);
        n.setTurnoId(e.getTurnoId());
        n.setTipo(e.getTipo().name());
        n.setTitulo(titulo);
        n.setMensaje(mensaje);
        n.setCreadaEn(LocalDateTime.now());
        repository.guardar(n);

        // Envio simulado: en un sistema real aca se mandaria un mail/SMS/push.
        // Solo id y titulo: el texto del aviso tiene nombres y fechas, que no van al log.
        LOG.info("[EMAIL simulado] Para: usuario #" + usuarioId + " | " + titulo);
    }

    @Override
    public List<Notificacion> listarDeUsuario(Long usuarioId) {
        return repository.listarPorUsuario(usuarioId, MAX_LISTADO);
    }

    @Override
    public long contarNoLeidas(Long usuarioId) {
        return repository.contarNoLeidas(usuarioId);
    }

    @Override
    public void marcarLeida(Long usuarioId, Long notificacionId) {
        Notificacion n = repository.buscarPorId(notificacionId);
        // Un usuario solo puede marcar sus propias notificaciones.
        if (n == null || !n.getUsuarioId().equals(usuarioId)) {
            throw new ar.com.mediconecta.config.RecursoNoEncontradoException(); // 404 igual que inexistente (D-29)
        }
        n.setLeida(true);
    }

    @Override
    public void marcarTodasLeidas(Long usuarioId) {
        repository.marcarTodasLeidas(usuarioId);
    }

    @Override
    public void avisar(Long usuarioId, String tipo, String titulo, String mensaje) {
        Notificacion n = new Notificacion();
        n.setEventoId(java.util.UUID.randomUUID().toString());
        n.setUsuarioId(usuarioId);
        n.setTipo(tipo);
        n.setTitulo(titulo);
        n.setMensaje(mensaje);
        n.setCreadaEn(LocalDateTime.now());
        repository.guardar(n);
        LOG.info("[EMAIL simulado] Para: usuario #" + usuarioId + " | " + titulo);
    }

    private String formatear(LocalDateTime fecha) {
        return fecha != null ? fecha.format(FORMATO) : "—";
    }
}