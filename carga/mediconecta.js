// Prueba de carga de MediConecta (k6): 50 usuarios concurrentes durante 5 minutos sobre los
// 3 endpoints críticos del flujo principal del paciente. Criterio de la cátedra: p95 < 500 ms y
// menos de 1 % de errores.
//
//   1. buscar horarios:  GET  /turnos/disponibilidad/{profesionalId}
//   2. sacar turno:      POST /turnos/{id}/reservar + POST /turnos/{id}/confirmar (transacción con
//                        base de datos y mensajería)
//   3. mis citas:        GET  /turnos/paciente/{pacienteId}
//
// Cada iteración: un profesional publica un horario nuevo (así nunca se agotan) y un paciente lo
// busca, lo reserva, lo confirma y mira sus citas. Va por nginx con HTTPS, como un usuario real.
//
//   docker run --rm -i -v "$PWD/carga:/carga" grafana/k6:0.55.0 run /carga/mediconecta.js \
//     -e BASE=https://host.docker.internal:8443/mediconecta/api -e ADMIN_PASSWORD=...
import http from "k6/http";
import { check, sleep } from "k6";

const BASE = __ENV.BASE || "https://localhost:8443/mediconecta/api";
const ADMIN_EMAIL = __ENV.ADMIN_EMAIL || "admin@mediconecta.com";
// La contraseña del administrador no está en el repositorio: se pasa con -e ADMIN_PASSWORD=...
const ADMIN_PASSWORD = __ENV.ADMIN_PASSWORD;
if (!ADMIN_PASSWORD) {
  throw new Error("Falta ADMIN_PASSWORD: la del administrador (-e ADMIN_PASSWORD=...)");
}
const USUARIOS = Number(__ENV.USUARIOS || 50);
const DURACION = __ENV.DURACION || "5m";
const PROFESIONALES = 5;

export const options = {
  insecureSkipTLSVerify: true, // certificado autofirmado del entorno local
  setupTimeout: "3m",
  scenarios: {
    flujo_principal: {
      executor: "constant-vus",
      vus: USUARIOS,
      duration: DURACION,
    },
  },
  thresholds: {
    "http_req_failed{critico:si}": ["rate<0.01"],
    "http_req_duration{endpoint:buscar_horarios}": ["p(95)<500"],
    "http_req_duration{endpoint:reservar}": ["p(95)<500"],
    "http_req_duration{endpoint:confirmar}": ["p(95)<500"],
    "http_req_duration{endpoint:mis_citas}": ["p(95)<500"],
    checks: ["rate>0.99"],
  },
};

const JSON_HEADERS = { "Content-Type": "application/json" };

function post(url, cuerpo, token, tags) {
  const headers = token ? { ...JSON_HEADERS, Authorization: `Bearer ${token}` } : JSON_HEADERS;
  return http.post(url, cuerpo === null ? null : JSON.stringify(cuerpo), { headers, tags });
}

function get(url, token, tags) {
  return http.get(url, { headers: { Authorization: `Bearer ${token}` }, tags });
}

// Prepara los usuarios una sola vez: profesionales (con la contraseña temporal ya cambiada) y un
// paciente por usuario virtual. Cada corrida usa emails nuevos.
export function setup() {
  const sufijo = Date.now();
  const admin = post(`${BASE}/usuarios/login`, { email: ADMIN_EMAIL, password: ADMIN_PASSWORD }, null, { endpoint: "setup" });
  check(admin, { "login del admin": (r) => r.status === 200 }) || fail("No se pudo ingresar como admin");
  const tokenAdmin = admin.json("token");

  const profesionales = [];
  for (let i = 0; i < PROFESIONALES; i++) {
    const email = `carga_prof_${sufijo}_${i}@test.local`;
    const alta = post(`${BASE}/admin/profesionales`, { nombre: `Profesional Carga ${i}`, email, passwordTemporal: "Temp1234" }, tokenAdmin, { endpoint: "setup" });
    const temporal = post(`${BASE}/usuarios/login`, { email, password: "Temp1234" }, null, { endpoint: "setup" }).json("token");
    const token = post(`${BASE}/usuarios/cambiar-password`, { passwordActual: "Temp1234", passwordNueva: "Prueba1234" }, temporal, { endpoint: "setup" }).json("token");
    profesionales.push({ id: alta.json("id"), token });
  }

  const pacientes = [];
  for (let i = 0; i < USUARIOS; i++) {
    const r = post(`${BASE}/usuarios`, { nombre: `Paciente Carga ${i}`, email: `carga_pac_${sufijo}_${i}@test.local`, password: "Prueba1234" }, null, { endpoint: "setup" });
    pacientes.push({ id: r.json("id"), token: r.json("token") });
  }
  return { profesionales, pacientes, inicio: Date.now() };
}

