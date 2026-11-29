# Despliegue de MediConecta

Guía para dejar la aplicación corriendo en WildFly + PostgreSQL desde cero.

## 1. Requisitos

- JDK 17
- Maven 3.9+
- WildFly 41.x (`WILDFLY_HOME`)
- PostgreSQL 14+ escuchando en `localhost:5432`

> **WildFly se arranca SIEMPRE con el perfil full**, que es el que trae
> mensajería (JMS / ActiveMQ Artemis). Con el `standalone.xml` común el deploy
> falla con `default-resource-adapter-name-service not found`.
>
> ```bash
> %WILDFLY_HOME%\bin\standalone.bat -c standalone-full.xml
> ```
>
> Los pasos 3 a 5 (driver, datasource, JMS) se hacen una sola vez, con WildFly
> levantado en ese perfil.

> **Zona horaria:** las fechas de los turnos se guardan sin zona, en hora de la
> clínica. Si la máquina no está en hora de Argentina, arrancar WildFly con
> `-Duser.timezone=America/Argentina/Buenos_Aires` (por ejemplo, en `JAVA_OPTS`).
> Si no, la reserva temporal, la regla de 24 horas y los recordatorios se corren
> varias horas. En Docker ya está configurado (`TZ` en `docker/wildfly/Dockerfile`).

## 2. Base de datos

```sql
CREATE DATABASE mediconecta;
```

Las tablas las crea Hibernate al desplegar (`hibernate.hbm2ddl.auto=update` en
`src/main/resources/META-INF/persistence.xml`). En una base **vacía** se crean
todas con el esquema completo; no hay que correr ningún script.

### Reiniciar la base (esquema desactualizado o datos de prueba)

`hbm2ddl.auto=update` agrega columnas nuevas, pero **no** puede agregar una
columna `NOT NULL` a una tabla que ya tiene filas. Si venís de una versión
anterior, la forma más limpia es borrar las tablas y dejar que Hibernate las
recree en el próximo despliegue:

```sql
DROP TABLE IF EXISTS salas_virtuales, notificaciones, turnos, diagnosticos, recetas, usuarios CASCADE;
```

Después `mvn clean package wildfly:deploy`. Hibernate recrea todo y el bean
`SeedAdmin` vuelve a crear la cuenta ADMIN.

> No cambiar `hbm2ddl.auto` a `create`: eso borraría los datos en **cada**
> redeploy.

### Cuenta ADMIN

Se siembra sola al desplegar (clase `ar.com.mediconecta.config.SeedAdmin`):

- **Email:** el que se configure en `MEDICONECTA_ADMIN_EMAIL`
- **Contraseña:** la que se configure en `MEDICONECTA_ADMIN_PASSWORD` (variable de entorno)
  o en la system property `mediconecta.admin.password`. **No está en el código**: si no se
  configura, no se crea la cuenta ADMIN.

Es la única forma de tener un ADMIN (el registro público solo crea PACIENTE).
Los profesionales los da de alta el ADMIN desde la pantalla de Administración.

## 3. Driver de PostgreSQL en WildFly

Descargar `postgresql-42.7.x.jar` y registrarlo como módulo:

```bash
$WILDFLY_HOME/bin/jboss-cli.bat --connect
module add --name=org.postgresql --resources=/ruta/postgresql-42.7.4.jar --dependencies=jakarta.transaction.api,jakarta.api
/subsystem=datasources/jdbc-driver=postgresql:add(driver-name=postgresql,driver-module-name=org.postgresql,driver-class-name=org.postgresql.Driver)
```

## 4. Datasource `java:/MediconectaDS`

La contraseña **no está versionada**. Setear la variable de entorno antes de
arrancar WildFly:

```bash
set MEDICONECTA_DB_PASSWORD=tu_password        # Windows CMD
$env:MEDICONECTA_DB_PASSWORD="tu_password"     # PowerShell
```

Luego, una de estas dos opciones:

- **Archivo desplegable:** copiar `deploy/mediconecta-ds.xml` a
  `$WILDFLY_HOME/standalone/deployments/`.
