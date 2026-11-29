import { APIRequestContext, expect, Page, test } from "@playwright/test";
import {
  abrirConSesion, ADMIN_EMAIL, ADMIN_PASSWORD, API, emailUnico, enHoras, ingresarPorUI, irA, login, nuevoPaciente,
  nuevoProfesional, publicarHorario, Sesion, toast, turnoConfirmado, ZONA,
} from "./datos";

/**
 * Verificación en pantalla de los criterios de aceptación cuya regla ya probaban las pruebas
 * unitarias o de API, pero no lo que ve el usuario (casos CP de Jira que estaban «pendientes de
 * validación integral»). El id de cada prueba es el del caso en Jira.
 */

const auth = (s: { token: string }) => ({ Authorization: "Bearer " + s.token });

async function cobertura(request: APIRequestContext, pac: Sesion, obraSocial: string, numeroAfiliado: string) {
  const r = await request.put(API + "/cobertura", { data: { obraSocial, numeroAfiliado }, headers: auth(pac) });
  expect(r.ok(), await r.text()).toBeTruthy();
}

/** Turno reservado y confirmado con la obra social del paciente (no como particular). */
async function turnoConObraSocial(request: APIRequestContext, prof: Sesion, pac: Sesion, horas: number) {
  const t = await publicarHorario(request, prof, horas);
  expect((await request.post(`${API}/turnos/${t.id}/reservar`, { headers: auth(pac) })).ok()).toBeTruthy();
  const c = await request.post(`${API}/turnos/${t.id}/confirmar`, { headers: auth(pac) });
  expect(c.ok(), await c.text()).toBeTruthy();
  return t;
}

async function notificaciones(request: APIRequestContext, s: Sesion): Promise<{ titulo: string; mensaje: string }[]> {
  const r = await request.get(API + "/notificaciones", { headers: auth(s) });
  expect(r.ok()).toBeTruthy();
  return r.json();
}

/** Espera a que al usuario le llegue un aviso (los avisos se crean de forma asincrónica, por JMS). */
async function esperarAviso(request: APIRequestContext, s: Sesion, titulo: string, contiene = "") {
  await expect
    .poll(async () => (await notificaciones(request, s)).filter((n) => n.titulo === titulo && n.mensaje.includes(contiene)).length, { timeout: 20_000 })
    .toBeGreaterThan(0);
}

/** "2026-12-01T10:07:00" → "2026-12-01T10:07", el formato del input datetime-local. */
const paraInput = (fechaHora: string) => fechaHora.slice(0, 16);

/** Día de la clínica (AAAA-MM-DD) a "horas" horas de ahora. */
function diaEnHoras(horas: number) {
  return new Date(Date.now() + horas * 3_600_000).toLocaleDateString("sv-SE", { timeZone: ZONA });
}

async function reservarEnAgendar(page: Page, profId: number) {
  await irA(page, "Agendar turno");
  await page.getByLabel("Profesional").selectOption(String(profId));
  await page.locator("#agDispLista").getByRole("button", { name: "Reservar" }).first().click();
  await expect(page.locator("#agCardHold")).toBeVisible();
}

test.describe("HU-01 Registro e ingreso", () => {
  test("CP-01.03 no se puede registrar dos veces el mismo email", async ({ page, request }) => {
    const pac = await nuevoPaciente(request);
    await page.goto("/");
    await page.locator("#tabRegistro").click();
    await page.locator("#regNombre").fill("Otra Persona");
    await page.locator("#regEmail").fill(pac.email);
    await page.locator("#regPass").fill("clave1234");
    await page.locator("#btnRegistro").click();

    await expect(toast(page, "err", "El correo ya está registrado")).toBeVisible();
    await expect(page.locator("#navPrincipal")).toBeHidden();
  });

  test("CP-01.04 con la sesión vencida la app vuelve al ingreso con un aviso", async ({ page, request }) => {
    const pac = await nuevoPaciente(request);
    const u = await login(request, pac.email, pac.password);
    // Un token que el servidor ya no acepta (como uno vencido): responde 401 igual que con el
    // vencimiento real, que prueba SeguridadApiTest.sec02b con la clave del servidor.
    const vencido = { ...u, token: u.token.slice(0, -4) + (u.token.endsWith("AAAA") ? "BBBB" : "AAAA") };
    await page.addInitScript((v) => window.localStorage.setItem("mc_user", v), JSON.stringify(vencido));
    await page.goto("/mis-citas");

    await expect(toast(page, "err", "Tu sesión venció o no es válida. Volvé a iniciar sesión.")).toBeVisible();
    await expect(page.locator("#login")).toHaveClass(/activa/);
  });
});

