package it.govpay.pendenze.avviso;

import static it.govpay.pendenze.avviso.DataAvvisoPagamento.risolviDataAvviso;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class DataAvvisoPagamentoTest {

    private static final LocalDate D_INPUT = LocalDate.of(2026, 1, 1);
    private static final LocalDate D_PROPRIETA = LocalDate.of(2026, 2, 2);
    private static final LocalDate D_VALIDITA = LocalDate.of(2026, 3, 3);
    private static final LocalDate D_SCADENZA = LocalDate.of(2026, 4, 4);
    private static final LocalDate D_OPZIONE = LocalDate.of(2026, 5, 5);
    private static final LocalDate D_CREAZIONE = LocalDate.of(2026, 6, 6);

    private static final String PROPRIETA_DATA = "{\"dataScandenzaAvviso\":\"2026-02-02T00:00\"}";
    private static final String PROPRIETA_NASCONDI = "{\"nascondiDataScadenzaAvviso\":true,"
            + "\"dataScandenzaAvviso\":\"2026-02-02T00:00\"}";

    private static InputDataAvviso input(Boolean nascondi, LocalDate data) {
        return new InputDataAvviso(nascondi, data);
    }

    @Test
    @DisplayName("la data in input prevale su ogni valore registrato")
    void dataInInput() {
        assertThat(risolviDataAvviso(input(null, D_INPUT), PROPRIETA_DATA, D_VALIDITA, D_SCADENZA, D_OPZIONE,
                D_CREAZIONE, 10)).contains(D_INPUT);
    }

    @Test
    @DisplayName("senza input vale la data delle proprieta'")
    void dataDelleProprieta() {
        assertThat(risolviDataAvviso(null, PROPRIETA_DATA, D_VALIDITA, D_SCADENZA, D_OPZIONE, D_CREAZIONE, 10))
                .contains(D_PROPRIETA);
        assertThat(risolviDataAvviso(input(null, null), PROPRIETA_DATA, D_VALIDITA, D_SCADENZA, D_OPZIONE,
                D_CREAZIONE, 10)).contains(D_PROPRIETA);
    }

    @Test
    @DisplayName("senza data in input e nelle proprieta' vale dataValidita")
    void dataValidita() {
        assertThat(risolviDataAvviso(null, null, D_VALIDITA, D_SCADENZA, D_OPZIONE, D_CREAZIONE, 10))
                .contains(D_VALIDITA);
    }

    @Test
    @DisplayName("dataValidita gia' trascorsa si stampa comunque")
    void dataValiditaTrascorsa() {
        LocalDate trascorsa = LocalDate.now().minusYears(1);
        assertThat(risolviDataAvviso(null, null, trascorsa, D_SCADENZA, null, D_CREAZIONE, null))
                .contains(trascorsa);
    }

    @Test
    @DisplayName("senza dataValidita vale la scadenza della pendenza")
    void dataScadenza() {
        assertThat(risolviDataAvviso(null, null, null, D_SCADENZA, D_OPZIONE, D_CREAZIONE, 10))
                .contains(D_SCADENZA);
    }

    @Test
    @DisplayName("senza scadenza della pendenza vale quella dell'opzione")
    void scadenzaOpzione() {
        assertThat(risolviDataAvviso(null, null, null, null, D_OPZIONE, D_CREAZIONE, 10)).contains(D_OPZIONE);
    }

    @Test
    @DisplayName("in mancanza di ogni data si somma i giorni alla creazione, se indicati")
    void creazionePiuGiorni() {
        assertThat(risolviDataAvviso(null, null, null, null, null, D_CREAZIONE, 10))
                .contains(D_CREAZIONE.plusDays(10));
        assertThat(risolviDataAvviso(null, null, null, null, null, D_CREAZIONE, 0)).contains(D_CREAZIONE);
    }

    @Test
    @DisplayName("senza giorni, senza creazione o senza alcun dato l'avviso non ha data")
    void nessunaData() {
        assertThat(risolviDataAvviso(null, null, null, null, null, D_CREAZIONE, null)).isEmpty();
        assertThat(risolviDataAvviso(null, null, null, null, null, null, 10)).isEmpty();
        assertThat(risolviDataAvviso(null, null, null, null, null, null, null)).isEmpty();
    }

    @Test
    @DisplayName("il flag nelle proprieta' toglie la data anche se ce ne sono di registrate")
    void flagNelleProprieta() {
        assertThat(risolviDataAvviso(null, PROPRIETA_NASCONDI, D_VALIDITA, D_SCADENZA, D_OPZIONE, D_CREAZIONE, 10))
                .isEmpty();
    }

    @Test
    @DisplayName("il flag in input toglie la data anche con una data in input")
    void flagInInput() {
        assertThat(risolviDataAvviso(input(true, D_INPUT), null, D_VALIDITA, D_SCADENZA, D_OPZIONE, D_CREAZIONE,
                10)).isEmpty();
    }

    @Test
    @DisplayName("il flag false in input prevale su quello true delle proprieta'")
    void flagFalseInInputPrevaleSulleProprieta() {
        assertThat(risolviDataAvviso(input(false, null), PROPRIETA_NASCONDI, D_VALIDITA, D_SCADENZA, D_OPZIONE,
                D_CREAZIONE, 10)).contains(D_PROPRIETA);
    }

    @Test
    @DisplayName("il flag assente in input lascia decidere le proprieta'")
    void flagAssenteInInput() {
        assertThat(risolviDataAvviso(input(null, D_INPUT), PROPRIETA_NASCONDI, D_VALIDITA, D_SCADENZA, D_OPZIONE,
                D_CREAZIONE, 10)).isEmpty();
    }

    @Test
    @DisplayName("proprieta' malformate o illeggibili non impediscono di usare i dati registrati")
    void proprietaIllegibili() {
        assertThat(risolviDataAvviso(null, "{non json", D_VALIDITA, D_SCADENZA, D_OPZIONE, D_CREAZIONE, 10))
                .contains(D_VALIDITA);
    }
}
