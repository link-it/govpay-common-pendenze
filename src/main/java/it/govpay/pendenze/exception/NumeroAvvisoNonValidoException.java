package it.govpay.pendenze.exception;

import java.util.Optional;

/** Numero avviso non utilizzabile per il dominio. */
public class NumeroAvvisoNonValidoException extends IllegalArgumentException implements ConCasoRifiuto {

    private static final long serialVersionUID = 1L;

    private final CasoRifiuto casoRifiuto;

    public NumeroAvvisoNonValidoException(String messaggio, CasoRifiuto casoRifiuto, Throwable causa) {
        super(messaggio, causa);
        this.casoRifiuto = casoRifiuto;
    }

    @Override
    public Optional<CasoRifiuto> casoRifiuto() {
        return Optional.ofNullable(casoRifiuto);
    }
}
