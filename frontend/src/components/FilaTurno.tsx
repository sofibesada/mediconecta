import type { ReactNode } from "react";
import type { Turno } from "../api/tipos";
import { estadoLindo, fmtFecha, fmtPesos, modalidadLinda } from "../lib/formato";
import { resumenDePago } from "../lib/turnos";
import { Badge } from "./comunes";

type Props = {
  turno: Turno;
  /** Desde el punto de vista del profesional se muestra el paciente; si no, el profesional. */
  vistaProfesional: boolean;
  onUnirse?: (t: Turno) => void;
  onCancelar?: (t: Turno) => void;
  onReprogramar?: (t: Turno) => void;
  /** Muestra el botón "Ver detalle"; detalleAbierto cambia el texto. */
  onDetalle?: (t: Turno) => void;
  detalleAbierto?: boolean;
  children?: ReactNode;
};

export function FilaTurno({ turno: t, vistaProfesional, onUnirse, onCancelar, onReprogramar, onDetalle, detalleAbierto, children }: Props) {
  const pago = resumenDePago(t);
  const otro = vistaProfesional
    ? t.pacienteNombre
      ? "Paciente: " + t.pacienteNombre
      : "Sin paciente aún"
    : "con " + (t.profesionalNombre || "Profesional #" + t.profesionalId);

  const esVideollamada = !!onUnirse && t.modalidad === "VIRTUAL" && t.estado === "CONFIRMADO";
  // En una teleconsulta no hay consultorio donde cobrar: el paciente paga antes de entrar (D-26).
  const debePagarParaEntrar = esVideollamada && !vistaProfesional && pago.puedePagar;
  const puedeUnirse = esVideollamada && !debePagarParaEntrar;
  const puedeReprogramar = onReprogramar && (t.estado === "CONFIRMADO" || t.estado === "DISPONIBLE");
  const puedeCancelar = onCancelar && t.estado !== "CANCELADO" && t.estado !== "FINALIZADO";

  return (
    <div className="fila">
      <div className="fila-info">
        <div className="fila-titulo">{fmtFecha(t.fechaHora)}</div>
        <div className="fila-detalle">
          {otro} · {modalidadLinda(t.modalidad)}
          {t.urgente && (
            <>
              {" · "}
              <strong>Urgente</strong>
            </>
          )}
          {t.obraSocial && ` · ${t.obraSocial} (${t.codigoAutorizacion ?? ""})`}
        </div>
        <Badge clase={t.estado}>{estadoLindo(t.estado)}</Badge>
        {pago.reembolsado ? (
          <span className="pill">Pago devuelto</span>
        ) : pago.pagado ? (
          <span className="pill pill-ok">{vistaProfesional ? "Pagado online" : "Pagado"}</span>
        ) : (
          pago.puedePagar && (
            <span className="pill pill-pendiente">
              {vistaProfesional ? "Cobrar en el consultorio " : "A pagar "}
              {fmtPesos(pago.aPagar)}
            </span>
          )
        )}
        {debePagarParaEntrar && <div className="fila-detalle">Para entrar a la videollamada, primero pagá la consulta.</div>}
        {children}
      </div>
      {(onDetalle || esVideollamada || puedeReprogramar || puedeCancelar) && (
        <div className="fila-acciones">
          {onDetalle && (
            <button type="button" className="btn-secondary btn-sm" aria-expanded={!!detalleAbierto} onClick={() => onDetalle(t)}>
              {detalleAbierto ? "Ocultar detalle" : "Ver detalle"}
            </button>
          )}
          {debePagarParaEntrar && onDetalle && !detalleAbierto && (
            <button type="button" className="btn-primary btn-sm" onClick={() => onDetalle(t)}>
              Pagá para unirte
            </button>
          )}
          {puedeUnirse && onUnirse && (
            <button type="button" className="btn-primary btn-sm" onClick={() => onUnirse(t)}>
              Unirse a la videollamada
            </button>
          )}
          {puedeReprogramar && (
            <button type="button" className="btn-secondary btn-sm" onClick={() => onReprogramar(t)}>
              Reprogramar
            </button>
          )}
          {puedeCancelar && (
            <button type="button" className="btn-danger btn-sm" onClick={() => onCancelar(t)}>
              Cancelar
            </button>
          )}
        </div>
      )}
    </div>
  );
}
