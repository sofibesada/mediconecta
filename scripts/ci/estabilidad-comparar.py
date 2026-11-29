"""Compara los resultados de varias corridas de las pruebas (tests inestables o "flaky").

    python3 scripts/ci/estabilidad-comparar.py target/estabilidad --rondas 3

Espera una carpeta por corrida (ronda-1, ronda-2, ...) con los reportes JUnit XML en
java/, frontend/ y e2e/, y un estado.txt con el código de salida de cada comando.

Criterio de la cátedra: la suite corrida 3 veces seguidas tiene que dar idéntico resultado. Para
que el control no pueda dar verde sin haber probado nada, sale con código 1 si:
  - hay menos rondas que las pedidas (--rondas);
  - a una ronda le falta una suite (java, frontend o e2e) o la suite no tiene pruebas;
  - hay un reporte XML que no se puede leer;
  - algún comando de una ronda terminó con error (estado.txt);
  - alguna prueba falló, cambió de resultado o falta en alguna ronda;
  - hay pruebas omitidas, salvo las que coinciden con la expresión de --permitir-omitidas
    (por ejemplo, en una máquina sin la clave JWT del servidor). Las permitidas se listan igual.
"""
import argparse
import glob
import os
import re
import sys
import xml.etree.ElementTree as ET

SUITES = ("java", "frontend", "e2e")
# El resumen va a un .md y al resumen del CI: siempre en UTF-8, también en Windows.
sys.stdout.reconfigure(encoding="utf-8")

parser = argparse.ArgumentParser()
parser.add_argument("base")
parser.add_argument("--rondas", type=int, default=3)
parser.add_argument("--permitir-omitidas", default="", help="expresión regular de pruebas que pueden omitirse")
args = parser.parse_args()

problemas = []


def leer_ronda(carpeta):
    pruebas = {}
    for suite in SUITES:
        archivos = glob.glob(os.path.join(carpeta, suite, "**", "*.xml"), recursive=True)
        cantidad = 0
        for archivo in archivos:
            try:
                raiz = ET.parse(archivo).getroot()
            except ET.ParseError as e:
                problemas.append(f"{os.path.relpath(archivo, args.base)}: XML inválido ({e})")
                continue
            for caso in raiz.iter("testcase"):
                cantidad += 1
                clave = f"{caso.get('classname', '')}::{caso.get('name', '')}"
                if caso.find("failure") is not None or caso.find("error") is not None:
                    estado = "falla"
                elif caso.find("skipped") is not None:
                    estado = "omitida"
                else:
                    estado = "pasa"
                pruebas[clave] = estado
        if cantidad == 0:
            problemas.append(f"{os.path.basename(carpeta)}: la suite {suite} no tiene pruebas (no corrió o no dejó reportes)")
    estado_txt = os.path.join(carpeta, "estado.txt")
    if not os.path.exists(estado_txt):
        problemas.append(f"{os.path.basename(carpeta)}: falta estado.txt (la ronda no terminó)")
    else:
        for linea in open(estado_txt, encoding="utf-8").read().split():
            comando, _, codigo = linea.partition("=")
            if codigo != "0":
                problemas.append(f"{os.path.basename(carpeta)}: {comando} terminó con código {codigo}")
    return pruebas


rondas = sorted((d for d in os.listdir(args.base) if re.fullmatch(r"ronda-\d+", d)), key=lambda d: int(d.split("-")[1]))
if len(rondas) < args.rondas:
    problemas.append(f"hay {len(rondas)} rondas y se pidieron {args.rondas}")
por_ronda = {r: leer_ronda(os.path.join(args.base, r)) for r in rondas}
todas = sorted(set().union(*[set(p) for p in por_ronda.values()])) if rondas else []

inestables = [t for t in todas if len({por_ronda[r].get(t, "falta") for r in rondas}) > 1]
fallidas = [t for t in todas if any(por_ronda[r].get(t) == "falla" for r in rondas)]
omitidas = [t for t in todas if t not in inestables and any(por_ronda[r].get(t) == "omitida" for r in rondas)]
permitida = re.compile(args.permitir_omitidas) if args.permitir_omitidas else None
omitidas_permitidas = [t for t in omitidas if permitida and permitida.search(t)]
omitidas_no_permitidas = [t for t in omitidas if t not in omitidas_permitidas]

print(f"### Estabilidad de las pruebas: {len(rondas)} corridas seguidas\n")
print("| Corrida | Pruebas | Pasan | Fallan | Omitidas |")
print("|---|---:|---:|---:|---:|")
for r in rondas:
    v = list(por_ronda[r].values())
    print(f"| {r} | {len(v)} | {v.count('pasa')} | {v.count('falla')} | {v.count('omitida')} |")
print()


def lista(titulo, pruebas, detalle=False):
    if pruebas:
        print(f"**{titulo} ({len(pruebas)}):**\n")
        for t in pruebas:
            extra = ": " + ", ".join(f"{r}={por_ronda[r].get(t, 'falta')}" for r in rondas) if detalle else ""
            print(f"- `{t}`{extra}")
        print()


if problemas:
    print(f"**Problemas del control: la evidencia no sirve ({len(problemas)}):**\n")
    for p in problemas:
        print(f"- {p}")
    print()
lista("Pruebas que cambiaron de resultado o faltan en alguna ronda", inestables, detalle=True)
lista("Pruebas que fallaron", [t for t in fallidas if t not in inestables])
lista("Pruebas omitidas no permitidas", omitidas_no_permitidas)
lista("Pruebas omitidas permitidas explícitamente", omitidas_permitidas)

ok = not (problemas or inestables or fallidas or omitidas_no_permitidas)
if ok:
    print(f"**Mismo resultado en las {len(rondas)} corridas, sin fallas ni omisiones no permitidas.**")
else:
    print("**El control NO pasa.**")
sys.exit(0 if ok else 1)
