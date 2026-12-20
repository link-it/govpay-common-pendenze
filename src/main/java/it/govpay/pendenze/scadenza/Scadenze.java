package it.govpay.pendenze.scadenza;

import java.time.LocalDate;
import java.util.Optional;

import it.govpay.pendenze.entity.OpzionePagamento;
import it.govpay.pendenze.entity.Pendenza;

/**
 * Regole sulle scadenze di una pendenza, condivise da tutti i chiamanti.
 *
 * <p>Le varianti sui giorni ({@link LocalDate}) sono pure: nessun orologio, nessuna entity.
 * Le varianti su {@link Pendenza} leggono la scadenza della pendenza, quella della sua opzione
 * di pagamento e la data di creazione, ciascuna come giorno del proprio {@code OffsetDateTime}.</p>
 */
public final class Scadenze {

    /** Scadenza convenzionale lontana nel tempo, per quando nessuna scadenza e' nota. */
    public static final LocalDate NESSUNA_SCADENZA_NOTA = LocalDate.of(2999, 12, 31);

    private Scadenze() {
    }

    /**
     * Prima scadenza, in ordine cronologico, tra quella della pendenza e quella della sua opzione
     * di pagamento.
     *
     * @return vuoto se nessuna delle due e' valorizzata
     */
    public static Optional<LocalDate> risolviDataScadenzaEffettiva(LocalDate scadenzaPendenza,
            LocalDate scadenzaOpzione) {
        if (scadenzaPendenza == null) {
            return Optional.ofNullable(scadenzaOpzione);
        }
        if (scadenzaOpzione == null || scadenzaPendenza.isBefore(scadenzaOpzione)) {
            return Optional.of(scadenzaPendenza);
        }
        return Optional.of(scadenzaOpzione);
    }

    /** Come {@link #risolviDataScadenzaEffettiva(LocalDate, LocalDate)}, sui dati della pendenza. */
    public static Optional<LocalDate> risolviDataScadenzaEffettiva(Pendenza pendenza) {
        OpzionePagamento opzione = pendenza.getOpzionePagamento();
        return risolviDataScadenzaEffettiva(
                pendenza.getDataScadenza() == null ? null : pendenza.getDataScadenza().toLocalDate(),
                opzione == null ? null : opzione.getDataScadenza());
    }

    /**
     * {@code dueDate} della richiesta di pagamento. Precedenza, la prima disponibile:
     * {@code dataValidita}, scadenza effettiva, {@code dataCreazione} piu'
     * {@code giorniValiditaSenzaData} (se indicati), {@link #NESSUNA_SCADENZA_NOTA}.
     *
     * @param scadenzaEffettiva       vedi {@link #risolviDataScadenzaEffettiva(LocalDate, LocalDate)},
     *                                {@code null} se assente
     * @param giorniValiditaSenzaData {@code null} per non applicare il passo
     */
    public static LocalDate calcolaDueDate(LocalDate dataValidita, LocalDate scadenzaEffettiva,
            LocalDate dataCreazione, Integer giorniValiditaSenzaData) {
        if (dataValidita != null) {
            return dataValidita;
        }
        if (scadenzaEffettiva != null) {
            return scadenzaEffettiva;
        }
        if (giorniValiditaSenzaData != null && dataCreazione != null) {
            return dataCreazione.plusDays(giorniValiditaSenzaData);
        }
        return NESSUNA_SCADENZA_NOTA;
    }

    /** Come {@link #calcolaDueDate(LocalDate, LocalDate, LocalDate, Integer)}, sui dati della pendenza. */
    public static LocalDate calcolaDueDate(Pendenza pendenza, Integer giorniValiditaSenzaData) {
        return calcolaDueDate(
                pendenza.getDataValidita() == null ? null : pendenza.getDataValidita().toLocalDate(),
                risolviDataScadenzaEffettiva(pendenza).orElse(null),
                pendenza.getDataCreazione() == null ? null : pendenza.getDataCreazione().toLocalDate(),
                giorniValiditaSenzaData);
    }
}
