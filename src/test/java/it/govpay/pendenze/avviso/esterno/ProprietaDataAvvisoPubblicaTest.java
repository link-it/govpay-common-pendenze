package it.govpay.pendenze.avviso.esterno;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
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
            "{\"dataScandenzaAvviso\":\"2027-03-31T00:00:00.000+0100\"}" })
    @DisplayName("la data si legge in tutti i formati scritti dal core e dal wrapper v2")
    void leggeLaData(String proprieta) {
        assertThat(ProprietaDataAvviso.da(proprieta).dataScadenzaAvviso()).isEqualTo(LocalDate.of(2027, 3, 31));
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
