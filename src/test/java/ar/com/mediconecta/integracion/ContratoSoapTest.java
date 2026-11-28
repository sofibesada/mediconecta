package ar.com.mediconecta.integracion;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.restassured.response.Response;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.Source;
import javax.xml.transform.dom.DOMSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * Prueba de contrato del canal SOAP (sistema legado de obras sociales): las respuestas de cada
 * operación que usa MediConecta se validan contra el esquema XSD del WSDL PUBLICADO. Si el legado
 * cambia un elemento, un tipo o un nombre, esta prueba falla antes que la integración.
 *
 * Corre con -Dapi.base=... (contra el sistema levantado).
 */
@EnabledIfSystemProperty(named = "api.base", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ContratoSoapTest {

    private static final String SOAP = "http://schemas.xmlsoap.org/soap/envelope/";
    private static final String XSD = XMLConstants.W3C_XML_SCHEMA_NS_URI;

    private String url;
    private String ns;
    private Schema esquema;

    @BeforeAll
    void cargarElContratoPublicado() throws Exception {
        url = System.getProperty("api.base").replace("/mediconecta/api", "/obras-sociales-mock/ObrasSociales");
        Document wsdl = xml(given().get(url + "?wsdl").then().statusCode(200).extract().asString());
        ns = wsdl.getDocumentElement().getAttribute("targetNamespace");
        assertFalse(ns.isBlank(), "el WSDL declara su targetNamespace");

        // Esquemas en línea (wsdl:types) y, si los hay, los importados por schemaLocation.
        List<Source> fuentes = new ArrayList<>();
        NodeList schemas = wsdl.getElementsByTagNameNS(XSD, "schema");
        for (int i = 0; i < schemas.getLength(); i++) {
            Element schema = (Element) schemas.item(i);
            fuentes.add(new DOMSource(schema, url + "?wsdl"));
            NodeList imports = schema.getElementsByTagNameNS(XSD, "import");
            for (int j = 0; j < imports.getLength(); j++) {
                String ubicacion = ((Element) imports.item(j)).getAttribute("schemaLocation");
                if (!ubicacion.isBlank()) {
                    String xsdUrl = URI.create(url).resolve(ubicacion).toString();
                    fuentes.add(new DOMSource(xml(given().get(xsdUrl).then().statusCode(200).extract().asString()), xsdUrl));
                }
            }
        }
        assertFalse(fuentes.isEmpty(), "el WSDL publica su esquema");
        SchemaFactory fabrica = SchemaFactory.newInstance(XSD);
        fabrica.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        fabrica.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        esquema = fabrica.newSchema(fuentes.toArray(new Source[0]));
    }

    @Test
    void listarObrasSocialesCumpleElContrato() throws Exception {
        Element respuesta = llamar("listarObrasSociales", "");
        assertCumpleElContrato(respuesta);
        assertTrue(respuesta.getElementsByTagName("obraSocial").getLength() > 0, "devuelve obras sociales");
    }

    @Test
    void consultarCoberturaCumpleElContrato() throws Exception {
        Element respuesta = llamar("consultarCobertura", "<obraSocial>OSDE</obraSocial><numeroAfiliado>12345678</numeroAfiliado>");
        assertCumpleElContrato(respuesta);
        assertEquals(1, respuesta.getElementsByTagName("resultado").getLength());
    }

    @Test
    void autorizarPrestacionCumpleElContrato() throws Exception {
        Element respuesta = llamar("autorizarPrestacion", "<obraSocial>OSDE</obraSocial><numeroAfiliado>12345678</numeroAfiliado>"
                + "<codigoPrestacion>420101</codigoPrestacion><fechaPrestacion>2027-03-01</fechaPrestacion>"
                + "<referencia>contrato-" + System.nanoTime() + "</referencia>");
        assertCumpleElContrato(respuesta);
    }

    @Test
    void consultarCoberturaDeMedicamentosCumpleElContrato() throws Exception {
        Element respuesta = llamar("consultarCoberturaMedicamentos", "<obraSocial>OSDE</obraSocial><numeroAfiliado>12345678</numeroAfiliado>"
                + "<medicamento>Enalapril 10mg</medicamento><medicamento>Ibuprofeno 400mg</medicamento>");
        assertCumpleElContrato(respuesta);
    }

    @Test
    void registrarReclamoCumpleElContrato() throws Exception {
        Element respuesta = llamar("registrarReclamo", "<obraSocial>OSDE</obraSocial><numeroAfiliado>12345678</numeroAfiliado>"
                + "<codigoAutorizacion>AUT-1</codigoAutorizacion><importe>1500.00</importe>"
                + "<referencia>contrato-" + System.nanoTime() + "</referencia>");
        assertCumpleElContrato(respuesta);
    }

    @Test
    void unPedidoInvalidoDevuelveUnSoapFaultConSuEstructura() throws Exception {
        Response r = given().contentType("text/xml; charset=utf-8").body(sobre("operacionQueNoExiste", "")).post(url);
        assertEquals(500, r.statusCode(), "SOAP 1.1: los Fault viajan con HTTP 500");
        Element fault = primerHijo(cuerpo(xml(r.asString())));
        assertEquals("Fault", fault.getLocalName());
        assertEquals(SOAP, fault.getNamespaceURI());
        assertEquals(1, fault.getElementsByTagName("faultcode").getLength(), "el Fault trae faultcode");
        assertEquals(1, fault.getElementsByTagName("faultstring").getLength(), "el Fault trae faultstring");
    }

    // ---------------------------------------------------------------- ayudas

    private Element llamar(String operacion, String parametros) throws Exception {
        Response r = given().contentType("text/xml; charset=utf-8").body(sobre(operacion, parametros)).post(url);
        assertEquals(200, r.statusCode(), r.asString());
        Element respuesta = primerHijo(cuerpo(xml(r.asString())));
        assertEquals(operacion + "Response", respuesta.getLocalName(), "el nombre de la respuesta");
        assertEquals(ns, respuesta.getNamespaceURI(), "el namespace del contrato");
        return respuesta;
    }

    private void assertCumpleElContrato(Element respuesta) {
        try {
            esquema.newValidator().validate(new DOMSource(respuesta));
        } catch (Exception e) {
            throw new AssertionError("La respuesta " + respuesta.getLocalName() + " no cumple el XSD del WSDL: " + e.getMessage(), e);
        }
    }

    private String sobre(String operacion, String parametros) {
        return "<soapenv:Envelope xmlns:soapenv=\"" + SOAP + "\" xmlns:ws=\"" + ns + "\">"
                + "<soapenv:Body><ws:" + operacion + ">" + parametros + "</ws:" + operacion + "></soapenv:Body></soapenv:Envelope>";
    }

    private static Element cuerpo(Document sobre) {
        NodeList bodies = sobre.getElementsByTagNameNS(SOAP, "Body");
        assertEquals(1, bodies.getLength(), "un solo soap:Body");
        return (Element) bodies.item(0);
    }

    private static Element primerHijo(Element padre) {
        for (Node n = padre.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n.getNodeType() == Node.ELEMENT_NODE) {
                return (Element) n;
            }
        }
        throw new AssertionError("El soap:Body vino vacío");
    }

    private static Document xml(String texto) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        Document d = f.newDocumentBuilder().parse(new ByteArrayInputStream(texto.getBytes(StandardCharsets.UTF_8)));
        assertNotNull(d.getDocumentElement());
        return d;
    }
}
