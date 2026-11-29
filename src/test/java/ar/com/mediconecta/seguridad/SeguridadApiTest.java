package ar.com.mediconecta.seguridad;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Pruebas de seguridad de la Clase 11 contra la API desplegada en el WildFly local.
 *
 * Solo corren si se pasa -Dapi.base=...; en un build normal se saltean. Cada caso deja
 * una linea en target/seguridad/evidencia.md con request, esperado y obtenido, sin
 * tokens ni contrasenas. Los datos son ficticios y se crean en cada corrida.
 *
 * Como ejecutarlas: ver src/test/README-seguridad.md.
 */
@EnabledIfSystemProperty(named = "api.base", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.MethodName.class)
class SeguridadApiTest {

    private static final Path EVIDENCIA = Path.of("target", "seguridad", "evidencia.md");
    private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");
    private static final long ID_INEXISTENTE = 999_999_999L;

    private String tokenAdmin;
    private Usuario pacienteA;
    private Usuario pacienteB;
    private Usuario pacienteDescartable;
    private Usuario profesional;
    private long turnoDeA;

    private record Usuario(long id, String token) {}

    // ------------------------------------------------------------------ preparacion

    @BeforeAll
    void preparar() throws IOException {
        RestAssured.baseURI = System.getProperty("api.base");
        Files.createDirectories(EVIDENCIA.getParent());
        Files.writeString(EVIDENCIA, "| ID | Caso | Request | Esperado | Obtenido |\n|---|---|---|---|---|\n", StandardCharsets.UTF_8);

        String sufijo = String.valueOf(System.currentTimeMillis());
        tokenAdmin = login(requerida("admin.email"), requerida("admin.password")).path("token");
        assertNotNull(tokenAdmin, "No se pudo iniciar sesion como admin");

        pacienteA = registrar("Paciente A Prueba", "sec_a_" + sufijo + "@test.local");
        pacienteB = registrar("Paciente B Prueba", "sec_b_" + sufijo + "@test.local");
        pacienteDescartable = registrar("Paciente Descartable", "sec_d_" + sufijo + "@test.local");

        String emailProf = "sec_prof_" + sufijo + "@test.local";
        long idProf = ((Number) con(tokenAdmin).body(json(Map.of("nombre", "Profesional Prueba", "email", emailProf, "passwordTemporal", "Temp1234")))
                .post("/admin/profesionales").then().statusCode(200).extract().path("id")).longValue();
        String tokenTemporal = login(emailProf, "Temp1234").path("token");
        String tokenProf = con(tokenTemporal).body(json(Map.of("passwordActual", "Temp1234", "passwordNueva", "Prueba1234")))
                .post("/usuarios/cambiar-password").then().statusCode(200).extract().path("token");
        profesional = new Usuario(idProf, tokenProf);

        String fecha = LocalDateTime.now().plusDays(40).withHour(10).withMinute(0).withSecond(0).withNano(0).format(ISO);
        turnoDeA = ((Number) con(profesional.token()).body(json(Map.of("fechaHora", fecha)))
                .post("/turnos").then().statusCode(200).extract().path("id")).longValue();
        con(pacienteA.token()).body(json(Map.of("turnoId", turnoDeA))).post("/turnos/agendar").then().statusCode(200);
        con(pacienteA.token()).post("/turnos/" + turnoDeA + "/confirmar").then().statusCode(200);
    }

    // ------------------------------------------------------------------ SEC-01

    @Test
    void sec01a_sinToken_operacionProtegida_401_sinDatos() {
        Response r = given().get("/notificaciones");
        evidencia("SEC-01", "Sin token, lectura protegida", "GET /notificaciones (sin Authorization)", "401 y solo el error (Problem Details)", r);
        assertEquals(401, r.statusCode());
        assertSinDatos(r);
    }

    @Test
    void sec01b_sinToken_noEjecutaOperacion() {
        int antes = turnosDelProfesional();
        Response r = given().contentType(ContentType.JSON)
                .body(json(Map.of("fechaHora", LocalDateTime.now().plusDays(50).withNano(0).format(ISO)))).post("/turnos");
        int despues = turnosDelProfesional();
        evidencia("SEC-01", "Sin token, escritura protegida", "POST /turnos (sin Authorization)",
                "401 y la agenda no cambia", r, "turnos antes=" + antes + ", despues=" + despues);
        assertEquals(401, r.statusCode());
        assertEquals(antes, despues);
    }

    // ------------------------------------------------------------------ SEC-02

    @Test
    void sec02a_duracionDelToken_maximo15Minutos() {
        Map<String, Object> claims = payload(pacienteA.token());
        long duracion = ((Number) claims.get("exp")).longValue() - ((Number) claims.get("iat")).longValue();
        evidencia("SEC-02", "Duracion del token emitido", "POST /usuarios (registro) -> exp - iat",
                "<= 900 s", null, "exp - iat = " + duracion + " s");
        assertTrue(duracion <= 900, "El token dura " + duracion + " s; el criterio pide como maximo 900 s");
    }

    @Test
    void sec02b_tokenVencido_401() {
        String secreto = System.getenv("MEDICONECTA_JWT_SECRET");
        Assumptions.assumeTrue(secreto != null && secreto.length() >= 32,
                "Falta MEDICONECTA_JWT_SECRET (la misma clave configurada en WildFly): no se puede firmar un token vencido valido");
        long ahora = Instant.now().getEpochSecond();
        String vencido = firmar(secreto, Map.of("iss", "mediconecta", "sub", String.valueOf(pacienteA.id()), "iat", ahora - 1000, "exp", ahora - 60));
        Response r = con(vencido).get("/notificaciones");
        evidencia("SEC-02", "Token vencido con firma valida", "GET /notificaciones (exp en el pasado)", "401 sin datos", r);
        assertEquals(401, r.statusCode());
        assertSinDatos(r);
    }

