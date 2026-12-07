import com.ibm.broker.javacompute.MbJavaComputeNode;
import com.ibm.broker.plugin.MbElement;
import com.ibm.broker.plugin.MbException;
import com.ibm.broker.plugin.MbMessage;
import com.ibm.broker.plugin.MbMessageAssembly;
import com.ibm.broker.plugin.MbOutputTerminal;

import java.io.ByteArrayInputStream;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.NodeList;

/**
 * JavaCompute node que recibe un mensaje en dominio BLOB (body crudo),
 * parsea el XML manualmente para detectar errores de formato y de fecha,
 * y responde siempre con un mensaje XML bien formado.
 *
 * Entrada esperada:
 *   <Message>
 *     <Name>Juan</Name>
 *     <Birthday>31/12/1985</Birthday>
 *   </Message>
 *
 * Respuesta de éxito:
 *   <Message>
 *     <Name>Juan</Name>
 *     <DiaSemana>Tu dia de nacimiento fue un MARTES</DiaSemana>
 *   </Message>
 *
 * Respuesta de error — mensaje inválido (XML malformado o campos faltantes):
 *   <Message>
 *     <Error>Mensaje Invalido</Error>
 *   </Message>
 *
 * Respuesta de error — fecha incorrecta:
 *   <Message>
 *     <Error>Formato de fecha incorrecto</Error>
 *   </Message>
 */
public class DiaSemanaJavaCompute extends MbJavaComputeNode {

    private static final String[] DIAS_SEMANA = {
        "DOMINGO", "LUNES", "MARTES", "MIERCOLES", "JUEVES", "VIERNES", "SABADO"
    };

    private static final String DATE_FORMAT = "dd/MM/yyyy";

    @Override
    public void evaluate(MbMessageAssembly inAssembly) throws MbException {

        MbOutputTerminal outTerminal = getOutputTerminal("out");

        MbMessage inMessage  = inAssembly.getMessage();
        MbMessage outMessage = new MbMessage();
        MbMessageAssembly outAssembly = new MbMessageAssembly(inAssembly, outMessage);

        try {
            // ----------------------------------------------------------------
            // 1. Leer el cuerpo crudo desde el dominio BLOB
            // ----------------------------------------------------------------
            MbElement blobRoot = inMessage.getRootElement()
                    .getFirstElementByPath("BLOB/BLOB");

            byte[] rawBytes = null;
            if (blobRoot != null) {
                Object val = blobRoot.getValue();
                if (val instanceof byte[]) {
                    rawBytes = (byte[]) val;
                }
            }

            if (rawBytes == null || rawBytes.length == 0) {
                buildErrorResponse(outMessage, "Mensaje Invalido");
                outTerminal.propagate(outAssembly);
                return;
            }

            // ----------------------------------------------------------------
            // 2. Parsear el XML del body — detecta XML malformado
            // ----------------------------------------------------------------
            Document doc;
            try {
                DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
                dbf.setNamespaceAware(false);
                DocumentBuilder db = dbf.newDocumentBuilder();
                doc = db.parse(new ByteArrayInputStream(rawBytes));
            } catch (Exception e) {
                // XML inválido / malformado
                buildErrorResponse(outMessage, "Mensaje Invalido");
                outTerminal.propagate(outAssembly);
                return;
            }

            // ----------------------------------------------------------------
            // 3. Validar estructura: <Message><Name/><Birthday/></Message>
            // ----------------------------------------------------------------
            org.w3c.dom.Element root = doc.getDocumentElement();
            if (root == null || !"Message".equals(root.getNodeName())) {
                buildErrorResponse(outMessage, "Mensaje Invalido");
                outTerminal.propagate(outAssembly);
                return;
            }

            String name     = getChildText(root, "Name");
            String birthday = getChildText(root, "Birthday");

            if (name == null || name.trim().isEmpty()
                    || birthday == null || birthday.trim().isEmpty()) {
                buildErrorResponse(outMessage, "Mensaje Invalido");
                outTerminal.propagate(outAssembly);
                return;
            }

            // ----------------------------------------------------------------
            // 4. Calcular el día de la semana — detecta fecha inválida
            // ----------------------------------------------------------------
            String diaSemana;
            try {
                diaSemana = calcularDiaSemana(birthday.trim());
            } catch (InvalidDateException e) {
                buildErrorResponse(outMessage, "Formato de fecha incorrecto");
                outTerminal.propagate(outAssembly);
                return;
            }

            // ----------------------------------------------------------------
            // 5. Construir respuesta de éxito en XMLNSC
            // ----------------------------------------------------------------
            MbElement outRoot     = outMessage.getRootElement();
            MbElement outXmlnsNew = outRoot.createElementAsLastChild("XMLNSC");
            MbElement outMsg      = outXmlnsNew.createElementAsLastChild(MbElement.TYPE_NAME, "Message", null);

            outMsg.createElementAsLastChild(MbElement.TYPE_NAME_VALUE, "Name",      name.trim());
            outMsg.createElementAsLastChild(MbElement.TYPE_NAME_VALUE, "DiaSemana",
                    "Tu dia de nacimiento fue un " + diaSemana);

        } catch (Exception e) {
            // Cualquier error inesperado → Mensaje Invalido
            try {
                buildErrorResponse(outMessage, "Mensaje Invalido");
            } catch (MbException mbe) {
                throw mbe;
            }
        }

        outTerminal.propagate(outAssembly);
    }

