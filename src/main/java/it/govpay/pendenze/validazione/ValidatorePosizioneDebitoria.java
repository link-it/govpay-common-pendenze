package it.govpay.pendenze.validazione;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashSet;
import java.util.Set;
import it.govpay.pendenze.model.StatoOpzionePagamento;
import it.govpay.pendenze.model.StatoPendenza;

import it.govpay.pendenze.entity.OpzionePagamento;
import it.govpay.pendenze.entity.PdDebitore;
import it.govpay.pendenze.entity.Pendenza;
import it.govpay.pendenze.entity.PosizioneDebitoria;
import it.govpay.pendenze.entity.VocePendenza;
import it.govpay.pendenze.exception.CasoRifiuto;
import it.govpay.pendenze.exception.ValidazioneNonSuperataException;
import it.govpay.pendenze.model.DettaglioContabile;
import it.govpay.pendenze.model.TipoRiferimentoVocePendenza;
import it.govpay.pendenze.model.TipologiaOpzionePagamento;

/**
 * Valida i vincoli semantici di un aggregato {@link PosizioneDebitoria} prima della
 * creazione — quelli che lo schema JSON non può esprimere da solo (cardinalità delle
 * pendenze per tipologia, coerenza fra l'importo di una pendenza e la somma delle sue
 * voci). Le validazioni puramente strutturali (campi obbligatori, lunghezze, pattern)
 * restano a carico del livello che espone i bean API, non di questa libreria.
 *
 * <p>Classe senza stato e senza dipendenze da Spring/JPA/persistenza (stesso principio
 * del package {@code model}): può essere invocata e testata senza un contesto Spring o
 * un database.</p>
 */
public final class ValidatorePosizioneDebitoria {

    private ValidatorePosizioneDebitoria() {
        // utility class
    }

    /**
     * Lunghezze delle colonne di {@code debitori}: un valore piu' lungo arriverebbe fino al
     * database invece di essere rifiutato. Sono i soli vincoli sulla consistenza dei dati; i
     * pattern e i limiti piu' stretti del contratto REST restano al livello API.
     */
    private static void validaAnagraficaDebitore(it.govpay.pendenze.entity.Debitore d) {
        if (d.getTipo() == null) {
            throw new ValidazioneNonSuperataException("'tipo' del debitore e' obbligatorio");
        }
        if (d.getIdentificativo() == null || d.getIdentificativo().isBlank()) {
            throw new ValidazioneNonSuperataException("'identificativo' del debitore e' obbligatorio");
        }
        controllaLunghezza("identificativo", d.getIdentificativo(), 35);
        controllaLunghezza("anagrafica", d.getAnagrafica(), 70);
        controllaLunghezza("indirizzo", d.getIndirizzo(), 70);
        controllaLunghezza("civico", d.getCivico(), 16);
        controllaLunghezza("cap", d.getCap(), 16);
        controllaLunghezza("localita", d.getLocalita(), 35);
        controllaLunghezza("provincia", d.getProvincia(), 35);
        controllaLunghezza("nazione", d.getNazione(), 2);
        controllaLunghezza("email", d.getEmail(), 256);
        controllaLunghezza("cellulare", d.getCellulare(), 35);
    }

    private static void controllaLunghezza(String campo, String valore, int massimo) {
        if (valore != null && valore.length() > massimo) {
            throw new ValidazioneNonSuperataException("'" + campo + "' del debitore non puo' superare "
                    + massimo + " caratteri (" + valore.length() + " forniti)");
        }
    }