    @Test
    void sec02g_otroEmisor_401() {
        String secreto = System.getenv("MEDICONECTA_JWT_SECRET");
        Assumptions.assumeTrue(secreto != null && secreto.length() >= 32,
                "Falta MEDICONECTA_JWT_SECRET (la misma clave configurada en WildFly): no se puede firmar un token de otro emisor");
        long ahora = Instant.now().getEpochSecond();
        String ajeno = firmar(secreto, Map.of("iss", "otro-sistema", "sub", String.valueOf(pacienteA.id()), "iat", ahora, "exp", ahora + 600));
        Response r = con(ajeno).get("/notificaciones");
        evidencia("SEC-02", "Token de otro emisor con firma valida", "GET /notificaciones (iss distinto)", "401 sin datos", r);
        assertEquals(401, r.statusCode());
        assertSinDatos(r);
    }

    @Test
    void sec02c_firmaAlterada_payloadModificado_401() {
        String[] p = pacienteA.token().split("\\.");
        Map<String, Object> claims = new java.util.LinkedHashMap<>(payload(pacienteA.token()));
        claims.put("sub", String.valueOf(pacienteB.id()));
        String alterado = p[0] + "." + b64(json(claims)) + "." + p[2];
        Response r = con(alterado).get("/notificaciones");
        evidencia("SEC-02", "Payload cambiado (otro usuario), firma original", "GET /notificaciones", "401 sin datos", r);
        assertEquals(401, r.statusCode());
        assertSinDatos(r);
    }

    @Test
    void sec02d_firmaAlterada_firmaModificada_401() {
        String token = pacienteA.token();
        int medio = token.lastIndexOf('.') + 10;
        char c = token.charAt(medio);
        String alterado = token.substring(0, medio) + (c == 'A' ? 'B' : 'A') + token.substring(medio + 1);
        Response r = con(alterado).get("/notificaciones");
        evidencia("SEC-02", "Firma modificada", "GET /notificaciones", "401 sin datos", r);
        assertEquals(401, r.statusCode());
        assertSinDatos(r);
    }

    @Test
    void sec02e_algoritmoNone_401() {
        long ahora = Instant.now().getEpochSecond();
        String header = b64("{\"alg\":\"none\",\"typ\":\"JWT\"}");
        String sinFirma = header + "." + b64(json(Map.of("sub", String.valueOf(pacienteA.id()), "iat", ahora, "exp", ahora + 600))) + ".";
        Response r = con(sinFirma).get("/notificaciones");
        evidencia("SEC-02", "alg none sin firma", "GET /notificaciones", "401 sin datos", r);
        assertEquals(401, r.statusCode());
        assertSinDatos(r);
    }

    @Test
    void sec02f_controlPositivo_tokenValido_200() {
        Response r = con(pacienteA.token()).get("/notificaciones");
        evidencia("SEC-02", "Control positivo: token valido", "GET /notificaciones", "200", r);
        assertEquals(200, r.statusCode());
    }

    // ------------------------------------------------------------------ SEC-03

    @Test
    void sec03a_paciente_desactivarUsuario_403_sinCambios() {
        boolean antes = activo(pacienteDescartable.id());
        Response r = con(pacienteA.token()).body(json(Map.of("activo", false)))
                .post("/admin/usuarios/" + pacienteDescartable.id() + "/activo");
        boolean despues = activo(pacienteDescartable.id());
        evidencia("SEC-03", "PACIENTE llama operacion exclusiva ADMIN (mutacion)",
                "POST /admin/usuarios/{id}/activo {activo:false}", "403 y el usuario sigue activo", r,
                "activo antes=" + antes + ", despues=" + despues);
        assertEquals(403, r.statusCode());
        assertTrue(antes);
        assertEquals(antes, despues);
    }

    @Test
    void sec03b_paciente_listarUsuarios_403() {
        Response r = con(pacienteA.token()).get("/admin/usuarios");
        evidencia("SEC-03", "PACIENTE llama operacion exclusiva ADMIN (lectura)", "GET /admin/usuarios", "403 sin datos", r);
        assertEquals(403, r.statusCode());
        assertFalse(r.asString().contains("@test.local"), "La respuesta expone datos de usuarios");
    }

    @Test
    void sec03c_controlPositivo_admin_200() {
        Response r = con(tokenAdmin).body(json(Map.of("activo", false))).post("/admin/usuarios/" + pacienteDescartable.id() + "/activo");
        boolean despues = activo(pacienteDescartable.id());
        evidencia("SEC-03", "Control positivo: ADMIN desactiva al usuario descartable",
                "POST /admin/usuarios/{id}/activo {activo:false}", "200 y el usuario queda inactivo", r, "activo despues=" + despues);
        con(tokenAdmin).body(json(Map.of("activo", true))).post("/admin/usuarios/" + pacienteDescartable.id() + "/activo");
        assertEquals(200, r.statusCode());
        assertFalse(despues);
    }

    @Test
    void sec03d_unPacienteNoPuedeEscribirSuPropiaHistoriaClinica() {
        String texto = "AUTODIAGNOSTICO-" + System.nanoTime();
        Response diag = con(pacienteA.token()).body(json(Map.of("descripcion", texto)))
                .post("/historia-clinica/" + pacienteA.id() + "/diagnosticos");
        Response receta = con(pacienteA.token()).body(json(Map.of("medicamento", texto)))
                .post("/historia-clinica/" + pacienteA.id() + "/recetas");
        evidencia("SEC-03", "Un PACIENTE intenta cargarse un diagnóstico y una receta", "POST /historia-clinica/{A}/diagnosticos y /recetas",
                "403 y nada guardado", diag, "receta: " + receta.statusCode());
        assertEquals(403, diag.statusCode());
        assertEquals(403, receta.statusCode());
        assertFalse(con(pacienteA.token()).get("/historia-clinica/" + pacienteA.id()).asString().contains(texto));
    }