test.describe("HU-02 Alta de profesionales", () => {
  test("CP-02.02 un paciente no puede crear profesionales (403)", async ({ request }) => {
    const pac = await nuevoPaciente(request);
    const r = await request.post(API + "/admin/profesionales", {
      data: { nombre: "Dr. Trucho", email: emailUnico("trucho"), passwordTemporal: "temp1234" },
      headers: auth(pac),
    });
    expect(r.status()).toBe(403);
  });

  test("CP-02.03 un profesional desactivado no puede ingresar", async ({ page, request }) => {
    const prof = await nuevoProfesional(request, "Dr. Desactivado E2E");
    const admin = await login(request, ADMIN_EMAIL, ADMIN_PASSWORD);
    const r = await request.post(`${API}/admin/usuarios/${prof.id}/activo`, { data: { activo: false }, headers: auth(admin) });
    expect(r.ok(), await r.text()).toBeTruthy();

    await ingresarPorUI(page, prof.email, prof.password);

    await expect(toast(page, "err", "Tu cuenta está desactivada. Contactá al administrador.")).toBeVisible();
    await expect(page.locator("#navPrincipal")).toBeHidden();
  });
});

test.describe("HU-03 Publicar disponibilidad", () => {
  test("CP-03.02 no se puede publicar un horario en el pasado", async ({ page, request }) => {
    const prof = await nuevoProfesional(request);
    await abrirConSesion(page, request, prof);
    await irA(page, "Mi Agenda");

    await page.locator("#agnFecha").fill(paraInput(enHoras(-24)));
    await page.locator("#btnPublicar").click();

    await expect(toast(page, "err", "Elegí una fecha y hora futuras")).toBeVisible();
    await expect(page.locator("#miAgendaLista .fila")).toHaveCount(0);
  });

  test("CP-03.03 no se pueden publicar dos horarios a la misma hora", async ({ page, request }) => {
    const prof = await nuevoProfesional(request);
    const t = await publicarHorario(request, prof, 80);
    await abrirConSesion(page, request, prof);
    await irA(page, "Mi Agenda");

    await page.locator("#agnFecha").fill(paraInput(t.fechaHora));
    await page.locator("#btnPublicar").click();

    await expect(toast(page, "err", "Ya tenés un turno publicado en ese horario")).toBeVisible();
    await expect(page.locator("#miAgendaLista .fila")).toHaveCount(1);
  });
});

test.describe("HU-04 Agendar y confirmar", () => {
  test("CP-04.01 el filtro por fecha muestra los horarios desde ese día", async ({ page, request }) => {
    const prof = await nuevoProfesional(request, "Dra. Fecha " + Date.now(), "Dermatología");
    await publicarHorario(request, prof, 100, "VIRTUAL");
    await publicarHorario(request, prof, 200, "VIRTUAL");
    await publicarHorario(request, prof, 201, "PRESENCIAL");
    const pac = await nuevoPaciente(request);
    await abrirConSesion(page, request, pac);

    await irA(page, "Agendar turno");
    await page.locator("#agEspecialidad").selectOption("Dermatología");
    await page.locator("#agModalidad").selectOption("VIRTUAL");
    await page.getByLabel("Profesional").selectOption(String(prof.id));
    const lista = page.locator("#agDispLista");
    await expect(lista.getByRole("button", { name: "Reservar" })).toHaveCount(2);

    await page.locator("#agDesde").fill(diaEnHoras(150));
    await expect(lista.getByRole("button", { name: "Reservar" })).toHaveCount(1);
    await expect(lista).toContainText("Teleconsulta");
  });

  test("CP-04.03 a los 5 minutos la reserva vence y ya no se puede confirmar", async ({ page, request }) => {
    const prof = await nuevoProfesional(request);
    await publicarHorario(request, prof, 90);
    const pac = await nuevoPaciente(request);
    // Reloj simulado del navegador para no esperar 5 minutos reales. Que el servidor libere el
    // horario vencido lo prueban TurnoServiceTest.holdVencidoLiberaElHorario y
    // EstadoDelTurnoTest.unaReservaVencidaSePuedeVolverAReservar.
    await page.clock.install();
    await abrirConSesion(page, request, pac);
    await reservarEnAgendar(page, prof.id);
    await expect(page.locator("#btnConfirmar")).toBeEnabled();

    await page.clock.fastForward("05:01");

    await expect(page.locator("#btnConfirmar")).toBeDisabled();
  });

  test("CP-04.04 al confirmar con la obra social veo la autorización y el copago del 30 %", async ({ page, request }) => {
    const prof = await nuevoProfesional(request);
    await publicarHorario(request, prof, 110);
    const pac = await nuevoPaciente(request);
    await cobertura(request, pac, "OSDE", "12345678");
    await abrirConSesion(page, request, pac);

    await reservarEnAgendar(page, prof.id);
    await page.locator("#btnConfirmar").click();

    const card = page.locator("#confirmCard");
    await expect(page.locator("#confirmacion")).toHaveClass(/activa/);
    await expect(card).toContainText("OSDE");
    await expect(card).toContainText("Autorización");
    await expect(card).toContainText("Copago a tu cargo");
    await expect(card).toContainText("6.000"); // 30 % de la consulta de 20.000
  });
});