- **Script CLI:** `jboss-cli.bat --connect --file=deploy/setup-datasource.cli`

## 5. Mensajería (JMS)

Crea el tópico `TurnosEventosTopic` (JNDI `java:/jms/topic/TurnosEventos`), la cola
`FacturacionQueue` (JNDI `java:/jms/queue/Facturacion`) y la configuración de
reintentos de cada una (3 intentos, 2 s entre cada uno, después a la `DLQ`):

```bash
jboss-cli.bat --connect --file=deploy/setup-jms.cli
```

Al tópico se suscriben dos MDB de MediConecta: `NotificacionTurnoMDB`
(notificaciones) y `TelemedicinaMDB` (salas de videollamada). Las
suscripciones son durables y se crean solas al desplegar.

Además, el timer `RecordatorioTurnos` (`@Schedule`, cada minuto) publica en el mismo
tópico un `TURNO_RECORDATORIO` por cada turno confirmado que empieza en las próximas
24 horas. No requiere configuración.

La cola `FacturacionQueue` (punto a punto) la consume `FacturacionMDB`: cada reclamo a
una obra social lo procesa un único consumidor. Si ya habían corrido el script antes
de la Entrega 4, alcanza con correr solo las dos líneas de la cola de `setup-jms.cli`.

## 6. Seguridad (Jakarta Security con token)

Los usuarios son los de la base de MediConecta (no hace falta `add-user`). Al iniciar
sesión, `POST /api/usuarios/login` devuelve un `token` que hay que mandar en cada
pedido como `Authorization: Bearer <token>`. `JwtAuthenticationMechanism` lo valida y
le informa al contenedor el usuario y su rol (`PACIENTE`, `PROFESIONAL` o `ADMIN`);
`web.xml` y los `@RolesAllowed` de los EJB hacen el resto.

Una sola vez, con WildFly levantado:

```bash
jboss-cli.bat --connect --file=deploy/setup-seguridad.cli
```

Clave de firma de los tokens (recomendado; sin ella se genera una al azar y los
tokens dejan de valer en cada redeploy). Mínimo 32 caracteres, **no versionarla**:

```bash
/system-property=mediconecta.jwt.secret:add(value=UNA_CLAVE_LARGA_Y_SECRETA)
```

## 7. Build y deploy

Son **cuatro aplicaciones**: MediConecta y tres simuladores de sistemas externos.
- La plataforma de videollamadas (moderna), que MediConecta consume por **REST**.
- La pasarela de pagos con tarjeta, que MediConecta consume por **REST**.
- El sistema **legado** de obras sociales, que MediConecta consume por **SOAP**.

```bash
cd videollamadas-mock
mvn clean package wildfly:deploy
cd ../pagos-mock
mvn clean package wildfly:deploy
cd ../obras-sociales-mock
mvn clean package wildfly:deploy
cd ..
mvn clean package wildfly:deploy
```

- MediConecta: `http://localhost:8080/mediconecta/api`
- Videollamadas (mock): `http://localhost:8080/videollamadas-mock/api/v1/rooms`
- Pasarela de pagos (mock): `http://localhost:8080/pagos-mock/api/v1/pagos`
- Obras sociales (mock, SOAP): WSDL en `http://localhost:8080/obras-sociales-mock/ObrasSociales?wsdl`

### Padrón del sistema de obras sociales (panel del legado)

Las obras sociales, sus afiliados y el vademécum (medicamentos con descuento) son datos
del sistema **legado**, no de MediConecta: se administran desde su propio panel,
`http://localhost:8080/obras-sociales-mock/admin.html` (clave: variable de entorno
`OBRASSOCIALES_ADMIN_KEY` o system property `obrassociales.mock.adminKey`; sin clave
configurada, el panel queda cerrado). Se guardan en
`<WildFly>/standalone/data/obras-sociales-mock/padron.json`, así que sobreviven a los
redeploys; para volver a los datos de prueba, borrar ese archivo y redesplegar el mock.

