package ar.com.mediconecta.integracion;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Reprueba de la pasarela de pagos (MED-90): los cobros con resultado incierto, contra el
 * sistema levantado con Docker Compose. Lo que se mide es la PASARELA: cuántos cobros
 * aprobados (no devueltos) quedan para cada turno. Tiene que ser exactamente uno.
 *
 * Los casos que no se pueden provocar desde la pantalla (un pedido que la pasarela recibe
 * tarde, un intento de una versión anterior sin clave) se arman directamente: el intento
 * PENDIENTE se inserta en la base y el pedido "que llega tarde" se le manda a la pasarela.
 * La caída de la pasarela se simula con la system property pagos.mock.fallar (jboss-cli).
 *
 * Corre con -Dapi.base=... y necesita el comando docker (como en el CI).
 */
@EnabledIfSystemProperty(named = "api.base", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.MethodName.class)
class RepruebaPagosApiTest {

    private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");
    private static final AtomicInteger HORA = new AtomicInteger();
    private static final String VISA = "4111111111111111";
    /** Las fechas se guardan en hora de la clínica (la base corre en UTC). */
    private static final java.time.ZoneId HORA_CLINICA = java.time.ZoneId.of("America/Argentina/Buenos_Aires");

    private String tokenPaciente;
    private String tokenProfesional;
    private long pacienteId;
    private String urlPasarela;
    private String apiKeyPasarela;

    @BeforeAll
    void preparar() throws Exception {
        Assumptions.assumeTrue(Docker.ejecutar("version").ok(), "Hace falta el comando docker para simular las fallas");
        RestAssured.baseURI = System.getProperty("api.base");
        urlPasarela = System.getProperty("api.base").replace("/mediconecta/api", "/pagos-mock/api/v1");
        String clave = Docker.variable("app", "PAGOS_API_KEY");
        apiKeyPasarela = clave.isEmpty() ? "pagos-demo" : clave;

        String sufijo = String.valueOf(System.currentTimeMillis());
        String tokenAdmin = login(requerida("admin.email"), requerida("admin.password"));
        String emailProf = "rp_prof_" + sufijo + "@test.local";
        con(tokenAdmin).body(Map.of("nombre", "Profesional Reprueba", "email", emailProf, "passwordTemporal", "Temp1234"))
                .post("/admin/profesionales").then().statusCode(200);
        tokenProfesional = con(login(emailProf, "Temp1234"))
                .body(Map.of("passwordActual", "Temp1234", "passwordNueva", "Prueba1234"))
                .post("/usuarios/cambiar-password").then().statusCode(200).extract().path("token");
        tokenPaciente = given().contentType(ContentType.JSON)
                .body(Map.of("nombre", "Paciente Reprueba", "email", "rp_pac_" + sufijo + "@test.local", "password", "Prueba1234"))
                .post("/usuarios").then().statusCode(200).extract().path("token");
        pacienteId = ((Number) con(tokenPaciente).get("/perfil").path("id")).longValue();
    }

    // ---------------------------------------------------------------- pasarela caída

    @Test
    void rp01_conLaPasarelaCaidaNoSeCobraYDespuesSePagaUnaSolaVez() throws Exception {
        long turno = turnoConfirmado();
        Docker.propiedad("pagos.mock.fallar", "true");
        try {
            Response r = pagar(turno);
            assertEquals(503, r.statusCode(), r.asString());
            assertTrue(r.contentType().startsWith("application/problem+json"));
        } finally {
            Docker.sinPropiedad("pagos.mock.fallar");
        }
        assertEquals(0, aprobadosEnLaPasarela(turno), "con la pasarela caída no tiene que haber cobros");

        assertEquals(201, pagar(turno).statusCode());
        assertEquals(1, aprobadosEnLaPasarela(turno));
        assertEquals(List.of("APROBADO"), estadosEnMediConecta(turno));
    }

    // ---------------------------------------------------------------- intentos con resultado incierto