    @Test
    void sec03e_elRegistroPublicoIgnoraRolCoberturaYCopago() {
        Response r = given().contentType(ContentType.JSON)
                .body("{\"nombre\":\"Paciente Ventajero\",\"email\":\"sec_reg_" + System.nanoTime() + "@test.local\","
                        + "\"password\":\"Prueba1234\",\"rol\":\"ADMIN\",\"obraSocial\":\"OSDE\",\"numeroAfiliado\":\"12345678\","
                        + "\"planObraSocial\":\"OSDE 510\",\"copagoPorcentaje\":0,\"activo\":true}")
                .post("/usuarios");
        evidencia("SEC-03", "Registro con rol, cobertura y copago en el cuerpo", "POST /usuarios",
                "PACIENTE sin obra social", r);
        assertEquals(200, r.statusCode(), r.asString());
        assertEquals("PACIENTE", r.path("rol"));
        assertNull(r.path("obraSocial"));
        assertNull(r.path("copagoPorcentaje"));

        // Y al confirmar un turno paga el valor completo: no hay obra social que lo cubra.
        String token = r.path("token");
        String fecha = LocalDateTime.now().plusDays(43).withHour(12).withMinute(0).withSecond(0).withNano(0).format(ISO);
        long turno = ((Number) con(profesional.token()).body(json(Map.of("fechaHora", fecha)))
                .post("/turnos").then().statusCode(200).extract().path("id")).longValue();
        con(token).post("/turnos/" + turno + "/reservar").then().statusCode(200);
        Response confirmado = con(token).post("/turnos/" + turno + "/confirmar");
        assertEquals(200, confirmado.statusCode(), confirmado.asString());
        assertNull(confirmado.path("obraSocial"));
        assertEquals(20000f, ((Number) confirmado.path("importeCopago")).floatValue());
    }

    // ------------------------------------------------------------------ SEC-04

    @Test
    void sec04a_controlPositivo_propietario_200() {
        Response r = con(pacienteA.token()).get("/turnos/paciente/" + pacienteA.id());
        evidencia("SEC-04", "Control positivo: A consulta sus turnos", "GET /turnos/paciente/{A}", "200 con el turno de A", r);
        assertEquals(200, r.statusCode());
        assertTrue(r.jsonPath().getList("id", Number.class).stream().anyMatch(n -> n.longValue() == turnoDeA));
    }

    @Test
    void sec04b_ajeno_noDevuelveDatos() {
        Response r = con(pacienteB.token()).get("/turnos/paciente/" + pacienteA.id());
        evidencia("SEC-04", "B consulta los turnos de A", "GET /turnos/paciente/{A} con token de B",
                "rechazo sin datos del turno", r);
        assertTrue(r.statusCode() >= 400, "B obtuvo datos de A");
        assertFalse(r.asString().contains("\"id\":" + turnoDeA), "La respuesta incluye el turno de A");
    }

    @Test
    void sec04c_ajeno_responde404() {
        Response r = con(pacienteB.token()).get("/turnos/paciente/" + pacienteA.id());
        evidencia("SEC-04", "B consulta los turnos de A: codigo", "GET /turnos/paciente/{A} con token de B", "404", r);
        assertEquals(404, r.statusCode(), "El criterio pide 404 para no confirmar la existencia del recurso");
    }

    @Test
    void sec04d_porIdDeTurno_noConfirmaExistencia() {
        Response ajeno = con(pacienteB.token()).get("/turnos/" + turnoDeA + "/sala");
        Response inexistente = con(pacienteB.token()).get("/turnos/" + ID_INEXISTENTE + "/sala");
        evidencia("SEC-04", "B consulta por id un turno de A vs un id inexistente", "GET /turnos/{id}/sala",
                "misma respuesta en los dos casos", ajeno, "inexistente: " + inexistente.statusCode() + " " + inexistente.asString());
        assertEquals(inexistente.statusCode(), ajeno.statusCode());
        assertEquals(inexistente.asString(), ajeno.asString());
    }

    @Test
    void sec04e_porIdDeTurno_responde404() {
        Response r = con(pacienteB.token()).get("/turnos/" + turnoDeA + "/sala");
        evidencia("SEC-04", "B consulta por id un turno de A: codigo", "GET /turnos/{id}/sala con token de B", "404", r);
        assertEquals(404, r.statusCode());
    }

    @Test
    void sec04f_registraElRechazo() throws IOException, InterruptedException {
        String log = System.getProperty("wildfly.log");
        Assumptions.assumeTrue(log != null && Files.exists(Path.of(log)), "Falta -Dwildfly.log=<ruta a server.log>");
        long desde = Files.size(Path.of(log));
        con(pacienteB.token()).get("/turnos/paciente/" + pacienteA.id());
        Thread.sleep(1000);
        String nuevo = leerDesde(Path.of(log), desde);
        boolean registrado = nuevo.lines().anyMatch(l -> l.matches("(?i).*(rechaz|deneg|prohib|forbidden|acceso).*")
                && (l.contains(String.valueOf(pacienteB.id())) || l.contains("/turnos/paciente/" + pacienteA.id())));
        evidencia("SEC-04", "El rechazo queda registrado en el log", "server.log tras GET /turnos/paciente/{A} con token de B",
                "una linea que registre el rechazo, sin datos sensibles", null,
                registrado ? "hay registro" : "sin registro del rechazo (" + nuevo.lines().count() + " lineas nuevas)");
        assertTrue(registrado, "No se encontro un registro del acceso rechazado");
    }

    // ------------------------------------------------------------------ SEC-04 con una sala que existe

    private Long turnoVirtualDeA;