    /**
     * @param posizione posizione da validare, con l'aggregato già collegato
     * @throws ValidazioneNonSuperataException se un vincolo semantico non è rispettato
     */
    public static void valida(PosizioneDebitoria posizione) {
        if (posizione.getPdDebitori().isEmpty()) {
            throw new ValidazioneNonSuperataException(
                    "la posizione debitoria deve avere almeno un debitore");
        }
        Set<String> identificativiDebitori = new HashSet<>();
        for (PdDebitore pdDebitore : posizione.getPdDebitori()) {
            validaAnagraficaDebitore(pdDebitore.getDebitore());
            String identificativo = pdDebitore.getDebitore().getIdentificativo();
            if (!identificativiDebitori.add(identificativo)) {
                throw new ValidazioneNonSuperataException(
                        "piu' debitori della posizione hanno lo stesso identificativo [" + identificativo + "]");
            }
            if (pdDebitore.getOpzioniPagamento().isEmpty()) {
                throw new ValidazioneNonSuperataException(
                        "ogni debitore della posizione debitoria deve avere almeno un'opzione di pagamento");
            }
        }
        for (OpzionePagamento opzione : posizione.getOpzioniPagamento()) {
            validaOpzione(opzione);
        }
        validaStati(posizione);
        validaNumeroAvvisoNonDuplicatoNellAggregato(posizione);
        validaIdPendenzaNonDuplicatoNellAggregato(posizione);
    }

    /**
     * Verifica lo stato finale, dopo che le transizioni hanno completato tutte le cascate.
     *
     * <p><b>{@code DISPONIBILE} copre anche il mix {@code NON_ESEGUITO}/{@code ANNULLATO}</b>
     * (nessuna pendenza eseguita, ma non tutte annullate): prima richiedeva che fossero
     * TUTTE {@code NON_ESEGUITO}, lasciando senza esito (eccezione sempre, qualunque stato
     * si scrivesse) un'opzione con una pendenza annullata singolarmente e le altre ancora
     * da eseguire — scenario reale sui dati migrati da v2, dove l'annullamento di una
     * singola pendenza era indipendente, senza cascata sui "fratelli" (a differenza di v3,
     * che non espone piu' un annullamento indipendente della singola pendenza — vedi
     * Javadoc di {@code PosizioneDebitoriaService#annulla(UUID)} — quindi questo mix non
     * puo' piu' essere prodotto da una scrittura v3-nativa, esiste solo come artefatto di
     * dati storici). Semanticamente corretto comunque: l'opzione non e' mai stata
     * "esercitata" (nessun pagamento registrato), indipendentemente dal fatto che una sua
     * rata sia stata cancellata a parte.</p>
     */
    public static void validaStati(PosizioneDebitoria posizione) {
        int attivate = 0;
        for (OpzionePagamento opzione : posizione.getOpzioniPagamento()) {
            boolean tutteAnnullate = !opzione.getPendenze().isEmpty();
            boolean conEsito = false;
            for (Pendenza pendenza : opzione.getPendenze()) {
                StatoPendenza stato = pendenza.getStato();
                if (stato == null) throw new ValidazioneNonSuperataException("stato pendenza assente");
                tutteAnnullate &= stato == StatoPendenza.ANNULLATO;
                conEsito |= stato != StatoPendenza.NON_ESEGUITO && stato != StatoPendenza.ANNULLATO;
            }
            StatoOpzionePagamento atteso = tutteAnnullate ? StatoOpzionePagamento.ANNULLATA
                    : conEsito ? StatoOpzionePagamento.ATTIVATA
                    : StatoOpzionePagamento.DISPONIBILE;
            if (opzione.getStato() != atteso) {
                throw new ValidazioneNonSuperataException("stato dell'opzione di pagamento non coerente con le sue pendenze");
            }
            if (atteso == StatoOpzionePagamento.ATTIVATA) attivate++;
        }
        if (attivate > 1 || attivate == 1 && posizione.getOpzioniPagamento().stream()
                .anyMatch(o -> o.getStato() == StatoOpzionePagamento.DISPONIBILE)) {
            throw new ValidazioneNonSuperataException("un'opzione ATTIVATA richiede tutte le alternative ANNULLATE");
        }
    }