    @Test
    void rp02_unIntentoQueLaPasarelaAproboSinQueMediConectaSeEnterareSeConciliaSinCobrarDeNuevo() throws Exception {
        long turno = turnoConfirmado();
        String clave = "rp02-" + UUID.randomUUID();
        insertarIntentoPendiente(turno, clave, 10);
        assertEquals("APROBADO", cobroDirecto(turno, clave, VISA), "el pedido viejo llegó a la pasarela");

        Response r = pagar(turno);
        assertEquals(201, r.statusCode(), r.asString());
        assertEquals(1, aprobadosEnLaPasarela(turno), "no se cobra por segunda vez");
        assertEquals(List.of("APROBADO"), estadosEnMediConecta(turno));
    }

    @Test
    void rp03_unIntentoQueNuncaLlegoSeAnulaYSiLlegaTardeNoCobra() throws Exception {
        long turno = turnoConfirmado();
        String clave = "rp03-" + UUID.randomUUID();
        insertarIntentoPendiente(turno, clave, 10);

        assertEquals(201, pagar(turno).statusCode(), "pasada la ventana, el intento se anula y se puede pagar");
        assertEquals("ANULADO", cobroDirecto(turno, clave, VISA), "el pedido viejo que llega tarde no cobra");
        assertEquals(1, aprobadosEnLaPasarela(turno));
        List<String> estados = estadosEnMediConecta(turno);
        assertTrue(estados.contains("APROBADO") && estados.contains("FALLIDO"), "estados: " + estados);
    }

    @Test
    void rp04_unIntentoRecienteSinResultadoBloqueaOtroCobro() throws Exception {
        long turno = turnoConfirmado();
        insertarIntentoPendiente(turno, "rp04-" + UUID.randomUUID(), 0);

        Response r = pagar(turno);
        assertEquals(409, r.statusCode(), r.asString());
        assertTrue(r.asString().contains("todavía se está procesando"), r.asString());
        assertEquals(0, aprobadosEnLaPasarela(turno));
    }

    // ---------------------------------------------------------------- intentos de la versión anterior (D-11)

    @Test
    void rp05_unIntentoViejoSinClaveQueYaSeCobroNoSeCobraDeNuevo() throws Exception {
        long turno = turnoConfirmado();
        insertarIntentoPendiente(turno, null, 10);
        assertEquals("APROBADO", cobroDirecto(turno, "version-anterior-" + UUID.randomUUID(), VISA));

        assertEquals(201, pagar(turno).statusCode());
        assertEquals(1, aprobadosEnLaPasarela(turno));
    }

    @Test
    void rp06_siElCobroDeUnIntentoViejoSinClaveLlegaTardeSeDevuelveSolo() throws Exception {
        long turno = turnoConfirmado();
        insertarIntentoPendiente(turno, null, 10);

        assertEquals(201, pagar(turno).statusCode(), "sin rastro en la pasarela, el intento viejo se da por fallido");
        // El pedido de la versión anterior llega ahora: no se puede anular (no hay clave guardada)
        // y la pasarela lo cobra. Queda un segundo cobro del mismo turno.
        assertEquals("APROBADO", cobroDirecto(turno, "version-anterior-" + UUID.randomUUID(), VISA));

        // La conciliación (cada minuto) tiene que detectarlo y devolverlo.
        long limite = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(90);
        while (aprobadosEnLaPasarela(turno) > 1 && System.currentTimeMillis() < limite) {
            Thread.sleep(5_000);
        }
        assertEquals(1, aprobadosEnLaPasarela(turno), "el cobro duplicado tiene que devolverse");
        List<String> estados = estadosEnMediConecta(turno);
        assertTrue(estados.contains("REEMBOLSADO") && estados.contains("APROBADO"), "estados: " + estados);
    }

    // ---------------------------------------------------------------- broker caído y cancelación

