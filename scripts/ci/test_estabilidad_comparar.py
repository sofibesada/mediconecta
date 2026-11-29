"""Pruebas del control de estabilidad: que no pueda dar verde sin evidencia (D-24).

    python3 scripts/ci/test_estabilidad_comparar.py
"""
import os
import subprocess
import sys
import tempfile
import unittest

COMPARAR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "estabilidad-comparar.py")


def reporte(casos):
    """casos: lista de (nombre, estado) con estado pasa / falla / omitida."""
    filas = []
    for nombre, estado in casos:
        interior = {"falla": "<failure message='x'/>", "omitida": "<skipped/>"}.get(estado, "")
        filas.append(f"<testcase classname='C' name='{nombre}'>{interior}</testcase>")
    return "<testsuite>" + "".join(filas) + "</testsuite>"


class ControlDeEstabilidad(unittest.TestCase):
    def armar(self, rondas, estado="maven=0 vitest=0 playwright=0", casos=None, omitir_suite=None, xml_roto=None):
        base = tempfile.mkdtemp()
        for n in range(1, rondas + 1):
            for suite in ("java", "frontend", "e2e"):
                carpeta = os.path.join(base, f"ronda-{n}", suite)
                os.makedirs(carpeta)
                if suite == omitir_suite and n == 1:
                    continue
                contenido = "<testsuite><testcase" if (xml_roto == suite and n == 2) else reporte(
                    (casos or {}).get((n, suite), [(f"{suite}-a", "pasa"), (f"{suite}-b", "pasa")]))
                with open(os.path.join(carpeta, "TEST.xml"), "w", encoding="utf-8") as f:
                    f.write(contenido)
            if estado is not None:
                with open(os.path.join(base, f"ronda-{n}", "estado.txt"), "w", encoding="utf-8") as f:
                    f.write(estado if not (isinstance(estado, dict)) else estado.get(n, "maven=0 vitest=0 playwright=0"))
        return base

    def correr(self, base, *extra):
        r = subprocess.run([sys.executable, COMPARAR, base, "--rondas", "3", *extra], capture_output=True, text=True, encoding="utf-8")
        return r.returncode, r.stdout

    def test_tres_rondas_iguales_y_completas_pasan(self):
        codigo, salida = self.correr(self.armar(3))
        self.assertEqual(0, codigo, salida)

    def test_menos_rondas_de_las_pedidas_falla(self):
        codigo, salida = self.correr(self.armar(2))
        self.assertEqual(1, codigo)
        self.assertIn("se pidieron 3", salida)

    def test_una_suite_sin_reportes_falla(self):
        codigo, salida = self.correr(self.armar(3, omitir_suite="e2e"))
        self.assertEqual(1, codigo)
        self.assertIn("la suite e2e no tiene pruebas", salida)

    def test_un_xml_invalido_falla(self):
        codigo, salida = self.correr(self.armar(3, xml_roto="java"))
        self.assertEqual(1, codigo)
        self.assertIn("XML inválido", salida)

    def test_un_comando_con_error_falla_aunque_los_reportes_esten_bien(self):
        codigo, salida = self.correr(self.armar(3, estado={2: "maven=1 vitest=0 playwright=0"}))
        self.assertEqual(1, codigo)
        self.assertIn("maven terminó con código 1", salida)

    def test_una_ronda_sin_estado_falla(self):
        codigo, salida = self.correr(self.armar(3, estado=None))
        self.assertEqual(1, codigo)
        self.assertIn("falta estado.txt", salida)

    def test_una_prueba_que_cambia_de_resultado_falla(self):
        casos = {(2, "java"): [("java-a", "falla"), ("java-b", "pasa")]}
        codigo, salida = self.correr(self.armar(3, casos=casos))
        self.assertEqual(1, codigo)
        self.assertIn("ronda-2=falla", salida)

    def test_una_prueba_que_falta_en_una_ronda_falla(self):
        casos = {(3, "java"): [("java-a", "pasa")]}
        codigo, salida = self.correr(self.armar(3, casos=casos))
        self.assertEqual(1, codigo)
        self.assertIn("ronda-3=falta", salida)

    def test_una_prueba_que_falla_siempre_igual_falla(self):
        casos = {(n, "java"): [("java-a", "falla")] for n in (1, 2, 3)}
        codigo, _ = self.correr(self.armar(3, casos=casos))
        self.assertEqual(1, codigo)

    def test_las_omitidas_fallan_salvo_que_se_permitan_y_se_listan(self):
        casos = {(n, "java"): [("java-a", "pasa"), ("sec02b", "omitida")] for n in (1, 2, 3)}
        base = self.armar(3, casos=casos)
        codigo, salida = self.correr(base)
        self.assertEqual(1, codigo)
        self.assertIn("omitidas no permitidas", salida)
        codigo, salida = self.correr(base, "--permitir-omitidas", "sec02b")
        self.assertEqual(0, codigo, salida)
        self.assertIn("omitidas permitidas explícitamente", salida)


if __name__ == "__main__":
    unittest.main(verbosity=2)