test.describe("HU-05 Cancelar un turno", () => {
  test("CP-05.01 cancelo con más de 24 horas y al profesional le llega el aviso", async ({ page, request }) => {
    const prof = await nuevoProfesional(request, "Dr. Cancelable E2E");
    const pac = await nuevoPaciente(request);
    await turnoConfirmado(request, prof, pac, 72);
    await abrirConSesion(page, request, pac);

    await irA(page, "Mis Citas");
    const fila = page.locator("#misCitasLista .fila").filter({ hasText: "Dr. Cancelable E2E" });
    page.once("dialog", (d) => d.accept());
    await fila.getByRole("button", { name: "Cancelar" }).click();

    await expect(fila.locator(".badge")).toHaveText("CANCELADO");
    await esperarAviso(request, prof, "Turno cancelado");
  });

  test("D-25 el profesional cancela un turno pagado aunque falten menos de 24 horas y al paciente se le devuelve", async ({ page, request }) => {
    const prof = await nuevoProfesional(request, "Dr. Imprevisto E2E");
    const pac = await nuevoPaciente(request, "Paciente Imprevisto");
    const t = await turnoConfirmado(request, prof, pac, 5);
    const pago = await request.post(`${API}/pagos`, {
      data: { turnoId: t.id, numero: "4111111111111111", vencimiento: "12/30", cvv: "123", titular: "PACIENTE" },
      headers: { ...auth(pac), "Idempotency-Key": "d25-" + t.id },
    });
    expect(pago.status(), await pago.text()).toBe(201);
    await abrirConSesion(page, request, prof);
    await irA(page, "Mi Agenda");

    const fila = page.locator("#miAgendaLista .fila").filter({ hasText: "Paciente Imprevisto" });
    page.once("dialog", (d) => d.accept());
    await fila.getByRole("button", { name: "Cancelar" }).click();

    await expect(toast(page, "ok", "Turno cancelado")).toBeVisible();
    await expect(fila.locator(".badge")).toHaveText("CANCELADO");
    await esperarAviso(request, pac, "Turno cancelado");
    await esperarAviso(request, pac, "Te devolvimos el pago");
    const pagos = await (await request.get(`${API}/pagos/turno/${t.id}`, { headers: auth(pac) })).json();
    expect(pagos.map((p: { estado: string }) => p.estado)).toEqual(["REEMBOLSADO"]);
  });

  test("CP-05.03 no puedo cancelar el turno de otro paciente (404) y el turno queda igual", async ({ request }) => {
    const prof = await nuevoProfesional(request);
    const duenio = await nuevoPaciente(request);
    const otro = await nuevoPaciente(request);
    const t = await turnoConfirmado(request, prof, duenio, 75);

    const r = await request.delete(`${API}/turnos/${t.id}`, { headers: auth(otro) });
    expect(r.status()).toBe(404);
    const turno = await (await request.get(`${API}/turnos/${t.id}`, { headers: auth(duenio) })).json();
    expect(turno.estado).toBe("CONFIRMADO");
  });
});

