package ar.com.mediconecta.historiaclinica.presentation;

import ar.com.mediconecta.historiaclinica.model.Diagnostico;
import ar.com.mediconecta.historiaclinica.model.HistoriaClinica;
import ar.com.mediconecta.historiaclinica.model.Receta;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Lo que devuelve GET /historia-clinica/{pacienteId}: un DTO propio, no las entidades JPA
 * (ADR 0010). Mismo JSON que antes; si una entidad suma un campo, no se publica sin querer.
 */
public record HistoriaClinicaResponse(Long pacienteId, List<DiagnosticoResponse> diagnosticos, List<RecetaResponse> recetas) {

    public record DiagnosticoResponse(Long id, Long pacienteId, String descripcion, LocalDateTime fecha) {}

    public record RecetaResponse(Long id, Long pacienteId, String medicamento, String indicaciones, LocalDateTime fecha) {}

    public static HistoriaClinicaResponse from(HistoriaClinica h) {
        List<Diagnostico> diagnosticos = h.getDiagnosticos() == null ? List.of() : h.getDiagnosticos();
        List<Receta> recetas = h.getRecetas() == null ? List.of() : h.getRecetas();
        return new HistoriaClinicaResponse(h.getPacienteId(),
                diagnosticos.stream().map(d -> new DiagnosticoResponse(d.getId(), d.getPacienteId(), d.getDescripcion(), d.getFecha())).toList(),
                recetas.stream().map(r -> new RecetaResponse(r.getId(), r.getPacienteId(), r.getMedicamento(), r.getIndicaciones(), r.getFecha())).toList());
    }
}
