"""Compara los resultados de varias corridas de las pruebas (tests inestables o "flaky").

    python3 scripts/ci/estabilidad-comparar.py target/estabilidad

Espera una carpeta por corrida (ronda-1, ronda-2, ...) con reportes JUnit XML en cualquier
subcarpeta. Para cada prueba compara el resultado (pasa / falla / omitida) entre corridas.
Criterio de la catedra: la suite corrida 3 veces seguidas tiene que dar identico resultado.
Sale con codigo 1 si alguna prueba cambio de resultado o fallo.
"""
import glob
import os
import sys
import xml.etree.ElementTree as ET


def resultados(carpeta):
    pruebas = {}
    for archivo in glob.glob(os.path.join(carpeta, "**", "*.xml"), recursive=True):
        try:
            raiz = ET.parse(archivo).getroot()
        except ET.ParseError:
            continue
        for caso in raiz.iter("testcase"):
            clave = f"{caso.get('classname', '')}::{caso.get('name', '')}"
            if caso.find("failure") is not None or caso.find("error") is not None:
                estado = "falla"
            elif caso.find("skipped") is not None:
                estado = "omitida"
            else:
                estado = "pasa"
            pruebas[clave] = estado
    return pruebas


base = sys.argv[1]
rondas = sorted(d for d in os.listdir(base) if d.startswith("ronda-"))
por_ronda = {r: resultados(os.path.join(base, r)) for r in rondas}
todas = sorted(set().union(*[set(p) for p in por_ronda.values()]))

inestables = [t for t in todas if len({por_ronda[r].get(t, "falta") for r in rondas}) > 1]
fallidas = [t for t in todas if any(por_ronda[r].get(t) == "falla" for r in rondas)]

print(f"### Estabilidad de las pruebas: {len(rondas)} corridas seguidas\n")
print("| Corrida | Pruebas | Pasan | Fallan | Omitidas |")
print("|---|---:|---:|---:|---:|")
for r in rondas:
    v = list(por_ronda[r].values())
    print(f"| {r} | {len(v)} | {v.count('pasa')} | {v.count('falla')} | {v.count('omitida')} |")
print()
if inestables:
    print(f"**{len(inestables)} pruebas cambiaron de resultado entre corridas (inestables):**\n")
    for t in inestables:
        print(f"- `{t}`: " + ", ".join(f"{r}={por_ronda[r].get(t, 'falta')}" for r in rondas))
elif fallidas:
    print(f"**{len(fallidas)} pruebas fallaron (siempre igual).**")
else:
    print(f"**Mismo resultado en las {len(rondas)} corridas: ninguna prueba inestable.**")
sys.exit(1 if inestables or fallidas else 0)
