package ar.com.mediconecta.obrassociales.presentation;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** D-17: un dato inválido se rechaza antes de consultar al legado (400 y no 503). */
class CoberturaResourceTest {

    @Test
    void unaObraSocialYUnAfiliadoNormalesPasan() {
        assertDoesNotThrow(() -> CoberturaResource.validarFormato("OSDE", "12345678"));
        assertDoesNotThrow(() -> CoberturaResource.validarFormato("SWISS_MEDICAL", "1"));
    }

    @ParameterizedTest
    @CsvSource({
            "osde, 12345678",          // minúsculas: no es un código
            "O, 12345678",             // demasiado corto
            "OS\u001bDE, 12345678",    // carácter de control (rompía el XML del SOAP)
            "OSDE, 1234-5678",         // el afiliado solo lleva números
            "OSDE, 123456789012345678901", // más de 20 dígitos
            "OSDE, 12\u001e34"})
    void unDatoInvalidoSeRechazaSinConsultarAlLegado(String obraSocial, String afiliado) {
        assertThrows(IllegalArgumentException.class, () -> CoberturaResource.validarFormato(obraSocial, afiliado));
    }
}