    // -------------------------------------------------------------------------
    // Construye <XMLNSC><Message><Error>...</Error></Message></XMLNSC>
    // -------------------------------------------------------------------------
    private void buildErrorResponse(MbMessage outMessage, String errorText) throws MbException {
        MbElement outRoot = outMessage.getRootElement();

        // Limpiar cualquier contenido previo
        MbElement existing = outRoot.getFirstElementByPath("XMLNSC");
        if (existing != null) {
            existing.delete();
        }

        MbElement outXmlns = outRoot.createElementAsLastChild("XMLNSC");
        MbElement outMsg   = outXmlns.createElementAsLastChild(MbElement.TYPE_NAME, "Message", null);
        outMsg.createElementAsLastChild(MbElement.TYPE_NAME_VALUE, "Error", errorText);
    }

    // -------------------------------------------------------------------------
    // Obtiene el texto de un hijo directo del elemento dado
    // -------------------------------------------------------------------------
    private String getChildText(org.w3c.dom.Element parent, String tagName) {
        NodeList list = parent.getElementsByTagName(tagName);
        if (list.getLength() == 0) {
            return null;
        }
        return list.item(0).getTextContent();
    }

    // -------------------------------------------------------------------------
    // Excepción interna para distinguir error de fecha del resto
    // -------------------------------------------------------------------------
    private static class InvalidDateException extends Exception {
        InvalidDateException(String message) {
            super(message);
        }
    }

    /**
     * Convierte "dd/MM/yyyy" al nombre del día de la semana en español.
     *
     * @param fechaStr fecha en formato "dd/MM/yyyy"
     * @return nombre del día (ej. "MARTES")
     * @throws InvalidDateException si el formato o el valor es inválido
     */
    private String calcularDiaSemana(String fechaStr) throws InvalidDateException {
        try {
            SimpleDateFormat sdf = new SimpleDateFormat(DATE_FORMAT, Locale.ENGLISH);
            sdf.setLenient(false);
            Date fecha = sdf.parse(fechaStr);

            Calendar cal = Calendar.getInstance();
            cal.setTime(fecha);

            int diaSemanaIndex = cal.get(Calendar.DAY_OF_WEEK); // 1=SUNDAY … 7=SATURDAY
            return DIAS_SEMANA[diaSemanaIndex - 1];

        } catch (ParseException e) {
            throw new InvalidDateException(
                    "Formato de fecha invalido: '" + fechaStr + "'. Se esperaba dd/MM/yyyy.");
        }
    }
}
