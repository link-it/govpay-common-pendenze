package it.govpay.pendenze.avviso;

import java.time.LocalDate;

/**
 * Dati di input della stampa che prevalgono su quelli registrati sulla pendenza.
 *
 * @param nascondiDataScadenzaAvviso {@code true} nessuna data sull'avviso, {@code false} la data
 *                                   si determina anche se le proprieta' registrate chiedono di
 *                                   nasconderla, {@code null} decidono le proprieta' registrate
 * @param dataScadenzaAvviso         data da stampare in sostituzione di quella registrata,
 *                                   {@code null} per non indicarla
 */
public record InputDataAvviso(Boolean nascondiDataScadenzaAvviso, LocalDate dataScadenzaAvviso) {
}
