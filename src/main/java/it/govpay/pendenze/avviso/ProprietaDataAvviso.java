package it.govpay.pendenze.avviso;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.regex.Pattern;

import it.govpay.common.utils.DateTimePatterns;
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
 * <p>La data e' il giorno scritto, senza fuso orario. Formati letti: {@code yyyy-MM-dd},
 * facoltativamente seguito da {@code 'T'HH:mm}, con secondi, frazione di secondo e fuso
 * ({@code Z}, {@code +hh}, {@code +hhmm} o {@code +hh:mm}) — il core scrive
 * {@code yyyy-MM-dd'T'HH:mm} — oppure l'array {@code [anno, mese, giorno]}. Ogni altro testo
 * vale dato assente.</p>
 */
public record ProprietaDataAvviso(Boolean nascondiDataScadenzaAvviso, LocalDate dataScadenzaAvviso) {

    public static final ProprietaDataAvviso ASSENTI = new ProprietaDataAvviso(null, null);

    private static final String CAMPO_NASCONDI = "nascondiDataScadenzaAvviso";
    private static final String CAMPO_DATA = "dataScandenzaAvviso";
    private static final Pattern GIORNO_CON_ORARIO = Pattern.compile("^(\\d{4}-\\d{2}-\\d{2})"
            + "(?:T(?:[01]\\d|2[0-3]):[0-5]\\d(?::[0-5]\\d(?:\\.\\d{1,9})?)?(?:Z|[+-]\\d{2}(?::?[0-5]\\d)?)?)?$");
    private static final ZoneId FUSO = ZoneId.of(DateTimePatterns.DEFAULT_TIME_ZONE);
    private static final ObjectMapper OBJECT_MAPPER = JsonMapper.builder().build();

    public static ProprietaDataAvviso da(String proprietaJson) {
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
                var corrispondenza = GIORNO_CON_ORARIO.matcher(nodo.stringValue());
                return corrispondenza.matches() ? LocalDate.parse(corrispondenza.group(1)) : null;
            }
            if (nodo.isIntegralNumber() && nodo.canConvertToLong()) {
                LocalDate giorno = Instant.ofEpochMilli(nodo.longValue()).atZone(FUSO).toLocalDate();
                return giorno.getYear() >= 1 && giorno.getYear() <= 9999 ? giorno : null;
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