Datos de prueba iniciales:

| Obra social / prepaga | Afiliado | Plan | Resultado |
|---|---|---|---|
| OSDE | `12345678` | OSDE 210 (copago 30 %) | Cubierto y autorizado |
| OSDE | `61234567` | OSDE 410 (copago 10 %) | Cubierto y autorizado |
| OSDE | `12345679` | — | **Dado de baja**: no se puede cargar la cobertura |
| Swiss Medical | `12345677` | SMG30 | **Tope alcanzado**: la autorización se rechaza |
| Swiss Medical | `22223333` | SMG40 (copago 15 %) | Cubierto y autorizado |
| Galeno | `33334444` | Galeno Plata 330 | Cubierto y autorizado |
| Medifé | `44445555` | Medifé Plata | Cubierto y autorizado |
| PAMI | `15012345678900` | PAMI (sin copago) | Cubierto y autorizado |
| IOMA | `66667777` | IOMA | Cubierto y autorizado |
| OSECAC | `77778888` | OSECAC | Cubierto y autorizado |
| SanCor Salud | `88889999` | SanCor 3000 | Cubierto y autorizado |
| OMINT | `99990000` | OMINT Clásico | Cubierto y autorizado |
| OSDEPYM | `11112222` | OSDEPYM 2000 | Cubierto y autorizado |

Son **obras sociales y prepagas reales** de Argentina con los nombres comerciales de sus
planes. Los afiliados, los porcentajes de copago y los descuentos son de ejemplo: el padrón
real de cada entidad no es público, así que lo simula el sistema legado (se administra desde
su panel, ver abajo).

Vademécum inicial (descuentos de ejemplo): OSDE (Enalapril 40 %, Amoxicilina 50 %,
Ibuprofeno 30 %, Losartán 40 %), Swiss Medical (Enalapril 70 %, Metformina 60 %), PAMI
(Enalapril, Losartán y Metformina 100 %, Atorvastatina 80 %), Galeno (Amoxicilina 40 %),
Medifé (Omeprazol 40 %), IOMA (Ibuprofeno 50 %) y SanCor Salud (Atorvastatina 60 %).

Credenciales de administración de WildFly usadas por `wildfly-maven-plugin`:
están en `~/.m2/settings.xml` bajo `<server><id>wildfly-admin</id>`, **no** en
el `pom.xml`.

### Configuración opcional (system properties de WildFly)

