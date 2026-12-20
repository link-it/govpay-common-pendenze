package it.govpay.pendenze.avviso.esterno;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import it.govpay.pendenze.avviso.ProprietaDataAvviso;

/** Il parser delle proprieta' si usa da fuori del package, come fanno i chiamanti della libreria. */
class ProprietaDataAvvisoPubblicaTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"dataScandenzaAvviso\":\"2027-03-31\"}",
            "{\"dataScandenzaAvviso\":\"2027-03-31T00:00\"}",
            "{\"dataScandenzaAvviso\":[2027,3,31]}",
            "{\"dataScandenzaAvviso\":\"2027-03-31T23:30:00Z\"}",
            "{\"dataScandenzaAvviso\":\"2027-03-31T00:00:00+01:00\"}",
            "{\"dataScandenzaAvviso\":\"2027-03-31T00:00:00.000+0100\"}",
            "{\"dataScandenzaAvviso\":1806444000000}" })
    @DisplayName("la data si legge in tutti i formati scritti dal core e dal wrapper v2")
    void leggeLaData(String proprieta) {
        assertThat(ProprietaDataAvviso.da(proprieta).dataScadenzaAvviso()).isEqualTo(LocalDate.of(2027, 3, 31));
    }

    @ParameterizedTest
    @CsvSource({
            "1806444000000, 2027-03-31",
            "1806443999999, 2027-03-30",
            "1806530399999, 2027-03-31",
            "1806530400000, 2027-04-01",
            "0, 1970-01-01" })
    @DisplayName("un timestamp in millisecondi vale il giorno in Europe/Rome")
    void leggeIlTimestampNelFusoDiRoma(String millisecondi, LocalDate atteso) {
        assertThat(ProprietaDataAvviso.da("{\"dataScandenzaAvviso\":" + millisecondi + "}").dataScadenzaAvviso())
                .isEqualTo(atteso);
    }

    @ParameterizedTest
    @ValueSource(strings = { "1806444000000.5", "9223372036854775807", "99999999999999999999999",
            "{\"dataScandenzaAvviso\":true}" })
    @DisplayName("un numero non intero o fuori intervallo vale dato assente")
    void numeroNonValidoVaDatoAssente(String valore) {
        String proprieta = valore.startsWith("{") ? valore : "{\"dataScandenzaAvviso\":" + valore + "}";
        assertThat(ProprietaDataAvviso.da(proprieta).dataScadenzaAvviso()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = { "{\"dataScandenzaAvviso\":\"2027-02-30\"}", "{\"dataScandenzaAvviso\":\"domani\"}",
            "non e' json", "[]", "" })
    @DisplayName("un valore non riconoscibile vale dato assente, senza eccezioni")
    void valoreNonRiconoscibileVaDatoAssente(String proprieta) {
        assertThat(ProprietaDataAvviso.da(proprieta)).isEqualTo(ProprietaDataAvviso.ASSENTI);
    }

    @ParameterizedTest
    @ValueSource(strings = { "true", "false" })
    @DisplayName("il flag si legge solo se e' un booleano")
    void leggeIlFlag(String valore) {
        assertThat(ProprietaDataAvviso.da("{\"nascondiDataScadenzaAvviso\":" + valore + "}")
                .nascondiDataScadenzaAvviso()).isEqualTo(Boolean.valueOf(valore));
        assertThat(ProprietaDataAvviso.da("{\"nascondiDataScadenzaAvviso\":\"" + valore + "\"}")
                .nascondiDataScadenzaAvviso()).isNull();
    }
}
