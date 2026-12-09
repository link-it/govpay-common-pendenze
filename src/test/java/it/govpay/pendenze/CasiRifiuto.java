package it.govpay.pendenze;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.function.Consumer;

import it.govpay.pendenze.exception.CasoRifiuto;
import it.govpay.pendenze.exception.ConCasoRifiuto;

/** Asserzioni sul caso di rifiuto identificato da un'eccezione. */
public final class CasiRifiuto {

    private CasiRifiuto() {
    }

    public static Consumer<Throwable> caso(CasoRifiuto atteso) {
        return e -> assertThat(((ConCasoRifiuto) e).casoRifiuto()).contains(atteso);
    }

    public static Consumer<Throwable> nessunCaso() {
        return e -> assertThat(((ConCasoRifiuto) e).casoRifiuto()).isEmpty();
    }
}