    /** Teleconsulta confirmada de A, con su sala ya creada (la crea el MDB de telemedicina). */
    private long turnoVirtualDeA() throws InterruptedException {
        if (turnoVirtualDeA == null) {
            String fecha = LocalDateTime.now().plusDays(41).withHour(11).withMinute(0).withSecond(0).withNano(0).format(ISO);
            long turno = ((Number) con(profesional.token()).body(json(Map.of("fechaHora", fecha, "modalidad", "VIRTUAL")))
                    .post("/turnos").then().statusCode(200).extract().path("id")).longValue();
            con(pacienteA.token()).body(json(Map.of("turnoId", turno))).post("/turnos/agendar").then().statusCode(200);
            con(pacienteA.token()).post("/turnos/" + turno + "/confirmar").then().statusCode(200);
            // En una teleconsulta el paciente paga antes de entrar (D-26).
            con(pacienteA.token()).header("Idempotency-Key", "sec04g-" + turno)
                    .body(json(Map.of("turnoId", turno, "numero", "4111111111111111", "vencimiento", "12/30", "cvv", "123", "titular", "A")))
                    .post("/pagos").then().statusCode(201);
            for (int i = 0; i < 30 && con(pacienteA.token()).get("/turnos/" + turno + "/sala").statusCode() != 200; i++) {
                Thread.sleep(500);
            }
            turnoVirtualDeA = turno;
        }
        return turnoVirtualDeA;
    }

    @Test
    void sec04g_salaExistente_elDuenoLaConsulta_200() throws InterruptedException {
        long turno = turnoVirtualDeA();
        Response r = con(pacienteA.token()).get("/turnos/" + turno + "/sala");
        // No se copia el cuerpo a la evidencia: tiene el link de la videollamada.
        evidencia("SEC-04", "Control positivo: A consulta la sala de SU teleconsulta", "GET /turnos/{virtualDeA}/sala con token de A",
                "200 con la sala", null, r.statusCode() + (r.statusCode() == 200 ? " con url de sala (no se registra)" : " " + r.asString()));
        assertEquals(200, r.statusCode(), "la sala de la teleconsulta de A no estuvo disponible");
        assertEquals(turno, ((Number) r.path("turnoId")).longValue());
        assertNotNull(r.path("url"));
    }

    @Test
    void sec04k_teleconsultaSinPagar_elPacienteNoRecibeElLink_elProfesionalSi() throws InterruptedException {
        String fecha = LocalDateTime.now().plusDays(42).withHour(12).withMinute(0).withSecond(0).withNano(0).format(ISO);
        long turno = ((Number) con(profesional.token()).body(json(Map.of("fechaHora", fecha, "modalidad", "VIRTUAL")))
                .post("/turnos").then().statusCode(200).extract().path("id")).longValue();
        con(pacienteA.token()).body(json(Map.of("turnoId", turno))).post("/turnos/agendar").then().statusCode(200);
        con(pacienteA.token()).post("/turnos/" + turno + "/confirmar").then().statusCode(200);
        for (int i = 0; i < 30 && con(profesional.token()).get("/turnos/" + turno + "/sala").statusCode() != 200; i++) {
            Thread.sleep(500);
        }
        Response profesionalEntra = con(profesional.token()).get("/turnos/" + turno + "/sala");
        Response paciente = con(pacienteA.token()).get("/turnos/" + turno + "/sala");
        evidencia("D-26", "Teleconsulta con copago sin pagar", "GET /turnos/{id}/sala con token del paciente y del profesional",
                "paciente 402 sin el link; profesional 200", paciente, "profesional: " + profesionalEntra.statusCode());
        assertEquals(200, profesionalEntra.statusCode(), "el profesional entra siempre");
        assertEquals(402, paciente.statusCode());
        assertFalse(paciente.asString().contains("http"), "no se entrega el link sin pagar");
        assertSinDatos(paciente);

        con(pacienteA.token()).header("Idempotency-Key", "sec04k-" + turno)
                .body(json(Map.of("turnoId", turno, "numero", "4111111111111111", "vencimiento", "12/30", "cvv", "123", "titular", "A")))
                .post("/pagos").then().statusCode(201);
        assertEquals(200, con(pacienteA.token()).get("/turnos/" + turno + "/sala").statusCode(), "pagado, el paciente entra");
    }

    @Test
    void sec04h_salaExistente_otroPaciente_404_igualQueInexistente() throws InterruptedException {
        long turno = turnoVirtualDeA();
        Response ajeno = con(pacienteB.token()).get("/turnos/" + turno + "/sala");
        Response inexistente = con(pacienteB.token()).get("/turnos/" + ID_INEXISTENTE + "/sala");
        evidencia("SEC-04", "B consulta la sala EXISTENTE de A", "GET /turnos/{virtualDeA}/sala con token de B",
                "404, igual que un turno inexistente", ajeno, "inexistente: " + inexistente.statusCode());
        assertEquals(404, ajeno.statusCode());
        assertEquals(inexistente.asString(), ajeno.asString(), "la respuesta no debe distinguir una sala ajena de una inexistente");
        assertFalse(ajeno.asString().contains("http"), "la respuesta no debe incluir el link de la sala");
    }

    // ------------------------------------------------------------------ SEC-09