test.describe("HU-06 Cobertura", () => {
  test("CP-06.01 el perfil muestra el plan y el porcentaje de copago", async ({ page, request }) => {
    const pac = await nuevoPaciente(request);
    await abrirConSesion(page, request, pac);
    await irA(page, "Mi Perfil");

    await page.locator("#cobObraSocial").selectOption("OSDE");
    await page.locator("#cobAfiliado").fill("12345678");
    await page.locator("#btnCobertura").click();

    await expect(toast(page, "ok", "Cobertura verificada")).toBeVisible();
    await expect(page.locator("#cobActual")).toContainText("12345678");
    await expect(page.locator("#cobActual")).toContainText("OSDE 210");
    await expect(page.locator("#cobActual")).toContainText("30%");
  });

  test("CP-06.03 quito la cobertura y el próximo turno es particular", async ({ page, request }) => {
    const prof = await nuevoProfesional(request);
    await publicarHorario(request, prof, 115);
    const pac = await nuevoPaciente(request);
    await cobertura(request, pac, "OSDE", "12345678");
    await abrirConSesion(page, request, pac);
    await irA(page, "Mi Perfil");

    page.once("dialog", (d) => d.accept());
    await page.getByRole("button", { name: /^Quitar/ }).click();
    await expect(page.locator("#cobActual")).toContainText("No cargaste obra social");

    await reservarEnAgendar(page, prof.id);
    await page.locator("#btnConfirmar").click();
    await expect(page.locator("#confirmCard")).toContainText("Particular");
  });
});

test.describe("HU-07 Avisos de turnos", () => {
  test("CP-07.02 el recordatorio del día anterior llega una sola vez", async ({ request }) => {
    test.slow(); // el proceso de recordatorios corre una vez por minuto
    const prof = await nuevoProfesional(request);
    const pac = await nuevoPaciente(request);
    await turnoConfirmado(request, prof, pac, 20);

    const recordatorios = async () => (await notificaciones(request, pac)).filter((n) => n.titulo === "Recordatorio de turno").length;
    await expect.poll(recordatorios, { timeout: 75_000, intervals: [5_000] }).toBe(1);
    // Pasa otra corrida del proceso y no se repite.
    await new Promise((r) => setTimeout(r, 65_000));
    expect(await recordatorios()).toBe(1);
  });
});

test.describe("HU-08 Teleconsulta", () => {
  test("CP-08.01 y CP-08.02 el turno virtual tiene su sala y el profesional entra como anfitrión", async ({ page, request }) => {
    const prof = await nuevoProfesional(request, "Dra. Virtual E2E");
    const pac = await nuevoPaciente(request, "Paciente Virtual");
    const t = await publicarHorario(request, prof, 60, "VIRTUAL");
    expect((await request.post(`${API}/turnos/${t.id}/reservar`, { headers: auth(pac) })).ok()).toBeTruthy();
    expect((await request.post(`${API}/turnos/${t.id}/confirmar?particular=true`, { headers: auth(pac) })).ok()).toBeTruthy();

    // La sala la crea un consumidor JMS: se espera a que exista (el profesional la ve siempre).
    const sala = async (s: Sesion) => {
      const r = await request.get(`${API}/turnos/${t.id}/sala`, { headers: auth(s) });
      return r.ok() ? r.json() : null;
    };
    await expect.poll(async () => (await sala(prof))?.url ?? null, { timeout: 20_000 }).not.toBeNull();
    // Sin pagar, el paciente no recibe el link (D-26).
    expect((await request.get(`${API}/turnos/${t.id}/sala`, { headers: auth(pac) })).status()).toBe(402);

    // No se abre Jitsi de verdad: cualquier pedido fuera de localhost se responde vacío.
    await page.context().route((url) => !["localhost", "127.0.0.1"].includes(url.hostname), (r) => r.fulfill({ body: "sala" }));

    await abrirConSesion(page, request, pac);
    await irA(page, "Mis Citas");
    const filaPac = page.locator("#misCitasLista .fila").filter({ hasText: "Dra. Virtual E2E" });
    await expect(filaPac).toContainText("Para entrar a la videollamada, primero pagá la consulta.");
    await expect(filaPac.getByRole("button", { name: "Unirse a la videollamada" })).toHaveCount(0);

    // Paga desde el mismo botón y recién ahí puede unirse.
    await filaPac.getByRole("button", { name: "Pagá para unirte" }).click();
    await filaPac.locator("[id^=btnPagar-]").click();
    const form = filaPac.locator(".tarjeta-form");
    await form.getByRole("button", { name: "Usar una tarjeta de prueba" }).click();
    await form.getByRole("button", { name: /^Pagar/ }).click();
    await expect(toast(page, "ok", "Pago aprobado")).toBeVisible();
    await expect(filaPac.getByRole("button", { name: "Unirse a la videollamada" })).toBeVisible();

    const delPaciente = await sala(pac);
    const delProfesional = await sala(prof);
    expect(delProfesional.rol).toBe("ANFITRION");
    expect(delProfesional.url).not.toBe(delPaciente.url);

    await page.evaluate(() => localStorage.clear());
    await abrirConSesion(page, request, prof);
    await irA(page, "Mi Agenda");
    const filaProf = page.locator("#miAgendaLista .fila").filter({ hasText: "Paciente Virtual" });
    const pestana = page.waitForEvent("popup");
    await filaProf.getByRole("button", { name: "Unirse a la videollamada" }).click();
    await expect(toast(page, "info", "Sos el anfitrión")).toBeVisible();
    const abierta = await pestana;
    await expect.poll(() => abierta.url()).toContain(delProfesional.url.split("#")[0]);
  });
});

