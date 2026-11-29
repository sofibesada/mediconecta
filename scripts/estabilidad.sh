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
set -uo pipefail
cd "$(dirname "$0")/.."

RONDAS="${RONDAS:-3}"
API="${API_BASE:-http://localhost:8080/mediconecta/api}"
ADMIN_PASSWORD="${ADMIN_PASSWORD:-admin1234}"
SALIDA=target/estabilidad
mkdir -p "$SALIDA"

for n in $(seq 1 "$RONDAS"); do
  echo "== Corrida $n de $RONDAS"
  dir="$SALIDA/ronda-$n"
  mkdir -p "$dir/java" "$dir/frontend" "$dir/e2e"

  # Se borran los reportes de antes: si una suite no llega a correr, tiene que faltar en la
  # comparacion, no aparecer con el resultado de una corrida anterior.
  rm -rf target/surefire-reports e2e/resultados/junit.xml

  # Backend: unitarias + API + seguridad + reprueba de pagos + resiliencia + contrato SOAP.
  mvn -B test -Djacoco.skip=true -Dapi.base="$API" \
    -Dadmin.email=admin@mediconecta.com -Dadmin.password="$ADMIN_PASSWORD" > "$dir/maven.log" 2>&1 \
    || echo "   Maven termino con errores (ver $dir/maven.log)"
  cp target/surefire-reports/TEST-*.xml "$dir/java/" 2>/dev/null || echo "   Maven no dejo reportes en la corrida $n"

  # Frontend (Vitest).
  (cd frontend && npx vitest run --reporter=junit --outputFile="../$dir/frontend/junit.xml" > "../$dir/vitest.log" 2>&1)

  # Punta a punta (Playwright). El reporte JUnit lo deja la configuracion en e2e/resultados.
  (cd e2e && npx playwright test ${PLAYWRIGHT_CONFIG:+-c "$PLAYWRIGHT_CONFIG"} > "../$dir/playwright.log" 2>&1)
  cp e2e/resultados/junit.xml "$dir/e2e/junit.xml" 2>/dev/null || true
done

"${PYTHON:-python3}" scripts/ci/estabilidad-comparar.py "$SALIDA" | tee "$SALIDA/resumen.md"
