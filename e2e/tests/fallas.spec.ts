import { execFileSync } from "node:child_process";
import path from "node:path";
import { APIRequestContext, expect, test } from "@playwright/test";
import { abrirConSesion, API, irA, nuevoPaciente, nuevoProfesional, publicarHorario, Sesion, toast, turnoConfirmado } from "./datos";

/**
 * Lo que ve el usuario cuando falla un sistema externo. Cada prueba prende una falla en el
 * servidor (propiedad de sistema de WildFly, con jboss-cli) y la apaga al terminar. Como la
 * falla afecta a todo el sistema, este archivo corre en su propio proyecto de Playwright,
 * después de las demás pruebas y de a una (ver playwright.config.ts).
 */
test.describe.configure({ mode: "serial" });

const COMPOSE = path.resolve(__dirname, "../../docker-compose.yml");

function cli(comando: string) {
  return execFileSync("docker", ["compose", "-f", COMPOSE, "exec", "-T", "app", "/opt/jboss/wildfly/bin/jboss-cli.sh", "--connect", "--command=" + comando], {
    encoding: "utf8",
    stdio: ["ignore", "pipe", "pipe"],
  });
}
function quitar(propiedad: string) {
  try {
    cli(`/system-property=${propiedad}:remove`);
  } catch {
    // No estaba puesta.
  }
}
/** Prende la falla mientras corre la función y la apaga siempre al final. */
async function conFalla(propiedad: string, valor: string, fn: () => Promise<void>) {
  quitar(propiedad);
  cli(`/system-property=${propiedad}:add(value=${valor})`);
  try {
    await fn();
  } finally {
    quitar(propiedad);
  }
}

const auth = (s: { token: string }) => ({ Authorization: "Bearer " + s.token });
async function estado(request: APIRequestContext, s: Sesion, turnoId: number) {
  return (await (await request.get(`${API}/turnos/${turnoId}`, { headers: auth(s) })).json()).estado;
}

test("CP-04.06 y CP-06.04 si el sistema de obras sociales no responde, a los 5 s se avisa y no cambia nada", async ({ page, request }) => {
  const prof = await nuevoProfesional(request);
  const t = await publicarHorario(request, prof, 210);
  const pac = await nuevoPaciente(request);
  const c = await request.put(API + "/cobertura", { data: { obraSocial: "SWISS", numeroAfiliado: "22223333" }, headers: auth(pac) });
  expect(c.ok(), await c.text()).toBeTruthy();
  const otro = await nuevoPaciente(request);

  // La lista de obras sociales se carga antes de que el legado empiece a tardar.
  await abrirConSesion(page, request, otro);
  await irA(page, "Mi Perfil");
  await expect(page.locator("#cobObraSocial option[value=OSDE]")).toHaveCount(1);

  await conFalla("obrassociales.mock.demoraMs", "7000", async () => {
    // CP-06.04: cargar la cobertura.
    await page.locator("#cobObraSocial").selectOption("OSDE");
    await page.locator("#cobAfiliado").fill("12345678");
    await page.locator("#btnCobertura").click();
    await expect(toast(page, "err", "El sistema de la obra social no responde (consultarCobertura)")).toBeVisible({ timeout: 8_000 });
    await expect(page.locator("#cobActual")).toContainText("No cargaste obra social");

    // CP-04.06: confirmar un turno con la obra social.
    await page.evaluate(() => localStorage.clear());
    await abrirConSesion(page, request, pac);
    await irA(page, "Agendar turno");
    await page.getByLabel("Profesional").selectOption(String(prof.id));
    await page.locator("#agDispLista").getByRole("button", { name: "Reservar" }).first().click();
    const inicio = Date.now();
    await page.locator("#btnConfirmar").click();
    await expect(page.locator("#agHoldContenido")).toContainText(
      "El sistema de SWISS no responde. Probá de nuevo en unos minutos o confirmá como particular.", { timeout: 8_000 });
    expect(Date.now() - inicio).toBeLessThan(6_000); // 5 s de timeout más el viaje de ida y vuelta
    await expect(page.locator("#agHoldContenido")).toContainText("La reserva vence en");
    expect(await estado(request, pac, t.id)).toBe("RESERVADO_TEMPORAL");
  });
});