test.describe("HU-09 Historia clínica", () => {
  test("CP-09.01 y CP-09.02 registro un diagnóstico y una receta, y veo el descuento de la obra social", async ({ page, request }) => {
    const prof = await nuevoProfesional(request);
    const pac = await nuevoPaciente(request, "Paciente Historia");
    await cobertura(request, pac, "OSDE", "12345678");
    await turnoConObraSocial(request, prof, pac, 50);
    await abrirConSesion(page, request, prof);
    await page.goto(`/pacientes/${pac.id}/historia`);

    await page.locator("#diagDesc").fill("Hipertensión arterial leve");
    await page.locator("#btnDiag").click();
    await expect(toast(page, "ok", "Diagnóstico registrado")).toBeVisible();
    await page.locator("#recMed").fill("Enalapril");
    await page.locator("#recInd").fill("1 comprimido por día");
    await page.locator("#btnRec").click();
    await expect(toast(page, "ok", "Receta registrada")).toBeVisible();

    const hoy = new Date().toLocaleDateString("es-AR", { day: "numeric", month: "long", timeZone: ZONA });
    await expect(page.locator("#histDiag .fila").filter({ hasText: "Hipertensión arterial leve" })).toContainText(hoy);
    const receta = page.locator("#histRec .fila").filter({ hasText: "Enalapril" });
    await expect(receta).toContainText(hoy);
    await expect(receta).toContainText("OSDE: 40% de descuento");
  });
});