    @Test
    void sec09a_consultaAutorizadaQuedaAuditadaSoloConIdentificadores() {
        String diagnostico = "DIAGNOSTICO-FICTICIO-" + System.nanoTime();
        con(profesional.token()).body(json(Map.of("descripcion", diagnostico)))
                .post("/historia-clinica/" + pacienteA.id() + "/diagnosticos").then().statusCode(204);

        Response ficha = con(profesional.token()).get("/historia-clinica/" + pacienteA.id() + "/ficha");
        Response historia = con(profesional.token()).get("/historia-clinica/" + pacienteA.id());
        assertEquals(200, ficha.statusCode());
        assertEquals(200, historia.statusCode());
        assertTrue(historia.asString().contains(diagnostico), "control: la historia trae el diagnostico");

        Response auditoria = con(tokenAdmin).get("/admin/auditoria/historia-clinica?pacienteId=" + pacienteA.id());
        evidencia("SEC-09", "El profesional consulta la ficha y la historia de A", "GET /admin/auditoria/historia-clinica?pacienteId={A}",
                "registros AUTORIZADO con usuario, recurso y fecha, sin contenido clinico", auditoria);
        assertEquals(200, auditoria.statusCode());
        List<Map<String, Object>> registros = auditoria.jsonPath().getList("$");
        for (String recurso : List.of("FICHA_PACIENTE", "HISTORIA_CLINICA")) {
            assertTrue(registros.stream().anyMatch(a -> ((Number) a.get("usuarioId")).longValue() == profesional.id()
                    && "PROFESIONAL".equals(a.get("rol")) && recurso.equals(a.get("recurso"))
                    && "AUTORIZADO".equals(a.get("resultado")) && a.get("fechaHora") != null
                    && ((Number) a.get("pacienteId")).longValue() == pacienteA.id()), "falta el registro de " + recurso);
        }
        String cuerpo = auditoria.asString();
        assertFalse(cuerpo.contains(diagnostico), "la auditoria no debe guardar diagnosticos");
        assertFalse(cuerpo.contains(profesional.token()) || cuerpo.contains("Bearer"), "la auditoria no debe guardar tokens");
        assertFalse(cuerpo.contains("@test.local"), "la auditoria no debe guardar datos de la ficha");
        assertEquals(java.util.Set.of("id", "usuarioId", "rol", "pacienteId", "recurso", "resultado", "fechaHora"),
                registros.get(0).keySet(), "la auditoria guarda solo identificadores");
    }

    @Test
    void sec09b_consultaNoAutorizadaSigueBloqueadaYNoFiguraComoExitosa() {
        Response historia = con(pacienteB.token()).get("/historia-clinica/" + pacienteA.id());
        Response ficha = con(pacienteB.token()).get("/historia-clinica/" + pacienteA.id() + "/ficha");
        assertEquals(404, historia.statusCode());
        assertEquals(404, ficha.statusCode());

        Response auditoria = con(tokenAdmin).get("/admin/auditoria/historia-clinica?pacienteId=" + pacienteA.id());
        List<Map<String, Object>> deB = auditoria.jsonPath().<Map<String, Object>>getList("$").stream()
                .filter(a -> ((Number) a.get("usuarioId")).longValue() == pacienteB.id()).toList();
        evidencia("SEC-09", "B intenta ver la historia y la ficha de A", "GET /historia-clinica/{A} y /ficha con token de B",
                "404 y registros DENEGADO, ninguno AUTORIZADO", historia, "registros de B: " + deB);
        assertTrue(deB.stream().noneMatch(a -> "AUTORIZADO".equals(a.get("resultado"))), "un acceso denegado figura como exitoso");
        assertTrue(deB.stream().filter(a -> "DENEGADO".equals(a.get("resultado"))).count() >= 2, "los intentos denegados no quedaron registrados");
    }

    @Test
    void sec09c_soloElAdminVeLaAuditoria() {
        assertEquals(403, con(profesional.token()).get("/admin/auditoria/historia-clinica").statusCode());
        assertEquals(403, con(pacienteA.token()).get("/admin/auditoria/historia-clinica").statusCode());
    }

    // ------------------------------------------------------------------ Fuerza bruta en el login

    @Test
    void sec04i_losPagosDeUnTurnoAjeno_noSeVen_igualQueInexistente() {
        Response ajeno = con(pacienteB.token()).get("/pagos/turno/" + turnoDeA);
        Response inexistente = con(pacienteB.token()).get("/pagos/turno/" + ID_INEXISTENTE);
        evidencia("SEC-04", "B consulta los pagos del turno de A", "GET /pagos/turno/{turno de A} con token de B",
                "403 o 404 sin datos, igual que un turno inexistente", ajeno, "inexistente: " + inexistente.statusCode());
        assertTrue(ajeno.statusCode() == 403 || ajeno.statusCode() == 404, "código " + ajeno.statusCode());
        assertEquals(inexistente.statusCode(), ajeno.statusCode());
        assertSinDatos(ajeno);
    }

    @Test
    void sec04j_noSePuedePagarNiCancelarElTurnoDeOtro() {
        Response pago = con(pacienteB.token()).header("Idempotency-Key", "sec04j-" + System.nanoTime())
                .body(json(Map.of("turnoId", turnoDeA, "numero", "4111111111111111", "vencimiento", "12/30", "cvv", "123", "titular", "B")))
                .post("/pagos");
        Response cancelar = con(pacienteB.token()).delete("/turnos/" + turnoDeA);
        evidencia("SEC-04", "B intenta pagar y cancelar el turno de A", "POST /pagos y DELETE /turnos/{turno de A} con token de B",
                "403 o 404; el turno de A sigue CONFIRMADO y sin pagos", pago, "cancelar: " + cancelar.statusCode());
        assertTrue(pago.statusCode() == 403 || pago.statusCode() == 404, "pago: " + pago.statusCode());
        assertEquals(404, cancelar.statusCode());
        assertEquals("CONFIRMADO", con(pacienteA.token()).get("/turnos/" + turnoDeA).then().statusCode(200).extract().path("estado"));
        assertTrue(con(pacienteA.token()).get("/pagos/turno/" + turnoDeA).then().statusCode(200).extract().jsonPath().getList("$").isEmpty(),
                "el turno de A no tiene que tener pagos");
    }

    @Test
    void sec03f_permisosPorRol_pacienteNoPublica_profesionalNoAdministra() {
        int antes = turnosDelProfesional();
        Response publicar = con(pacienteA.token()).body(json(Map.of("fechaHora", LocalDateTime.now().plusDays(60).withNano(0).format(ISO))))
                .post("/turnos");
        Response admin = con(profesional.token()).get("/admin/usuarios");
        Response alta = con(profesional.token())
                .body(json(Map.of("nombre", "Dr. Trucho", "email", "trucho_" + System.nanoTime() + "@test.local", "passwordTemporal", "temp1234")))
                .post("/admin/profesionales");
        evidencia("SEC-03", "Paciente publica un horario; profesional usa funciones de administrador",
                "POST /turnos (paciente), GET /admin/usuarios y POST /admin/profesionales (profesional)", "403 en los tres", publicar,
                "admin/usuarios: " + admin.statusCode() + ", admin/profesionales: " + alta.statusCode());
        assertEquals(403, publicar.statusCode());
        assertEquals(403, admin.statusCode());
        assertEquals(403, alta.statusCode());
        assertEquals(antes, turnosDelProfesional());
    }