test("CP-12.08 con la pasarela caída no se cobra y el turno sigue a pagar", async ({ page, request }) => {
  const prof = await nuevoProfesional(request, "Dra. Pasarela Caida");
  const pac = await nuevoPaciente(request);
  const t = await turnoConfirmado(request, prof, pac, 220);
  await abrirConSesion(page, request, pac);
  await irA(page, "Mis Citas");
  const fila = page.locator("#misCitasLista .fila").filter({ hasText: "Dra. Pasarela Caida" });
  await fila.getByRole("button", { name: "Ver detalle" }).click();
  await fila.locator("[id^=btnPagar-]").click();
  const form = fila.locator(".tarjeta-form");
  await form.getByRole("button", { name: "Usar una tarjeta de prueba" }).click();

  await conFalla("pagos.mock.fallar", "true", async () => {
    await form.getByRole("button", { name: /^Pagar/ }).click();
    await expect(page.getByText("El servicio de pagos no está disponible. Probá de nuevo en unos minutos o pagá en el consultorio.").first()).toBeVisible();
  });
  await expect(fila.locator(".pill-pendiente")).toContainText("A pagar");
  expect(await estado(request, pac, t.id)).toBe("CONFIRMADO");
});

test("CP-08.04 si la plataforma de videollamadas falla, el turno queda confirmado y la sala se crea en el reintento", async ({ page, request }) => {
  const prof = await nuevoProfesional(request, "Dra. Reintento Sala");
  const pac = await nuevoPaciente(request);
  const t = await publicarHorario(request, prof, 230, "VIRTUAL");
  expect((await request.post(`${API}/turnos/${t.id}/reservar`, { headers: auth(pac) })).ok()).toBeTruthy();

  await conFalla("videollamadas.mock.fallarPedidos", "2", async () => {
    const r = await request.post(`${API}/turnos/${t.id}/confirmar?particular=true`, { headers: auth(pac) });
    expect(r.ok(), await r.text()).toBeTruthy();
    // La cola reintenta (3 intentos, cada 2 s): al tercero la sala existe. Se consulta como
    // profesional: el paciente recibe el link recién cuando paga la consulta (D-26).
    await expect
      .poll(async () => (await request.get(`${API}/turnos/${t.id}/sala`, { headers: auth(prof) })).status(), { timeout: 20_000 })
      .toBe(200);
  });
  const pago = await request.post(`${API}/pagos`, {
    data: { turnoId: t.id, numero: "4111111111111111", vencimiento: "12/30", cvv: "123", titular: "PACIENTE" },
    headers: { ...auth(pac), "Idempotency-Key": "cp0804-" + t.id },
  });
  expect(pago.status(), await pago.text()).toBe(201);

  await abrirConSesion(page, request, pac);
  await irA(page, "Mis Citas");
  const fila = page.locator("#misCitasLista .fila").filter({ hasText: "Dra. Reintento Sala" });
  await expect(fila.locator(".badge")).toHaveText("CONFIRMADO");
  await expect(fila.getByRole("button", { name: "Unirse a la videollamada" })).toBeVisible();
});

test("CP-15.06 si la IA tarda, en menos de 6 s se ve Clínica médica como sugerencia general", async ({ page, request }) => {
  const pac = await nuevoPaciente(request);
  await abrirConSesion(page, request, pac);
  await page.locator("#asistAbrir").click();

  await conFalla("mediconecta.ia.simularFalla", "lento", async () => {
    await page.locator("#asistTexto").fill("Hace dos días que me duele la cabeza");
    const inicio = Date.now();
    await page.locator("#asistEnviar").click();
    await expect(page.locator("#asistMensajes .asist-respaldo")).toHaveText("Sugerencia general", { timeout: 8_000 });
    expect(Date.now() - inicio).toBeLessThan(6_000);
    await expect(page.locator("#asistMensajes")).toContainText("Clínica médica");
  });
});
