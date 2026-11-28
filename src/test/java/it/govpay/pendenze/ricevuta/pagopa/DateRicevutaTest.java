package it.govpay.pendenze.ricevuta.pagopa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import it.govpay.pendenze.ricevuta.pagopa.adapter.DataTypeAdapterCXF;

class DateRicevutaTest {

    @ParameterizedTest(name = "{0} -> {1}")
    @DisplayName("Un valore con offset e' convertito in ora Europe/Rome, uno senza offset resta invariato")
    @CsvSource({
            "2026-07-15T00:30:00,           2026-07-15T00:30:00",
            "2026-01-15T00:30:00,           2026-01-15T00:30:00",
            "2026-07-15T00:30,              2026-07-15T00:30:00",
            "2026-07-15T00:30:00+02:00,     2026-07-15T00:30:00",
            "2026-01-15T00:30:00+01:00,     2026-01-15T00:30:00",
            "2026-07-14T22:30:00Z,          2026-07-15T00:30:00",
            "2026-01-14T23:30:00Z,          2026-01-15T00:30:00",
            "2026-07-14T22:30:00.614239Z,   2026-07-15T00:30:00.614239",
            "2026-07-15T00:30:00+01:00,     2026-07-15T01:30:00",
            "2026-07-15T04:00:00+05:30,     2026-07-15T00:30:00",
            "2026-07-14T17:30:00-05:00,     2026-07-15T00:30:00",
            "2026-12-31T23:30:00Z,          2027-01-01T00:30:00",
            // passaggio all'ora legale
            "2026-03-29T00:59:59Z,          2026-03-29T01:59:59",
            "2026-03-29T01:00:00Z,          2026-03-29T03:00:00",
            // ritorno all'ora solare: la stessa ora locale per due istanti distinti
            "2026-10-25T00:30:00Z,          2026-10-25T02:30:00",
            "2026-10-25T01:30:00Z,          2026-10-25T02:30:00" })
    void dataOraInOraItaliana(String valore, LocalDateTime attesa) {
        assertThat(DataTypeAdapterCXF.parseLocalDateTime(valore)).isEqualTo(attesa);
    }

    @ParameterizedTest(name = "[{index}] \"{0}\"")
    @DisplayName("Un valore assente non ha data")
    @NullAndEmptySource
    void valoreAssente(String valore) {
        assertThat(DataTypeAdapterCXF.parseLocalDateTime(valore)).isNull();
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("Un valore non valido e' rifiutato")
    @ValueSource(strings = { "2026-07-15", "2026-07-15 00:30:00Z", "2026-02-30T10:00:00Z" })
    void valoreNonValido(String valore) {
        assertThatThrownBy(() -> DataTypeAdapterCXF.parseLocalDateTime(valore))
                .isInstanceOf(DateTimeParseException.class);
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @DisplayName("La data di pagamento letta da una RT e riscritta e' in ora Europe/Rome")
    @CsvSource({
            "2026-07-14T22:30:00Z,          2026-07-15T00:30:00",
            "2026-09-01T10:00:00.000+02:00, 2026-09-01T10:00:00",
            "2026-09-01T10:00:00,           2026-09-01T10:00:00" })
    void dataPagamentoDellaRicevuta(String valore, LocalDateTime attesa) throws Exception {
        String xml = new String(fixture("rt-v2_2-ok.xml"), StandardCharsets.UTF_8)
                .replace("2026-09-01T10:00:00.000+02:00", valore);

        var richiesta = JaxbUtils.toPaSendRTV2RequestRT(xml.getBytes(StandardCharsets.UTF_8));

        assertThat(richiesta.getReceipt().getPaymentDateTime()).isEqualTo(attesa);
        assertThat(DataTypeAdapterCXF.printLocalDateTime(richiesta.getReceipt().getPaymentDateTime()))
                .isEqualTo(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss").format(attesa));
    }

    private static byte[] fixture(String nome) throws IOException {
        try (InputStream in = DateRicevutaTest.class.getResourceAsStream("/rt/" + nome)) {
            return in.readAllBytes();
        }
    }
}