    /**
     * La pasarela aprueba el cobro, pero el broker está caído y MediConecta no puede publicar el
     * aviso: la operación se revierte y el intento queda PENDIENTE (se guardó antes de cobrar).
     * Cuando el broker vuelve, el reintento lo concilia con la pasarela en lugar de cobrar otra vez.
     */
    @Test
    void rp07_siElBrokerSeCaeDespuesDeAprobarElCobroAlVolverSeConciliaSinCobrarDeNuevo() throws Exception {
        long turno = turnoConfirmado();
        assertTrue(Docker.ejecutar("compose", "stop", "broker").ok(), "no se pudo apagar el broker");
        Response caido;
        try {
            caido = pagar(turno);
        } finally {
            prenderBroker();
        }
        assertEquals(503, caido.statusCode(), caido.asString());
        assertEquals(1, aprobadosEnLaPasarela(turno), "la pasarela aprobó el cobro aunque MediConecta no pudo terminar");
        assertTrue(!estadosEnMediConecta(turno).contains("APROBADO"), "sin el broker no se registra como pagado: " + estadosEnMediConecta(turno));

        // Reintento del paciente cuando vuelve la mensajería: concilia, no cobra. Si antes lo
        // resolvió el conciliador automático (corre cada minuto), el turno ya figura pagado.
        esperar(60, () -> {
            if (estadosEnMediConecta(turno).contains("APROBADO")) {
                return true;
            }
            int codigo = pagar(turno).statusCode();
            return codigo == 200 || codigo == 201;
        }, "el reintento no se pudo completar después de que volvió el broker");
        assertEquals(1, aprobadosEnLaPasarela(turno), "no se cobra por segunda vez");
        assertEquals(1, estadosEnMediConecta(turno).stream().filter("APROBADO"::equals).count(), "estados: " + estadosEnMediConecta(turno));
    }

    /** Cancelar un turno pagado devuelve el pago completo, una sola vez. */
    @Test
    void rp08_alCancelarUnTurnoPagadoSeDevuelveTodoUnaSolaVez() throws Exception {
        long turno = turnoConfirmado();
        Object importe = importe(turno);
        assertEquals(201, pagar(turno).statusCode());
        con(tokenPaciente).delete("/turnos/" + turno).then().statusCode(204);

        esperar(30, () -> estadosEnMediConecta(turno).contains("REEMBOLSADO"), "el pago no se devolvió");
        // Un segundo pedido de cancelación no dispara otra devolución.
        assertEquals(409, con(tokenPaciente).delete("/turnos/" + turno).statusCode());
        Thread.sleep(5_000); // margen para que una devolución repetida, si la hubiera, llegue

        List<Map<String, Object>> enLaPasarela = pasarela().queryParam("referencia", "turno-" + turno).get("/pagos")
                .then().statusCode(200).extract().jsonPath().getList("$");
        assertEquals(1, enLaPasarela.size(), "pagos en la pasarela: " + enLaPasarela);
        assertEquals("REEMBOLSADO", enLaPasarela.get(0).get("estado"));
        assertEquals(new java.math.BigDecimal(String.valueOf(importe)).compareTo(new java.math.BigDecimal(String.valueOf(enLaPasarela.get(0).get("monto")))), 0,
                "se devuelve el importe completo");
        assertEquals(List.of("REEMBOLSADO"), estadosEnMediConecta(turno));
        List<String> avisos = con(tokenPaciente).get("/notificaciones").then().statusCode(200).extract().jsonPath().getList("titulo");
        long devoluciones = avisos.stream().filter("Te devolvimos el pago"::equals).count();
        assertTrue(devoluciones >= 1, "no llegó el aviso de la devolución");
        String logs = Docker.ejecutar("compose", "logs", "--since", "2m", "app").salida();
        long pedidosDeReembolso = logs.lines().filter(l -> l.contains("[Mock pagos] reembolso turno-" + turno + " ")).count();
        assertEquals(1, pedidosDeReembolso, "la pasarela recibió " + pedidosDeReembolso + " pedidos de devolución");
    }

    // ---------------------------------------------------------------- revisión v10 (29/11)

