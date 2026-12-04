package it.govpay.pendenze.exception;

import java.util.Optional;

/** Prefisso IUV del dominio che, risolti i segnaposto, non e' numerico. */
public class PrefissoIuvNonNumericoException extends IllegalStateException implements ConCasoRifiuto {

    private static final long serialVersionUID = 1L;

    private final CasoRifiuto casoRifiuto;

    public PrefissoIuvNonNumericoException(String messaggio, CasoRifiuto casoRifiuto) {
        super(messaggio);
        this.casoRifiuto = casoRifiuto;
    }

    @Override
    public Optional<CasoRifiuto> casoRifiuto() {
        return Optional.ofNullable(casoRifiuto);
    }
}
