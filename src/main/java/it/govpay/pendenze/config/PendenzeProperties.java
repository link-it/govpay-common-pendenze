package it.govpay.pendenze.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configurazione della libreria di gestione delle pendenze.
 *
 * @param giorniMassimiDataPubblicazione giorni oltre i quali una data di pubblicazione futura e'
 *                   rifiutata. Default 7: la data deve restare entro la finestra con cui il batch ACA
 *                   prende in carico le posizioni.
 * @param attesaMassimaBlocco attesa massima del blocco su una posizione debitoria occupata da
 *                   un'altra transazione. Default 5 secondi.
 */
@ConfigurationProperties("govpay.pendenze")
public record PendenzeProperties(Integer giorniMassimiDataPubblicazione, Duration attesaMassimaBlocco) {

    /** Giorni massimi tra oggi e una data di pubblicazione futura, se la property non e' valorizzata. */
    public static final int GIORNI_MASSIMI_DATA_PUBBLICAZIONE_DEFAULT = 7;

    /** Attesa massima del blocco su una posizione, se la property non e' valorizzata. */
    public static final Duration ATTESA_MASSIMA_BLOCCO_DEFAULT = Duration.ofSeconds(5);

    public PendenzeProperties {
        attesaMassimaBlocco = attesaMassimaBlocco == null ? ATTESA_MASSIMA_BLOCCO_DEFAULT : attesaMassimaBlocco;
        giorniMassimiDataPubblicazione = giorniMassimiDataPubblicazione == null
                ? GIORNI_MASSIMI_DATA_PUBBLICAZIONE_DEFAULT : giorniMassimiDataPubblicazione;
    }
}