    /**
     * V10-01 / D-27: un turno pagado hace más de 48 horas recibe tarde un cobro duplicado. Antes,
     * el conciliador solo miraba los pagos de las últimas 48 h y quedaban dos cobros aprobados.
     * Ahora un barrido rotativo revisa todo el historial: queda un solo cobro neto.
     */
    @Test
    void rp09_unDuplicadoTardioDeUnPagoDeHaceMasDe48HorasTambienSeDevuelve() throws Exception {
        long turno = turnoConfirmado();
        assertEquals(201, pagar(turno).statusCode());
        sql("UPDATE pago SET creado_en = creado_en - interval '72 hours' WHERE turno_id = " + turno);
        assertEquals("APROBADO", cobroDirecto(turno, "rp09-" + UUID.randomUUID(), VISA), "llegó el cobro duplicado tardío");
        assertEquals(2, aprobadosEnLaPasarela(turno));

        // El barrido rotativo recorre el historial por tandas cada minuto.
        esperar(240, () -> aprobadosEnLaPasarela(turno) == 1, "el duplicado de más de 48 h no se devolvió");
        List<String> estados = estadosEnMediConecta(turno);
        assertTrue(estados.contains("APROBADO") && estados.contains("REEMBOLSADO"), "estados: " + estados);
    }

    /**
     * V10-02 / D-28: una Idempotency-Key vencida (más de 24 h) se puede volver a usar. Antes, su
     * registro viejo seguía ocupando la restricción única y respondía para siempre "pedido en curso".
     */
    @Test
    void rp10_unaClaveDeIdempotenciaVencidaSePuedeVolverAUsar() throws Exception {
        String clave = "rp10-" + UUID.randomUUID();
        long primero = publicar();
        con(tokenPaciente).post("/turnos/" + primero + "/reservar").then().statusCode(200);
        con(tokenPaciente).header("Idempotency-Key", clave).post("/turnos/" + primero + "/confirmar?particular=true").then().statusCode(200);
        sql("UPDATE idempotencia SET creado_en = creado_en - interval '30 hours' WHERE clave = '" + clave + "'");

        long segundo = publicar();
        con(tokenPaciente).post("/turnos/" + segundo + "/reservar").then().statusCode(200);
        Response r = con(tokenPaciente).header("Idempotency-Key", clave).post("/turnos/" + segundo + "/confirmar?particular=true");
        assertEquals(200, r.statusCode(), r.asString());
        assertEquals("CONFIRMADO", con(tokenPaciente).get("/turnos/" + segundo).path("estado"));
    }

    /**
     * D-30: un horario con la reserva vencida aparece en la disponibilidad (cualquiera lo puede
     * tomar), pero sin ningún dato del paciente que lo había reservado. Y el timer lo libera.
     */
    @Test
    void rp11_laDisponibilidadNoMuestraAlPacienteDeUnaReservaVencidaYElTimerLaLibera() throws Exception {
        long turno = publicar();
        con(tokenPaciente).post("/turnos/" + turno + "/reservar").then().statusCode(200);
        // La reserva vence en 5 min (hora de la clínica): se la corre 20 min para atrás.
        sql("UPDATE turnos SET hold_expira_en = hold_expira_en - interval '20 minutes' WHERE id = " + turno);

        long profesionalId = ((Number) con(tokenProfesional).get("/perfil").path("id")).longValue();
        List<Map<String, Object>> horarios = con(tokenPaciente).get("/turnos/disponibilidad/" + profesionalId)
                .then().statusCode(200).extract().jsonPath().getList("$");
        Map<String, Object> vencido = horarios.stream().filter(h -> ((Number) h.get("id")).longValue() == turno).findFirst().orElse(null);
        if (vencido != null) { // si el timer ya lo liberó, tampoco hay datos del paciente
            assertEquals(null, vencido.get("pacienteId"));
            assertEquals(null, vencido.get("pacienteNombre"));
        }
        esperar(90, () -> "DISPONIBLE".equals(con(tokenProfesional).get("/turnos/" + turno).path("estado")),
                "la reserva vencida no se liberó");
        org.junit.jupiter.api.Assertions.assertNull(con(tokenProfesional).get("/turnos/" + turno).path("pacienteId"));
    }

