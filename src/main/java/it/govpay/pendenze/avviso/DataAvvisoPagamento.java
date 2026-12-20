package it.govpay.pendenze.avviso;

import java.time.LocalDate;
import java.util.Optional;

/**
 * Data da stampare sull'avviso di pagamento. Funzione pura: nessun orologio, nessuna entity.
 *
 * <p>Precedenza, la prima che da' un risultato:</p>
 * <ol>
 *   <li>{@code nascondiDataScadenzaAvviso}, dall'input e in sua assenza dalle proprieta': se
 *       {@code true} nessuna data</li>
 *   <li>data in input</li>
 *   <li>{@code dataScandenzaAvviso} delle proprieta'</li>
 *   <li>{@code dataValidita}, anche se gia' trascorsa</li>
 *   <li>{@code dataScadenza} della pendenza</li>
 *   <li>scadenza dell'opzione di pagamento</li>
 *   <li>{@code dataCreazione} piu' {@code giorniValiditaSenzaData}, se il numero di giorni e'
 *       indicato</li>
 * </ol>
 *
 * <p>Le date sono giorni: chi chiama le converte dai propri istanti con il fuso Europe/Rome.</p>
 */
public final class DataAvvisoPagamento {

    private DataAvvisoPagamento() {
    }

    /**
     * @param input                   dati di input della stampa, {@code null} se non ce ne sono
     * @param proprietaJson           JSON {@code proprieta} della pendenza, {@code null} se assente
     * @param dataValidita            {@code Pendenza.dataValidita}
     * @param dataScadenza            {@code Pendenza.dataScadenza}
     * @param scadenzaOpzione         scadenza dell'opzione di pagamento, {@code null} se non prevista
     * @param dataCreazione           {@code Pendenza.dataCreazione}
     * @param giorniValiditaSenzaData giorni da sommare alla data di creazione in mancanza di ogni
     *                                altra data, {@code null} per non applicare il passo
     * @return la data da stampare, vuoto se l'avviso non ne riporta alcuna
     */
    public static Optional<LocalDate> risolviDataAvviso(InputDataAvviso input, String proprietaJson,
            LocalDate dataValidita, LocalDate dataScadenza, LocalDate scadenzaOpzione, LocalDate dataCreazione,
            Integer giorniValiditaSenzaData) {
        ProprietaDataAvviso proprieta = ProprietaDataAvviso.da(proprietaJson);

        Boolean nascondi = input != null && input.nascondiDataScadenzaAvviso() != null
                ? input.nascondiDataScadenzaAvviso() : proprieta.nascondiDataScadenzaAvviso();
        if (Boolean.TRUE.equals(nascondi)) {
            return Optional.empty();
        }
        if (input != null && input.dataScadenzaAvviso() != null) {
            return Optional.of(input.dataScadenzaAvviso());
        }
        if (proprieta.dataScadenzaAvviso() != null) {
            return Optional.of(proprieta.dataScadenzaAvviso());
        }
        if (dataValidita != null) {
            return Optional.of(dataValidita);
        }
        if (dataScadenza != null) {
            return Optional.of(dataScadenza);
        }
        if (scadenzaOpzione != null) {
            return Optional.of(scadenzaOpzione);
        }
        if (dataCreazione != null && giorniValiditaSenzaData != null) {
            return Optional.of(dataCreazione.plusDays(giorniValiditaSenzaData));
        }
        return Optional.empty();
    }
}