function fail(mensaje) {
  throw new Error(mensaje);
}

/** Fecha y hora única por usuario virtual e iteración, lejos en el futuro y en hora de la clínica. */
function fechaUnica(inicio) {
  const minutos = __VU * 100000 + __ITER * 15;
  const d = new Date(inicio + 200 * 864e5 + minutos * 60e3);
  const dos = (n) => String(n).padStart(2, "0");
  return `${d.getUTCFullYear()}-${dos(d.getUTCMonth() + 1)}-${dos(d.getUTCDate())}T${dos(d.getUTCHours())}:${dos(d.getUTCMinutes())}:00`;
}

export default function (datos) {
  const paciente = datos.pacientes[(__VU - 1) % datos.pacientes.length];
  const profesional = datos.profesionales[(__VU - 1) % datos.profesionales.length];

  // Preparación (no es un endpoint crítico): el profesional publica un horario nuevo.
  const publicado = post(`${BASE}/turnos`, { fechaHora: fechaUnica(datos.inicio) }, profesional.token, { endpoint: "publicar" });
  if (!check(publicado, { "horario publicado": (r) => r.status === 200 })) {
    sleep(1);
    return;
  }
  const turnoId = publicado.json("id");

  // 1. Buscar horarios del profesional.
  const horarios = get(`${BASE}/turnos/disponibilidad/${profesional.id}`, paciente.token, { endpoint: "buscar_horarios", critico: "si" });
  check(horarios, { "buscar horarios: 200": (r) => r.status === 200 });
  sleep(Math.random() * 2 + 1); // el paciente mira la lista

  // 2. Sacar turno: reservar y confirmar como particular.
  const reserva = post(`${BASE}/turnos/${turnoId}/reservar`, null, paciente.token, { endpoint: "reservar", critico: "si" });
  check(reserva, { "reservar: 200": (r) => r.status === 200 });
  sleep(Math.random() + 0.5); // revisa la reserva
  const confirmacion = post(`${BASE}/turnos/${turnoId}/confirmar?particular=true`, null, paciente.token, { endpoint: "confirmar", critico: "si" });
  check(confirmacion, { "confirmar: 200": (r) => r.status === 200 });
  sleep(Math.random() + 0.5);

  // 3. Mis citas.
  const citas = get(`${BASE}/turnos/paciente/${paciente.id}`, paciente.token, { endpoint: "mis_citas", critico: "si" });
  check(citas, { "mis citas: 200": (r) => r.status === 200 });
  sleep(Math.random() * 2 + 1);
}

// Reporte: resumen en texto (consola) y en JSON y Markdown (artefactos / informe).
export function handleSummary(datos) {
  const m = datos.metrics;
  const fila = (nombre, clave) => {
    const v = m[`http_req_duration{endpoint:${clave}}`];
    if (!v) return `| ${nombre} | — | — | — |`;
    const ok = v.thresholds ? Object.values(v.thresholds).every((t) => t.ok !== false) : true;
    return `| ${nombre} | ${v.values["p(95)"].toFixed(0)} ms | ${v.values.med.toFixed(0)} ms | ${ok ? "✅" : "❌"} |`;
  };
  const fallidos = m["http_req_failed{critico:si}"];
  const iteraciones = m.iterations ? m.iterations.values.count : 0;
  const md = [
    `### Prueba de carga (k6): ${USUARIOS} usuarios durante ${DURACION}`,
    "",
    "| Endpoint crítico | p95 | Mediana | p95 < 500 ms |",
    "|---|---:|---:|:---:|",
    fila("Buscar horarios (GET /turnos/disponibilidad/{id})", "buscar_horarios"),
    fila("Reservar (POST /turnos/{id}/reservar)", "reservar"),
    fila("Confirmar (POST /turnos/{id}/confirmar)", "confirmar"),
    fila("Mis citas (GET /turnos/paciente/{id})", "mis_citas"),
    "",
    `Errores en los endpoints críticos: **${fallidos ? (fallidos.values.rate * 100).toFixed(2) : "0"} %** (máximo 1 %). ` +
      `Pedidos totales: ${m.http_reqs.values.count}; flujos completos: ${iteraciones}.`,
    "",
  ].join("\n");
  return {
    stdout: md + "\n",
    "/carga/resultados/resumen.md": md,
    "/carga/resultados/resumen.json": JSON.stringify(datos, null, 2),
  };
}