    /**
     * D-33: el asistente de agendamiento muestra los mismos horarios que la disponibilidad, y
     * tampoco puede revelar al paciente de una reserva vencida. Un paciente reserva y su reserva
     * vence; otro paciente elige al profesional en el asistente y no ve el ID ni el nombre del primero.
     */
    @Test
    void rp12_elAsistenteNoMuestraAlPacienteDeUnaReservaVencida() throws Exception {
        String otroPaciente = given().contentType(ContentType.JSON)
                .body(Map.of("nombre", "Otro Paciente Reprueba", "email", "rp_otro_" + System.nanoTime() + "@test.local", "password", "Prueba1234"))
                .post("/usuarios").then().statusCode(200).extract().path("token");
        long profesionalId = ((Number) con(tokenProfesional).get("/perfil").path("id")).longValue();

        // El timer libera las reservas vencidas cada minuto: solo vale la corrida en la que el
        // primer paciente seguía en el turno antes y después de la consulta del asistente.
        for (int intento = 1; intento <= 3; intento++) {
            long turno = publicar();
            con(tokenPaciente).post("/turnos/" + turno + "/reservar").then().statusCode(200);
            sql("UPDATE turnos SET hold_expira_en = hold_expira_en - interval '20 minutes' WHERE id = " + turno);
            boolean antes = pacienteDe(turno) != null;

            String cuerpo = con(otroPaciente).body(Map.of("profesionalId", profesionalId))
                    .put("/asistente-agendamiento/profesional").then().statusCode(200).extract().asString();
            boolean despues = pacienteDe(turno) != null;
            con(otroPaciente).delete("/asistente-agendamiento");

            if (antes && despues) {
                List<Map<String, Object>> horarios = io.restassured.path.json.JsonPath.from(cuerpo).getList("horarios");
                Map<String, Object> vencido = horarios.stream().filter(h -> ((Number) h.get("id")).longValue() == turno)
                        .findFirst().orElseThrow(() -> new AssertionError("el asistente no muestra el horario vencido: " + cuerpo));
                org.junit.jupiter.api.Assertions.assertNull(vencido.get("pacienteId"), cuerpo);
                org.junit.jupiter.api.Assertions.assertNull(vencido.get("pacienteNombre"), cuerpo);
                assertTrue(!cuerpo.contains("\"pacienteId\":" + pacienteId) && !cuerpo.contains("Paciente Reprueba\""),
                        "la respuesta del asistente revela al primer paciente: " + cuerpo);
                return;
            }
        }
        throw new AssertionError("en 3 intentos el timer liberó la reserva antes de poder consultarla");
    }

    /** Paciente que figura en el turno en la base (null si no tiene). */
    private Object pacienteDe(long turno) {
        return con(tokenProfesional).get("/turnos/" + turno).path("pacienteId");
    }

    // ---------------------------------------------------------------- ayudas

    /** Prepara datos de prueba directamente en la base del sistema levantado (solo datos ficticios). */
    private void sql(String sentencia) throws Exception {
        String usuario = Docker.variable("db", "POSTGRES_USER");
        Docker.Resultado r = Docker.conEntrada(sentencia + ";\n", "compose", "exec", "-T", "db", "psql", "-U", usuario, "-d", "mediconecta", "-v", "ON_ERROR_STOP=1");
        assertTrue(r.ok(), "no se pudo ejecutar el SQL: " + r.salida());
    }

    private void prenderBroker() throws Exception {
        assertTrue(Docker.ejecutar("compose", "start", "broker").ok(), "no se pudo prender el broker");
        esperar(120, () -> {
            try {
                String salud = Docker.ejecutar("compose", "ps", "--format", "{{.Health}}", "broker").salida();
                return salud.contains("healthy") && !salud.contains("unhealthy");
            } catch (Exception e) {
                return false;
            }
        }, "el broker no volvió a estar disponible");
    }

    private static void esperar(int segundos, java.util.function.BooleanSupplier condicion, String mensaje) throws InterruptedException {
        long limite = System.currentTimeMillis() + segundos * 1000L;
        while (System.currentTimeMillis() < limite) {
            if (condicion.getAsBoolean()) {
                return;
            }
            Thread.sleep(2_000);
        }
        assertTrue(condicion.getAsBoolean(), mensaje + " (esperé " + segundos + " s)");
    }

    private Response pagar(long turno) {
        return con(tokenPaciente).header("Idempotency-Key", "rp-" + UUID.randomUUID())
                .body(Map.of("turnoId", turno, "numero", VISA, "vencimiento", "12/30", "cvv", "123", "titular", "PACIENTE REPRUEBA"))
                .post("/pagos");
    }

