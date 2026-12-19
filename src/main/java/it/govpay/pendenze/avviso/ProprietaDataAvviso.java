package it.govpay.pendenze.avviso;

import java.time.LocalDate;
import java.util.regex.Pattern;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * I due dati di stampa letti dal JSON {@code proprieta} della pendenza:
 * {@code nascondiDataScadenzaAvviso} e {@code dataScandenzaAvviso} (con il refuso del core).
 *
 * <p>Gli altri campi sono ignorati. Un JSON assente, vuoto, malformato o che non e' un oggetto,
 * come un valore non riconoscibile, vale "dato assente": nessuna eccezione.</p>
 *
 * <p>La data e' il giorno scritto, senza fuso orario. Formati letti: {@code yyyy-MM-dd}
 * seguito da un eventuale orario, anche con secondi, millisecondi e fuso (il core scrive
 * {@code yyyy-MM-dd'T'HH:mm}), oppure l'array {@code [anno, mese, giorno]}.</p>
 */
record ProprietaDataAvviso(Boolean nascondiDataScadenzaAvviso, LocalDate dataScadenzaAvviso) {

    static final ProprietaDataAvviso ASSENTI = new ProprietaDataAvviso(null, null);

    private static final String CAMPO_NASCONDI = "nascondiDataScadenzaAvviso";
    private static final String CAMPO_DATA = "dataScandenzaAvviso";
    private static final Pattern GIORNO_INIZIALE = Pattern.compile("^(\\d{4}-\\d{2}-\\d{2})(?:\\D.*)?$");
    private static final ObjectMapper OBJECT_MAPPER = JsonMapper.builder().build();

    static ProprietaDataAvviso da(String proprietaJson) {
        if (proprietaJson == null || proprietaJson.isBlank()) {
            return ASSENTI;
        }
        JsonNode radice;
        try {
            radice = OBJECT_MAPPER.readTree(proprietaJson);
        } catch (JacksonException e) {
            return ASSENTI;
        }
        if (radice == null || !radice.isObject()) {
            return ASSENTI;
        }
        JsonNode nascondi = radice.get(CAMPO_NASCONDI);
        return new ProprietaDataAvviso(
                nascondi != null && nascondi.isBoolean() ? nascondi.booleanValue() : null,
                giorno(radice.get(CAMPO_DATA)));
    }

    private static LocalDate giorno(JsonNode nodo) {
        if (nodo == null) {
            return null;
        }
        try {
            if (nodo.isString()) {
                var corrispondenza = GIORNO_INIZIALE.matcher(nodo.stringValue().trim());
                return corrispondenza.matches() ? LocalDate.parse(corrispondenza.group(1)) : null;
            }
            if (nodo.isArray() && nodo.size() == 3 && nodo.get(0).isInt() && nodo.get(1).isInt()
                    && nodo.get(2).isInt()) {
                return LocalDate.of(nodo.get(0).intValue(), nodo.get(1).intValue(), nodo.get(2).intValue());
            }
        } catch (java.time.DateTimeException e) {
            return null;
        }
        return null;
    }
}