    /**
     * Come {@link #validaNumeroAvvisoNonDuplicatoNellAggregato}, stessa motivazione: il
     * controllo del servizio contro il DB
     * ({@code PosizioneDebitoriaService#verificaIdPendenzaNonDuplicato}) confronta ogni
     * pendenza contro le righe gia' persistite, non contro le altre pendenze della stessa
     * richiesta ancora in memoria.
     */
    private static void validaIdPendenzaNonDuplicatoNellAggregato(PosizioneDebitoria posizione) {
        Set<String> idPendenze = new HashSet<>();
        for (OpzionePagamento opzione : posizione.getOpzioniPagamento()) {
            for (Pendenza pendenza : opzione.getPendenze()) {
                if (!idPendenze.add(pendenza.getIdPendenza())) {
                    throw new ValidazioneNonSuperataException(
                            "piu' pendenze della stessa richiesta hanno lo stesso idPendenza ["
                                    + pendenza.getIdPendenza() + "]");
                }
            }
        }
    }

    /**
     * Rifiuta due pendenze dello stesso {@code numeroAvviso} gia' all'interno dello stesso
     * aggregato in ingresso: il controllo del servizio contro il
     * DB ({@code PosizioneDebitoriaService#verificaNumeroAvvisoNonDuplicato}) confronta ogni
     * pendenza contro le righe gia' persistite, non contro le altre pendenze della stessa
     * richiesta ancora in memoria — due pendenze duplicate nella stessa richiesta superano
     * entrambe quel controllo (nessuna delle due e' ancora su DB quando vengono verificate) e
     * vengono salvate entrambe. Riproducibile senza concorrenza, va risolto qui: un controllo
     * puramente strutturale sull'aggregato, non serve alcun accesso al DB.
     */
    private static void validaNumeroAvvisoNonDuplicatoNellAggregato(PosizioneDebitoria posizione) {
        Set<String> numeriAvviso = new HashSet<>();
        for (OpzionePagamento opzione : posizione.getOpzioniPagamento()) {
            for (Pendenza pendenza : opzione.getPendenze()) {
                String numeroAvviso = pendenza.getNumeroAvviso();
                if (numeroAvviso != null && !numeriAvviso.add(numeroAvviso)) {
                    throw new ValidazioneNonSuperataException(
                            "piu' pendenze della stessa richiesta hanno lo stesso numeroAvviso ["
                                    + numeroAvviso + "]", CasoRifiuto.NUMERO_AVVISO_GIA_USATO);
                }
            }
        }
    }

    private static void validaOpzione(OpzionePagamento opzione) {
        TipologiaOpzionePagamento tipologia = opzione.getTipologia();
        int numeroPendenze = opzione.getPendenze().size();

        if (numeroPendenze < tipologia.cardinalitaPendenzeMinima()) {
            throw new ValidazioneNonSuperataException(
                    "l'opzione di tipo " + tipologia + " richiede almeno "
                            + tipologia.cardinalitaPendenzeMinima() + " pendenza/e, trovate " + numeroPendenze);
        }
        Integer massimo = tipologia.cardinalitaPendenzeMassima();
        if (massimo != null && numeroPendenze > massimo) {
            throw new ValidazioneNonSuperataException(
                    "l'opzione di tipo " + tipologia + " ammette al massimo " + massimo
                            + " pendenza/e, trovate " + numeroPendenze);
        }

        if (tipologia.richiedeGiorni() && (opzione.getGiorni() == null || opzione.getGiorni() <= 0)) {
            throw new ValidazioneNonSuperataException(
                    "l'opzione di tipo " + tipologia + " richiede 'giorni' positivo");
        }
        if (!tipologia.richiedeGiorni() && opzione.getGiorni() != null) {
            throw new ValidazioneNonSuperataException(
                    "l'opzione di tipo " + tipologia + " non ammette 'giorni'");
        }

        for (Pendenza pendenza : opzione.getPendenze()) {
            validaPendenza(pendenza);
        }
    }