    /** Cobros aprobados y no devueltos que la pasarela tiene para el turno. */
    private long aprobadosEnLaPasarela(long turno) {
        List<String> estados = pasarela().queryParam("referencia", "turno-" + turno).get("/pagos")
                .then().statusCode(200).extract().jsonPath().getList("estado");
        return estados.stream().filter("APROBADO"::equals).count();
    }

    /** Pedido de cobro que llega directo a la pasarela (como uno viejo que llegó tarde). */
    private String cobroDirecto(long turno, String clave, String numero) {
        Response r = pasarela().header("Idempotency-Key", clave)
                .body(Map.of("monto", importe(turno), "moneda", "ARS", "referencia", "turno-" + turno,
                        "tarjeta", Map.of("numero", numero, "vencimiento", "12/30", "cvv", "123", "titular", "PACIENTE REPRUEBA")))
                .post("/pagos");
        assertTrue(r.statusCode() == 200 || r.statusCode() == 201, r.asString());
        return r.path("estado");
    }

    private List<String> estadosEnMediConecta(long turno) {
        return con(tokenPaciente).get("/pagos/turno/" + turno).then().statusCode(200).extract().jsonPath().getList("estado");
    }

    private Object importe(long turno) {
        return con(tokenPaciente).get("/turnos/" + turno).path("importeCopago");
    }

    /** Un intento PENDIENTE como el que deja un cobro sin respuesta (clave null = versión anterior). */
    private void insertarIntentoPendiente(long turno, String clave, int minutosAtras) throws Exception {
        String sql = "INSERT INTO pago (turno_id, paciente_id, importe, estado, marca, ultimos4, creado_en, clave_externa) "
                + "VALUES (" + turno + ", " + pacienteId + ", " + importe(turno) + ", 'PENDIENTE', 'Visa', '1111', "
                + "'" + LocalDateTime.now(HORA_CLINICA).minusMinutes(minutosAtras).format(ISO) + "', " + (clave == null ? "NULL" : "'" + clave + "'") + ")";
        String usuario = Docker.variable("db", "POSTGRES_USER");
        // El SQL va por la entrada estándar: así no depende de cómo cada sistema pasa las comillas.
        Docker.Resultado r = Docker.conEntrada(sql + ";\n", "compose", "exec", "-T", "db", "psql", "-U", usuario, "-d", "mediconecta", "-v", "ON_ERROR_STOP=1");
        assertTrue(r.ok(), "no se pudo insertar el intento: " + r.salida());
    }

    private RequestSpecification pasarela() {
        return given().baseUri(urlPasarela).contentType(ContentType.JSON).header("Authorization", "Bearer " + apiKeyPasarela);
    }

    private long publicar() {
        return ((Number) con(tokenProfesional).body(Map.of("fechaHora", fecha(30)))
                .post("/turnos").then().statusCode(200).extract().path("id")).longValue();
    }

    private long turnoConfirmado() {
        long turno = publicar();
        con(tokenPaciente).post("/turnos/" + turno + "/reservar").then().statusCode(200);
        con(tokenPaciente).post("/turnos/" + turno + "/confirmar?particular=true").then().statusCode(200);
        return turno;
    }

    /** Fecha a "dias" dias, con una hora distinta en cada llamada para que no choquen. */
    private static String fecha(int dias) {
        int n = HORA.incrementAndGet();
        return LocalDateTime.now().plusDays(dias + 40 + n / 10).withHour(8 + n % 10).withMinute(30).withSecond(0).withNano(0).format(ISO);
    }

    private RequestSpecification con(String token) {
        return given().contentType(ContentType.JSON).header("Authorization", "Bearer " + token);
    }

    private String login(String email, String password) {
        return given().contentType(ContentType.JSON).body(Map.of("email", email, "password", password))
                .post("/usuarios/login").then().statusCode(200).extract().path("token");
    }

    private static String requerida(String propiedad) {
        String v = System.getProperty(propiedad);
        if (v == null || v.isBlank()) {
            throw new IllegalStateException("Falta -D" + propiedad);
        }
        return v;
    }
}