test.describe("HU-10 Reprogramar un turno", () => {
  test("CP-10.01 reprogramo y al paciente le llega el aviso con la fecha anterior y la nueva", async ({ page, request }) => {
    const prof = await nuevoProfesional(request);
    const pac = await nuevoPaciente(request, "Paciente Repro");
    const t = await turnoConfirmado(request, prof, pac, 170);
    await abrirConSesion(page, request, prof);
    await irA(page, "Mi Agenda");

    const fila = page.locator("#miAgendaLista .fila").filter({ hasText: "Paciente Repro" });
    await fila.getByRole("button", { name: "Reprogramar" }).click();
    await page.locator(`#reproFecha-${t.id}`).fill(paraInput(enHoras(180)));
    await page.locator(`#btnRepro-${t.id}`).click();

    await expect(toast(page, "ok", "Turno reprogramado")).toBeVisible();
    await esperarAviso(request, pac, "Turno reprogramado", " al ");
    const aviso = (await notificaciones(request, pac)).find((n) => n.titulo === "Turno reprogramado")!;
    expect(aviso.mensaje).toMatch(/pasó del .+ al .+/);
  });

  test("CP-10.02 no puedo reprogramar a un horario donde ya tengo otro turno", async ({ page, request }) => {
    const prof = await nuevoProfesional(request);
    const pac = await nuevoPaciente(request, "Paciente Ocupado");
    const a = await turnoConfirmado(request, prof, pac, 175);
    const b = await turnoConfirmado(request, prof, pac, 185);
    await abrirConSesion(page, request, prof);
    await irA(page, "Mi Agenda");

    const fila = page.locator("#miAgendaLista .fila").filter({ hasText: "Paciente Ocupado" }).first();
    await fila.getByRole("button", { name: "Reprogramar" }).click();
    const id = (await page.locator("[id^=reproFecha-]").getAttribute("id"))!.split("-")[1];
    await page.locator(`#reproFecha-${id}`).fill(paraInput(Number(id) === a.id ? b.fechaHora : a.fechaHora));
    await page.locator(`#btnRepro-${id}`).click();

    await expect(toast(page, "err", "Ya tenés otro turno en ese horario")).toBeVisible();
  });

  test("CP-10.03 no puedo reprogramar un turno que el paciente está confirmando", async ({ page, request }) => {
    const prof = await nuevoProfesional(request);
    const pac = await nuevoPaciente(request, "Paciente Confirmando");
    const t = await publicarHorario(request, prof, 190);
    expect((await request.post(`${API}/turnos/${t.id}/reservar`, { headers: auth(pac) })).ok()).toBeTruthy();

    // En la pantalla no se ofrece reprogramar un turno reservado temporalmente…
    await abrirConSesion(page, request, prof);
    await irA(page, "Mi Agenda");
    await expect(page.locator("#miAgendaLista .fila")).toHaveCount(1);
    await expect(page.locator("#miAgendaLista .fila").getByRole("button", { name: "Reprogramar" })).toHaveCount(0);

    // …y si se intenta por la API, el servidor lo rechaza con el mensaje del criterio.
    const actual = await request.get(`${API}/turnos/${t.id}`, { headers: auth(prof) });
    const r = await request.put(`${API}/turnos/${t.id}/reprogramar`, {
      data: { fechaHora: enHoras(195) },
      headers: { ...auth(prof), "If-Match": actual.headers()["etag"] },
    });
    expect(r.status()).toBe(409);
    expect(await r.text()).toContain("El paciente está confirmando este turno; esperá a que lo confirme o se libere");
  });
});