    /**
     * L'unicita' di {@code idVocePendenza} entro la pendenza non e' verificabile dal JPA/DB
     * (nessun vincolo di unicita' sulla colonna, e comunque un confronto contro le righe gia'
     * persistite non vedrebbe due voci duplicate nella stessa richiesta, nessuna delle due
     * ancora su DB quando verrebbero controllate — stesso principio di
     * {@link #validaIdPendenzaNonDuplicatoNellAggregato}): senza questo controllo, una
     * {@code PUT .../pendenze/{idA2A}/{idPendenza}} con due voci nuove con lo stesso
     * {@code idVocePendenza} (importi diversi, somma coerente) viene accettata e le salva
     * entrambe; un aggiornamento successivo della stessa pendenza fallisce poi con un errore
     * non gestito, perche' il matching per identificativo (es.
     * {@code PosizioneDebitoriaMapper#sostituisciVoci} in govpay-pendenze-api) indicizza le voci
     * esistenti con {@code Collectors.toMap}, che non accetta chiavi duplicate.
     */
    /**
     * Notifica SEND della pendenza: il NAV e' ammesso solo con la notifica abilitata, e' di 18
     * cifre e non coincide con il numero avviso della pendenza. Il numero avviso puo' non essere
     * ancora assegnato: il confronto con esso si ripete dopo l'assegnazione.
     */
    public static void validaNotificaSend(Pendenza pendenza) {
        String nav = pendenza.getSendNav();
        if (nav == null) {
            return;
        }
        if (!pendenza.isSendAbilitato()) {
            throw new ValidazioneNonSuperataException("'sendNav' della pendenza [" + pendenza.getIdPendenza()
                    + "] e' ammesso solo con la notifica SEND abilitata", CasoRifiuto.NAV_SEND_SENZA_NOTIFICA);
        }
        if (!NAV_SEND.matcher(nav).matches()) {
            throw new ValidazioneNonSuperataException("'sendNav' della pendenza [" + pendenza.getIdPendenza()
                    + "] deve essere di 18 cifre");
        }
        if (nav.equals(pendenza.getNumeroAvviso())) {
            throw new ValidazioneNonSuperataException("'sendNav' della pendenza [" + pendenza.getIdPendenza()
                    + "] non puo' coincidere con il numero avviso della pendenza stessa",
                    CasoRifiuto.NAV_SEND_UGUALE_A_NUMERO_AVVISO);
        }
    }

    private static final java.util.regex.Pattern NAV_SEND = java.util.regex.Pattern.compile("\\d{18}");

    private static void validaPendenza(Pendenza pendenza) {
        validaNotificaSend(pendenza);
        int numeroVoci = pendenza.getVoci().size();
        if (numeroVoci < 1 || numeroVoci > 5) {
            throw new ValidazioneNonSuperataException(
                    "la pendenza [" + pendenza.getIdPendenza() + "] deve avere da 1 a 5 voci, trovate "
                            + numeroVoci);
        }

        validaScalaImporto(BigDecimal.valueOf(pendenza.getImporto()), "la pendenza [" + pendenza.getIdPendenza() + "]");
        validaLimitiImporto(BigDecimal.valueOf(pendenza.getImporto()), "la pendenza [" + pendenza.getIdPendenza() + "]");

        Set<String> idVociViste = new HashSet<>();
        BigDecimal sommaVoci = BigDecimal.ZERO;
        for (VocePendenza voce : pendenza.getVoci()) {
            if (!idVociViste.add(voce.getIdVocePendenza())) {
                throw new ValidazioneNonSuperataException(
                        "la pendenza [" + pendenza.getIdPendenza() + "] ha piu' voci con lo stesso idVocePendenza ["
                                + voce.getIdVocePendenza() + "]", CasoRifiuto.VOCE_DUPLICATA);
            }
            validaScalaImporto(BigDecimal.valueOf(voce.getImporto()), "la voce [" + voce.getIdVocePendenza() + "]");
            validaLimitiImporto(BigDecimal.valueOf(voce.getImporto()), "la voce [" + voce.getIdVocePendenza() + "]");
            sommaVoci = sommaVoci.add(BigDecimal.valueOf(voce.getImporto()));
            validaDettaglioContabile(voce);
            validaTassonomiaBollo(voce);
        }
        if (sommaVoci.compareTo(BigDecimal.valueOf(pendenza.getImporto())) != 0) {
            throw new ValidazioneNonSuperataException(
                    "la pendenza [" + pendenza.getIdPendenza() + "] ha importo " + pendenza.getImporto()
                            + " ma la somma delle voci e' " + sommaVoci, CasoRifiuto.IMPORTO_DIVERSO_DA_SOMMA_VOCI);
        }
    }