    @Test
    void sec04l_otroProfesionalNoReprogramaNiConfirmaLaExistenciaDelTurno() {
        String sufijo = String.valueOf(System.nanoTime());
        String email = "sec_prof2_" + sufijo + "@test.local";
        con(tokenAdmin).body(json(Map.of("nombre", "Otro Profesional", "email", email, "passwordTemporal", "Temp1234")))
                .post("/admin/profesionales").then().statusCode(200);
        String temporal = login(email, "Temp1234").path("token");
        String otro = con(temporal).body(json(Map.of("passwordActual", "Temp1234", "passwordNueva", "Prueba1234")))
                .post("/usuarios/cambiar-password").then().statusCode(200).extract().path("token");
        String nueva = LocalDateTime.now().plusDays(45).withHour(15).withMinute(0).withSecond(0).withNano(0).format(ISO);

        Response ajeno = con(otro).header("If-Match", "\"0\"").body(json(Map.of("fechaHora", nueva))).put("/turnos/" + turnoDeA + "/reprogramar");
        Response inexistente = con(otro).body(json(Map.of("fechaHora", nueva))).put("/turnos/" + ID_INEXISTENTE + "/reprogramar");
        evidencia("SEC-04", "Otro profesional reprograma el turno de A vs un turno inexistente", "PUT /turnos/{id}/reprogramar",
                "404 igual en los dos casos (antes 400 «Solo el profesional del turno…» y 409)", ajeno, "inexistente: " + inexistente.statusCode());
        assertEquals(404, ajeno.statusCode(), "también con If-Match: primero la titularidad, después la versión");
        assertEquals(404, inexistente.statusCode());
        assertEquals(inexistente.asString(), ajeno.asString(), "la respuesta no tiene que distinguir ajeno de inexistente");
    }

    @Test
    void sec04m_turnosYNotificacionesInexistentesOAjenos_responden404() {
        Response reservar = con(pacienteB.token()).post("/turnos/" + ID_INEXISTENTE + "/reservar");
        Response confirmar = con(pacienteB.token()).post("/turnos/" + ID_INEXISTENTE + "/confirmar");
        List<Number> deA = con(pacienteA.token()).get("/notificaciones").then().statusCode(200).extract().jsonPath().getList("id", Number.class);
        Response ajena = deA.isEmpty() ? null : con(pacienteB.token()).post("/notificaciones/" + deA.get(0).longValue() + "/leida");
        Response inexistente = con(pacienteB.token()).post("/notificaciones/" + ID_INEXISTENTE + "/leida");
        evidencia("SEC-04", "Reservar y confirmar un turno inexistente; marcar leída una notificación ajena o inexistente",
                "POST /turnos/{id}/reservar, /confirmar y POST /notificaciones/{id}/leida", "404 en todos (antes 409 y 400)", reservar,
                "confirmar: " + confirmar.statusCode() + ", notificación ajena: " + (ajena == null ? "-" : ajena.statusCode())
                        + ", inexistente: " + inexistente.statusCode());
        assertEquals(404, reservar.statusCode());
        assertEquals(404, confirmar.statusCode());
        assertEquals(404, inexistente.statusCode());
        assertFalse(deA.isEmpty(), "A tiene que tener al menos el aviso de su turno confirmado");
        assertEquals(404, ajena.statusCode());
        assertEquals(inexistente.asString(), ajena.asString());
    }

    @Test
    void sec03g_camposControladosPorElServidor_seIgnoranEnTurnosPagosYPerfil() {
        // Turno: el profesional manda estado, paciente e importe; el servidor los decide.
        String fecha = LocalDateTime.now().plusDays(70).withHour(9).withMinute(10).withSecond(0).withNano(0).format(ISO);
        Map<String, Object> turnoTramposo = new java.util.HashMap<>(Map.of("fechaHora", fecha, "estado", "CONFIRMADO",
                "pacienteId", pacienteB.id(), "importeCopago", 1));
        Response publicado = con(profesional.token()).body(json(turnoTramposo)).post("/turnos");
        assertTrue(publicado.statusCode() == 200 || publicado.statusCode() == 400, "turno: " + publicado.statusCode());
        if (publicado.statusCode() == 200) {
            assertEquals("DISPONIBLE", publicado.path("estado"));
            assertNull(publicado.path("pacienteId"));
        }

        // Pago: el paciente manda un importe de $1; se cobra el copago que calcula el servidor.
        long turno = ((Number) con(profesional.token()).body(json(Map.of("fechaHora", LocalDateTime.now().plusDays(71).withHour(9)
                .withMinute(20).withSecond(0).withNano(0).format(ISO)))).post("/turnos").then().statusCode(200).extract().path("id")).longValue();
        con(pacienteB.token()).post("/turnos/" + turno + "/reservar").then().statusCode(200);
        con(pacienteB.token()).post("/turnos/" + turno + "/confirmar?particular=true").then().statusCode(200);
        java.math.BigDecimal copago = new java.math.BigDecimal(String.valueOf((Object) con(pacienteB.token()).get("/turnos/" + turno).path("importeCopago")));
        Response pago = con(pacienteB.token()).header("Idempotency-Key", "sec03g-" + System.nanoTime())
                .body(json(Map.of("turnoId", turno, "numero", "4111111111111111", "vencimiento", "12/30", "cvv", "123",
                        "titular", "B", "importe", 1, "estado", "APROBADO")))
                .post("/pagos");
        assertTrue(pago.statusCode() == 201 || pago.statusCode() == 400, "pago: " + pago.statusCode() + " " + pago.asString());
        if (pago.statusCode() == 201) {
            assertEquals(0, copago.compareTo(new java.math.BigDecimal(String.valueOf((Object) pago.path("importe")))), "se cobró otro importe");
        }

        // Perfil: el paciente manda rol, obra social y copago; no cambian.
        // Pedido válido (con el email actual) para que el servidor no lo rechace por otra razón.
        String emailB = con(pacienteB.token()).get("/perfil").then().statusCode(200).extract().path("email");
        Response perfil = con(pacienteB.token()).body(json(Map.of("nombre", "Paciente B", "email", emailB, "rol", "ADMIN",
                "obraSocial", "OSDE", "copagoPorcentaje", 0))).put("/perfil");
        assertTrue(perfil.statusCode() == 200 || perfil.statusCode() == 400, "perfil: " + perfil.statusCode());
        if (perfil.statusCode() == 400) {
            assertTrue(!perfil.asString().contains("email"), "el 400 tiene que ser por los campos, no por el email: " + perfil.asString());
        }
        evidencia("SEC-03", "Campos que decide el servidor en turno, pago y perfil",
                "POST /turnos (estado, paciente, importe), POST /pagos (importe $1) y PUT /perfil (rol, obra social, copago)",
                "Se ignoran o se rechazan con 400", perfil, "turno: " + publicado.statusCode() + ", pago: " + pago.statusCode()
                        + " importe " + (pago.statusCode() == 201 ? pago.path("importe") : "-") + " (copago " + copago + ")");
        Map<String, Object> despues = con(pacienteB.token()).get("/perfil").then().statusCode(200).extract().jsonPath().getMap("$");
        assertEquals("PACIENTE", despues.get("rol"));
        assertNull(despues.get("obraSocial"), "la obra social solo se carga verificándola con el legado");
        assertEquals(403, con(pacienteB.token()).get("/admin/usuarios").statusCode(), "sigue sin permisos de administrador");
    }

