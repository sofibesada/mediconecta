#!/usr/bin/env bash
# Corre TODAS las suites varias veces seguidas contra el sistema levantado y compara los
# resultados prueba por prueba (criterio de la catedra: 3 corridas con identico resultado).
#
#   scripts/estabilidad.sh            # 3 corridas
#   RONDAS=5 scripts/estabilidad.sh
#
# Necesita el sistema levantado (scripts/iniciar.sh), Java 17 + Maven, Node y el Chrome de
# Playwright. Deja los reportes en target/estabilidad/ronda-N y el resumen en
# target/estabilidad/resumen.md.
#
# Mientras corre, nada mas puede usar el sistema: las pruebas de resiliencia apagan el broker y
# prenden fallas en los simuladores. Tampoco puede suspenderse la maquina.
#
# El control falla si falta una ronda o una suite, si un reporte no se puede leer, si un comando
# termina con error, si alguna prueba falla o cambia de resultado, o si hay pruebas omitidas.
# En una maquina sin la clave JWT del servidor (MEDICONECTA_JWT_SECRET), las pruebas que la
# necesitan se omiten: se pueden permitir a mano, y quedan listadas en el resumen:
#   OMITIDAS_PERMITIDAS='sec02b|sec02g' scripts/estabilidad.sh
set -uo pipefail
cd "$(dirname "$0")/.."

RONDAS="${RONDAS:-3}"
API="${API_BASE:-http://localhost:8080/mediconecta/api}"
# La contraseña del administrador no está en el repositorio: se toma del entorno o del .env.
desde_env() { [ -f .env ] && grep -E "^$1=" .env | head -1 | cut -d= -f2- | tr -d '\r'; }
ADMIN_PASSWORD="${ADMIN_PASSWORD:-${MEDICONECTA_ADMIN_PASSWORD:-$(desde_env MEDICONECTA_ADMIN_PASSWORD)}}"
ADMIN_EMAIL="${ADMIN_EMAIL:-${MEDICONECTA_ADMIN_EMAIL:-$(desde_env MEDICONECTA_ADMIN_EMAIL)}}"
ADMIN_EMAIL="${ADMIN_EMAIL:-admin@mediconecta.com}"
if [ -z "$ADMIN_PASSWORD" ]; then
  echo "Falta la contraseña del administrador (MEDICONECTA_ADMIN_PASSWORD en el entorno o en .env)" >&2
  exit 1
fi
export ADMIN_PASSWORD ADMIN_EMAIL
SALIDA=target/estabilidad
rm -rf "$SALIDA"
mkdir -p "$SALIDA"

for n in $(seq 1 "$RONDAS"); do
  echo "== Corrida $n de $RONDAS"
  dir="$SALIDA/ronda-$n"
  mkdir -p "$dir/java" "$dir/frontend" "$dir/e2e"

  # Se borran los reportes de antes: si una suite no llega a correr, tiene que faltar en la
  # comparacion, no aparecer con el resultado de una corrida anterior.
  rm -rf target/surefire-reports e2e/resultados/junit.xml

  # Log del servidor de esta ronda (sec04f comprueba que el rechazo quede registrado).
  docker compose logs -f --no-log-prefix app > "$dir/app.log" 2>&1 &
  logs=$!

  # Backend: unitarias + API + seguridad + reprueba de pagos + resiliencia + contrato SOAP.
  # Con el mismo entorno que el sistema: las pruebas de resiliencia y pagos usan docker compose,
  # que necesita sus variables.
  mvn -B test -Djacoco.skip=true -Dapi.base="$API" \
    -Dadmin.email="$ADMIN_EMAIL" -Dadmin.password="$ADMIN_PASSWORD" \
    -Dwildfly.log="$dir/app.log" > "$dir/maven.log" 2>&1
  maven=$?
  kill "$logs" 2>/dev/null
  cp target/surefire-reports/TEST-*.xml "$dir/java/" 2>/dev/null

  # Frontend (Vitest).
  (cd frontend && npx vitest run --reporter=junit --outputFile="../$dir/frontend/junit.xml" > "../$dir/vitest.log" 2>&1)
  vitest=$?

  # Punta a punta (Playwright). El reporte JUnit lo deja la configuracion en e2e/resultados.
  (cd e2e && npx playwright test ${PLAYWRIGHT_CONFIG:+-c "$PLAYWRIGHT_CONFIG"} > "../$dir/playwright.log" 2>&1)
  playwright=$?
  cp e2e/resultados/junit.xml "$dir/e2e/junit.xml" 2>/dev/null

  echo "maven=$maven vitest=$vitest playwright=$playwright" > "$dir/estado.txt"
  echo "   $(cat "$dir/estado.txt")"
done

"${PYTHON:-python3}" scripts/ci/estabilidad-comparar.py "$SALIDA" --rondas "$RONDAS" \
  ${OMITIDAS_PERMITIDAS:+--permitir-omitidas "$OMITIDAS_PERMITIDAS"} | tee "$SALIDA/resumen.md"
exit "${PIPESTATUS[0]}"
