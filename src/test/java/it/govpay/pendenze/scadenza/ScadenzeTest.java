package it.govpay.pendenze.scadenza;

import static it.govpay.pendenze.scadenza.Scadenze.NESSUNA_SCADENZA_NOTA;
import static it.govpay.pendenze.scadenza.Scadenze.calcolaDueDate;
import static it.govpay.pendenze.scadenza.Scadenze.risolviDataScadenzaEffettiva;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import it.govpay.pendenze.entity.OpzionePagamento;
import it.govpay.pendenze.entity.Pendenza;

class ScadenzeTest {

    private static final LocalDate VALIDITA = LocalDate.of(2026, 12, 31);
    private static final LocalDate SCADENZA_PENDENZA = LocalDate.of(2026, 11, 30);
    private static final LocalDate SCADENZA_OPZIONE = LocalDate.of(2026, 10, 31);
    private static final LocalDate CREAZIONE = LocalDate.of(2026, 6, 6);

    private static OffsetDateTime mezzanotte(LocalDate giorno) {
        return giorno.atStartOfDay().atOffset(ZoneOffset.ofHours(1));
    }

    @Test
    @DisplayName("la scadenza effettiva e' la prima in ordine cronologico, qualunque sia la sua origine")
    void effettivaLaPiuVicina() {
        assertThat(risolviDataScadenzaEffettiva(SCADENZA_PENDENZA, SCADENZA_OPZIONE)).contains(SCADENZA_OPZIONE);
        assertThat(risolviDataScadenzaEffettiva(SCADENZA_OPZIONE, SCADENZA_PENDENZA)).contains(SCADENZA_OPZIONE);
        assertThat(risolviDataScadenzaEffettiva(SCADENZA_OPZIONE, SCADENZA_OPZIONE)).contains(SCADENZA_OPZIONE);
    }

    @Test
    @DisplayName("con una sola scadenza valorizzata e' quella, senza nessuna e' vuota")
    void effettivaConUnaSolaOSenzaScadenze() {
        assertThat(risolviDataScadenzaEffettiva(SCADENZA_PENDENZA, null)).contains(SCADENZA_PENDENZA);
        assertThat(risolviDataScadenzaEffettiva(null, SCADENZA_OPZIONE)).contains(SCADENZA_OPZIONE);
        assertThat(risolviDataScadenzaEffettiva(null, null)).isEmpty();
    }

    @Test
    @DisplayName("la scadenza effettiva di una Pendenza legge la pendenza e la sua opzione")
    void effettivaDaPendenza() {
        Pendenza pendenza = new Pendenza();
        pendenza.setDataScadenza(mezzanotte(SCADENZA_PENDENZA));
        assertThat(risolviDataScadenzaEffettiva(pendenza)).contains(SCADENZA_PENDENZA);

        OpzionePagamento opzione = new OpzionePagamento();
        opzione.setDataScadenza(SCADENZA_OPZIONE);
        pendenza.setOpzionePagamento(opzione);
        assertThat(risolviDataScadenzaEffettiva(pendenza)).contains(SCADENZA_OPZIONE);

        assertThat(risolviDataScadenzaEffettiva(new Pendenza())).isEmpty();
    }

    @Test
    @DisplayName("dueDate: dataValidita prevale anche se successiva alla scadenza effettiva")
    void dueDateDataValiditaPrevale() {
        assertThat(calcolaDueDate(VALIDITA, SCADENZA_OPZIONE, CREAZIONE, 10)).isEqualTo(VALIDITA);
    }

    @Test
    @DisplayName("dueDate: senza dataValidita vale la scadenza effettiva")
    void dueDateScadenzaEffettiva() {
        assertThat(calcolaDueDate(null, SCADENZA_OPZIONE, CREAZIONE, 10)).isEqualTo(SCADENZA_OPZIONE);
    }

    @Test
    @DisplayName("dueDate: senza date vale la creazione piu' i giorni, se indicati")
    void dueDateCreazionePiuGiorni() {
        assertThat(calcolaDueDate(null, null, CREAZIONE, 10)).isEqualTo(CREAZIONE.plusDays(10));
        assertThat(calcolaDueDate(null, null, CREAZIONE, 0)).isEqualTo(CREAZIONE);
    }

    @Test
    @DisplayName("dueDate: senza giorni o senza creazione vale la scadenza convenzionale")
    void dueDateNessunaScadenzaNota() {
        assertThat(calcolaDueDate(null, null, CREAZIONE, null)).isEqualTo(NESSUNA_SCADENZA_NOTA);
        assertThat(calcolaDueDate(null, null, null, 10)).isEqualTo(NESSUNA_SCADENZA_NOTA);
        assertThat(NESSUNA_SCADENZA_NOTA).isEqualTo(LocalDate.of(2999, 12, 31));
    }

    @Test
    @DisplayName("dueDate di una Pendenza: dataValidita, poi la prima scadenza tra pendenza e opzione")
    void dueDateDaPendenza() {
        Pendenza pendenza = new Pendenza();
        pendenza.setDataCreazione(mezzanotte(CREAZIONE));
        OpzionePagamento opzione = new OpzionePagamento();
        opzione.setDataScadenza(SCADENZA_OPZIONE);
        pendenza.setOpzionePagamento(opzione);
        pendenza.setDataScadenza(mezzanotte(SCADENZA_PENDENZA));

        assertThat(calcolaDueDate(pendenza, 10)).isEqualTo(SCADENZA_OPZIONE);

        pendenza.setDataValidita(mezzanotte(VALIDITA));
        assertThat(calcolaDueDate(pendenza, 10)).isEqualTo(VALIDITA);

        assertThat(calcolaDueDate(new Pendenza(), null)).isEqualTo(NESSUNA_SCADENZA_NOTA);
    }
}