| Propiedad | Para qué | Valor por defecto |
|---|---|---|
| `mediconecta.jwt.secret` | Clave HMAC con la que se firman los tokens de sesión | aleatoria en cada deploy |
| `mediconecta.cors.origenes` | Orígenes del frontend que pueden mandar cookies | `http://localhost:5173,http://127.0.0.1:5173` |
| `mediconecta.recordatorio.horas` | Con cuántas horas de anticipación se avisa un turno | `24` |
| `mediconecta.ia.proveedor` | Proveedor del orientador de IA: `simulado` o `claude` (también `MEDICONECTA_IA_PROVEEDOR`) | `simulado` |
| `mediconecta.ia.apiKey` | API key de Anthropic, solo para `claude` (también `ANTHROPIC_API_KEY`) | sin valor: se usa el simulado |
| `mediconecta.ia.modelo` | Modelo de Claude (también `MEDICONECTA_IA_MODELO`) | `claude-haiku-5-5` (rápido: la respuesta tiene que llegar en menos de 5 s) |
| `mediconecta.ia.consultasPorMinuto` | Consultas al orientador por paciente y por minuto (también `MEDICONECTA_IA_CONSULTAS_POR_MINUTO`) | `5` |
| `mediconecta.login.maxFallidos` | Intentos fallidos de ingreso a una cuenta antes de responder 429 (también `MEDICONECTA_LOGIN_MAX_FALLIDOS`) | `5` |
| `mediconecta.login.ventanaSegundos` | Ventana en que se cuentan esos intentos (también `MEDICONECTA_LOGIN_VENTANA_SEGUNDOS`) | `900` (15 min) |
| `mediconecta.ia.simularFalla` | Demo de fallas del proveedor simulado: `lento` (8 s) o `caido` | sin valor |
| `mediconecta.videollamadas.url` | URL base del proveedor de videollamadas | `http://localhost:8080/videollamadas-mock/api/v1` |
| `mediconecta.videollamadas.apiKey` | API key que se le envía al proveedor (también `VIDEOLLAMADAS_API_KEY`) | sin valor: hay que configurarla |
| `videollamadas.mock.apiKey` | API key que exige el mock (también `VIDEOLLAMADAS_API_KEY`) | sin valor: hay que configurarla |
| `videollamadas.mock.fallar` | `true`: el mock responde 503 (para ver los reintentos y la DLQ) | `false` |
| `videollamadas.mock.demoraMs` | El mock tarda N ms (con más de 5000 vence el timeout del cliente) | `0` |
| `mediconecta.datos.clave` | **Obligatoria.** Clave AES-256 de los datos clínicos, 32 bytes en Base64 (también `MEDICONECTA_CLAVE_DATOS`). Generarla con `openssl rand -base64 32`; si se pierde, no se recuperan los datos | sin valor: el despliegue falla |
| `mediconecta.pagos.url` | URL base de la pasarela de pagos | `http://localhost:8080/pagos-mock/api/v1` |
| `mediconecta.pagos.apiKey` | API key que se le envía a la pasarela (también `PAGOS_API_KEY`) | sin valor: hay que configurarla |
| `pagos.mock.apiKey` | API key que exige el mock de pagos (también `PAGOS_API_KEY`) | sin valor: hay que configurarla |
| `pagos.mock.fallar` | `true`: la pasarela responde 503 | `false` |
| `pagos.mock.demoraMs` | La pasarela tarda N ms (con más de 5000 vence el timeout del cliente) | `0` |
| `mediconecta.obrassociales.url` | Endpoint SOAP del sistema de obras sociales | `http://localhost:8080/obras-sociales-mock/ObrasSociales` |
| `mediconecta.consulta.valor` | Valor de la consulta (base del copago y del reclamo) | `20000` |
| `obrassociales.mock.fallar` | `true`: `registrarReclamo` responde con SOAP Fault (reintentos de la cola y DLQ) | `false` |
| `obrassociales.mock.adminKey` | Clave del panel del legado (también `OBRASSOCIALES_ADMIN_KEY`) | sin valor: panel cerrado |
| `obrassociales.mock.demoraMs` | El mock tarda N ms (con más de 5000 la autorización no responde y se revierte la confirmación) | `0` |

Se setean sin reiniciar, por ejemplo:
`/system-property=videollamadas.mock.fallar:add(value=true)` en `jboss-cli`
(y `:remove` para volver a la normalidad).

## 8. Frontend

El frontend es React + TypeScript (Vite). Requiere Node 22 o más nuevo.

```bash
cd frontend
npm install
npm run dev        # desarrollo, con recarga automática
```

Abrir `http://localhost:5173` (es el origen que el backend acepta por CORS).

Para producción, `npm run build` deja los archivos estáticos en `frontend/dist`,
listos para cualquier servidor web. Como es una SPA, el servidor tiene que devolver
`index.html` en todas las rutas (ver `frontend/nginx.conf`).

## 9. Verificación rápida

```bash
curl -s -X POST http://localhost:8080/mediconecta/api/usuarios \
  -H "Content-Type: application/json" \
  -d '{"nombre":"NOMBRE","email":"EMAIL","password":"CONTRASENA"}'

# Login como admin (la respuesta trae "token") y consulta protegida con rol ADMIN
curl -s -X POST http://localhost:8080/mediconecta/api/usuarios/login   -H "Content-Type: application/json"   -d '{"email":"EMAIL_ADMIN","password":"PASSWORD_ADMIN"}'

curl -s -H "Authorization: Bearer $TOKEN" http://localhost:8080/mediconecta/api/usuarios/1
```