    /**
     * Rifiuta un importo con più di 2 decimali significativi, invece di lasciare che sia
     * il database ad arrotondarlo in modo implicito alla colonna {@code NUMERIC(19,2)}.
     * Senza questo controllo, due voci come {@code 0.005} superano la validazione
     * ({@code compareTo} in memoria non distingue {@code 0.005+0.005} da {@code 0.01}),
     * ma dopo il giro in banca dati ciascuna diventa {@code 0.01}: la somma riletta
     * ({@code 0.02}) non coincide più con l'importo della pendenza. Rifiutare qui, prima
     * di persistere, evita che l'incoerenza si manifesti solo alla rilettura.
     *
     * @param importo  valore da controllare
     * @param contesto descrizione dell'entità a cui appartiene, per il messaggio d'errore
     */
    private static void validaScalaImporto(BigDecimal importo, String contesto) {
        try {
            importo.setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException e) {
            throw new ValidazioneNonSuperataException(
                    contesto + " ha un importo con più di 2 decimali significativi: " + importo.toPlainString());
        }
    }

    /**
     * Stessi limiti dichiarati nello YAML v3 per {@code PendenzaBase.importo}/
     * {@code DatiComuniVocePendenza.importo} ({@code minimum: 0.00, maximum: 10000000000000000.00}).
     * Il controllo di coerenza sopra (somma voci = importo pendenza) non basta a escludere
     * importi fuori limite: due importi negativi la cui somma torna comunque coerente con
     * un importo pendenza altrettanto negativo lo superano senza problemi (bug riscontrato:
     * importi negativi con somma coerente accettati). Verificato qui, non solo a livello di
     * bean validation del DTO REST, cosi' vale anche per un chiamante diretto della libreria
     * (es. la futura console-api) che non passa dalla validazione del body HTTP.
     */
    private static final BigDecimal IMPORTO_MINIMO = BigDecimal.ZERO;
    private static final BigDecimal IMPORTO_MASSIMO = new BigDecimal("10000000000000000");

    private static void validaLimitiImporto(BigDecimal importo, String contesto) {
        if (importo.compareTo(IMPORTO_MINIMO) < 0 || importo.compareTo(IMPORTO_MASSIMO) > 0) {
            throw new ValidazioneNonSuperataException(
                    contesto + " ha un importo " + importo.toPlainString() + " fuori dai limiti ammessi ["
                            + IMPORTO_MINIMO + ", " + IMPORTO_MASSIMO + "]");
        }
    }