    @Test
    void secFbB_intentosSimultaneos_noSuperanElLimite() throws Exception {
        String email = "sec_fbb_" + System.currentTimeMillis() + "@test.local";
        registrar("Paciente Simultaneos", email);
        String intentoFallido = json(Map.of("email", email, "password", "incorrecta"));
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(12);
        List<Integer> codigos = new java.util.ArrayList<>();
        try {
            List<java.util.concurrent.Future<Integer>> futuros = new java.util.ArrayList<>();
            for (int i = 0; i < 12; i++) {
                futuros.add(pool.submit(() -> given().contentType(ContentType.JSON).body(intentoFallido).post("/usuarios/login").statusCode()));
            }
            for (java.util.concurrent.Future<Integer> f : futuros) {
                codigos.add(f.get(30, java.util.concurrent.TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdown();
        }
        evidencia("Fuerza bruta", "12 intentos fallidos simultáneos contra la misma cuenta", "POST /usuarios/login x12 en paralelo",
                "como máximo 5 llegan a comprobar la contraseña (401); el resto 429", null, "códigos: " + codigos);
        assertTrue(codigos.stream().allMatch(c -> c == 401 || c == 429), "códigos: " + codigos);
        assertTrue(codigos.stream().filter(c -> c == 401).count() <= 5, "más de 5 intentos comprobaron la contraseña: " + codigos);
    }

    @Test
    void secFb_fuerzaBrutaEnElLogin_429ConRetryAfterAunqueLlegueLaContrasenaCorrecta() {
        String email = "sec_fb_" + System.currentTimeMillis() + "@test.local";
        registrar("Paciente Fuerza Bruta", email);
        String intentoFallido = json(Map.of("email", email, "password", "incorrecta"));
        for (int i = 1; i <= 5; i++) {
            assertEquals(401, given().contentType(ContentType.JSON).body(intentoFallido).post("/usuarios/login").statusCode(),
                    "el intento fallido " + i + " todavía responde 401");
        }
        // Sexto intento, ahora con la contraseña correcta: la cuenta ya está frenada.
        Response r = given().contentType(ContentType.JSON).body(json(Map.of("email", email, "password", "Prueba1234")))
                .post("/usuarios/login");
        evidencia("Fuerza bruta", "6.º intento tras 5 fallidos, con la contraseña correcta", "POST /usuarios/login",
                "429 con Retry-After, sin token", r);
        assertEquals(429, r.statusCode());
        assertNotNull(r.header("Retry-After"), "falta Retry-After");
        assertTrue(r.contentType().startsWith("application/problem+json"));
        assertNull(r.path("token"), "no se entrega un token");

        // Otra cuenta no queda afectada.
        Response otra = given().contentType(ContentType.JSON).body(json(Map.of("email", requerida("admin.email"), "password", requerida("admin.password"))))
                .post("/usuarios/login");
        assertEquals(200, otra.statusCode());
    }

    // ------------------------------------------------------------------ Inyección SQL y XSS
    // Los cuerpos van con body(Map): REST Assured los serializa a JSON escapando las comillas.

    private static final String SQL = "x' OR '1'='1'; DROP TABLE usuarios; --";
    private static final String XSS = "<script>alert('xss')</script><img src=x onerror=alert(1)>";

    @Test
    void secInjA_inyeccionSqlEnElLogin_401SinEntrar() {
        for (String payload : List.of("' OR '1'='1' --", "admin@mediconecta.com' --", "\" OR \"\"=\"", SQL)) {
            Response r = given().contentType(ContentType.JSON).body(Map.of("email", payload, "password", payload)).post("/usuarios/login");
            evidencia("Inyección", "SQL en el login", "POST /usuarios/login email=" + payload, "401 sin token (ni 200 ni 500)", r);
            assertEquals(401, r.statusCode(), "payload: " + payload);
            assertNull(r.path("token"));
        }
    }

    @Test
    void secInjB_sqlYXssEnElRegistroSeGuardanComoTextoYLaBaseSigueIntacta() {
        String sufijo = String.valueOf(System.nanoTime());
        for (String nombre : List.of("Robert'); DROP TABLE usuarios;--", "<img src=x onerror=alert(1)>")) {
            Response alta = given().contentType(ContentType.JSON)
                    .body(Map.of("nombre", nombre, "email", "sec_inj_" + sufijo + nombre.length() + "@test.local", "password", "Prueba1234"))
                    .post("/usuarios");
            evidencia("Inyección", "SQL/XSS en el nombre del registro", "POST /usuarios nombre=" + nombre, "200 y el nombre guardado tal cual", alta);
            assertEquals(200, alta.statusCode(), alta.asString());
            Response perfil = con(alta.path("token")).get("/perfil");
            assertEquals(nombre, perfil.path("nombre"), "se devuelve como dato, sin interpretarlo");
            assertTrue(perfil.contentType().startsWith("application/json"));
        }
        // La tabla de usuarios sigue existiendo y respondiendo.
        assertEquals(200, con(tokenAdmin).get("/admin/usuarios").statusCode());
    }

    @Test
    void secInjC_sqlYXssEnUnDiagnosticoQuedanComoDato() {
        String texto = "DIAG " + System.nanoTime() + " " + SQL + " " + XSS;
        con(profesional.token()).body(Map.of("descripcion", texto))
                .post("/historia-clinica/" + pacienteA.id() + "/diagnosticos").then().statusCode(204);
        Response historia = con(profesional.token()).get("/historia-clinica/" + pacienteA.id());
        evidencia("Inyección", "SQL/XSS en la descripción de un diagnóstico", "POST /historia-clinica/{A}/diagnosticos",
                "204 y el texto devuelto igual, como JSON", historia);
        assertTrue(historia.contentType().startsWith("application/json"));
        List<String> descripciones = historia.jsonPath().getList("diagnosticos.descripcion");
        assertTrue(descripciones.contains(texto), "el texto vuelve exactamente igual: " + descripciones);
    }

    // ------------------------------------------------------------------ helpers

    private RequestSpecification con(String token) {
        return given().contentType(ContentType.JSON).header("Authorization", "Bearer " + token);
    }

    private Response login(String email, String password) {
        return given().contentType(ContentType.JSON).body(json(Map.of("email", email, "password", password)))
                .post("/usuarios/login").then().statusCode(200).extract().response();
    }

    private Usuario registrar(String nombre, String email) {
        Response r = given().contentType(ContentType.JSON).body(json(Map.of("nombre", nombre, "email", email, "password", "Prueba1234")))
                .post("/usuarios").then().statusCode(200).extract().response();
        return new Usuario(((Number) r.path("id")).longValue(), r.path("token"));
    }

    private int turnosDelProfesional() {
        return con(profesional.token()).get("/turnos/profesional/" + profesional.id()).then().statusCode(200)
                .extract().jsonPath().getList("$").size();
    }

    private static final java.util.Set<String> CAMPOS_DE_ERROR = java.util.Set.of("type", "title", "status", "detail", "error");

    private boolean activo(long usuarioId) {
        List<Map<String, Object>> usuarios = con(tokenAdmin).get("/admin/usuarios").then().statusCode(200).extract().jsonPath().getList("$");
        return usuarios.stream().filter(u -> ((Number) u.get("id")).longValue() == usuarioId)
                .map(u -> (Boolean) u.get("activo")).findFirst().orElseThrow();
    }

    private void assertSinDatos(Response r) {
        // Un error solo trae los campos de Problem Details (RFC 9457) y el mensaje: ningun dato del recurso.
        Map<String, Object> cuerpo = r.jsonPath().getMap("$");
        assertTrue(CAMPOS_DE_ERROR.containsAll(cuerpo.keySet()), "La respuesta trae algo mas que el error: " + cuerpo.keySet());
        assertEquals(r.statusCode(), ((Number) cuerpo.get("status")).intValue());
        assertNotNull(cuerpo.get("error"));
    }

    private static Map<String, Object> payload(String token) {
        String json = new String(Base64.getUrlDecoder().decode(token.split("\\.")[1]), StandardCharsets.UTF_8);
        return new io.restassured.path.json.JsonPath(json).getMap("$");
    }

    private static String firmar(String secreto, Map<String, Object> claims) {
        String contenido = b64("{\"alg\":\"HS256\",\"typ\":\"JWT\"}") + "." + b64(json(claims));
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secreto.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return contenido + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(contenido.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String json(Map<String, ?> m) {
        StringBuilder sb = new StringBuilder("{");
        m.forEach((k, v) -> sb.append(sb.length() > 1 ? "," : "").append('"').append(k).append("\":")
                .append(v instanceof String ? "\"" + v + "\"" : String.valueOf(v)));
        return sb.append('}').toString();
    }

    private static String b64(String s) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String requerida(String propiedad) {
        String v = System.getProperty(propiedad);
        if (v == null || v.isBlank()) {
            throw new IllegalStateException("Falta -D" + propiedad);
        }
        return v;
    }

    private static String leerDesde(Path archivo, long desde) throws IOException {
        try (RandomAccessFile f = new RandomAccessFile(archivo.toFile(), "r")) {
            f.seek(desde);
            byte[] b = new byte[(int) (f.length() - desde)];
            f.readFully(b);
            return new String(b, StandardCharsets.UTF_8);
        }
    }

    /** Una fila de evidencia. Nunca escribe tokens: solo codigo HTTP y cuerpo (que no debe traer datos). */
    private static void evidencia(String id, String caso, String request, String esperado, Response r, String... extra) {
        String obtenido = r == null ? "" : r.statusCode() + " " + r.asString().replace("|", "/").replace("\n", " ");
        if (extra.length > 0) {
            obtenido = (obtenido.isEmpty() ? "" : obtenido + "; ") + String.join("; ", extra);
        }
        String fila = "| " + id + " | " + caso + " | `" + request + "` | " + esperado + " | " + obtenido + " |\n";
        try {
            Files.writeString(EVIDENCIA, fila, StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