test.describe("HU-12 Pagar el turno online", () => {
  test("CP-12.01 el detalle muestra el valor, lo que cubre la obra social y el copago", async ({ page, request }) => {
    const prof = await nuevoProfesional(request, "Dra. Detalle E2E");
    const pac = await nuevoPaciente(request);
    await cobertura(request, pac, "OSDE", "12345678");
    await turnoConObraSocial(request, prof, pac, 125);
    await abrirConSesion(page, request, pac);

    await irA(page, "Mis Citas");
    const fila = page.locator("#misCitasLista .fila").filter({ hasText: "Dra. Detalle E2E" });
    await expect(fila.locator(".pill-pendiente")).toContainText("A pagar");
    await fila.getByRole("button", { name: "Ver detalle" }).click();
    const detalle = fila.locator(".detalle-cita");
    await expect(detalle).toContainText(/Valor de la consulta\s*\$\s?20\.000/);
    await expect(detalle).toContainText(/Cubre tu obra social\s*\$\s?14\.000/);
    await expect(detalle).toContainText(/Copago a tu cargo\s*\$\s?6\.000/);
  });

  test("CP-12.02 al pagar con una tarjeta aprobada llega el aviso de pago acreditado", async ({ page, request }) => {
    const prof = await nuevoProfesional(request, "Dra. Acreditado E2E");
    const pac = await nuevoPaciente(request);
    await turnoConfirmado(request, prof, pac, 127);
    await abrirConSesion(page, request, pac);

    await irA(page, "Mis Citas");
    const fila = page.locator("#misCitasLista .fila").filter({ hasText: "Dra. Acreditado E2E" });
    await fila.getByRole("button", { name: "Ver detalle" }).click();
    await fila.locator("[id^=btnPagar-]").click();
    const form = fila.locator(".tarjeta-form");
    await form.getByRole("button", { name: "Usar una tarjeta de prueba" }).click();
    await form.getByRole("button", { name: /^Pagar/ }).click();

    await expect(toast(page, "ok", "Pago aprobado con Visa terminada en 1111")).toBeVisible();
    await expect(fila.locator(".pill-ok")).toHaveText("Pagado");
    await esperarAviso(request, pac, "Pago acreditado");
  });

  test("CP-12.03 el profesional ve el importe a cobrar del turno sin pagar", async ({ page, request }) => {
    const prof = await nuevoProfesional(request);
    const pac = await nuevoPaciente(request, "Paciente Importe");
    await turnoConfirmado(request, prof, pac, 135);
    await abrirConSesion(page, request, prof);
    await irA(page, "Mi Agenda");

    const fila = page.locator("#miAgendaLista .fila").filter({ hasText: "Paciente Importe" });
    await expect(fila.locator(".pill-pendiente")).toContainText(/Cobrar en el consultorio\s*\$\s?20\.000/);
  });

  test("CP-12.06 una tarjeta mal escrita se marca antes de enviarla a la pasarela", async ({ page, request }) => {
    const prof = await nuevoProfesional(request, "Dra. Tarjeta E2E");
    const pac = await nuevoPaciente(request);
    await turnoConfirmado(request, prof, pac, 128);
    await abrirConSesion(page, request, pac);
    const pagos: string[] = [];
    page.on("request", (r) => r.url().includes("/pagos") && r.method() === "POST" && pagos.push(r.url()));

    await irA(page, "Mis Citas");
    const fila = page.locator("#misCitasLista .fila").filter({ hasText: "Dra. Tarjeta E2E" });
    await fila.getByRole("button", { name: "Ver detalle" }).click();
    await fila.locator("[id^=btnPagar-]").click();
    const form = fila.locator(".tarjeta-form");
    const pagar = form.getByRole("button", { name: /^Pagar/ });
    await form.getByLabel(/Titular/).fill("PACIENTE");

    await form.getByLabel("Número de tarjeta").fill("4111111111111112"); // dígito verificador mal
    await form.getByLabel("Vencimiento").fill("12/30");
    await form.getByLabel("Código de seguridad").fill("123");
    await pagar.click();
    await expect(form).toContainText("El número de tarjeta no es válido");

    await form.getByLabel("Número de tarjeta").fill("4111111111111111");
    await form.getByLabel("Vencimiento").fill("01/20");
    await pagar.click();
    await expect(form).toContainText("La tarjeta está vencida");

    await form.getByLabel("Vencimiento").fill("12/30");
    await form.getByLabel("Código de seguridad").fill("12");
    await pagar.click();
    await expect(form).toContainText("El código de seguridad tiene 3 dígitos");

    expect(pagos).toHaveLength(0);
  });
});

