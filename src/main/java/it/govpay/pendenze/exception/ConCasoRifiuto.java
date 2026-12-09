package it.govpay.pendenze.exception;

import java.util.Optional;

/** Eccezione che puo' identificare il caso del rifiuto. */
public interface ConCasoRifiuto {

    /** Il caso del rifiuto, vuoto se non identificato. */
    Optional<CasoRifiuto> casoRifiuto();
}
