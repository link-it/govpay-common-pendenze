package it.govpay.pendenze.exception;

import java.util.Optional;

/**
 * Sollevata quando si tenta una transizione di stato non ammessa dalla macchina a stati
 * di {@code OpzionePagamento} (es. annullare un'opzione gia' {@code ATTIVATA}).
 */
public class TransizioneStatoNonAmmessaException extends RuntimeException implements ConCasoRifiuto {

    private static final long serialVersionUID = 1L;

    private CasoRifiuto casoRifiuto;

    public TransizioneStatoNonAmmessaException(String messaggio) {
        super(messaggio);
    }

    public TransizioneStatoNonAmmessaException(String messaggio, CasoRifiuto casoRifiuto) {
        super(messaggio);
        this.casoRifiuto = casoRifiuto;
    }

    @Override
    public Optional<CasoRifiuto> casoRifiuto() {
        return Optional.ofNullable(casoRifiuto);
    }
}
