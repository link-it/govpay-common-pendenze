package it.govpay.pendenze.avviso;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class ProprietaDataAvvisoTest {

    private static final LocalDate GIORNO = LocalDate.of(2026, 12, 31);

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "{\"dataScandenzaAvviso\":\"2026-12-31T00:00\"}",
            "{\"dataScandenzaAvviso\":\"2026-12-31\"}",
            "{\"dataScandenzaAvviso\":\"2026-12-31T00:00:00\"}",
            "{\"dataScandenzaAvviso\":\"2026-12-31T00:00:00.000+0100\"}",
            "{\"dataScandenzaAvviso\":\"2026-12-31T23:30:00Z\"}",
            "{\"dataScandenzaAvviso\":\"2026-12-31T23:30:00+01:00\"}",
            "{\"dataScandenzaAvviso\":\"2026-12-31T23:30+01\"}",
            "{\"dataScandenzaAvviso\":\"2026-12-31T23:59:59.123456\"}",
            "{\"dataScandenzaAvviso\":[2026,12,31]}" })
    @DisplayName("la data e' il giorno scritto, nei formati del core e del wrapper v2")
    void leggeIlGiornoScritto(String json) {
        assertThat(ProprietaDataAvviso.da(json).dataScadenzaAvviso()).isEqualTo(GIORNO);
    }

    @Test
    @DisplayName("il flag e gli altri campi delle proprieta' si leggono senza interferire")
    void leggeIlFlagEIgnoraIlResto() {
        ProprietaDataAvviso proprieta = ProprietaDataAvviso.da("{\"linguaSecondaria\":\"DE\","
                + "\"informativaImportoAvviso\":\"x\",\"nascondiDataScadenzaAvviso\":true,"
                + "\"dataScandenzaAvviso\":\"2026-12-31T00:00\",\"descrizioneImporto\":[{\"a\":1}]}");

        assertThat(proprieta.nascondiDataScadenzaAvviso()).isTrue();
        assertThat(proprieta.dataScadenzaAvviso()).isEqualTo(GIORNO);
    }

    @Test
    @DisplayName("il flag false si legge come false e non come assente")
    void flagFalse() {
        assertThat(ProprietaDataAvviso.da("{\"nascondiDataScadenzaAvviso\":false}")
                .nascondiDataScadenzaAvviso()).isFalse();
    }

    @Test
    @DisplayName("un timestamp in millisecondi si legge come giorno in Europe/Rome")
    void timestampInMillisecondi() {
        assertThat(ProprietaDataAvviso.da("{\"dataScandenzaAvviso\":1798675200000}").dataScadenzaAvviso())
                .isEqualTo(LocalDate.of(2026, 12, 31));
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @NullSource
    @ValueSource(strings = { "", "   ", "non e' json", "{\"dataScandenzaAvviso\":", "[]", "\"testo\"", "42", "{}",
            "{\"dataScandenzaAvviso\":null}", "{\"dataScandenzaAvviso\":\"\"}",
            "{\"dataScandenzaAvviso\":\"31/12/2026\"}", "{\"dataScandenzaAvviso\":\"2026-12-31pippo\"}",
            "{\"dataScandenzaAvviso\":\"2026-12-31T99:99\"}", "{\"dataScandenzaAvviso\":\"2026-12-31T24:00\"}",
            "{\"dataScandenzaAvviso\":\"2026-12-31T00:00pippo\"}", "{\"dataScandenzaAvviso\":\"2026-12-31T00\"}",
            "{\"dataScandenzaAvviso\":\"2026-12-31/2027-01-01\"}", "{\"dataScandenzaAvviso\":\"2026-12-31 00:00\"}",
            "{\"dataScandenzaAvviso\":\" 2026-12-31 \"}", "{\"dataScandenzaAvviso\":\"2026-13-45\"}",
            "{\"dataScandenzaAvviso\":[2026,13,45]}", "{\"dataScandenzaAvviso\":[2026,12]}",
            "{\"dataScandenzaAvviso\":[\"2026\",\"12\",\"31\"]}",
            "{\"dataScandenzaAvviso\":{\"anno\":2026}}", "{\"nascondiDataScadenzaAvviso\":\"true\"}" })
    @DisplayName("JSON assente, malformato o valori non riconoscibili valgono dato assente")
    void datoAssente(String json) {
        assertThat(ProprietaDataAvviso.da(json)).isEqualTo(ProprietaDataAvviso.ASSENTI);
    }
}