    /**
     * {@code dettaglioContabile} e' ammesso solo per {@code RIFERIMENTO_ENTRATA}/
     * {@code ENTRATA} (mai {@code BOLLO}, che si classifica solo tramite {@code tassonomia}
     * — vedi lo YAML v3). Ogni voce dell'elenco e' poi validata per tipologia: vincoli di
     * "esattamente uno tra N campi"/"alternativi" che un record da solo non può esprimere,
     * e il rifiuto di {@code UNKNOWN_ENTRIES} (sola lettura, mai da GovPay in scrittura).
     */
    private static void validaDettaglioContabile(VocePendenza voce) {
        if (voce.getDettaglioContabile().isEmpty()) {
            return;
        }
        if (voce.getTipoRiferimento() == TipoRiferimentoVocePendenza.BOLLO) {
            throw new ValidazioneNonSuperataException(
                    "la voce [" + voce.getIdVocePendenza() + "] e' di tipo BOLLO: non ammette dettaglioContabile"
                            + " (la classificazione avviene solo tramite tassonomia)");
        }
        for (DettaglioContabile dettaglio : voce.getDettaglioContabile()) {
            validaVoceDettaglioContabile(voce, dettaglio);
        }
    }

    /**
     * Una voce {@code BOLLO} richiede la tassonomia completa ({@link
     * VocePendenza#getTipoContabilita()} e {@link VocePendenza#getCodiceContabilita()}
     * entrambi presenti): e' l'unica classificazione contabile ammessa per il bollo (vedi
     * {@link #validaDettaglioContabile}), quindi la sua assenza o il suo stato parziale
     * lascerebbero la voce senza alcuna classificazione.
     */
    private static void validaTassonomiaBollo(VocePendenza voce) {
        if (voce.getTipoRiferimento() != TipoRiferimentoVocePendenza.BOLLO) {
            return;
        }
        if (voce.getTipoContabilita() == null || voce.getCodiceContabilita() == null) {
            throw new ValidazioneNonSuperataException(
                    "la voce [" + voce.getIdVocePendenza() + "] e' di tipo BOLLO: richiede la tassonomia "
                            + "(tipoContabilita e codiceContabilita entrambi presenti)");
        }
    }

    private static void validaVoceDettaglioContabile(VocePendenza voce, DettaglioContabile dettaglio) {
        if (dettaglio instanceof DettaglioContabile.Sconosciuto) {
            throw new ValidazioneNonSuperataException(
                    "la voce [" + voce.getIdVocePendenza() + "] contiene un dettaglioContabile di tipo"
                            + " UNKNOWN_ENTRIES: e' generato solo in lettura, non ammesso in scrittura");
        } else if (dettaglio instanceof DettaglioContabile.CorrispettivoDl118 d) {
            richiedeEsattamenteUno(voce, "CORRISPETTIVO_DL118",
                    "capitolo", d.capitolo(), "accertamento", d.accertamento(),
                    "pianoFinanziario5Livello", d.pianoFinanziario5Livello());
        } else if (dettaglio instanceof DettaglioContabile.Civilistico d) {
            richiedeEsattamenteUno(voce, "CIVILISTICO",
                    "conto", d.conto(), "commessa", d.commessa(), "nrDocumento", d.nrDocumento());
        } else if (dettaglio instanceof DettaglioContabile.IncassoTipico d
                && d.emissioneFattura() != null && d.nrDocumento() != null) {
            throw new ValidazioneNonSuperataException(
                    "la voce [" + voce.getIdVocePendenza() + "] ha un dettaglioContabile INCASSO_TIPICO con sia"
                            + " emissioneFattura sia nrDocumento: sono alternativi, non ammessi insieme");
        }
        // SpeseNotifica: nessun vincolo.
    }

    private static void richiedeEsattamenteUno(VocePendenza voce, String tipo, String nome1, Object valore1,
            String nome2, Object valore2, String nome3, Object valore3) {
        int presenti = (valore1 != null ? 1 : 0) + (valore2 != null ? 1 : 0) + (valore3 != null ? 1 : 0);
        if (presenti != 1) {
            throw new ValidazioneNonSuperataException(
                    "la voce [" + voce.getIdVocePendenza() + "] ha un dettaglioContabile " + tipo + " con "
                            + presenti + " tra " + nome1 + "/" + nome2 + "/" + nome3
                            + " valorizzati: deve essere presente esattamente uno");
        }
    }
}