test.describe("HU-13 Mi perfil", () => {
  test("CP-13.01 cambio mi nombre y se ve en la barra superior", async ({ page, request }) => {
    const pac = await nuevoPaciente(request, "Nombre Viejo");
    await abrirConSesion(page, request, pac);
    await irA(page, "Mi Perfil");

    await page.locator("#perfNombre").fill("Nombre Nuevo");
    await page.locator("#btnGuardarPerfil").click();

    await expect(toast(page, "ok", "Datos actualizados")).toBeVisible();
    await expect(page.locator(".header-user")).toHaveText("Nombre Nuevo");
  });

  test("CP-13.02 cambiar el email pide la contraseña actual y no acepta uno ocupado", async ({ page, request }) => {
    const pac = await nuevoPaciente(request);
    const otro = await nuevoPaciente(request);
    await abrirConSesion(page, request, pac);
    await irA(page, "Mi Perfil");

    await page.locator("#perfEmail").fill(emailUnico("nuevo"));
    await page.locator("#btnGuardarPerfil").click();
    await expect(toast(page, "err", "Para cambiar el email ingresá tu contraseña actual")).toBeVisible();

    await page.locator("#perfEmail").fill(otro.email);
    await page.locator("#perfPassActual").fill(pac.password);
    await page.locator("#btnGuardarPerfil").click();
    await expect(toast(page, "err", "Ya existe una cuenta con ese email")).toBeVisible();
  });

  test("CP-13.03 el profesional elige su especialidad y los pacientes lo encuentran", async ({ page, request }) => {
    const prof = await nuevoProfesional(request, "Dr. Especialidad " + Date.now());
    await abrirConSesion(page, request, prof);
    await irA(page, "Mi Perfil");
    await page.locator("#perfEspecialidad").selectOption("Cardiología");
    await page.locator("#btnGuardarPerfil").click();
    await expect(toast(page, "ok", "Datos actualizados")).toBeVisible();

    const pac = await nuevoPaciente(request);
    await page.evaluate(() => localStorage.clear());
    await abrirConSesion(page, request, pac);
    await irA(page, "Agendar turno");
    await page.locator("#agEspecialidad").selectOption("Cardiología");
    await expect(page.getByLabel("Profesional").locator(`option[value="${prof.id}"]`)).toHaveCount(1);
  });

  test("CP-13.04 mi perfil no muestra mi número de usuario interno", async ({ page, request }) => {
    const prof = await nuevoProfesional(request);
    await abrirConSesion(page, request, prof);
    await irA(page, "Mi Perfil");
    await expect(page.locator("#cardCuenta")).toBeVisible();

    const texto = await page.locator("#perfil").innerText();
    expect(texto).not.toMatch(new RegExp(`(^|\\D)${prof.id}(\\D|$)`));
  });

  test("CP-13.05 y CP-13.06 pedir recuperar la contraseña avisa al administrador sin revelar si la cuenta existe", async ({ page, request }) => {
    const pac = await nuevoPaciente(request, "Paciente Olvidadizo " + Date.now());
    const pedir = async (email: string) => {
      await page.goto("/");
      await page.getByText("¿Olvidaste tu contraseña?").click();
      await page.locator("#recEmail").fill(email);
      await page.locator("#btnRecuperar").click();
      const respuesta = page.locator("#login [role=status]").last();
      await expect(respuesta).toBeVisible();
      return respuesta.innerText();
    };
    const existente = await pedir(pac.email);
    const inexistente = await pedir(emailUnico("nadie"));
    expect(inexistente).toBe(existente);

    const admin = { ...(await login(request, ADMIN_EMAIL, ADMIN_PASSWORD)), password: ADMIN_PASSWORD };
    await esperarAviso(request, admin, "Pedido de recuperación de contraseña", pac.nombre);
    await abrirConSesion(page, request, admin);
    await irA(page, "Administración");
    const fila = page.locator("#adminUsuarios .fila").filter({ hasText: pac.nombre });
    await expect(fila).toContainText("Pidió recuperar su contraseña.");
    page.once("dialog", (d) => d.accept());
    await fila.getByRole("button", { name: "Resetear contraseña" }).click();
    await expect(fila).toContainText("Contraseña temporal para");
  });
});

test.describe("HU-14 Cartilla de obras sociales", () => {
  test("CP-14.01 el paciente ve las obras sociales que atiende el profesional", async ({ page, request }) => {
    const prof = await nuevoProfesional(request, "Dra. Convenio " + Date.now());
    const r = await request.put(API + "/perfil/cartilla", { data: { todas: false, obrasSociales: ["OSDE", "PAMI"] }, headers: auth(prof) });
    expect(r.ok(), await r.text()).toBeTruthy();
    await publicarHorario(request, prof, 140);
    const pac = await nuevoPaciente(request);
    await abrirConSesion(page, request, pac);

    await irA(page, "Agendar turno");
    await page.getByLabel("Profesional").selectOption(String(prof.id));
    await expect(page.locator("#agCartilla")).toContainText("OSDE");
    await expect(page.locator("#agCartilla")).toContainText("PAMI");
  });

  test("CP-14.02 un profesional recién dado de alta atiende la obra social del paciente", async ({ page, request }) => {
    const prof = await nuevoProfesional(request, "Dr. Recien " + Date.now());
    await publicarHorario(request, prof, 145);
    const pac = await nuevoPaciente(request);
    await cobertura(request, pac, "GALENO", "33334444");
    await abrirConSesion(page, request, pac);

    await irA(page, "Agendar turno");
    await page.getByLabel("Profesional").selectOption(String(prof.id));
    await expect(page.locator("#agCartilla .pill-ok")).toContainText("Atiende");
  });
});
