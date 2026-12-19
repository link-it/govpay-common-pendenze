package it.govpay.pendenze.service;

import it.govpay.pendenze.exception.CasoRifiuto;
import it.govpay.pendenze.comando.AggiornamentoPendenza;
import it.govpay.pendenze.comando.AggiornamentoPosizioneDebitoria;
import it.govpay.pendenze.criteri.FiltriPendenze;
import it.govpay.pendenze.comando.DatiPdDebitore;
import it.govpay.pendenze.comando.DatiAggiornamentoDebitore;
import it.govpay.pendenze.comando.DatiOpzionePagamento;
import it.govpay.pendenze.comando.DatiPendenza;
import it.govpay.pendenze.comando.DatiPosizioneDebitoria;
import it.govpay.pendenze.comando.DatiOpzionePagamentoDebitore;
import it.govpay.pendenze.comando.ModificaCampo;

import static it.govpay.pendenze.CasiRifiuto.nessunCaso;
import static it.govpay.pendenze.CasiRifiuto.caso;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import it.govpay.common.entity.ApplicazioneEntity;
import it.govpay.common.entity.DominioEntity;
import it.govpay.common.persistence.config.DatabaseTimezoneAutoConfiguration;
import it.govpay.pendenze.config.PendenzeAutoConfiguration;
import it.govpay.pendenze.criteri.OffsetPageRequest;
import it.govpay.pendenze.criteri.PaginaRisultati;
import it.govpay.pendenze.entity.FlussoRendicontazione;
import it.govpay.pendenze.entity.OpzionePagamento;
import it.govpay.pendenze.entity.Pendenza;
import it.govpay.pendenze.entity.PosizioneDebitoria;
import it.govpay.pendenze.entity.Rpt;
import it.govpay.pendenze.entity.Rendicontazione;
import it.govpay.pendenze.entity.Debitore;
import it.govpay.pendenze.entity.PdDebitore;
import it.govpay.pendenze.entity.VocePendenza;
import it.govpay.pendenze.exception.RisorsaGiaEsistenteException;
import it.govpay.pendenze.exception.RisorsaNonTrovataException;
import it.govpay.pendenze.exception.TransizioneStatoNonAmmessaException;
import it.govpay.pendenze.exception.ValidazioneNonSuperataException;
import it.govpay.pendenze.model.StatoFlussoRendicontazione;
import it.govpay.pendenze.model.StatoOpzionePagamento;
import it.govpay.pendenze.model.StatoPendenza;
import it.govpay.pendenze.model.StatoRendicontazione;
import it.govpay.pendenze.model.StatoVocePendenza;
import it.govpay.pendenze.model.TipoSoggetto;
import it.govpay.pendenze.model.TipologiaOpzionePagamento;
import it.govpay.pendenze.repository.PosizioneDebitoriaRepository;

/**
 * Verifica {@link PosizioneDebitoriaService}, in particolare i tre difetti trovati in
 * revisione (non solo il comportamento a lieto fine): marcatura ACA mancante su
 * {@code attiva}/{@code annulla}, e le transizioni di stato di {@code OpzionePagamento}.
 * L'unicita' IUV/NAV per dominio (M13) e' verificata a livello di entita' in
 * {@code PosizioneDebitoriaMappingTest}, non qui.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ImportAutoConfiguration({ PendenzeAutoConfiguration.class, DatabaseTimezoneAutoConfiguration.class })
@Import(PosizioneDebitoriaService.class)
@EntityScan(basePackages = {"it.govpay.pendenze.entity", "it.govpay.common.entity"})
@EnableJpaRepositories(basePackages = {"it.govpay.pendenze.repository", "it.govpay.common.repository"})
@ActiveProfiles("test")
class PosizioneDebitoriaServiceTest {

    @Autowired
    private TestEntityManager em;

    @Autowired
    private PosizioneDebitoriaService service;

    /**
     * Spia sul bean reale (non un mock puro): usata solo per forzare
     * {@code existsByIdApplicazioneAndIdPosizioneDebitoria} a restituire {@code false} in un
     * singolo test, simulando la finestra di corsa fra il controllo preliminare e l'INSERT
     * reale — l'unico modo deterministico di riprodurre una violazione del vincolo UNIQUE
     * rilevata solo al flush, dato che in un test a singolo thread quel controllo la
     * intercetterebbe sempre per primo.
     */
    @MockitoSpyBean
    private PosizioneDebitoriaRepository posizioneDebitoriaRepository;

    private final Map<String, Long> applicazioni = new HashMap<>();
    private final Map<String, Long> domini = new HashMap<>();

    /** "dominio 1" nei test che devono solo distinguere un dominio da un altro. */
    private static final String DOMINIO_1 = "12345678901";
    /** "dominio 2": diverso da {@link #DOMINIO_1}, stessa lunghezza fissa (11 cifre). */
    private static final String DOMINIO_2 = "10987654321";

    private Long idApplicazionePer(String codApplicazione) {
        return applicazioni.computeIfAbsent(codApplicazione, cod -> {
            ApplicazioneEntity applicazione = ApplicazioneEntity.builder()
                    .codApplicazione(cod).autoIuv(true).firmaRicevuta("N").trusted(true)
                    .idUtenza((long) (applicazioni.size() + 1)).build();
            em.persistAndFlush(applicazione);
            return applicazione.getId();
        });
    }

    /**
     * Riga reale in {@code domini}, non piu' un {@code id_dominio} inventato senza anagrafica:
     * da quando {@code idPosizioneDebitoria} e' l'IUPD (idA2A+idDominio+codDocumento, vedi
     * Javadoc di {@link PosizioneDebitoria}), il service deve poter risolvere ogni
     * {@code idDominio} usato dai test a un {@code codDominio} reale (11 cifre, vedi
     * {@link #DOMINIO_1}/{@link #DOMINIO_2}).
     */
    private Long idDominioPer(String codDominio) {
        return domini.computeIfAbsent(codDominio, cod -> {
            DominioEntity dominio = DominioEntity.builder()
                    .codDominio(cod).abilitato(true).ragioneSociale("test").auxDigit(0)
                    .intermediato(false).scaricaFr(false).build();
            em.persistAndFlush(dominio);
            return dominio.getId();
        });
    }

    @Test
    @DisplayName("crea valorizza audit e marcatura ACA su tutta la gerarchia, genera l'UUID dell'opzione")
    void creaValorizzaAuditETimestampAca() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        OpzionePagamento opzione = posizione.getOpzioniPagamento().get(0);
        Pendenza pendenza = opzione.getPendenze().get(0);
        opzione.setIdOpzionePagamento(null); // deve generarlo crea()

        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));

        assertThat(salvata.getDataCreazione()).isNotNull();
        assertThat(salvata.getDataUltimoAggiornamento()).isNotNull();
        assertThat(salvata.getDataUltimaModificaAca()).isNotNull();
        assertThat(salvata.getOpzioniPagamento().get(0).getIdOpzionePagamento()).isNotNull();
        assertThat(salvata.getOpzioniPagamento().get(0).getPendenze().get(0).getDataUltimaModificaAca()).isNotNull();
        assertThat(salvata.getOpzioniPagamento().get(0).getPendenze().get(0).getIdDominio()).isEqualTo(posizione.getIdDominio());
    }

    @Test
    @DisplayName("attiva porta ad ATTIVATA, annulla automaticamente le altre DISPONIBILI e marca ACA su entrambe")
    void attivaAnnullaLeAlternativeEMarcaAca() {
        PosizioneDebitoria posizione = new PosizioneDebitoria();
        posizione.setIdApplicazione(idApplicazionePer("A2A-1"));
        posizione.setCodDocumento("pos-1");
        posizione.setIdDominio(idDominioPer(DOMINIO_1));
        posizione.setDescrizione("test");
        posizione.addPdDebitore(pdDiProva());

        OpzionePagamento scelta = opzioneConPendenza(posizione, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "1");
        OpzionePagamento alternativa = opzioneConPendenza(posizione, TipologiaOpzionePagamento.PIANO_RATEALE, "2");
        opzioneConPendenza(alternativa, "3"); // seconda rata, per un piano rateale realistico

        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));
        em.flush();
        // Simula: l'ultima marcatura ACA e' gia' stata sincronizzata (colonne azzerate),
        // cosi' l'asserzione sotto dimostra che registraEsitoPendenza (via attiva) le
        // ripopola davvero, non che sono rimaste valorizzate dalla creazione.
        azzeraMarcatureAca(salvata);
        em.flush();
        em.clear();

        UUID idScelta = salvata.getOpzioniPagamento().get(0).getIdOpzionePagamento();
        UUID idAlternativa = salvata.getOpzioniPagamento().get(1).getIdOpzionePagamento();

        Pendenza pendenzaEseguita = service.registraEsitoPendenza("A2A-1", "pendenza-1", StatoPendenza.ESEGUITO);
        OpzionePagamento attivata = pendenzaEseguita.getOpzionePagamento();
        em.flush();
        em.clear();

        assertThat(attivata.getStato()).isEqualTo(StatoOpzionePagamento.ATTIVATA);

        PosizioneDebitoria riletta = em.find(PosizioneDebitoria.class, salvata.getId());
        assertThat(riletta.getDataUltimaModificaAca()).isNotNull();

        OpzionePagamento alternativaRiletta = riletta.getOpzioniPagamento().stream()
                .filter(o -> o.getIdOpzionePagamento().equals(idAlternativa))
                .findFirst().orElseThrow();
        assertThat(alternativaRiletta.getStato()).isEqualTo(StatoOpzionePagamento.ANNULLATA);
        assertThat(alternativaRiletta.getPendenze()).allSatisfy(
                p -> assertThat(p.getDataUltimaModificaAca()).isNotNull());
        assertThat(alternativaRiletta.getPendenze()).extracting(Pendenza::getStato)
                .containsOnly(StatoPendenza.ANNULLATO);

        OpzionePagamento sceltaRiletta = riletta.getOpzioniPagamento().stream()
                .filter(o -> o.getIdOpzionePagamento().equals(idScelta))
                .findFirst().orElseThrow();
        assertThat(sceltaRiletta.getPendenze()).allSatisfy(
                p -> assertThat(p.getDataUltimaModificaAca()).isNotNull());
    }

    @Test
    @DisplayName("crea rifiuta una pendenza priva di IUV/numero avviso se nessun GeneratoreIuv e' configurato")
    void creaRifiutaSenzaGeneratoreIuv() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        posizione.getOpzioniPagamento().get(0).getPendenze().get(0).setIuv(null);
        posizione.getOpzioniPagamento().get(0).getPendenze().get(0).setNumeroAvviso(null);

        assertThatThrownBy(() -> service.crea(DatiPosizioneDebitoria.da(posizione))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("crea rifiuta una pendenza con solo numeroAvviso valorizzato se nessun GeneratoreIuv "
            + "e' configurato per ricavarne lo iuv")
    void creaRifiutaSoloNumeroAvvisoSenzaGeneratoreIuv() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        String numeroAvvisoFornito = posizione.getOpzioniPagamento().get(0).getPendenze().get(0).getNumeroAvviso();
        posizione.getOpzioniPagamento().get(0).getPendenze().get(0).setIuv(null);

        assertThatThrownBy(() -> service.crea(DatiPosizioneDebitoria.da(posizione)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(numeroAvvisoFornito);
    }

    @Test
    @DisplayName("crea rifiuta una pendenza con solo iuv valorizzato (senza numeroAvviso)")
    void creaRifiutaSoloIuv() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        posizione.getOpzioniPagamento().get(0).getPendenze().get(0).setNumeroAvviso(null);

        assertThatThrownBy(() -> service.crea(DatiPosizioneDebitoria.da(posizione))).isInstanceOf(ValidazioneNonSuperataException.class);
    }

    @Test
    @DisplayName("crea assegna numeroRata e ordine dalla posizione nelle liste, non li lascia a 0")
    void creaAssegnaNumeroRataEOrdine() {
        PosizioneDebitoria posizione = new PosizioneDebitoria();
        posizione.setIdApplicazione(idApplicazionePer("A2A-indici"));
        posizione.setCodDocumento("pos-indici");
        posizione.setIdDominio(idDominioPer(DOMINIO_1));
        posizione.setDescrizione("test");
        PdDebitore primo = pdDiProva();
        PdDebitore secondo = pdDiProva2();
        posizione.addPdDebitore(primo);
        posizione.addPdDebitore(secondo);

        OpzionePagamento opzione = opzioneConPendenza(primo, TipologiaOpzionePagamento.PIANO_RATEALE, "1");
        opzioneConPendenza(opzione, "2");
        opzioneConPendenza(secondo, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "3");

        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));

        assertThat(salvata.getPdDebitori()).extracting(PdDebitore::getPosizione)
                .containsExactly(0, 1);
        assertThat(salvata.getOpzioniPagamento().get(0).getPendenze()).extracting(Pendenza::getNumeroRata)
                .containsExactly(1, 2);
    }

    @Test
    @DisplayName("crea assegna l'indice delle voci aggiunte con addVocePendenza, non le lascia a 0")
    void creaAssegnaIndiceVoci() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        Pendenza pendenza = posizione.getOpzioniPagamento().get(0).getPendenze().get(0);
        // la fixture parte gia' con una voce da 10.00: la sostituiamo con due da 5.00
        // aggiunte nello stesso modo (addVocePendenza), per riprodurre esattamente il caso
        // segnalato — entrambe partirebbero da indice 0 senza il fix.
        pendenza.getVoci().clear();
        pendenza.addVocePendenza(voceDiProva("voce-a", 5.00));
        pendenza.addVocePendenza(voceDiProva("voce-b", 5.00));

        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));

        assertThat(salvata.getOpzioniPagamento().get(0).getPendenze().get(0).getVoci()).extracting(VocePendenza::getIndice).containsExactly(1, 2);
    }

    @Test
    @DisplayName("crea valorizza VocePendenza.idDominio con quello della posizione se il chiamante "
            + "non indica un override esplicito (multi-beneficiario pagoPA)")
    void creaValorizzaIdDominioVoceConQuelloDellaPosizioneSeAssente() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        VocePendenza voce = posizione.getOpzioniPagamento().get(0).getPendenze().get(0).getVoci().get(0);
        voce.setIdDominio(null);

        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));

        assertThat(salvata.getOpzioniPagamento().get(0).getPendenze().get(0).getVoci().get(0).getIdDominio()).isEqualTo(posizione.getIdDominio());
    }

    @Test
    @DisplayName("crea mantiene l'idDominio esplicito di una voce se diverso da quello della posizione "
            + "(multi-beneficiario pagoPA: entrata destinata a un ente creditore diverso)")
    void creaMantieneIdDominioEsplicitoDellaVoceSeDiverso() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        VocePendenza voce = posizione.getOpzioniPagamento().get(0).getPendenze().get(0).getVoci().get(0);
        voce.setIdDominio(99L);

        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));

        assertThat(salvata.getOpzioniPagamento().get(0).getPendenze().get(0).getVoci().get(0).getIdDominio()).isEqualTo(99L);
        assertThat(salvata.getOpzioniPagamento().get(0).getPendenze().get(0).getVoci().get(0).getIdDominio()).isNotEqualTo(posizione.getIdDominio());
    }

    @Test
    @DisplayName("crea in un piano rateale scrive la notifica SEND solo sulla prima rata e la legge dall'opzione")
    void creaPianoRatealeConSendLaPortaSoloLaPrimaRata() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.PIANO_RATEALE);
        opzioneConPendenza(posizione.getOpzioniPagamento().get(0), "2");
        opzioneConPendenza(posizione.getOpzioniPagamento().get(0), "3");
        posizione.getOpzioniPagamento().get(0).impostaNotificaSend(true, NAV_SEND_ESTERNO);

        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));

        OpzionePagamento opzione = salvata.getOpzioniPagamento().get(0);
        assertThat(opzione.getPendenze()).extracting(Pendenza::isSendAbilitato).containsExactly(true, false, false);
        assertThat(opzione.getPendenze()).extracting(Pendenza::getSendNav)
                .containsExactly(NAV_SEND_ESTERNO, null, null);
        assertThat(opzione.isSendAbilitato()).isTrue();
        assertThat(opzione.getSendNav()).isEqualTo(NAV_SEND_ESTERNO);
    }

    @Test
    @DisplayName("crea in un'opzione diversa dal piano rateale scrive la notifica SEND solo sulla prima pendenza")
    void creaSoluzioneUnicaConSendLaPortaSoloLaPrimaPendenza() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        opzioneConPendenza(posizione.getOpzioniPagamento().get(0), "2");
        posizione.getOpzioniPagamento().get(0).impostaNotificaSend(true, null);

        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));

        OpzionePagamento opzione = salvata.getOpzioniPagamento().get(0);
        assertThat(opzione.getPendenze()).extracting(Pendenza::isSendAbilitato).containsExactly(true, false);
        assertThat(opzione.getPendenze()).extracting(Pendenza::getSendNav).containsOnlyNulls();
        assertThat(opzione.isSendAbilitato()).isTrue();
    }

    @Test
    @DisplayName("crea gestisce la notifica SEND di ciascuna opzione in modo indipendente")
    void creaOpzioniAlternativeConSendIndipendente() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        OpzionePagamento piano = opzioneConPendenza(posizione, TipologiaOpzionePagamento.PIANO_RATEALE, "2");
        opzioneConPendenza(piano, "3");
        posizione.getOpzioniPagamento().get(0).impostaNotificaSend(true, null);

        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));

        assertThat(salvata.getOpzioniPagamento().get(0).isSendAbilitato()).isTrue();
        assertThat(salvata.getOpzioniPagamento().get(1).isSendAbilitato()).isFalse();
        assertThat(salvata.getOpzioniPagamento().get(1).getPendenze())
                .extracting(Pendenza::isSendAbilitato).containsOnly(false);
    }

    @Test
    @DisplayName("crea rifiuta un sendNav senza la notifica SEND abilitata")
    void creaRifiutaSendNavSenzaSendAbilitato() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        DatiPosizioneDebitoria comando = DatiPosizioneDebitoria.da(posizione);
        DatiOpzionePagamento opzione = comando.debitori().get(0).opzioniPagamento().get(0);
        DatiOpzionePagamento conNav = new DatiOpzionePagamento(opzione.tipologia(), opzione.giorni(),
                opzione.dataInizioValidita(), opzione.dataScadenza(), false, NAV_SEND_ESTERNO, opzione.pendenze());
        DatiPosizioneDebitoria modificato = new DatiPosizioneDebitoria(comando.codDocumento(), comando.idApplicazione(),
                comando.idDominio(), comando.idUnitaOperativa(), comando.descrizione(), comando.dataPubblicazione(),
                List.of(new DatiPdDebitore(comando.debitori().get(0).debitore(), List.of(conNav))));

        assertThatThrownBy(() -> service.crea(modificato))
                .isInstanceOf(ValidazioneNonSuperataException.class)
                .hasMessageContaining("sendNav")
                .satisfies(caso(CasoRifiuto.NAV_SEND_SENZA_NOTIFICA));
    }

    @Test
    @DisplayName("crea rifiuta un sendNav di formato errato o uguale al numero avviso della pendenza")
    void creaRifiutaSendNavNonValido() {
        PosizioneDebitoria corto = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        corto.getOpzioniPagamento().get(0).impostaNotificaSend(true, "12345");
        assertThatThrownBy(() -> service.crea(DatiPosizioneDebitoria.da(corto)))
                .isInstanceOf(ValidazioneNonSuperataException.class)
                .hasMessageContaining("18 cifre")
                .satisfies(nessunCaso());

        PosizioneDebitoria uguale = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        String proprioNav = uguale.getOpzioniPagamento().get(0).getPendenze().get(0).getNumeroAvviso();
        uguale.getOpzioniPagamento().get(0).impostaNotificaSend(true, proprioNav);
        assertThatThrownBy(() -> service.crea(DatiPosizioneDebitoria.da(uguale)))
                .isInstanceOf(ValidazioneNonSuperataException.class)
                .hasMessageContaining("numero avviso")
                .satisfies(caso(CasoRifiuto.NAV_SEND_UGUALE_A_NUMERO_AVVISO));
    }

    // ── Opzioni di pagamento per debitore ────────────────────────────────────

    private static final String NAV_SEND_ESTERNO = "999999999999999999";
    private static final String MARIO = "RSSMRA80A01H501U";
    private static final String GIOVANNA = "VRDGNN80A01H501W";

    /** Due debitori, ciascuno con la propria soluzione unica ({@code pendenza-1} a Mario, {@code pendenza-2} a Giovanna). */
    private PosizioneDebitoria posizioneConDueDebitori() {
        PosizioneDebitoria posizione = new PosizioneDebitoria();
        String suffisso = UUID.randomUUID().toString().substring(0, 8);
        posizione.setIdApplicazione(idApplicazionePer("A2A-" + suffisso));
        posizione.setCodDocumento("pos-" + suffisso);
        posizione.setIdDominio(idDominioPer(DOMINIO_1));
        posizione.setDescrizione("test");
        PdDebitore mario = pdDiProva();
        PdDebitore giovanna = pdDiProva2();
        posizione.addPdDebitore(mario);
        posizione.addPdDebitore(giovanna);
        opzioneConPendenza(mario, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "1");
        opzioneConPendenza(giovanna, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "2");
        return posizione;
    }

    private OpzionePagamento opzioneDaAggiungere(String suffisso, String numeroAvviso) {
        OpzionePagamento opzione = nuovaOpzioneStandalone(1L, TipologiaOpzionePagamento.SOLUZIONE_UNICA, suffisso);
        opzione.getPendenze().get(0).setNumeroAvviso(numeroAvviso);
        opzione.getPendenze().get(0).setIuv(numeroAvviso);
        opzione.getPendenze().get(0).setSrcIuv(numeroAvviso);
        return opzione;
    }

    @Test
    @DisplayName("crea con due debitori: ciascuno ha le proprie opzioni, pendenze e NAV")
    void creaConDueDebitoriOpzioniIndipendenti() {
        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizioneConDueDebitori()));
        em.flush();
        em.clear();

        PosizioneDebitoria riletta = em.find(PosizioneDebitoria.class, salvata.getId());
        assertThat(riletta.getPdDebitori()).hasSize(2);
        assertThat(riletta.getPdDebitori()).extracting(pd -> pd.getDebitore().getIdentificativo())
                .containsExactly(MARIO, GIOVANNA);
        assertThat(riletta.getPdDebitori()).allSatisfy(pd -> assertThat(pd.getOpzioniPagamento()).hasSize(1));
        assertThat(riletta.getPdDebitori().get(0).getOpzioniPagamento().get(0).getPendenze())
                .extracting(Pendenza::getIdPendenza).containsExactly("pendenza-1");
        assertThat(riletta.getPdDebitori().get(1).getOpzioniPagamento().get(0).getPendenze())
                .extracting(Pendenza::getIdPendenza).containsExactly("pendenza-2");
        assertThat(riletta.getOpzioniPagamento()).hasSize(2);
    }

    @Test
    @DisplayName("l'attivazione di un'opzione annulla le alternative di tutti i debitori della posizione")
    void attivazioneAnnullaLeOpzioniDegliAltriDebitori() {
        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizioneConDueDebitori()));
        em.flush();
        em.clear();

        service.registraEsitoPendenza(codApplicazioneDi(salvata), "pendenza-1", StatoPendenza.ESEGUITO);
        em.flush();
        em.clear();

        PosizioneDebitoria riletta = em.find(PosizioneDebitoria.class, salvata.getId());
        assertThat(riletta.getPdDebitori().get(0).getOpzioniPagamento().get(0).getStato())
                .isEqualTo(StatoOpzionePagamento.ATTIVATA);
        OpzionePagamento altroDebitore = riletta.getPdDebitori().get(1).getOpzioniPagamento().get(0);
        assertThat(altroDebitore.getStato()).isEqualTo(StatoOpzionePagamento.ANNULLATA);
        assertThat(altroDebitore.getPendenze().get(0).getStato()).isEqualTo(StatoPendenza.ANNULLATO);
    }

    @Test
    @DisplayName("aggiungiOpzionePagamento aggiunge un'opzione a ciascun debitore, abbinata per identificativo")
    void aggiungiOpzionePagamentoUnaPerDebitore() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConDueDebitori()));

        java.util.List<OpzionePagamento> nuove = service.aggiungiOpzionePagamento(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione), java.util.List.of(
                        new DatiOpzionePagamentoDebitore(GIOVANNA,
                                DatiOpzionePagamento.da(opzioneDaAggiungere("nuova-g", "400000000000000002"))),
                        new DatiOpzionePagamentoDebitore(MARIO,
                                DatiOpzionePagamento.da(opzioneDaAggiungere("nuova-m", "400000000000000001")))));
        em.flush();
        em.clear();

        assertThat(nuove).hasSize(2);
        PosizioneDebitoria riletta = em.find(PosizioneDebitoria.class, posizione.getId());
        assertThat(riletta.getPdDebitori().get(0).getOpzioniPagamento()).hasSize(2)
                .flatExtracting(OpzionePagamento::getPendenze).extracting(Pendenza::getIdPendenza)
                .containsExactlyInAnyOrder("pendenza-1", "pendenza-nuova-m");
        assertThat(riletta.getPdDebitori().get(1).getOpzioniPagamento()).hasSize(2)
                .flatExtracting(OpzionePagamento::getPendenze).extracting(Pendenza::getIdPendenza)
                .containsExactlyInAnyOrder("pendenza-2", "pendenza-nuova-g");
    }

    @Test
    @DisplayName("aggiungiOpzionePagamento rifiuta un comando che non copre tutti i debitori")
    void aggiungiOpzionePagamentoRifiutaDebitoreMancante() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConDueDebitori()));

        assertThatThrownBy(() -> service.aggiungiOpzionePagamento(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione),
                java.util.List.of(new DatiOpzionePagamentoDebitore(MARIO,
                        DatiOpzionePagamento.da(opzioneDaAggiungere("nuova-m", "400000000000000001"))))))
                .isInstanceOf(ValidazioneNonSuperataException.class)
                .hasMessageContaining("ciascun debitore");
    }

    @Test
    @DisplayName("aggiungiOpzionePagamento rifiuta un identificativo che non e' un debitore della posizione")
    void aggiungiOpzionePagamentoRifiutaDebitoreSconosciuto() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConDueDebitori()));

        assertThatThrownBy(() -> service.aggiungiOpzionePagamento(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione), java.util.List.of(
                        new DatiOpzionePagamentoDebitore(MARIO,
                                DatiOpzionePagamento.da(opzioneDaAggiungere("nuova-m", "400000000000000001"))),
                        new DatiOpzionePagamentoDebitore("BNCLRA85M41F205Z",
                                DatiOpzionePagamento.da(opzioneDaAggiungere("nuova-x", "400000000000000003"))))))
                .isInstanceOf(ValidazioneNonSuperataException.class);
    }

    @Test
    @DisplayName("aggiungiOpzionePagamento rifiuta due opzioni indicate per lo stesso debitore")
    void aggiungiOpzionePagamentoRifiutaDebitoreRipetuto() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConDueDebitori()));

        assertThatThrownBy(() -> service.aggiungiOpzionePagamento(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione), java.util.List.of(
                        new DatiOpzionePagamentoDebitore(MARIO,
                                DatiOpzionePagamento.da(opzioneDaAggiungere("nuova-m", "400000000000000001"))),
                        new DatiOpzionePagamentoDebitore(MARIO,
                                DatiOpzionePagamento.da(opzioneDaAggiungere("nuova-x", "400000000000000003"))))))
                .isInstanceOf(ValidazioneNonSuperataException.class)
                .hasMessageContaining("piu' opzioni");
    }

    @Test
    @DisplayName("crea rifiuta due debitori con lo stesso identificativo nella stessa posizione")
    void creaRifiutaDebitoriConStessoIdentificativo() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        PdDebitore doppione = pdDiProva();
        posizione.addPdDebitore(doppione);
        opzioneConPendenza(doppione, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "2");

        assertThatThrownBy(() -> service.crea(DatiPosizioneDebitoria.da(posizione)))
                .isInstanceOf(ValidazioneNonSuperataException.class)
                .hasMessageContaining("stesso identificativo");
    }

    @Test
    @DisplayName("crea rifiuta un debitore senza opzioni di pagamento")
    void creaRifiutaDebitoreSenzaOpzioni() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        posizione.addPdDebitore(pdDiProva2());

        assertThatThrownBy(() -> service.crea(DatiPosizioneDebitoria.da(posizione)))
                .isInstanceOf(ValidazioneNonSuperataException.class)
                .hasMessageContaining("ogni debitore");
    }

    // ── Aggiunta, modifica e rimozione logica di un debitore ─────────────────

    /** Comando per un nuovo debitore con una soluzione unica, numeri avviso e idPendenza propri. */
    private DatiPdDebitore nuovoDebitore(String identificativo, String suffisso, String numeroAvviso) {
        PdDebitore pd = pdDebitore(TipoSoggetto.F, identificativo, "Debitore " + identificativo);
        OpzionePagamento opzione = nuovaOpzioneStandalone(1L, TipologiaOpzionePagamento.SOLUZIONE_UNICA, suffisso);
        Pendenza pendenza = opzione.getPendenze().get(0);
        pendenza.setNumeroAvviso(numeroAvviso);
        pendenza.setIuv(numeroAvviso);
        pendenza.setSrcIuv(numeroAvviso);
        pd.addOpzionePagamento(opzione);
        return DatiPdDebitore.da(pd);
    }

    @Test
    @DisplayName("rimuoviDebitore annulla le opzioni e le pendenze del debitore, lo marca rimosso e lo nasconde "
            + "dalla posizione; la pendenza resta leggibile per idPendenza come ANNULLATO")
    void rimuoviDebitoreAnnullaENasconde() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConDueDebitori()));
        em.flush();
        em.clear();

        service.rimuoviDebitore(codApplicazioneDi(posizione), service.idPosizioneDebitoriaPubblica(posizione), GIOVANNA);
        em.flush();
        em.clear();

        PosizioneDebitoria riletta = em.find(PosizioneDebitoria.class, posizione.getId());
        assertThat(riletta.getPdDebitori()).extracting(d -> d.getDebitore().getIdentificativo())
                .containsExactly(MARIO);
        assertThat(riletta.getOpzioniPagamento()).hasSize(1);
        assertThat(riletta.getPdDebitoriInclusiRimossi()).hasSize(2);
        PdDebitore rimosso = riletta.getPdDebitoriInclusiRimossi().get(1);
        assertThat(rimosso.isRimosso()).isTrue();
        assertThat(rimosso.getOpzioniPagamento()).allSatisfy(o -> {
            assertThat(o.getStato()).isEqualTo(StatoOpzionePagamento.ANNULLATA);
            assertThat(o.getPendenze()).allSatisfy(p -> {
                assertThat(p.getStato()).isEqualTo(StatoPendenza.ANNULLATO);
                assertThat(p.getDataUltimaModificaAca()).isNotNull();
            });
        });
        assertThat(riletta.getDataUltimaModificaAca()).isNotNull();
        assertThat(service.trovaPendenzaPerIdentificativo(codApplicazioneDi(posizione), "pendenza-2"))
                .hasValueSatisfying(p -> assertThat(p.getStato()).isEqualTo(StatoPendenza.ANNULLATO));
    }

    @Test
    @DisplayName("rimuoviDebitore rifiuta l'unico debitore attivo della posizione")
    void rimuoviDebitoreRifiutaSeUnico() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(
                posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));

        assertThatThrownBy(() -> service.rimuoviDebitore(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione), MARIO))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class)
                .hasMessageContaining("unico");
    }

    @Test
    @DisplayName("rimuoviDebitore rifiuta se nella posizione c'e' un pagamento: opzione ATTIVATA di un qualunque debitore")
    void rimuoviDebitoreRifiutaSeCePagamento() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConDueDebitori()));
        service.registraEsitoPendenza(codApplicazioneDi(posizione), "pendenza-1", StatoPendenza.ESEGUITO);

        assertThatThrownBy(() -> service.rimuoviDebitore(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione), GIOVANNA))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class)
                .hasMessageContaining("pagamento");
    }

    @Test
    @DisplayName("rimuoviDebitore: un debitore sconosciuto o gia' rimosso non si trova")
    void rimuoviDebitoreSconosciutoOGiaRimosso() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConDueDebitori()));
        String id = service.idPosizioneDebitoriaPubblica(posizione);

        assertThatThrownBy(() -> service.rimuoviDebitore(codApplicazioneDi(posizione), id, "BNCLRA85M41F205Z"))
                .isInstanceOf(RisorsaNonTrovataException.class);
        service.rimuoviDebitore(codApplicazioneDi(posizione), id, GIOVANNA);
        assertThatThrownBy(() -> service.rimuoviDebitore(codApplicazioneDi(posizione), id, GIOVANNA))
                .isInstanceOf(RisorsaNonTrovataException.class);
    }

    @Test
    @DisplayName("un debitore rimosso non e' trovato dalla ricerca per debitore, e non conta in aggiungiOpzionePagamento")
    void debitoreRimossoIgnoratoDaRicercaEDaAggiuntaOpzione() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConDueDebitori()));
        String id = service.idPosizioneDebitoriaPubblica(posizione);
        String a2a = codApplicazioneDi(posizione);
        em.flush();

        service.rimuoviDebitore(a2a, id, GIOVANNA);
        em.flush();
        em.clear();

        assertThat(service.cercaPerDebitore(a2a, GIOVANNA, OffsetPageRequest.of(0, 10))
                .numeroRisultatiTotali()).isZero();
        assertThat(service.cercaPerDebitore(a2a, MARIO, OffsetPageRequest.of(0, 10))
                .numeroRisultatiTotali()).isEqualTo(1);

        // la nuova opzione va indicata solo per il debitore attivo
        assertThat(service.aggiungiOpzionePagamento(a2a, id,
                perMario(opzioneDaAggiungere("nuova-m", "400000000000000977")))).hasSize(1);
    }

    @Test
    @DisplayName("dopo la rimozione si puo' aggiungere un debitore con lo stesso identificativo")
    void aggiungiDebitoreConIdentificativoDiUnoRimosso() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConDueDebitori()));
        String id = service.idPosizioneDebitoriaPubblica(posizione);
        String a2a = codApplicazioneDi(posizione);
        service.rimuoviDebitore(a2a, id, GIOVANNA);

        PdDebitore aggiunto = service.aggiungiDebitore(a2a, id,
                nuovoDebitore(GIOVANNA, "nuovo-g", "400000000000000988"));
        em.flush();
        em.clear();

        PosizioneDebitoria riletta = em.find(PosizioneDebitoria.class, posizione.getId());
        assertThat(riletta.getPdDebitori()).extracting(d -> d.getDebitore().getIdentificativo())
                .containsExactly(MARIO, GIOVANNA);
        assertThat(riletta.getPdDebitoriInclusiRimossi()).hasSize(3);
        assertThat(aggiunto.getPosizione()).isEqualTo(2);
    }

    @Test
    @DisplayName("aggiungiDebitore rifiuta un identificativo gia' presente tra i debitori attivi")
    void aggiungiDebitoreRifiutaDuplicato() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConDueDebitori()));

        assertThatThrownBy(() -> service.aggiungiDebitore(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione),
                nuovoDebitore(MARIO, "dup-m", "400000000000000966")))
                .isInstanceOf(ValidazioneNonSuperataException.class)
                .hasMessageContaining("stesso identificativo");
    }

    @Test
    @DisplayName("aggiungiDebitore rifiuta se la posizione ha gia' un'opzione ATTIVATA")
    void aggiungiDebitoreRifiutaSeCePagamento() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConDueDebitori()));
        service.registraEsitoPendenza(codApplicazioneDi(posizione), "pendenza-1", StatoPendenza.ESEGUITO);

        assertThatThrownBy(() -> service.aggiungiDebitore(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione),
                nuovoDebitore("BNCLRA85M41F205Z", "nuovo-b", "400000000000000955")))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class)
                .hasMessageContaining("ATTIVATA");
    }

    @Test
    @DisplayName("aggiornaDebitore modifica anagrafica e identificativo, e marca ACA le pendenze del debitore")
    void aggiornaDebitoreModificaAnagraficaEIdentificativo() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConDueDebitori()));
        String id = service.idPosizioneDebitoriaPubblica(posizione);
        String a2a = codApplicazioneDi(posizione);
        em.flush();
        azzeraMarcatureAca(posizione);
        em.flush();
        em.clear();

        DatiAggiornamentoDebitore comando = new DatiAggiornamentoDebitore(
                ModificaCampo.invariato(), ModificaCampo.imposta("BNCLRA85M41F205Z"), ModificaCampo.imposta("Laura Bianchi"),
                ModificaCampo.invariato(), ModificaCampo.invariato(), ModificaCampo.invariato(),
                ModificaCampo.invariato(), ModificaCampo.invariato(), ModificaCampo.invariato(),
                ModificaCampo.imposta("laura@example.org"), ModificaCampo.invariato());
        service.aggiornaDebitore(a2a, id, GIOVANNA, comando);
        em.flush();
        em.clear();

        PosizioneDebitoria riletta = em.find(PosizioneDebitoria.class, posizione.getId());
        PdDebitore modificato = riletta.getPdDebitori().get(1);
        assertThat(modificato.getDebitore().getIdentificativo()).isEqualTo("BNCLRA85M41F205Z");
        assertThat(modificato.getDebitore().getAnagrafica()).isEqualTo("Laura Bianchi");
        assertThat(modificato.getDebitore().getEmail()).isEqualTo("laura@example.org");
        assertThat(modificato.getOpzioniPagamento().get(0).getPendenze().get(0).getDataUltimaModificaAca())
                .isNotNull();
        assertThat(riletta.getPdDebitori().get(0).getOpzioniPagamento().get(0).getPendenze().get(0)
                .getDataUltimaModificaAca()).isNull();
    }

    @Test
    @DisplayName("aggiornaDebitore rifiuta un identificativo gia' usato da un altro debitore attivo")
    void aggiornaDebitoreRifiutaIdentificativoDuplicato() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConDueDebitori()));
        DatiAggiornamentoDebitore comando = new DatiAggiornamentoDebitore(
                ModificaCampo.invariato(), ModificaCampo.imposta(MARIO), ModificaCampo.invariato(),
                ModificaCampo.invariato(), ModificaCampo.invariato(), ModificaCampo.invariato(),
                ModificaCampo.invariato(), ModificaCampo.invariato(), ModificaCampo.invariato(),
                ModificaCampo.invariato(), ModificaCampo.invariato());

        assertThatThrownBy(() -> service.aggiornaDebitore(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione), GIOVANNA, comando))
                .isInstanceOf(ValidazioneNonSuperataException.class)
                .hasMessageContaining("stesso identificativo");
    }

    @Test
    @DisplayName("un'opzione di un debitore rimosso non si ripristina, nemmeno con il suo UUID: il debitore resta "
            + "nascosto e l'opzione ANNULLATA")
    void ripristinaRifiutatoPerUnDebitoreRimosso() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConDueDebitori()));
        String id = service.idPosizioneDebitoriaPubblica(posizione);
        String a2a = codApplicazioneDi(posizione);
        UUID idOpzioneDiGiovanna = posizione.getPdDebitori().get(1).getOpzioniPagamento().get(0)
                .getIdOpzionePagamento();
        service.rimuoviDebitore(a2a, id, GIOVANNA);

        assertThatThrownBy(() -> service.ripristina(a2a, id, idOpzioneDiGiovanna))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class)
                .hasMessageContaining("debitore rimosso");
        em.flush();
        em.clear();

        PdDebitore rimosso = em.find(PosizioneDebitoria.class, posizione.getId())
                .getPdDebitoriInclusiRimossi().get(1);
        assertThat(rimosso.getOpzioniPagamento().get(0).getStato()).isEqualTo(StatoOpzionePagamento.ANNULLATA);
        assertThat(rimosso.getOpzioniPagamento().get(0).getPendenze().get(0).getStato())
                .isEqualTo(StatoPendenza.ANNULLATO);
    }

    @Test
    @DisplayName("aggiornaPendenza rifiuta una pendenza di un debitore rimosso: resta leggibile come ANNULLATO ma non "
            + "si modifica")
    void aggiornaPendenzaRifiutataPerUnDebitoreRimosso() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConDueDebitori()));
        String a2a = codApplicazioneDi(posizione);
        service.rimuoviDebitore(a2a, service.idPosizioneDebitoriaPubblica(posizione), GIOVANNA);
        Pendenza rimossa = service.trovaPendenzaPerIdentificativo(a2a, "pendenza-2").orElseThrow();
        AggiornamentoPendenza comando = AggiornamentoPendenza.da(rimossa);

        assertThatThrownBy(() -> service.aggiornaPendenza(a2a, "pendenza-2", comando))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class)
                .hasMessageContaining("debitore rimosso")
                .satisfies(nessunCaso());
    }

    @Test
    @DisplayName("aggiornaDebitore rifiuta valori piu' lunghi delle colonne dell'anagrafica, invece di lasciarli "
            + "arrivare al database")
    void aggiornaDebitoreRifiutaValoriTroppoLunghi() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConDueDebitori()));
        DatiAggiornamentoDebitore anagraficaLunga = new DatiAggiornamentoDebitore(
                ModificaCampo.invariato(), ModificaCampo.invariato(), ModificaCampo.imposta("A".repeat(71)),
                ModificaCampo.invariato(), ModificaCampo.invariato(), ModificaCampo.invariato(),
                ModificaCampo.invariato(), ModificaCampo.invariato(), ModificaCampo.invariato(),
                ModificaCampo.invariato(), ModificaCampo.invariato());
        DatiAggiornamentoDebitore nazioneLunga = new DatiAggiornamentoDebitore(
                ModificaCampo.invariato(), ModificaCampo.invariato(), ModificaCampo.invariato(),
                ModificaCampo.invariato(), ModificaCampo.invariato(), ModificaCampo.invariato(),
                ModificaCampo.invariato(), ModificaCampo.invariato(), ModificaCampo.imposta("ITA"),
                ModificaCampo.invariato(), ModificaCampo.invariato());

        assertThatThrownBy(() -> service.aggiornaDebitore(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione), GIOVANNA, anagraficaLunga))
                .isInstanceOf(ValidazioneNonSuperataException.class).hasMessageContaining("anagrafica");
        em.clear(); // il rifiuto fa rollback in produzione: qui si scarta l'entity gia' modificata
        assertThatThrownBy(() -> service.aggiornaDebitore(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione), GIOVANNA, nazioneLunga))
                .isInstanceOf(ValidazioneNonSuperataException.class).hasMessageContaining("nazione");
    }

    @Test
    @DisplayName("aggiornaDebitore: un debitore rimosso non si modifica")
    void aggiornaDebitoreRimossoNonTrovato() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConDueDebitori()));
        String id = service.idPosizioneDebitoriaPubblica(posizione);
        String a2a = codApplicazioneDi(posizione);
        service.rimuoviDebitore(a2a, id, GIOVANNA);

        assertThatThrownBy(() -> service.aggiornaDebitore(a2a, id, GIOVANNA,
                DatiAggiornamentoDebitore.nessunaModifica())).isInstanceOf(RisorsaNonTrovataException.class);
    }

    @Test
    @DisplayName("annulla e' idempotente su un'opzione gia' ANNULLATA")
    void annullaIdempotente() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));
        UUID id = salvata.getOpzioniPagamento().get(0).getIdOpzionePagamento();

        String idA2A = codApplicazioneDi(salvata);
        String idPos = service.idPosizioneDebitoriaPubblica(salvata);
        service.annulla(idA2A, idPos, id);
        OpzionePagamento risultato = service.annulla(idA2A, idPos, id);

        assertThat(risultato.getStato()).isEqualTo(StatoOpzionePagamento.ANNULLATA);
    }

    @Test
    @DisplayName("annulla rifiuta un'opzione gia' ATTIVATA")
    void annullaRifiutaOpzioneAttivata() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));
        UUID id = salvata.getOpzioniPagamento().get(0).getIdOpzionePagamento();
        service.registraEsitoPendenza(codApplicazioneDi(salvata), "pendenza-1", StatoPendenza.ESEGUITO);

        assertThatThrownBy(() -> service.annulla(codApplicazioneDi(salvata), service.idPosizioneDebitoriaPubblica(salvata), id))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class)
                .satisfies(caso(CasoRifiuto.STATO_NON_ANNULLABILE));
    }

    @Test
    @DisplayName("annulla(idA2A, idPosizioneDebitoria, idOpzionePagamento) annulla l'opzione se "
            + "appartiene davvero a quella posizione/applicazione")
    void annullaScopedFunzionaSeLidentitaCorrisponde() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        UUID id = posizione.getOpzioniPagamento().get(0).getIdOpzionePagamento();

        OpzionePagamento risultato = service.annulla(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione), id);

        assertThat(risultato.getStato()).isEqualTo(StatoOpzionePagamento.ANNULLATA);
    }

    @Test
    @DisplayName("annulla(idA2A, idPosizioneDebitoria, idOpzionePagamento) rifiuta con "
            + "RisorsaNonTrovataException (non annulla nulla) se l'opzione esiste ma appartiene "
            + "a un'ALTRA posizione/applicazione — un'applicazione non deve poter annullare "
            + "un'opzione di un'altra indovinandone lo UUID")
    void annullaScopedRifiutaSeLopzioneNonAppartieneAQuestaPosizione() {
        PosizioneDebitoria posizioneA = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));

        // Non posizioneConUnaOpzione() una seconda volta: userebbe lo stesso idDominio (DOMINIO_1) e
        // lo stesso suffisso fisso "1" per la pendenza, collidendo su numeroAvviso con
        // posizioneA gia' creata (stesso identico bug di isolamento che avrebbe
        // attivaAnnullaLeAlternativeEMarcaAca se non costruisse le sue opzioni a mano).
        PosizioneDebitoria posizioneB = new PosizioneDebitoria();
        posizioneB.setIdApplicazione(idApplicazionePer("A2A-" + UUID.randomUUID().toString().substring(0, 8)));
        posizioneB.setCodDocumento("pos-" + UUID.randomUUID().toString().substring(0, 8));
        posizioneB.setIdDominio(idDominioPer(DOMINIO_2));
        posizioneB.setDescrizione("test");
        posizioneB.addPdDebitore(pdDiProva());
        opzioneConPendenza(posizioneB, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "b");
        posizioneB = service.crea(DatiPosizioneDebitoria.da(posizioneB));
        UUID idOpzioneB = posizioneB.getOpzioniPagamento().get(0).getIdOpzionePagamento();

        assertThatThrownBy(() -> service.annulla(codApplicazioneDi(posizioneA),
                service.idPosizioneDebitoriaPubblica(posizioneA), idOpzioneB))
                .isInstanceOf(RisorsaNonTrovataException.class);

        // ancora DISPONIBILE: il tentativo di annullamento rifiutato sopra non l'ha toccata.
        Pendenza pendenzaBEseguita = service.registraEsitoPendenza(codApplicazioneDi(posizioneB), "pendenza-b",
                StatoPendenza.ESEGUITO);
        assertThat(pendenzaBEseguita.getOpzionePagamento().getStato()).isEqualTo(StatoOpzionePagamento.ATTIVATA);
    }

    @Test
    @DisplayName("annulla(idA2A, idPosizioneDebitoria, idOpzionePagamento) rifiuta con "
            + "RisorsaNonTrovataException un'opzione inesistente")
    void annullaScopedRifiutaOpzioneInesistente() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));

        assertThatThrownBy(() -> service.annulla(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione), UUID.randomUUID()))
                .isInstanceOf(RisorsaNonTrovataException.class);
    }

    @Test
    @DisplayName("annulla(idA2A, idPosizioneDebitoria, idOpzionePagamento) rifiuta un'opzione gia' ATTIVATA")
    void annullaScopedRifiutaOpzioneAttivata() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        UUID id = posizione.getOpzioniPagamento().get(0).getIdOpzionePagamento();
        service.registraEsitoPendenza(codApplicazioneDi(posizione), "pendenza-1", StatoPendenza.ESEGUITO);

        assertThatThrownBy(() -> service.annulla(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione), id))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class)
                .satisfies(caso(CasoRifiuto.STATO_NON_ANNULLABILE));
    }

    @Test
    @DisplayName("annulla imposta ANNULLATO su tutte le pendenze dell'opzione (PIANO_RATEALE, piu' di una rata)")
    void annullaCascataSuTutteLePendenze() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.PIANO_RATEALE);
        opzioneConPendenza(posizione.getOpzioniPagamento().get(0), "2");
        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));
        UUID id = salvata.getOpzioniPagamento().get(0).getIdOpzionePagamento();

        OpzionePagamento risultato = service.annulla(codApplicazioneDi(salvata), service.idPosizioneDebitoriaPubblica(salvata),
                id);

        assertThat(risultato.getPendenze()).extracting(Pendenza::getStato).containsOnly(StatoPendenza.ANNULLATO);
    }

    @Test
    @DisplayName("ripristina riporta DISPONIBILE un'opzione ANNULLATA, con cascata NON_ESEGUITO su tutte le pendenze")
    void ripristinaFunzionaECascataSuTutteLePendenze() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.PIANO_RATEALE);
        opzioneConPendenza(posizione.getOpzioniPagamento().get(0), "2");
        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));
        UUID id = salvata.getOpzioniPagamento().get(0).getIdOpzionePagamento();
        String idA2A = codApplicazioneDi(salvata);
        String idPos = service.idPosizioneDebitoriaPubblica(salvata);
        service.annulla(idA2A, idPos, id);

        OpzionePagamento risultato = service.ripristina(idA2A, idPos, id);

        assertThat(risultato.getStato()).isEqualTo(StatoOpzionePagamento.DISPONIBILE);
        assertThat(risultato.getPendenze()).extracting(Pendenza::getStato).containsOnly(StatoPendenza.NON_ESEGUITO);
    }

    @Test
    @DisplayName("ripristina e' idempotente su un'opzione gia' DISPONIBILE")
    void ripristinaIdempotente() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));
        UUID id = salvata.getOpzioniPagamento().get(0).getIdOpzionePagamento();

        OpzionePagamento risultato = service.ripristina(codApplicazioneDi(salvata), service.idPosizioneDebitoriaPubblica(salvata),
                id);

        assertThat(risultato.getStato()).isEqualTo(StatoOpzionePagamento.DISPONIBILE);
    }

    @Test
    @DisplayName("ripristina rifiuta un'opzione ATTIVATA")
    void ripristinaRifiutaOpzioneAttivata() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));
        UUID id = salvata.getOpzioniPagamento().get(0).getIdOpzionePagamento();
        service.registraEsitoPendenza(codApplicazioneDi(salvata), "pendenza-1", StatoPendenza.ESEGUITO);

        assertThatThrownBy(() -> service.ripristina(codApplicazioneDi(salvata), service.idPosizioneDebitoriaPubblica(salvata), id))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class);
    }

    @Test
    @DisplayName("ripristina(idA2A, idPosizioneDebitoria, idOpzionePagamento) ripristina l'opzione se "
            + "appartiene davvero a quella posizione/applicazione")
    void ripristinaScopedFunzionaSeLidentitaCorrisponde() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        UUID id = posizione.getOpzioniPagamento().get(0).getIdOpzionePagamento();
        service.annulla(codApplicazioneDi(posizione), service.idPosizioneDebitoriaPubblica(posizione), id);

        OpzionePagamento risultato = service.ripristina(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione), id);

        assertThat(risultato.getStato()).isEqualTo(StatoOpzionePagamento.DISPONIBILE);
    }

    @Test
    @DisplayName("ripristina(idA2A, idPosizioneDebitoria, idOpzionePagamento) rifiuta con "
            + "RisorsaNonTrovataException se l'opzione appartiene a un'ALTRA posizione/applicazione")
    void ripristinaScopedRifiutaSeLopzioneNonAppartieneAQuestaPosizione() {
        PosizioneDebitoria posizioneA = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));

        PosizioneDebitoria posizioneB = new PosizioneDebitoria();
        posizioneB.setIdApplicazione(idApplicazionePer("A2A-" + UUID.randomUUID().toString().substring(0, 8)));
        posizioneB.setCodDocumento("pos-" + UUID.randomUUID().toString().substring(0, 8));
        posizioneB.setIdDominio(idDominioPer(DOMINIO_2));
        posizioneB.setDescrizione("test");
        posizioneB.addPdDebitore(pdDiProva());
        opzioneConPendenza(posizioneB, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "b");
        posizioneB = service.crea(DatiPosizioneDebitoria.da(posizioneB));
        UUID idOpzioneB = posizioneB.getOpzioniPagamento().get(0).getIdOpzionePagamento();
        service.annulla(codApplicazioneDi(posizioneB), service.idPosizioneDebitoriaPubblica(posizioneB), idOpzioneB);

        assertThatThrownBy(() -> service.ripristina(codApplicazioneDi(posizioneA),
                service.idPosizioneDebitoriaPubblica(posizioneA), idOpzioneB))
                .isInstanceOf(RisorsaNonTrovataException.class);
    }

    @Test
    @DisplayName("ripristina(idA2A, idPosizioneDebitoria, idOpzionePagamento) rifiuta con "
            + "RisorsaNonTrovataException un'opzione inesistente")
    void ripristinaScopedRifiutaOpzioneInesistente() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));

        assertThatThrownBy(() -> service.ripristina(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione), UUID.randomUUID()))
                .isInstanceOf(RisorsaNonTrovataException.class);
    }

    @Test
    @DisplayName("ripristina(idA2A, idPosizioneDebitoria, idOpzionePagamento) rifiuta un'opzione gia' ATTIVATA")
    void ripristinaScopedRifiutaOpzioneAttivata() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        UUID id = posizione.getOpzioniPagamento().get(0).getIdOpzionePagamento();
        service.registraEsitoPendenza(codApplicazioneDi(posizione), "pendenza-1", StatoPendenza.ESEGUITO);

        assertThatThrownBy(() -> service.ripristina(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione), id))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class);
    }

    /**
     * Bug riprodotto in revisione: senza questo controllo, annulla() sovrascriveva
     * silenziosamente con ANNULLATO una pendenza gia' eseguita (disallineamento fra
     * opzione.stato e lo stato reale delle sue pendenze).
     */
    @Test
    @DisplayName("annulla rifiuta se una pendenza e' gia' eseguita, invece di sovrascriverla silenziosamente")
    void annullaRifiutaSePendenzaGiaEseguita() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        UUID id = posizione.getOpzioniPagamento().get(0).getIdOpzionePagamento();
        Pendenza pendenza = posizione.getOpzioniPagamento().get(0).getPendenze().get(0);
        pendenza.setStato(StatoPendenza.ESEGUITO);

        assertThatThrownBy(() -> service.annulla(codApplicazioneDi(posizione), service.idPosizioneDebitoriaPubblica(posizione),
                id)).isInstanceOf(TransizioneStatoNonAmmessaException.class)
                .satisfies(caso(CasoRifiuto.STATO_NON_ANNULLABILE));
        assertThat(pendenza.getStato()).isEqualTo(StatoPendenza.ESEGUITO);
    }

    /**
     * Il ramo idempotente (opzione gia' ANNULLATA) deve rilevare il disallineamento, non
     * ignorarlo solo perche' non ci sarebbe nulla da mutare sull'opzione stessa.
     */
    @Test
    @DisplayName("annulla rileva un disallineamento anche quando sarebbe idempotente (opzione gia' ANNULLATA)")
    void annullaIdempotenteRilevaPendenzaDisallineata() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        UUID id = posizione.getOpzioniPagamento().get(0).getIdOpzionePagamento();
        String idA2A = codApplicazioneDi(posizione);
        String idPos = service.idPosizioneDebitoriaPubblica(posizione);
        service.annulla(idA2A, idPos, id);
        // Simula un disallineamento esterno (es. un futuro motore di registrazione pagamenti
        // che scrivesse la pendenza senza passare da questo service).
        posizione.getOpzioniPagamento().get(0).getPendenze().get(0).setStato(StatoPendenza.ESEGUITO);

        assertThatThrownBy(() -> service.annulla(idA2A, idPos, id))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class);
    }

    /**
     * Bug riprodotto in revisione: {@code verificaNessunaPendenzaEseguita} da sola accetta
     * qualunque mix di NON_ESEGUITO/ANNULLATO, quindi non rilevava una pendenza rimasta
     * NON_ESEGUITO mentre l'opzione e' GIA' ANNULLATA (nessuna cascata l'avrebbe mai
     * corretta, essendo un ritorno idempotente).
     */
    @Test
    @DisplayName("annulla rifiuta (non ignora) se l'opzione e' gia' ANNULLATA ma una pendenza e' rimasta NON_ESEGUITO")
    void annullaIdempotenteRilevaPendenzaNonEseguitaDisallineata() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        UUID id = posizione.getOpzioniPagamento().get(0).getIdOpzionePagamento();
        String idA2A = codApplicazioneDi(posizione);
        String idPos = service.idPosizioneDebitoriaPubblica(posizione);
        service.annulla(idA2A, idPos, id);
        // Simula un disallineamento esterno: l'opzione e' ANNULLATA ma questa pendenza non
        // ha seguito la cascata (es. scritta direttamente da un futuro motore esterno).
        posizione.getOpzioniPagamento().get(0).getPendenze().get(0).setStato(StatoPendenza.NON_ESEGUITO);

        assertThatThrownBy(() -> service.annulla(idA2A, idPos, id))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class);
    }

    @Test
    @DisplayName("ripristina rifiuta se una pendenza e' gia' eseguita, invece di sovrascriverla silenziosamente")
    void ripristinaRifiutaSePendenzaGiaEseguita() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        UUID id = posizione.getOpzioniPagamento().get(0).getIdOpzionePagamento();
        String idA2A = codApplicazioneDi(posizione);
        String idPos = service.idPosizioneDebitoriaPubblica(posizione);
        service.annulla(idA2A, idPos, id);
        Pendenza pendenza = posizione.getOpzioniPagamento().get(0).getPendenze().get(0);
        pendenza.setStato(StatoPendenza.ESEGUITO);

        assertThatThrownBy(() -> service.ripristina(idA2A, idPos, id))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class)
                .satisfies(nessunCaso());
        assertThat(pendenza.getStato()).isEqualTo(StatoPendenza.ESEGUITO);
    }

    @Test
    @DisplayName("ripristina rileva un disallineamento anche quando sarebbe idempotente (opzione gia' DISPONIBILE)")
    void ripristinaIdempotenteRilevaPendenzaDisallineata() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        UUID id = posizione.getOpzioniPagamento().get(0).getIdOpzionePagamento();
        posizione.getOpzioniPagamento().get(0).getPendenze().get(0).setStato(StatoPendenza.ESEGUITO);

        assertThatThrownBy(() -> service.ripristina(codApplicazioneDi(posizione), service.idPosizioneDebitoriaPubblica(posizione),
                id)).isInstanceOf(TransizioneStatoNonAmmessaException.class);
    }

    /**
     * Simmetrico di {@link #annullaIdempotenteRilevaPendenzaNonEseguitaDisallineata}: una
     * pendenza rimasta ANNULLATO mentre l'opzione e' GIA' DISPONIBILE non viene rilevata da
     * {@code verificaNessunaPendenzaEseguita} (ANNULLATO non e' "eseguita"), ma e' comunque
     * un disallineamento perche' nessuna cascata e' in corso per correggerla.
     */
    @Test
    @DisplayName("ripristina rifiuta (non ignora) se l'opzione e' gia' DISPONIBILE ma una pendenza e' rimasta ANNULLATO")
    void ripristinaIdempotenteRilevaPendenzaAnnullataDisallineata() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        UUID id = posizione.getOpzioniPagamento().get(0).getIdOpzionePagamento();
        // L'opzione resta DISPONIBILE (nessuna transizione reale), ma la pendenza viene
        // forzata ad ANNULLATO per simulare un disallineamento esterno.
        posizione.getOpzioniPagamento().get(0).getPendenze().get(0).setStato(StatoPendenza.ANNULLATO);

        assertThatThrownBy(() -> service.ripristina(codApplicazioneDi(posizione), service.idPosizioneDebitoriaPubblica(posizione),
                id)).isInstanceOf(TransizioneStatoNonAmmessaException.class);
    }

    /**
     * Bug riprodotto in revisione: 1) attiva(A) annulla automaticamente B (ancora
     * DISPONIBILE) e le sue pendenze; 2) senza questo controllo, ripristina(B) la riportava
     * DISPONIBILE (pendenze a NON_ESEGUITO) con A ancora ATTIVATA, vanificando l'esclusione
     * reciproca e rendendo B di nuovo attivabile in seguito.
     */
    @Test
    @DisplayName("ripristina rifiuta se un'altra opzione della stessa posizione e' ATTIVATA")
    void ripristinaRifiutaSeAltraOpzioneAttivata() {
        PosizioneDebitoria posizione = new PosizioneDebitoria();
        posizione.setIdApplicazione(idApplicazionePer("A2A-" + UUID.randomUUID().toString().substring(0, 8)));
        posizione.setCodDocumento("pos-" + UUID.randomUUID().toString().substring(0, 8));
        posizione.setIdDominio(idDominioPer(DOMINIO_1));
        posizione.setDescrizione("test");
        posizione.addPdDebitore(pdDiProva());
        opzioneConPendenza(posizione, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "a");
        OpzionePagamento b = opzioneConPendenza(posizione, TipologiaOpzionePagamento.PIANO_RATEALE, "b1");
        opzioneConPendenza(b, "b2"); // seconda rata, per un piano rateale realistico

        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));
        UUID idB = salvata.getOpzioniPagamento().get(1).getIdOpzionePagamento();

        // cascata automatica: B -> ANNULLATA, sue pendenze -> ANNULLATO
        String idA2A = codApplicazioneDi(salvata);
        service.registraEsitoPendenza(idA2A, "pendenza-a", StatoPendenza.ESEGUITO);

        assertThatThrownBy(() -> service.ripristina(idA2A, service.idPosizioneDebitoriaPubblica(salvata), idB))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class);
    }

    @Test
    @DisplayName("registraEsitoPendenza allinea l'opzione ad ATTIVATA, in un'unica operazione")
    void registraEsitoPendenzaAllineaOpzioneAdAttivata() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));

        Pendenza risultato = service.registraEsitoPendenza(codApplicazioneDi(posizione), "pendenza-1",
                StatoPendenza.ESEGUITO);

        assertThat(risultato.getStato()).isEqualTo(StatoPendenza.ESEGUITO);
        assertThat(posizione.getOpzioniPagamento().get(0).getStato()).isEqualTo(StatoOpzionePagamento.ATTIVATA);
    }

    /**
     * Stessa cascata di {@link #attivaAnnullaLeAlternativeEMarcaAca} ({@code attiva(UUID)}),
     * ma innescata dal verso pendenza, non dall'opzione — e' esattamente il coordinamento
     * che {@code registraEsitoPendenza} deve garantire in un'unica operazione.
     */
    @Test
    @DisplayName("registraEsitoPendenza annulla automaticamente le alternative e le loro pendenze")
    void registraEsitoPendenzaAnnullaAutomaticamenteLeAlternative() {
        PosizioneDebitoria posizione = new PosizioneDebitoria();
        posizione.setIdApplicazione(idApplicazionePer("A2A-" + UUID.randomUUID().toString().substring(0, 8)));
        posizione.setCodDocumento("pos-" + UUID.randomUUID().toString().substring(0, 8));
        posizione.setIdDominio(idDominioPer(DOMINIO_1));
        posizione.setDescrizione("test");
        posizione.addPdDebitore(pdDiProva());
        opzioneConPendenza(posizione, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "a");
        OpzionePagamento alternativa = opzioneConPendenza(posizione, TipologiaOpzionePagamento.PIANO_RATEALE, "b1");
        opzioneConPendenza(alternativa, "b2"); // seconda rata, per un piano rateale realistico

        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));
        String idA2A = codApplicazioneDi(salvata);

        service.registraEsitoPendenza(idA2A, "pendenza-a", StatoPendenza.ESEGUITO);

        OpzionePagamento alternativaRiletta = salvata.getOpzioniPagamento().get(1);
        assertThat(alternativaRiletta.getStato()).isEqualTo(StatoOpzionePagamento.ANNULLATA);
        assertThat(alternativaRiletta.getPendenze()).extracting(Pendenza::getStato)
                .containsOnly(StatoPendenza.ANNULLATO);
    }

    /**
     * Caso d'uso dedicato (issue #6/govpay-pafornode-api, 2026-11-04): una ricevuta
     * REALMENTE avvenuta arriva per "pendenza-b1", la cui opzione e' stata ANNULLATA nel
     * frattempo dall'attivazione dell'alternativa "a" (stesso scenario di {@link
     * #registraEsitoPendenzaAnnullaAutomaticamenteLeAlternative}). L'opzione resta
     * ANNULLATA (stato definitivo, nessuna cascata), solo questa pendenza assume
     * {@code ESEGUITO}+anomalo — la sua "sorella" "b2" (seconda rata, stessa opzione) resta
     * ANNULLATO, non toccata.
     */
    @Test
    @DisplayName("registraEsitoPendenzaSuOpzioneAnnullataDaCanaleConcorrente marca anomalo senza riattivare l'opzione")
    void registraEsitoPendenzaSuOpzioneAnnullataDaCanaleConcorrenteMarcaAnomalo() {
        PosizioneDebitoria posizione = new PosizioneDebitoria();
        posizione.setIdApplicazione(idApplicazionePer("A2A-" + UUID.randomUUID().toString().substring(0, 8)));
        posizione.setCodDocumento("pos-" + UUID.randomUUID().toString().substring(0, 8));
        posizione.setIdDominio(idDominioPer(DOMINIO_1));
        posizione.setDescrizione("test");
        posizione.addPdDebitore(pdDiProva());
        opzioneConPendenza(posizione, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "a");
        OpzionePagamento alternativa = opzioneConPendenza(posizione, TipologiaOpzionePagamento.PIANO_RATEALE, "b1");
        opzioneConPendenza(alternativa, "b2");

        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));
        String idA2A = codApplicazioneDi(salvata);
        service.registraEsitoPendenza(idA2A, "pendenza-a", StatoPendenza.ESEGUITO);

        Pendenza risultato = service.registraEsitoPendenzaSuOpzioneAnnullataDaCanaleConcorrente(idA2A, "pendenza-b1",
                StatoPendenza.ESEGUITO, "Ricevuta acquisita su un'opzione di pagamento gia' annullata");

        assertThat(risultato.getStato()).isEqualTo(StatoPendenza.ESEGUITO);
        assertThat(risultato.isAnomalo()).isTrue();
        assertThat(risultato.getDescrizioneStato())
                .isEqualTo("Ricevuta acquisita su un'opzione di pagamento gia' annullata");

        OpzionePagamento alternativaRiletta = salvata.getOpzioniPagamento().get(1);
        assertThat(alternativaRiletta.getStato()).isEqualTo(StatoOpzionePagamento.ANNULLATA);
        Pendenza sorella = alternativaRiletta.getPendenze().stream()
                .filter(p -> p.getIdPendenza().equals("pendenza-b2")).findFirst().orElseThrow();
        assertThat(sorella.getStato()).isEqualTo(StatoPendenza.ANNULLATO);
    }

    @Test
    @DisplayName("registraEsitoPendenzaSuOpzioneAnnullataDaCanaleConcorrente rifiuta se l'opzione NON e' annullata")
    void registraEsitoPendenzaSuOpzioneAnnullataDaCanaleConcorrenteRifiutaSeOpzioneNonAnnullata() {
        PosizioneDebitoria posizione = service
                .crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));

        assertThatThrownBy(() -> service.registraEsitoPendenzaSuOpzioneAnnullataDaCanaleConcorrente(
                codApplicazioneDi(posizione), "pendenza-1", StatoPendenza.ESEGUITO, "motivo"))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class);
    }

    @Test
    @DisplayName("registraEsitoPendenzaSuOpzioneAnnullataDaCanaleConcorrente rifiuta descrizioneStato vuota")
    void registraEsitoPendenzaSuOpzioneAnnullataDaCanaleConcorrenteRifiutaDescrizioneVuota() {
        PosizioneDebitoria posizione = new PosizioneDebitoria();
        posizione.setIdApplicazione(idApplicazionePer("A2A-" + UUID.randomUUID().toString().substring(0, 8)));
        posizione.setCodDocumento("pos-" + UUID.randomUUID().toString().substring(0, 8));
        posizione.setIdDominio(idDominioPer(DOMINIO_1));
        posizione.setDescrizione("test");
        posizione.addPdDebitore(pdDiProva());
        opzioneConPendenza(posizione, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "a");
        OpzionePagamento alternativa = opzioneConPendenza(posizione, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "b");
        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));
        String idA2A = codApplicazioneDi(salvata);
        service.registraEsitoPendenza(idA2A, "pendenza-a", StatoPendenza.ESEGUITO);

        assertThatThrownBy(() -> service.registraEsitoPendenzaSuOpzioneAnnullataDaCanaleConcorrente(idA2A,
                "pendenza-b", StatoPendenza.ESEGUITO, " "))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class);
    }

    @Test
    @DisplayName("segnalaAnomalia marca la posizione debitoria e aggiorna le marcature")
    void segnalaAnomaliaMarcaPosizione() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));
        azzeraMarcatureAca(salvata);
        em.flush();

        PosizioneDebitoria risultato = service.segnalaAnomalia(salvata.getIdApplicazione(),
                salvata.getIdDominio(), salvata.getCodDocumento(), "Ricevuta acquisita su un'opzione annullata");

        assertThat(risultato.isAnomalo()).isTrue();
        assertThat(risultato.getDescrizioneStato()).isEqualTo("Ricevuta acquisita su un'opzione annullata");
        assertThat(risultato.getDataUltimoAggiornamento()).isNotNull();
        assertThat(risultato.getDataUltimaModificaAca()).isNotNull();
    }

    @Test
    @DisplayName("segnalaAnomalia rifiuta se non esiste una posizione con questa chiave")
    void segnalaAnomaliaRifiutaSeNonTrovata() {
        assertThatThrownBy(() -> service.segnalaAnomalia(999999L, idDominioPer(DOMINIO_1), "inesistente", "motivo"))
                .isInstanceOf(RisorsaNonTrovataException.class);
    }

    @Test
    @DisplayName("segnalaAnomalia rifiuta descrizioneStato vuota")
    void segnalaAnomaliaRifiutaDescrizioneVuota() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));

        assertThatThrownBy(() -> service.segnalaAnomalia(salvata.getIdApplicazione(), salvata.getIdDominio(),
                salvata.getCodDocumento(), " "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** Piano rateale di tre rate con SEND abilitato sulla prima e la quota memorizzata sulle prime due. */
    private PosizioneDebitoria pianoConQuotaSend() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.PIANO_RATEALE);
        opzioneConPendenza(posizione.getOpzioniPagamento().get(0), "2");
        opzioneConPendenza(posizione.getOpzioniPagamento().get(0), "3");
        posizione.getOpzioniPagamento().get(0).impostaNotificaSend(true, null);
        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));
        List<Pendenza> rate = salvata.getOpzioniPagamento().get(0).getPendenze();
        OffsetDateTime aggiornamento = OffsetDateTime.now();
        rate.get(0).setSendImportoTotale(5.0);
        rate.get(0).setSendDataAggiornamento(aggiornamento);
        rate.get(1).setSendImportoTotale(5.0);
        rate.get(1).setSendDataAggiornamento(aggiornamento);
        return salvata;
    }

    private OpzionePagamento aggiornaNotificaSend(PosizioneDebitoria salvata, ModificaCampo<Boolean> abilitato,
            ModificaCampo<String> nav) {
        return service.aggiornaNotificaSend(codApplicazioneDi(salvata), service.idPosizioneDebitoriaPubblica(salvata),
                salvata.getOpzioniPagamento().get(0).getIdOpzionePagamento(), abilitato, nav);
    }

    @Test
    @DisplayName("aggiornaNotificaSend con un sendNav diverso toglie la quota SEND dalla prima rata e non dalle altre")
    void aggiornaNotificaSendCambiaNavEInvalidaLaQuotaDellaPortatrice() {
        PosizioneDebitoria salvata = pianoConQuotaSend();
        List<Pendenza> rate = salvata.getOpzioniPagamento().get(0).getPendenze();

        aggiornaNotificaSend(salvata, ModificaCampo.invariato(), ModificaCampo.imposta(NAV_SEND_ESTERNO));

        assertThat(rate.get(0).getSendNav()).isEqualTo(NAV_SEND_ESTERNO);
        assertThat(rate.get(0).getSendImportoTotale()).isNull();
        assertThat(rate.get(0).getSendDataAggiornamento()).isNull();
        assertThat(rate.get(1).getSendImportoTotale()).isEqualTo(5.0);
    }

    @Test
    @DisplayName("aggiornaNotificaSend senza indicare il sendNav conserva quello salvato e la quota")
    void aggiornaNotificaSendSenzaNavConservaQuelloSalvato() {
        PosizioneDebitoria salvata = pianoConQuotaSend();
        aggiornaNotificaSend(salvata, ModificaCampo.invariato(), ModificaCampo.imposta(NAV_SEND_ESTERNO));
        List<Pendenza> rate = salvata.getOpzioniPagamento().get(0).getPendenze();
        rate.get(0).setSendImportoTotale(6.0);

        aggiornaNotificaSend(salvata, ModificaCampo.imposta(true), ModificaCampo.invariato());

        assertThat(rate.get(0).getSendNav()).isEqualTo(NAV_SEND_ESTERNO);
        assertThat(rate.get(0).getSendImportoTotale()).isEqualTo(6.0);
    }

    @Test
    @DisplayName("aggiornaNotificaSend disabilitata azzera il NAV e la quota della pendenza che la portava")
    void aggiornaNotificaSendDisabilitaEInvalidaLaQuota() {
        PosizioneDebitoria salvata = pianoConQuotaSend();
        aggiornaNotificaSend(salvata, ModificaCampo.invariato(), ModificaCampo.imposta(NAV_SEND_ESTERNO));
        List<Pendenza> rate = salvata.getOpzioniPagamento().get(0).getPendenze();

        aggiornaNotificaSend(salvata, ModificaCampo.imposta(false), ModificaCampo.invariato());

        assertThat(salvata.getOpzioniPagamento().get(0).isSendAbilitato()).isFalse();
        assertThat(rate.get(0).getSendNav()).isNull();
        assertThat(rate.get(0).getSendImportoTotale()).isNull();
    }

    @Test
    @DisplayName("aggiornaNotificaSend toglie la quota anche da una pendenza annullata, cosi' il ripristino non la riporta")
    void aggiornaNotificaSendInvalidaLaQuotaDiUnaPendenzaAnnullata() {
        PosizioneDebitoria salvata = pianoConQuotaSend();
        String a2a = codApplicazioneDi(salvata);
        String id = service.idPosizioneDebitoriaPubblica(salvata);
        UUID opzione = salvata.getOpzioniPagamento().get(0).getIdOpzionePagamento();
        List<Pendenza> rate = salvata.getOpzioniPagamento().get(0).getPendenze();
        service.annulla(a2a, id, opzione);

        aggiornaNotificaSend(salvata, ModificaCampo.imposta(false), ModificaCampo.invariato());
        service.ripristina(a2a, id, opzione);

        assertThat(rate.get(0).isSendAbilitato()).isFalse();
        assertThat(rate.get(0).getSendImportoTotale()).isNull();
        assertThat(rate.get(0).getSendDataAggiornamento()).isNull();
    }

    @Test
    @DisplayName("la marcatura ACA usa l'offset del fuso alla data di pubblicazione, anche attraverso il cambio dell'ora")
    void marcaturaAcaUsaIlFusoAllaDataDiPubblicazione() {
        ZoneId roma = ZoneId.of("Europe/Rome");
        PosizioneDebitoria posizione = new PosizioneDebitoria();

        posizione.setDataPubblicazione(LocalDate.of(2026, 10, 26));
        assertThat(PosizioneDebitoriaService.istanteModificaAca(posizione,
                OffsetDateTime.parse("2026-10-23T10:00:00+02:00"), roma))
                .isEqualTo(OffsetDateTime.parse("2026-10-26T00:00:00+01:00"));

        posizione.setDataPubblicazione(LocalDate.of(2026, 3, 30));
        assertThat(PosizioneDebitoriaService.istanteModificaAca(posizione,
                OffsetDateTime.parse("2026-03-27T10:00:00+01:00"), roma))
                .isEqualTo(OffsetDateTime.parse("2026-03-30T00:00:00+02:00"));

        OffsetDateTime dopo = OffsetDateTime.parse("2026-10-27T10:00:00+01:00");
        posizione.setDataPubblicazione(LocalDate.of(2026, 10, 26));
        assertThat(PosizioneDebitoriaService.istanteModificaAca(posizione, dopo, roma)).isEqualTo(dopo);
    }

    @Test
    @DisplayName("aggiornaNotificaSend non tocca la quota di una pendenza con una RPT (pagamento in corso)")
    void aggiornaNotificaSendPreservaLaQuotaDiUnaPendenzaConRpt() {
        PosizioneDebitoria salvata = pianoConQuotaSend();
        em.flush();
        List<Pendenza> rate = salvata.getOpzioniPagamento().get(0).getPendenze();
        Rpt rpt = new Rpt();
        rpt.setIdVersamento(rate.get(0).getId());
        rpt.setIuv(rate.get(0).getIuv());
        rpt.setIur("iur-send");
        rpt.setCodDominio("DOMINIO_1");
        rpt.setCodStazione("STAZIONE_1");
        rpt.setCodMsgRichiesta("msg-send");
        rpt.setStato("RPT_ATTIVATA");
        rpt.setDataMsgRichiesta(OffsetDateTime.now());
        rpt.setDataAggiornamentoStato(OffsetDateTime.now());
        rpt.setVersione("RPTV2_RTV1");
        em.persist(rpt);
        em.flush();

        aggiornaNotificaSend(salvata, ModificaCampo.invariato(), ModificaCampo.imposta(NAV_SEND_ESTERNO));

        assertThat(rate.get(0).getSendNav()).isEqualTo(NAV_SEND_ESTERNO);
        assertThat(rate.get(0).getSendImportoTotale()).isEqualTo(5.0);
    }

    @Test
    @DisplayName("impostaNotificaSendPendenza valida il NAV, e se lo stato SEND cambia toglie la quota")
    void impostaNotificaSendPendenzaValidaEInvalidaLaQuota() {
        PosizioneDebitoria salvata = pianoConQuotaSend();
        Pendenza prima = salvata.getOpzioniPagamento().get(0).getPendenze().get(0);

        service.impostaNotificaSendPendenza(prima, true, prima.getSendNav());
        assertThat(prima.getSendImportoTotale()).isEqualTo(5.0);

        service.impostaNotificaSendPendenza(prima, true, NAV_SEND_ESTERNO);
        assertThat(prima.getSendNav()).isEqualTo(NAV_SEND_ESTERNO);
        assertThat(prima.getSendImportoTotale()).isNull();

        assertThatThrownBy(() -> service.impostaNotificaSendPendenza(prima, true, "12"))
                .isInstanceOf(ValidazioneNonSuperataException.class);

        service.impostaNotificaSendPendenza(prima, false, NAV_SEND_ESTERNO);
        assertThat(prima.isSendAbilitato()).isFalse();
        assertThat(prima.getSendNav()).isNull();
    }

    @Test
    @DisplayName("impostaNotificaSendPendenza rifiuta di abilitare la notifica su una pendenza che non e' la prima dell'opzione")
    void impostaNotificaSendPendenzaRifiutaUnaPendenzaNonPrima() {
        PosizioneDebitoria salvata = pianoConQuotaSend();
        Pendenza seconda = salvata.getOpzioniPagamento().get(0).getPendenze().get(1);

        assertThatThrownBy(() -> service.impostaNotificaSendPendenza(seconda, true, null))
                .isInstanceOf(ValidazioneNonSuperataException.class)
                .hasMessageContaining("prima pendenza");

        service.impostaNotificaSendPendenza(seconda, false, null);
        assertThat(seconda.isSendAbilitato()).isFalse();
    }

    @Test
    @DisplayName("aggiornaNotificaSend rifiuta se una pendenza dell'opzione e' stata pagata")
    void aggiornaNotificaSendRifiutaSeUnaPendenzaEPagata() {
        PosizioneDebitoria salvata = pianoConQuotaSend();
        salvata.getOpzioniPagamento().get(0).getPendenze().get(1).setStato(StatoPendenza.ESEGUITO);

        assertThatThrownBy(() -> aggiornaNotificaSend(salvata, ModificaCampo.imposta(false), ModificaCampo.invariato()))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class);
    }

    @Test
    @DisplayName("aggiornaNotificaSend rifiuta un sendNav senza notifica abilitata o non valido")
    void aggiornaNotificaSendRifiutaSendNavNonValido() {
        PosizioneDebitoria salvata = pianoConQuotaSend();

        assertThatThrownBy(() -> aggiornaNotificaSend(salvata, ModificaCampo.imposta(false),
                ModificaCampo.imposta(NAV_SEND_ESTERNO))).isInstanceOf(ValidazioneNonSuperataException.class);
        assertThatThrownBy(() -> aggiornaNotificaSend(salvata, ModificaCampo.invariato(),
                ModificaCampo.imposta("1234"))).isInstanceOf(ValidazioneNonSuperataException.class);
        assertThatThrownBy(() -> aggiornaNotificaSend(salvata, ModificaCampo.invariato(),
                ModificaCampo.imposta(salvata.getOpzioniPagamento().get(0).getPendenze().get(0).getNumeroAvviso())))
                .isInstanceOf(ValidazioneNonSuperataException.class);
    }

    @Test
    @DisplayName("aggiungiPendenza non porta la notifica SEND sulla nuova pendenza, in nessuna tipologia di opzione")
    void aggiungiPendenzaNonEreditaLaNotificaSend() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        OpzionePagamento piano = opzioneConPendenza(posizione, TipologiaOpzionePagamento.PIANO_RATEALE, "2");
        posizione.getOpzioniPagamento().get(0).impostaNotificaSend(true, NAV_SEND_ESTERNO);
        piano.impostaNotificaSend(true, null);
        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));
        String a2a = codApplicazioneDi(salvata);
        String id = service.idPosizioneDebitoriaPubblica(salvata);
        OpzionePagamento unica = salvata.getOpzioniPagamento().get(0);
        OpzionePagamento rateale = salvata.getOpzioniPagamento().get(1);

        Pendenza nellaUnica = service.aggiungiPendenza(a2a, id, unica.getIdOpzionePagamento(),
                DatiPendenza.da(nuovaPendenzaStandalone(salvata.getIdApplicazione(), "rata-3")));
        Pendenza nelPiano = service.aggiungiPendenza(a2a, id, rateale.getIdOpzionePagamento(),
                DatiPendenza.da(nuovaPendenzaStandalone(salvata.getIdApplicazione(), "seconda")));

        assertThat(nellaUnica.isSendAbilitato()).isFalse();
        assertThat(nellaUnica.getSendNav()).isNull();
        assertThat(nelPiano.isSendAbilitato()).isFalse();
        assertThat(unica.isSendAbilitato()).isTrue();
        assertThat(unica.getSendNav()).isEqualTo(NAV_SEND_ESTERNO);
    }

    @Test
    @DisplayName("crea rifiuta una data di pubblicazione oltre i giorni massimi dalla data corrente")
    void creaRifiutaDataPubblicazioneOltreIlLimite() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        posizione.setDataPubblicazione(LocalDate.now().plusDays(8));

        assertThatThrownBy(() -> service.crea(DatiPosizioneDebitoria.da(posizione)))
                .isInstanceOf(ValidazioneNonSuperataException.class)
                .hasMessageContaining("7 giorni")
                .satisfies(caso(CasoRifiuto.DATA_PUBBLICAZIONE_OLTRE_LIMITE));
    }

    @Test
    @DisplayName("crea accetta una data di pubblicazione al limite dei giorni massimi")
    void creaAccettaDataPubblicazioneAlLimite() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        posizione.setDataPubblicazione(LocalDate.now().plusDays(7));

        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));

        assertThat(service.isPubblicata(salvata)).isFalse();
    }

    @Test
    @DisplayName("crea rifiuta una data di pubblicazione non antecedente alla scadenza di una pendenza")
    void creaRifiutaDataPubblicazioneNonAntecedenteAllaScadenza() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.PIANO_RATEALE);
        opzioneConPendenza(posizione.getOpzioniPagamento().get(0), "2");
        posizione.setDataPubblicazione(LocalDate.now().plusDays(3));
        List<Pendenza> rate = posizione.getOpzioniPagamento().get(0).getPendenze();
        rate.get(0).setDataScadenza(OffsetDateTime.now().plusDays(3));
        rate.get(1).setDataScadenza(OffsetDateTime.now().plusDays(60));

        assertThatThrownBy(() -> service.crea(DatiPosizioneDebitoria.da(posizione)))
                .isInstanceOf(ValidazioneNonSuperataException.class)
                .hasMessageContaining("antecedente alla scadenza")
                .satisfies(caso(CasoRifiuto.DATA_PUBBLICAZIONE_NON_ANTECEDENTE_SCADENZA));
    }

    @Test
    @DisplayName("la scadenza dell'opzione vincola le pendenze senza scadenza dell'avviso, e le pendenze senza scadenza non vincolano")
    void scadenzaDellOpzioneVincolaLaDataDiPubblicazione() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        posizione.setDataPubblicazione(LocalDate.now().plusDays(3));
        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));
        assertThat(salvata.getDataPubblicazione()).isNotNull();

        PosizioneDebitoria conScadenzaOpzione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        conScadenzaOpzione.setDataPubblicazione(LocalDate.now().plusDays(3));
        conScadenzaOpzione.getOpzioniPagamento().get(0).setDataScadenza(LocalDate.now().plusDays(3));
        assertThatThrownBy(() -> service.crea(DatiPosizioneDebitoria.da(conScadenzaOpzione)))
                .isInstanceOf(ValidazioneNonSuperataException.class);
    }

    @Test
    @DisplayName("la data di pubblicazione e' controllata anche contro la scadenza dell'opzione quando la pendenza ha una scadenza propria piu' lontana")
    void scadenzaDellOpzioneVincolaAncheConScadenzaDellaPendenza() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        posizione.setDataPubblicazione(LocalDate.now().plusDays(3));
        OpzionePagamento opzione = posizione.getOpzioniPagamento().get(0);
        opzione.setDataScadenza(LocalDate.now().plusDays(2));
        opzione.getPendenze().get(0).setDataScadenza(OffsetDateTime.now().plusDays(30));

        assertThatThrownBy(() -> service.crea(DatiPosizioneDebitoria.da(posizione)))
                .isInstanceOf(ValidazioneNonSuperataException.class)
                .hasMessageContaining("dell'opzione di pagamento")
                .satisfies(caso(CasoRifiuto.DATA_PUBBLICAZIONE_NON_ANTECEDENTE_SCADENZA));
    }

    @Test
    @DisplayName("la scadenza della pendenza vincola la data di pubblicazione anche con una scadenza dell'opzione piu' lontana")
    void scadenzaDellaPendenzaVincolaAncheConScadenzaDellOpzione() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        posizione.setDataPubblicazione(LocalDate.now().plusDays(3));
        OpzionePagamento opzione = posizione.getOpzioniPagamento().get(0);
        opzione.setDataScadenza(LocalDate.now().plusDays(30));
        opzione.getPendenze().get(0).setDataScadenza(OffsetDateTime.now().plusDays(2));

        assertThatThrownBy(() -> service.crea(DatiPosizioneDebitoria.da(posizione)))
                .isInstanceOf(ValidazioneNonSuperataException.class)
                .hasMessageContaining("della pendenza")
                .satisfies(caso(CasoRifiuto.DATA_PUBBLICAZIONE_NON_ANTECEDENTE_SCADENZA));
    }

    @Test
    @DisplayName("la data di pubblicazione antecedente a entrambe le scadenze e' accettata")
    void pubblicazioneAntecedenteAEntrambeLeScadenzeEAccettata() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        posizione.setDataPubblicazione(LocalDate.now().plusDays(3));
        OpzionePagamento opzione = posizione.getOpzioniPagamento().get(0);
        opzione.setDataScadenza(LocalDate.now().plusDays(20));
        opzione.getPendenze().get(0).setDataScadenza(OffsetDateTime.now().plusDays(30));

        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));

        assertThat(salvata.getDataPubblicazione()).isNotNull();
    }

    @Test
    @DisplayName("aggiungiOpzionePagamento con scadenza anteriore alla data di pubblicazione salvata e' rifiutata")
    void aggiungiOpzionePagamentoRifiutaLaScadenzaControLaDataSalvata() {
        LocalDate oggi = LocalDate.now();
        PosizioneDebitoria posizione = posizioneConDueDebitoriEOpzioniDaAggiungere(oggi);

        assertThatThrownBy(() -> service.aggiungiOpzionePagamento(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione), comandoOpzioniScadenti(oggi)))
                .isInstanceOf(ValidazioneNonSuperataException.class);
    }

    @Test
    @DisplayName("aggiungiOpzionePagamento con la data di pubblicazione valida le scadenze contro la data finale")
    void aggiungiOpzionePagamentoConDataPubblicazioneValidaLoStatoFinale() {
        LocalDate oggi = LocalDate.now();
        PosizioneDebitoria posizione = posizioneConDueDebitoriEOpzioniDaAggiungere(oggi);

        service.aggiungiOpzionePagamento(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione), comandoOpzioniScadenti(oggi),
                ModificaCampo.imposta(oggi.plusDays(1)));

        assertThat(posizione.getDataPubblicazione()).isEqualTo(oggi.plusDays(1));
        assertThat(posizione.getDataUltimaModificaAca().toLocalDate()).isEqualTo(oggi.plusDays(1));
        assertThat(posizione.getOpzioniPagamento()).flatExtracting(OpzionePagamento::getPendenze)
                .isNotEmpty()
                .allSatisfy(p -> assertThat(p.getDataUltimaModificaAca().toLocalDate()).isEqualTo(oggi.plusDays(1)));
    }

    @Test
    @DisplayName("aggiungiPendenza con una nuova data di pubblicazione riallinea la marcatura ACA di tutte le pendenze")
    void aggiungiPendenzaConDataPubblicazioneRiallineaLeMarcatureAca() {
        LocalDate oggi = LocalDate.now();
        PosizioneDebitoria da = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        da.setDataPubblicazione(oggi.plusDays(5));
        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(da));
        assertThat(salvata.getOpzioniPagamento().get(0).getPendenze().get(0).getDataUltimaModificaAca().toLocalDate())
                .isEqualTo(oggi.plusDays(5));

        service.aggiungiPendenza(codApplicazioneDi(salvata), service.idPosizioneDebitoriaPubblica(salvata),
                salvata.getOpzioniPagamento().get(0).getIdOpzionePagamento(),
                DatiPendenza.da(nuovaPendenzaStandalone(salvata.getIdApplicazione(), "rata-aca")),
                ModificaCampo.imposta(oggi.plusDays(1)));

        assertThat(salvata.getOpzioniPagamento().get(0).getPendenze()).hasSize(2)
                .allSatisfy(p -> assertThat(p.getDataUltimaModificaAca().toLocalDate()).isEqualTo(oggi.plusDays(1)));
    }

    private PosizioneDebitoria posizioneConDueDebitoriEOpzioniDaAggiungere(LocalDate oggi) {
        PosizioneDebitoria da = posizioneConDueDebitori();
        da.setDataPubblicazione(oggi.plusDays(5));
        return service.crea(DatiPosizioneDebitoria.da(da));
    }

    private java.util.List<DatiOpzionePagamentoDebitore> comandoOpzioniScadenti(LocalDate oggi) {
        OpzionePagamento perG = opzioneDaAggiungere("nuova-g", "400000000000000002");
        perG.setDataScadenza(oggi.plusDays(2));
        OpzionePagamento perM = opzioneDaAggiungere("nuova-m", "400000000000000001");
        perM.setDataScadenza(oggi.plusDays(2));
        return java.util.List.of(
                new DatiOpzionePagamentoDebitore(GIOVANNA, DatiOpzionePagamento.da(perG)),
                new DatiOpzionePagamentoDebitore(MARIO, DatiOpzionePagamento.da(perM)));
    }

    @Test
    @DisplayName("aggiornaPendenza con la data di pubblicazione valida le scadenze contro la data finale")
    void aggiornaPendenzaConDataPubblicazioneValidaLoStatoFinale() {
        LocalDate oggi = LocalDate.now();
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        posizione.setDataPubblicazione(oggi.plusDays(5));
        posizione.getOpzioniPagamento().get(0).getPendenze().get(0)
                .setDataScadenza(oggi.plusDays(6).atStartOfDay().atOffset(java.time.ZoneOffset.UTC));
        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));
        Pendenza pendenza = salvata.getOpzioniPagamento().get(0).getPendenze().get(0);
        AggiornamentoPendenza base = AggiornamentoPendenza.da(pendenza);
        AggiornamentoPendenza anticipata = new AggiornamentoPendenza(base.idPendenza(), base.idTipoPendenza(),
                base.idTipoVersamento(), base.codificaIuvTipoPendenza(), base.importo(), base.numeroAvviso(),
                base.dataValidita(), oggi.plusDays(2).atStartOfDay().atOffset(java.time.ZoneOffset.UTC),
                base.voci(), base.causale());
        String a2a = codApplicazioneDi(salvata);

        assertThatThrownBy(() -> service.aggiornaPendenza(a2a, pendenza.getIdPendenza(), anticipata))
                .isInstanceOf(ValidazioneNonSuperataException.class);

        Pendenza aggiornata = service.aggiornaPendenza(a2a, pendenza.getIdPendenza(), anticipata,
                ModificaCampo.imposta(oggi.plusDays(1)));

        assertThat(aggiornata.getOpzionePagamento().getPosizioneDebitoria().getDataPubblicazione())
                .isEqualTo(oggi.plusDays(1));
    }

    @Test
    @DisplayName("la causale si salva e si legge in chiaro, senza codifica (govpay#929)")
    void causaleInChiaro() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        posizione.getOpzioniPagamento().get(0).getPendenze().get(0).setCausaleVersamento("Rata città – € «prova»");
        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));
        Pendenza pendenza = salvata.getOpzioniPagamento().get(0).getPendenze().get(0);
        String a2a = codApplicazioneDi(salvata);
        em.flush();
        em.clear();

        Pendenza letta = service.trovaPendenzaPerIdentificativo(a2a, pendenza.getIdPendenza()).orElseThrow();
        assertThat(letta.getCausaleVersamento()).isEqualTo("Rata città – € «prova»");
        assertThat(AggiornamentoPendenza.da(letta).causale()).isEqualTo("Rata città – € «prova»");

        // Un testo che somiglia al vecchio formato "01 " + base64 resta com'e'.
        AggiornamentoPendenza base = AggiornamentoPendenza.da(letta);
        service.aggiornaPendenza(a2a, pendenza.getIdPendenza(), new AggiornamentoPendenza(base.idPendenza(),
                base.idTipoPendenza(), base.idTipoVersamento(), base.codificaIuvTipoPendenza(), base.importo(),
                base.numeroAvviso(), base.dataValidita(), base.dataScadenza(), base.voci(), "01 VEFSSSAyMDI2"));
        em.flush();
        em.clear();

        assertThat(service.trovaPendenzaPerIdentificativo(a2a, pendenza.getIdPendenza()).orElseThrow()
                .getCausaleVersamento()).isEqualTo("01 VEFSSSAyMDI2");
    }

    @Test
    @DisplayName("aggiorna rifiuta una data di pubblicazione futura su una posizione gia' pubblicata")
    void aggiornaRifiutaDataFuturaSuPosizionePubblicata() {
        PosizioneDebitoria salvata = service.crea(
                DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));

        assertThatThrownBy(() -> service.aggiorna(codApplicazioneDi(salvata),
                service.idPosizioneDebitoriaPubblica(salvata), new AggiornamentoPosizioneDebitoria(
                        ModificaCampo.invariato(), ModificaCampo.imposta(LocalDate.now().plusDays(2)))))
                .isInstanceOf(ValidazioneNonSuperataException.class)
                .hasMessageContaining("gia' pubblicata")
                .satisfies(caso(CasoRifiuto.DATA_PUBBLICAZIONE_FUTURA_SU_PUBBLICATA));
    }

    @Test
    @DisplayName("aggiorna sposta la data di una posizione non ancora pubblicata e la marca per ACA alla nuova data")
    void aggiornaSpostaLaDataEMarcaAcaAllaNuovaData() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        posizione.setDataPubblicazione(LocalDate.now().plusDays(2));
        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));
        LocalDate nuova = LocalDate.now().plusDays(5);

        service.aggiorna(codApplicazioneDi(salvata), service.idPosizioneDebitoriaPubblica(salvata),
                new AggiornamentoPosizioneDebitoria(ModificaCampo.invariato(), ModificaCampo.imposta(nuova)));

        assertThat(salvata.getDataPubblicazione()).isEqualTo(nuova);
        assertThat(salvata.getDataUltimaModificaAca().toLocalDate()).isEqualTo(nuova);
        assertThat(salvata.getOpzioniPagamento().get(0).getPendenze().get(0).getDataUltimaModificaAca().toLocalDate())
                .isEqualTo(nuova);
    }

    @Test
    @DisplayName("crea marca per ACA all'inizio del giorno di pubblicazione, e a adesso senza data di pubblicazione")
    void creaMarcaAcaAllaDataDiPubblicazione() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        LocalDate pubblicazione = LocalDate.now().plusDays(2);
        posizione.setDataPubblicazione(pubblicazione);
        PosizioneDebitoria futura = service.crea(DatiPosizioneDebitoria.da(posizione));

        assertThat(futura.getDataUltimaModificaAca().toLocalDate()).isEqualTo(pubblicazione);
        assertThat(futura.getDataUltimaModificaAca().toLocalTime()).isEqualTo(java.time.LocalTime.MIDNIGHT);
    }

    @Test
    @DisplayName("crea senza data di pubblicazione marca per ACA a adesso")
    void creaSenzaDataDiPubblicazioneMarcaAcaAdesso() {
        PosizioneDebitoria immediata = service.crea(
                DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));

        assertThat(immediata.getDataUltimaModificaAca().toLocalDate()).isEqualTo(LocalDate.now());
    }

    @Test
    @DisplayName("registraEsitoPendenza non richiama di nuovo la cascata se l'opzione e' gia' ATTIVATA")
    void registraEsitoPendenzaNonRipeteLaCascataSeGiaAttivata() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.PIANO_RATEALE);
        opzioneConPendenza(posizione.getOpzioniPagamento().get(0), "2");
        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));
        String idA2A = codApplicazioneDi(salvata);
        service.registraEsitoPendenza(idA2A, "pendenza-1", StatoPendenza.ESEGUITO);
        em.flush();
        // Simula: l'ultima marcatura ACA e' gia' stata sincronizzata (colonne azzerate), cosi'
        // l'asserzione sotto dimostra che il secondo esito la ripopola davvero (bug riprodotto
        // in revisione: senza marcaModificaAca esplicito su questo ramo, restava nulla).
        azzeraMarcatureAca(salvata);
        em.flush();

        Pendenza risultato = service.registraEsitoPendenza(idA2A, "pendenza-2", StatoPendenza.ESEGUITO);

        assertThat(risultato.getStato()).isEqualTo(StatoPendenza.ESEGUITO);
        assertThat(risultato.getDataUltimaModificaAca()).isNotNull();
        assertThat(salvata.getOpzioniPagamento().get(0).getStato()).isEqualTo(StatoOpzionePagamento.ATTIVATA);
        assertThat(salvata.getDataUltimaModificaAca()).isNotNull();
    }

    /**
     * Bug riprodotto in revisione: senza questo controllo, {@code registraEsitoPendenza(...,
     * NON_ESEGUITO)} su una pendenza gia' ESEGUITO lasciava l'opzione incoerentemente
     * ATTIVATA con la pendenza "appena pagata" tornata NON_ESEGUITO — un disallineamento
     * silenzioso.
     */
    @Test
    @DisplayName("registraEsitoPendenza rifiuta NON_ESEGUITO: non e' un esito di pagamento")
    void registraEsitoPendenzaRifiutaNonEseguito() {
        String idA2A = codApplicazioneDi(service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA))));

        assertThatThrownBy(() -> service.registraEsitoPendenza(idA2A, "pendenza-1", StatoPendenza.NON_ESEGUITO))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class);
    }

    /**
     * Bug riprodotto in revisione: senza questo controllo, {@code registraEsitoPendenza(...,
     * ANNULLATO)} reintroduceva l'annullamento indipendente della singola pendenza da una
     * porta laterale — esattamente il percorso che la v3 ha deliberatamente eliminato in
     * favore del solo annullamento a livello di opzione.
     */
    @Test
    @DisplayName("registraEsitoPendenza rifiuta ANNULLATO: non e' un esito di pagamento")
    void registraEsitoPendenzaRifiutaAnnullato() {
        String idA2A = codApplicazioneDi(service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA))));

        assertThatThrownBy(() -> service.registraEsitoPendenza(idA2A, "pendenza-1", StatoPendenza.ANNULLATO))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class);
    }

    @Test
    @DisplayName("registraEsitoPendenza rifiuta un nuovoStato nullo")
    void registraEsitoPendenzaRifiutaStatoNullo() {
        String idA2A = codApplicazioneDi(service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA))));

        assertThatThrownBy(() -> service.registraEsitoPendenza(idA2A, "pendenza-1", null))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class);
    }

    @Test
    @DisplayName("registraEsitoPendenza rifiuta se l'opzione della pendenza e' ANNULLATA")
    void registraEsitoPendenzaRifiutaSeOpzioneAnnullata() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        String idA2A = codApplicazioneDi(posizione);
        service.annulla(idA2A, service.idPosizioneDebitoriaPubblica(posizione),
                posizione.getOpzioniPagamento().get(0).getIdOpzionePagamento());

        assertThatThrownBy(() -> service.registraEsitoPendenza(idA2A, "pendenza-1", StatoPendenza.ESEGUITO))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class);
    }

    @Test
    @DisplayName("registraEsitoPendenza solleva RisorsaNonTrovataException per una pendenza inesistente")
    void registraEsitoPendenzaRisorsaInesistente() {
        assertThatThrownBy(() -> service.registraEsitoPendenza("A2A-INESISTENTE", "pendenza-inesistente",
                StatoPendenza.ESEGUITO))
                .isInstanceOf(RisorsaNonTrovataException.class);
    }

    @Test
    @DisplayName("aggiorna applica la mutazione, rivalida e marca ACA su posizione e pendenze")
    void aggiornaApplicaMutazioneEMarcaAca() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        em.flush();
        azzeraMarcatureAca(posizione);
        em.flush();
        em.clear();

        PosizioneDebitoria aggiornata = service.aggiorna(codApplicazioneDi(posizione), service.idPosizioneDebitoriaPubblica(posizione),
                new AggiornamentoPosizioneDebitoria(ModificaCampo.imposta("nuova descrizione"), ModificaCampo.invariato()));

        assertThat(aggiornata.getDescrizione()).isEqualTo("nuova descrizione");
        assertThat(aggiornata.getDataUltimoAggiornamento()).isNotNull();
        assertThat(aggiornata.getDataUltimaModificaAca()).isNotNull();
        assertThat(aggiornata.getOpzioniPagamento().get(0).getPendenze().get(0).getDataUltimaModificaAca())
                .isNotNull();
    }

    @Test
    @DisplayName("aggiorna solleva RisorsaNonTrovataException per una posizione inesistente")
    void aggiornaRisorsaInesistente() {
        assertThatThrownBy(() -> service.aggiorna("A2A-INESISTENTE", "pos-inesistente", AggiornamentoPosizioneDebitoria.nessunaModifica())).isInstanceOf(RisorsaNonTrovataException.class);
    }

    @Test
    @DisplayName("aggiorna non tocca i debitori e le loro opzioni")
    void aggiornaNonTocaDebitori() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        Long idPdDebitore = posizione.getPdDebitori().get(0).getId();
        Long idDebitore = posizione.getPdDebitori().get(0).getDebitore().getId();
        em.flush();
        em.clear();

        service.aggiorna(codApplicazioneDi(posizione), service.idPosizioneDebitoriaPubblica(posizione),
                new AggiornamentoPosizioneDebitoria(ModificaCampo.imposta("nuova descrizione"), ModificaCampo.invariato()));
        em.flush();
        em.clear();

        PosizioneDebitoria riletta = em.find(PosizioneDebitoria.class, posizione.getId());
        assertThat(riletta.getPdDebitori()).hasSize(1);
        assertThat(riletta.getPdDebitori().get(0).getId()).isEqualTo(idPdDebitore);
        assertThat(riletta.getPdDebitori().get(0).getDebitore().getId()).isEqualTo(idDebitore);
        assertThat(riletta.getOpzioniPagamento()).hasSize(1);
    }

    @Test
    @DisplayName("aggiungiOpzionePagamento aggiunge una nuova opzione all'aggregato esistente, "
            + "assegna id/stato/timestamp/ACA solo alla nuova opzione")
    void aggiungiOpzionePagamentoAggiungeENonToccaLeEsistenti() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        em.flush();
        azzeraMarcatureAca(posizione);
        em.flush();
        em.clear();

        OpzionePagamento nuova = service.aggiungiOpzionePagamento(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione),
                perMario(nuovaOpzioneStandalone(1L, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "nuova"))).get(0);

        assertThat(nuova.getIdOpzionePagamento()).isNotNull();
        assertThat(nuova.getStato()).isEqualTo(StatoOpzionePagamento.DISPONIBILE);
        assertThat(nuova.getDataCreazione()).isNotNull();
        assertThat(nuova.getPendenze().get(0).getDataUltimaModificaAca()).isNotNull();
        assertThat(nuova.getPendenze().get(0).getIdDominio()).isEqualTo(posizione.getIdDominio());

        PosizioneDebitoria riletta = em.find(PosizioneDebitoria.class, posizione.getId());
        assertThat(riletta.getOpzioniPagamento()).hasSize(2);
        assertThat(riletta.getDataUltimaModificaAca()).isNotNull();
        // La marcatura ACA azzerata sopra sulla pendenza GIA' esistente non viene ritoccata
        // dall'aggiunta di una nuova opzione (solo quella nuova ne ha bisogno).
        Pendenza pendenzaEsistente = riletta.getOpzioniPagamento().stream()
                .filter(o -> !o.getIdOpzionePagamento().equals(nuova.getIdOpzionePagamento()))
                .findFirst().orElseThrow()
                .getPendenze().get(0);
        assertThat(pendenzaEsistente.getDataUltimaModificaAca()).isNull();
    }

    @Test
    @DisplayName("aggiungiOpzionePagamento assegna numeroRata/indice alla nuova opzione in base "
            + "all'ordine delle sue liste, senza toccare quelli delle opzioni esistenti")
    void aggiungiOpzionePagamentoAssegnaIndici() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));

        OpzionePagamento nuova = service.aggiungiOpzionePagamento(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione),
                perMario(nuovaOpzioneStandalone(1L, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "nuova"))).get(0);

        assertThat(nuova.getPendenze().get(0).getNumeroRata()).isEqualTo(1);
        assertThat(nuova.getPendenze().get(0).getVoci().get(0).getIndice()).isEqualTo(1);
        assertThat(posizione.getOpzioniPagamento().get(0).getPendenze().get(0).getNumeroRata()).isEqualTo(1);
    }

    @Test
    @DisplayName("aggiungiOpzionePagamento solleva RisorsaNonTrovataException per una posizione inesistente")
    void aggiungiOpzionePagamentoRisorsaInesistente() {
        assertThatThrownBy(() -> service.aggiungiOpzionePagamento("A2A-INESISTENTE", "pos-inesistente",
                perMario(nuovaOpzioneStandalone(1L, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "x"))))
                .isInstanceOf(RisorsaNonTrovataException.class);
    }

    @Test
    @DisplayName("aggiungiOpzionePagamento rivalida l'intero aggregato: rifiuta un numeroAvviso "
            + "duplicato tra la nuova opzione e una gia' esistente")
    void aggiungiOpzionePagamentoRifiutaNumeroAvvisoDuplicato() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        String numeroAvvisoEsistente = posizione.getOpzioniPagamento().get(0).getPendenze().get(0)
                .getNumeroAvviso();

        assertThatThrownBy(() -> service.aggiungiOpzionePagamento(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione),
                perMario(((java.util.function.Supplier<OpzionePagamento>) () -> {
                    OpzionePagamento opzione = nuovaOpzioneStandalone(1L,
                            TipologiaOpzionePagamento.SOLUZIONE_UNICA, "duplicata");
                    opzione.getPendenze().get(0).setNumeroAvviso(numeroAvvisoEsistente);
                    opzione.getPendenze().get(0).setIuv(numeroAvvisoEsistente);
                    return opzione;
                }).get())))
                .isInstanceOf(ValidazioneNonSuperataException.class)
                .hasMessageContaining("numeroAvviso")
                .satisfies(caso(CasoRifiuto.NUMERO_AVVISO_GIA_USATO));
    }

    @Test
    @DisplayName("aggiungiOpzionePagamento rifiuta se la posizione ha gia' un'opzione ATTIVATA "
            + "(pagamento gia' eseguito): un'alternativa aggiunta dopo non sarebbe mai passata "
            + "per l'annullamento automatico")
    void aggiungiOpzionePagamentoRifiutaSeEsisteGiaUnaOpzioneAttivata() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        service.registraEsitoPendenza(codApplicazioneDi(posizione), "pendenza-1", StatoPendenza.ESEGUITO);

        assertThatThrownBy(() -> service.aggiungiOpzionePagamento(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione),
                perMario(nuovaOpzioneStandalone(1L, TipologiaOpzionePagamento.SOLUZIONE_UNICA,
                        "dopo-attivazione"))))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class)
                .hasMessageContaining("ATTIVATA");
    }

    @Test
    @DisplayName("aggiungiOpzionePagamento rifiuta con RisorsaGiaEsistenteException (non 500) un "
            + "idPendenza gia' usato da un'altra pendenza della stessa applicazione, anche di "
            + "un'altra posizione")
    void aggiungiOpzionePagamentoRifiutaIdPendenzaGiaUsatoDaAltraPosizione() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        String idPendenzaEsistente = posizione.getOpzioniPagamento().get(0).getPendenze().get(0).getIdPendenza();

        assertThatThrownBy(() -> service.aggiungiOpzionePagamento(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione),
                perMario(((java.util.function.Supplier<OpzionePagamento>) () -> {
                    OpzionePagamento opzione = nuovaOpzioneStandalone(1L,
                            TipologiaOpzionePagamento.SOLUZIONE_UNICA, "id-duplicato");
                    opzione.getPendenze().get(0).setIdPendenza(idPendenzaEsistente);
                    return opzione;
                }).get())))
                .isInstanceOf(RisorsaGiaEsistenteException.class)
                .hasMessageContaining(idPendenzaEsistente);
    }

    @Test
    @DisplayName("aggiungiPendenza aggiunge una pendenza a un'opzione SOLUZIONE_UNICA esistente, "
            + "con numeroRata successivo a quello della pendenza gia' presente")
    void aggiungiPendenzaAggiungeAOpzioneSoluzioneUnicaEsistente() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        UUID idOpzione = posizione.getOpzioniPagamento().get(0).getIdOpzionePagamento();
        em.flush();
        em.clear();

        Pendenza aggiunta = service.aggiungiPendenza(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione), idOpzione,
                DatiPendenza.da(nuovaPendenzaStandalone(1L, "aggiunta")));

        assertThat(aggiunta.getNumeroRata()).isEqualTo(2);
        assertThat(aggiunta.getIdDominio()).isEqualTo(posizione.getIdDominio());
        assertThat(aggiunta.getVoci().get(0).getIndice()).isEqualTo(1);

        OpzionePagamento opzioneRiletta = em.find(OpzionePagamento.class,
                posizione.getOpzioniPagamento().get(0).getId());
        assertThat(opzioneRiletta.getPendenze()).hasSize(2);
    }

    @Test
    @DisplayName("aggiungiPendenza funziona anche su PIANO_RATEALE (non solo SOLUZIONE_UNICA): "
            + "nessuna delle due tipologie ha un limite massimo di pendenze")
    void aggiungiPendenzaAggiungeAOpzionePianoRatealeEsistente() {
        // Due pendenze fin dalla creazione, per uno scenario di piano rateale realistico
        // (il minimo di 2 e' comunque solo nel contratto REST v3, non in questa libreria —
        // vedi cardinalitaPendenzeMinima).
        PosizioneDebitoria posizioneDaCreare = posizioneConUnaOpzione(TipologiaOpzionePagamento.PIANO_RATEALE);
        opzioneConPendenza(posizioneDaCreare.getOpzioniPagamento().get(0), "2");
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneDaCreare));
        UUID idOpzione = posizione.getOpzioniPagamento().get(0).getIdOpzionePagamento();

        Pendenza aggiunta = service.aggiungiPendenza(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione), idOpzione,
                DatiPendenza.da(nuovaPendenzaStandalone(1L, "rata-3")));

        assertThat(aggiunta.getNumeroRata()).isEqualTo(3);
    }

    @Test
    @DisplayName("aggiungiPendenza rifiuta con ValidazioneNonSuperataException (la cardinalita' massima "
            + "e' verificata dal validatore di libreria, non da un controllo duplicato qui) l'aggiunta "
            + "a un'opzione SOLUZIONE_UNICA_ENTRO che ne ammette al massimo una")
    void aggiungiPendenzaRifiutaSeSuperaLaCardinalitaMassima() {
        PosizioneDebitoria posizioneDaCreare = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA_ENTRO);
        posizioneDaCreare.getOpzioniPagamento().get(0).setGiorni(30);
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneDaCreare));
        UUID idOpzione = posizione.getOpzioniPagamento().get(0).getIdOpzionePagamento();

        assertThatThrownBy(() -> service.aggiungiPendenza(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione), idOpzione,
                DatiPendenza.da(nuovaPendenzaStandalone(1L, "seconda"))))
                .isInstanceOf(ValidazioneNonSuperataException.class)
                .hasMessageContaining("al massimo");
    }

    @Test
    @DisplayName("aggiungiPendenza rifiuta se l'opzione non e' DISPONIBILE (es. ANNULLATA)")
    void aggiungiPendenzaRifiutaSeOpzioneNonDisponibile() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        UUID idOpzione = posizione.getOpzioniPagamento().get(0).getIdOpzionePagamento();
        service.annulla(codApplicazioneDi(posizione), service.idPosizioneDebitoriaPubblica(posizione), idOpzione);

        assertThatThrownBy(() -> service.aggiungiPendenza(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione), idOpzione,
                DatiPendenza.da(nuovaPendenzaStandalone(1L, "su-annullata"))))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class)
                .hasMessageContaining("DISPONIBILE");
    }

    @Test
    @DisplayName("aggiungiPendenza solleva RisorsaNonTrovataException per un'opzione inesistente")
    void aggiungiPendenzaRisorsaInesistente() {
        assertThatThrownBy(() -> service.aggiungiPendenza("A2A-INESISTENTE", "pos-inesistente", UUID.randomUUID(),
                DatiPendenza.da(nuovaPendenzaStandalone(1L, "x"))))
                .isInstanceOf(RisorsaNonTrovataException.class);
    }

    @Test
    @DisplayName("aggiungiPendenza solleva RisorsaNonTrovataException se l'opzione esiste ma appartiene "
            + "a un'altra posizione/applicazione (nessuna rivelazione dell'appartenenza reale)")
    void aggiungiPendenzaRisorsaInesistenteSeOpzioneDiAltraPosizione() {
        PosizioneDebitoria posizioneA = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));

        // Non posizioneConUnaOpzione per posizioneB: usa sempre suffisso pendenza/voce "1" fisso,
        // che qui collide (stesso idDominio=DOMINIO_1) con la pendenza-1/numeroAvviso di posizioneA.
        PosizioneDebitoria posizioneBDaCreare = new PosizioneDebitoria();
        String suffissoB = UUID.randomUUID().toString().substring(0, 8);
        posizioneBDaCreare.setIdApplicazione(idApplicazionePer("A2A-" + suffissoB));
        posizioneBDaCreare.setCodDocumento("pos-" + suffissoB);
        posizioneBDaCreare.setIdDominio(idDominioPer(DOMINIO_1));
        posizioneBDaCreare.setDescrizione("test");
        posizioneBDaCreare.addPdDebitore(pdDiProva());
        opzioneConPendenza(posizioneBDaCreare, TipologiaOpzionePagamento.SOLUZIONE_UNICA, suffissoB);
        PosizioneDebitoria posizioneB = service.crea(DatiPosizioneDebitoria.da(posizioneBDaCreare));
        UUID idOpzioneDiB = posizioneB.getOpzioniPagamento().get(0).getIdOpzionePagamento();

        assertThatThrownBy(() -> service.aggiungiPendenza(codApplicazioneDi(posizioneA),
                service.idPosizioneDebitoriaPubblica(posizioneA), idOpzioneDiB,
                DatiPendenza.da(nuovaPendenzaStandalone(1L, "cross"))))
                .isInstanceOf(RisorsaNonTrovataException.class);
    }

    @Test
    @DisplayName("crea rifiuta con RisorsaGiaEsistenteException (non 500) un idPendenza gia' "
            + "usato da un'altra posizione della stessa applicazione")
    void creaRifiutaIdPendenzaGiaUsatoDaAltraPosizione() {
        PosizioneDebitoria prima = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        String idPendenzaEsistente = prima.getOpzioniPagamento().get(0).getPendenze().get(0).getIdPendenza();

        PosizioneDebitoria seconda = new PosizioneDebitoria();
        seconda.setIdApplicazione(prima.getIdApplicazione());
        seconda.setCodDocumento("pos-id-pendenza-duplicato");
        seconda.setIdDominio(idDominioPer(DOMINIO_1));
        seconda.setDescrizione("test");
        seconda.addPdDebitore(pdDiProva());
        OpzionePagamento opzione = opzioneConPendenza(seconda, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "altra");
        opzione.getPendenze().get(0).setIdPendenza(idPendenzaEsistente);

        assertThatThrownBy(() -> service.crea(DatiPosizioneDebitoria.da(seconda)))
                .isInstanceOf(RisorsaGiaEsistenteException.class)
                .hasMessageContaining("idPendenza");
    }

    /**
     * Opzione autonoma, NON ancora collegata a nessuna posizione (a differenza di
     * {@link #opzioneConPendenza(PosizioneDebitoria, TipologiaOpzionePagamento, String)}): il
     * chiamante di {@code aggiungiOpzionePagamento} costruisce l'opzione dentro la funzione
     * passata al servizio, prima che sia collegata all'aggregato reale.
     */
    private OpzionePagamento nuovaOpzioneStandalone(Long idApplicazione, TipologiaOpzionePagamento tipologia,
            String suffisso) {
        OpzionePagamento opzione = new OpzionePagamento();
        opzione.setTipologia(tipologia);

        Pendenza pendenza = new Pendenza();
        pendenza.setIdApplicazione(idApplicazione);
        pendenza.setIdPendenza("pendenza-" + suffisso);
        pendenza.setIdTipoPendenza(1L);
        pendenza.setIdTipoVersamento(1L);
        pendenza.setImporto(10.00);
        String cifraUnica = String.valueOf((Math.abs(suffisso.hashCode()) % 9) + 1);
        pendenza.setNumeroAvviso("4000000000000000" + cifraUnica);
        pendenza.setIuv("4000000000000000" + cifraUnica);
        pendenza.setSrcIuv(pendenza.getIuv());
        pendenza.setDebitoreIdentificativo("RSSMRA80A01H501U");
        pendenza.setDebitoreAnagrafica("Mario Rossi");
        pendenza.setSrcDebitoreIdentificativo("RSSMRA80A01H501U");
        pendenza.setStato(StatoPendenza.NON_ESEGUITO);
        opzione.addPendenza(pendenza);

        VocePendenza voce = new VocePendenza();
        voce.setIdVocePendenza("voce-" + suffisso);
        voce.setImporto(10.00);
        voce.setDescrizione("test");
        voce.setStato(StatoVocePendenza.NON_ESEGUITO);
        voce.setIdTributo(42L);
        pendenza.addVocePendenza(voce);

        return opzione;
    }

    /** Come {@link #nuovaOpzioneStandalone}, ma solo la pendenza (per {@code aggiungiPendenza}). */
    private Pendenza nuovaPendenzaStandalone(Long idApplicazione, String suffisso) {
        Pendenza pendenza = new Pendenza();
        pendenza.setIdApplicazione(idApplicazione);
        pendenza.setIdPendenza("pendenza-" + suffisso);
        pendenza.setIdTipoPendenza(1L);
        pendenza.setIdTipoVersamento(1L);
        pendenza.setImporto(10.00);
        String cifraUnica = String.valueOf((Math.abs(suffisso.hashCode()) % 9) + 1);
        pendenza.setNumeroAvviso("5000000000000000" + cifraUnica);
        pendenza.setIuv("5000000000000000" + cifraUnica);
        pendenza.setSrcIuv(pendenza.getIuv());
        pendenza.setDebitoreIdentificativo("RSSMRA80A01H501U");
        pendenza.setDebitoreAnagrafica("Mario Rossi");
        pendenza.setSrcDebitoreIdentificativo("RSSMRA80A01H501U");
        pendenza.setStato(StatoPendenza.NON_ESEGUITO);

        VocePendenza voce = new VocePendenza();
        voce.setIdVocePendenza("voce-" + suffisso);
        voce.setImporto(10.00);
        voce.setDescrizione("test");
        voce.setStato(StatoVocePendenza.NON_ESEGUITO);
        voce.setIdTributo(42L);
        pendenza.addVocePendenza(voce);

        return pendenza;
    }

    private String codApplicazioneDi(PosizioneDebitoria posizione) {
        return applicazioni.entrySet().stream()
                .filter(e -> e.getValue().equals(posizione.getIdApplicazione()))
                .map(Map.Entry::getKey)
                .findFirst().orElseThrow();
    }

    @Test
    @DisplayName("cercaPerDebitore trova tutte le posizioni dello stesso gestionale con quel soggetto, "
            + "non solo quelle in cui e' il primo debitore")
    void cercaPerDebitoreTrovaLePosizioniConQuelSoggetto() {
        PosizioneDebitoria posizioneA = new PosizioneDebitoria();
        posizioneA.setIdApplicazione(idApplicazionePer("A2A-CERCA-DEBITORE"));
        posizioneA.setCodDocumento("pos-cerca-1");
        posizioneA.setIdDominio(idDominioPer(DOMINIO_1));
        posizioneA.setDescrizione("test");
        PdDebitore primoDiverso = pdDiProva2();
        PdDebitore cercato = pdDiProva();
        posizioneA.addPdDebitore(primoDiverso); // primo debitore diverso
        posizioneA.addPdDebitore(cercato); // debitore cercato, non il primo
        opzioneConPendenza(primoDiverso, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "1");
        opzioneConPendenza(cercato, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "4");
        service.crea(DatiPosizioneDebitoria.da(posizioneA));

        PosizioneDebitoria posizioneB = new PosizioneDebitoria();
        posizioneB.setIdApplicazione(idApplicazionePer("A2A-CERCA-DEBITORE"));
        posizioneB.setCodDocumento("pos-cerca-2");
        posizioneB.setIdDominio(idDominioPer(DOMINIO_1));
        posizioneB.setDescrizione("test");
        posizioneB.addPdDebitore(pdDiProva());
        opzioneConPendenza(posizioneB, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "2");
        service.crea(DatiPosizioneDebitoria.da(posizioneB));

        PosizioneDebitoria posizioneAltroDebitore = new PosizioneDebitoria();
        posizioneAltroDebitore.setIdApplicazione(idApplicazionePer("A2A-CERCA-DEBITORE"));
        posizioneAltroDebitore.setCodDocumento("pos-cerca-3");
        posizioneAltroDebitore.setIdDominio(idDominioPer(DOMINIO_1));
        posizioneAltroDebitore.setDescrizione("test");
        posizioneAltroDebitore.addPdDebitore(pdDiProva2());
        opzioneConPendenza(posizioneAltroDebitore, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "3");
        service.crea(DatiPosizioneDebitoria.da(posizioneAltroDebitore));

        PaginaRisultati<PosizioneDebitoria> risultato = service.cercaPerDebitore("A2A-CERCA-DEBITORE",
                "RSSMRA80A01H501U", OffsetPageRequest.of(0, 10));

        assertThat(risultato.numeroRisultatiTotali()).isEqualTo(2);
        assertThat(risultato.risultati()).extracting(PosizioneDebitoria::getCodDocumento)
                .containsExactlyInAnyOrder("pos-cerca-1", "pos-cerca-2");
    }

    @Test
    @DisplayName("cercaPerDebitore rispetta offset e limit (scorrimento libero, non a pagine allineate)")
    void cercaPerDebitoreRispettaOffsetELimit() {
        for (int i = 1; i <= 3; i++) {
            PosizioneDebitoria posizione = new PosizioneDebitoria();
            posizione.setIdApplicazione(idApplicazionePer("A2A-PAGINAZIONE"));
            posizione.setCodDocumento("pos-pag-" + i);
            posizione.setIdDominio(idDominioPer(DOMINIO_1));
            posizione.setDescrizione("test");
            posizione.addPdDebitore(pdDiProva());
            opzioneConPendenza(posizione, TipologiaOpzionePagamento.SOLUZIONE_UNICA, String.valueOf(i));
            service.crea(DatiPosizioneDebitoria.da(posizione));
        }

        PaginaRisultati<PosizioneDebitoria> primaPagina = service.cercaPerDebitore("A2A-PAGINAZIONE",
                "RSSMRA80A01H501U", OffsetPageRequest.of(0, 2));
        PaginaRisultati<PosizioneDebitoria> secondaPagina = service.cercaPerDebitore("A2A-PAGINAZIONE",
                "RSSMRA80A01H501U", OffsetPageRequest.of(2, 2));

        assertThat(primaPagina.numeroRisultatiTotali()).isEqualTo(3);
        assertThat(primaPagina.risultati()).hasSize(2);
        assertThat(primaPagina.haAltriRisultati()).isTrue();
        assertThat(secondaPagina.risultati()).hasSize(1);
        assertThat(secondaPagina.haAltriRisultati()).isFalse();
    }

    @Test
    @DisplayName("haAltriRisultati() e' corretto anche con un offset non multiplo di limit — riproduce esattamente "
            + "il caso segnalato: 3 risultati totali, offset 1, limit 2, restituiti gli ultimi due")
    void cercaPerDebitoreHaAltriRisultatiConOffsetNonAllineato() {
        for (int i = 1; i <= 3; i++) {
            PosizioneDebitoria posizione = new PosizioneDebitoria();
            posizione.setIdApplicazione(idApplicazionePer("A2A-OFFSET-DISALLINEATO"));
            posizione.setCodDocumento("pos-off-" + i);
            posizione.setIdDominio(idDominioPer(DOMINIO_1));
            posizione.setDescrizione("test");
            posizione.addPdDebitore(pdDiProva());
            opzioneConPendenza(posizione, TipologiaOpzionePagamento.SOLUZIONE_UNICA, String.valueOf(i));
            service.crea(DatiPosizioneDebitoria.da(posizione));
        }

        PaginaRisultati<PosizioneDebitoria> pagina = service.cercaPerDebitore("A2A-OFFSET-DISALLINEATO",
                "RSSMRA80A01H501U", OffsetPageRequest.of(1, 2));

        assertThat(pagina.numeroRisultatiTotali()).isEqualTo(3);
        assertThat(pagina.risultati()).hasSize(2);
        assertThat(pagina.haAltriRisultati()).isFalse();
    }

    @Test
    @DisplayName("cercaPendenze senza idDominio trova pendenze con lo stesso numeroAvviso su domini diversi (M13)")
    void cercaPendenzeSenzaIdDominioTrovaSuDominiDiversi() {
        PosizioneDebitoria posizioneDominio1 = new PosizioneDebitoria();
        posizioneDominio1.setIdApplicazione(idApplicazionePer("A2A-CERCA-NAV"));
        posizioneDominio1.setCodDocumento("pos-nav-dominio1");
        posizioneDominio1.setIdDominio(idDominioPer(DOMINIO_1));
        posizioneDominio1.setDescrizione("test");
        posizioneDominio1.addPdDebitore(pdDiProva());
        Pendenza pendenzaDominio1 = opzioneConPendenza(posizioneDominio1, TipologiaOpzionePagamento.SOLUZIONE_UNICA,
                "nav-1").getPendenze().get(0);
        pendenzaDominio1.setNumeroAvviso("300000000000000001");
        pendenzaDominio1.setIuv("300000000000000001");
        service.crea(DatiPosizioneDebitoria.da(posizioneDominio1));

        PosizioneDebitoria posizioneDominio2 = new PosizioneDebitoria();
        posizioneDominio2.setIdApplicazione(idApplicazionePer("A2A-CERCA-NAV"));
        posizioneDominio2.setCodDocumento("pos-nav-dominio2");
        posizioneDominio2.setIdDominio(idDominioPer(DOMINIO_2));
        posizioneDominio2.setDescrizione("test");
        posizioneDominio2.addPdDebitore(pdDiProva());
        Pendenza pendenzaDominio2 = opzioneConPendenza(posizioneDominio2, TipologiaOpzionePagamento.SOLUZIONE_UNICA,
                "nav-2").getPendenze().get(0);
        pendenzaDominio2.setNumeroAvviso("300000000000000001"); // stesso NAV, dominio diverso: M13
        pendenzaDominio2.setIuv("300000000000000002");
        service.crea(DatiPosizioneDebitoria.da(posizioneDominio2));

        Long idDominio2 = idDominioPer(DOMINIO_2);
        PaginaRisultati<Pendenza> senzaFiltroDominio = service.cercaPendenze("A2A-CERCA-NAV", "300000000000000001",
                null, OffsetPageRequest.of(0, 10));
        PaginaRisultati<Pendenza> conFiltroDominio = service.cercaPendenze("A2A-CERCA-NAV", "300000000000000001",
                idDominio2, OffsetPageRequest.of(0, 10));

        assertThat(senzaFiltroDominio.numeroRisultatiTotali()).isEqualTo(2);
        assertThat(conFiltroDominio.numeroRisultatiTotali()).isEqualTo(1);
        assertThat(conFiltroDominio.risultati().get(0).getIdDominio()).isEqualTo(idDominio2);
    }

    @Test
    @DisplayName("trovaPerIdentificativo trova comunque una posizione con dataPubblicazione futura: lo YAML v3 "
            + "dice che una posizione non pubblicata resta invisibile solo per ricerca/pagamento ESTERNO "
            + "(Nodo dei Pagamenti), ma sempre visibile e gestibile per l'applicazione che l'ha creata — "
            + "decisione del lead, 2026-09-27, che corregge un filtro incondizionato introdotto il 2026-09-26: "
            + "ogni chiamante di questo metodo e' sempre l'applicazione proprietaria (mai un consumatore "
            + "realmente esterno), quindi filtrare qui era sbagliato — vedi Javadoc di "
            + "PosizioneDebitoriaRepository#findByIdApplicazioneAndIdPosizioneDebitoria")
    void trovaPerIdentificativoTrovaPosizioneAncheSeNonAncoraPubblicata() {
        PosizioneDebitoria posizione = new PosizioneDebitoria();
        posizione.setIdApplicazione(idApplicazionePer("A2A-NON-PUBBLICATA"));
        posizione.setCodDocumento("pos-non-pubblicata");
        posizione.setIdDominio(idDominioPer(DOMINIO_1));
        posizione.setDescrizione("test");
        posizione.setDataPubblicazione(LocalDate.now().plusDays(3));
        posizione.addPdDebitore(pdDiProva());
        opzioneConPendenza(posizione, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "1");
        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));

        assertThat(service.trovaPerIdentificativo("A2A-NON-PUBBLICATA", service.idPosizioneDebitoriaPubblica(salvata)))
                .isPresent();
    }

    @Test
    @DisplayName("trovaPendenzaPerIdentificativo trova la pendenza per idPendenza+idA2A")
    void trovaPendenzaPerIdentificativoTrovaLaPendenza() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        String idPendenza = posizione.getOpzioniPagamento().get(0).getPendenze().get(0).getIdPendenza();

        java.util.Optional<Pendenza> trovata = service.trovaPendenzaPerIdentificativo(codApplicazioneDi(posizione),
                idPendenza);

        assertThat(trovata).isPresent();
        assertThat(trovata.get().getIdPendenza()).isEqualTo(idPendenza);
    }

    @Test
    @DisplayName("trovaPendenzaPerIdentificativo non trova nulla per idA2A inesistente o idPendenza sbagliato")
    void trovaPendenzaPerIdentificativoNonTrovaSeIdentificativoSbagliato() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        String idPendenza = posizione.getOpzioniPagamento().get(0).getPendenze().get(0).getIdPendenza();

        assertThat(service.trovaPendenzaPerIdentificativo("A2A-INESISTENTE", idPendenza)).isEmpty();
        assertThat(service.trovaPendenzaPerIdentificativo(codApplicazioneDi(posizione), "pendenza-inesistente"))
                .isEmpty();
    }

    @Test
    @DisplayName("cercaPerDebitore trova comunque una posizione con dataPubblicazione futura — stessa "
            + "decisione del lead, 2026-09-27, vedi trovaPerIdentificativoTrovaPosizioneAncheSeNonAncoraPubblicata")
    void cercaPerDebitoreTrovaPosizioneAncheSeNonAncoraPubblicata() {
        PosizioneDebitoria nonPubblicata = new PosizioneDebitoria();
        nonPubblicata.setIdApplicazione(idApplicazionePer("A2A-CERCA-PUBBLICAZIONE"));
        nonPubblicata.setCodDocumento("pos-cp-non-pubblicata");
        nonPubblicata.setIdDominio(idDominioPer(DOMINIO_1));
        nonPubblicata.setDescrizione("test");
        nonPubblicata.setDataPubblicazione(LocalDate.now().plusDays(3));
        nonPubblicata.addPdDebitore(pdDiProva());
        opzioneConPendenza(nonPubblicata, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "1");
        service.crea(DatiPosizioneDebitoria.da(nonPubblicata));

        PaginaRisultati<PosizioneDebitoria> risultato = service.cercaPerDebitore("A2A-CERCA-PUBBLICAZIONE",
                "RSSMRA80A01H501U", OffsetPageRequest.of(0, 10));

        assertThat(risultato.numeroRisultatiTotali()).isEqualTo(1);
        assertThat(risultato.risultati()).extracting(PosizioneDebitoria::getCodDocumento)
                .containsExactly("pos-cp-non-pubblicata");
    }

    @Test
    @DisplayName("cercaPendenze trova comunque le pendenze la cui posizione non e' ancora pubblicata — stessa "
            + "decisione del lead, 2026-09-27, vedi trovaPerIdentificativoTrovaPosizioneAncheSeNonAncoraPubblicata")
    void cercaPendenzeTrovaPendenzaAncheSePosizioneNonAncoraPubblicata() {
        PosizioneDebitoria posizione = new PosizioneDebitoria();
        posizione.setIdApplicazione(idApplicazionePer("A2A-CERCA-PENDENZE-PUBBLICAZIONE"));
        posizione.setCodDocumento("pos-cpp-non-pubblicata");
        posizione.setIdDominio(idDominioPer(DOMINIO_1));
        posizione.setDescrizione("test");
        posizione.setDataPubblicazione(LocalDate.now().plusDays(3));
        posizione.addPdDebitore(pdDiProva());
        OpzionePagamento opzione = opzioneConPendenza(posizione, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "1");
        String numeroAvviso = opzione.getPendenze().get(0).getNumeroAvviso();
        service.crea(DatiPosizioneDebitoria.da(posizione));

        PaginaRisultati<Pendenza> risultato = service.cercaPendenze("A2A-CERCA-PENDENZE-PUBBLICAZIONE", numeroAvviso,
                null, OffsetPageRequest.of(0, 10));

        assertThat(risultato.numeroRisultatiTotali()).isEqualTo(1);
    }

    @Test
    @DisplayName("cercaPendenzeFiltrate con nonPubblicata separa le pendenze di una posizione con data di pubblicazione futura")
    void cercaPendenzeFiltrateSeparaLeNonPubblicate() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        posizione.setDataPubblicazione(LocalDate.now().plusDays(3));
        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));
        String a2a = codApplicazioneDi(salvata);
        FiltriPendenze nessuno = FiltriPendenze.nessuno();

        assertThat(service.cercaPendenzeFiltrate(a2a, nessuno, OffsetPageRequest.of(0, 10))
                .numeroRisultatiTotali()).isEqualTo(1);
        assertThat(service.cercaPendenzeFiltrate(a2a, filtroNonPubblicata(true), OffsetPageRequest.of(0, 10))
                .numeroRisultatiTotali()).isEqualTo(1);
        assertThat(service.cercaPendenzeFiltrate(a2a, filtroNonPubblicata(false), OffsetPageRequest.of(0, 10))
                .numeroRisultatiTotali()).isZero();
    }

    private int conteggioScadute(String a2a, boolean scaduta) {
        return (int) service.cercaPendenzeFiltrate(a2a,
                new FiltriPendenze(null, null, null, null, null, null, null, null, null, scaduta, null, null),
                OffsetPageRequest.of(0, 10)).numeroRisultatiTotali();
    }

    private PosizioneDebitoria posizioneSalvataConScadenze(LocalDate scadenzaOpzione, OffsetDateTime scadenzaPendenza) {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        OpzionePagamento opzione = posizione.getOpzioniPagamento().get(0);
        opzione.setDataScadenza(scadenzaOpzione);
        opzione.getPendenze().get(0).setDataScadenza(scadenzaPendenza);
        return service.crea(DatiPosizioneDebitoria.da(posizione));
    }

    /** Il 25/10/2026 alle 12:00 Roma e' a +01:00, ma a mezzanotte l'offset era ancora +02:00. */
    private void conOrologioNelGiornoDelCambioDellOra(Runnable prova) {
        Object target = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(service);
        Clock originale = (Clock) org.springframework.test.util.ReflectionTestUtils.getField(target, "clock");
        try {
            org.springframework.test.util.ReflectionTestUtils.setField(target, "clock",
                    Clock.fixed(java.time.Instant.parse("2026-10-25T11:00:00Z"), ZoneId.of("Europe/Rome")));
            prova.run();
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(target, "clock", originale);
        }
    }

    @Test
    @DisplayName("il filtro scaduta nel giorno del cambio dell'ora non considera scaduta la scadenza di oggi")
    void filtroScadutaNelGiornoDelCambioDellOraScadenzaDiOggi() {
        conOrologioNelGiornoDelCambioDellOra(() -> {
            String a2a = codApplicazioneDi(posizioneSalvataConScadenze(null,
                    LocalDate.of(2026, 10, 25).atStartOfDay(ZoneId.of("Europe/Rome")).toOffsetDateTime()));
            assertThat(conteggioScadute(a2a, true)).isZero();
            assertThat(conteggioScadute(a2a, false)).isEqualTo(1);
        });
    }

    @Test
    @DisplayName("il filtro scaduta nel giorno del cambio dell'ora considera scaduta la scadenza di ieri")
    void filtroScadutaNelGiornoDelCambioDellOraScadenzaDiIeri() {
        conOrologioNelGiornoDelCambioDellOra(() -> {
            String a2a = codApplicazioneDi(posizioneSalvataConScadenze(null,
                    LocalDate.of(2026, 10, 24).atStartOfDay(ZoneId.of("Europe/Rome")).toOffsetDateTime()));
            assertThat(conteggioScadute(a2a, true)).isEqualTo(1);
            assertThat(conteggioScadute(a2a, false)).isZero();
        });
    }

    @Test
    @DisplayName("il filtro scaduta considera scaduta la pendenza con la sola opzione scaduta")
    void filtroScadutaConOpzioneScadutaESenzaScadenzaDellaPendenza() {
        String a2a = codApplicazioneDi(posizioneSalvataConScadenze(LocalDate.now().minusDays(1), null));

        assertThat(conteggioScadute(a2a, true)).isEqualTo(1);
        assertThat(conteggioScadute(a2a, false)).isZero();
    }

    @Test
    @DisplayName("il filtro scaduta considera scaduta la pendenza scaduta anche con l'opzione non scaduta")
    void filtroScadutaConPendenzaScadutaEOpzioneNonScaduta() {
        String a2a = codApplicazioneDi(posizioneSalvataConScadenze(LocalDate.now().plusDays(30),
                LocalDate.now().minusDays(1).atStartOfDay(java.time.ZoneId.of("Europe/Rome")).toOffsetDateTime()));

        assertThat(conteggioScadute(a2a, true)).isEqualTo(1);
        assertThat(conteggioScadute(a2a, false)).isZero();
    }

    @Test
    @DisplayName("il filtro scaduta non considera scaduta la pendenza con opzione e pendenza non scadute, "
            + "anche se la scadenza dell'opzione e' oggi")
    void filtroScadutaConScadenzeNonPassate() {
        String a2a = codApplicazioneDi(posizioneSalvataConScadenze(LocalDate.now(),
                LocalDate.now().plusDays(30).atStartOfDay(java.time.ZoneId.of("Europe/Rome")).toOffsetDateTime()));

        assertThat(conteggioScadute(a2a, true)).isZero();
        assertThat(conteggioScadute(a2a, false)).isEqualTo(1);
    }

    @Test
    @DisplayName("il filtro scaduta non considera scaduta la pendenza senza alcuna scadenza")
    void filtroScadutaSenzaScadenze() {
        String a2a = codApplicazioneDi(posizioneSalvataConScadenze(null, null));

        assertThat(conteggioScadute(a2a, true)).isZero();
        assertThat(conteggioScadute(a2a, false)).isEqualTo(1);
    }

    private static FiltriPendenze filtroNonPubblicata(boolean nonPubblicata) {
        return new FiltriPendenze(null, null, null, null, null, null, null, null, null, null, null, nonPubblicata);
    }

    @Test
    @DisplayName("cercaPendenze esclude una pendenza priva di opzionePagamento (creata da v2/migrazione) sia dai "
            + "risultati sia dal conteggio — bug del lead, 2026-09-28: un primo tentativo la faceva trovare da "
            + "cercaPendenze e la filtrava solo nel controller REST, DOPO che la Page era gia' stata paginata e "
            + "contata dal DB. Con dati misti questo produceva pagine incomplete o numRisultati disallineato dal "
            + "numero di elementi restituiti (es. numRisultati: 1, risultati: [] con una sola pendenza v2 in "
            + "pagina) — il filtro deve stare nella query, non dopo")
    void cercaPendenzeEscludeLaPendenzaSenzaOpzionePagamentoDaRisultatiENumeroTotale() {
        Long idApplicazione = idApplicazionePer("A2A-PENDENZA-V2");

        Pendenza pendenzaV2 = new Pendenza();
        pendenzaV2.setIdApplicazione(idApplicazione);
        pendenzaV2.setIdDominio(idDominioPer(DOMINIO_1));
        pendenzaV2.setIdPendenza("pendenza-v2");
        pendenzaV2.setIdTipoPendenza(1L);
        pendenzaV2.setIdTipoVersamento(1L);
        pendenzaV2.setImporto(10.00);
        pendenzaV2.setNumeroAvviso("300000000000000v2");
        pendenzaV2.setDataCreazione(java.time.OffsetDateTime.now());
        pendenzaV2.setDataUltimoAggiornamento(java.time.OffsetDateTime.now());
        em.persistAndFlush(pendenzaV2);

        PaginaRisultati<Pendenza> risultato = service.cercaPendenze("A2A-PENDENZA-V2", "300000000000000v2", null,
                OffsetPageRequest.of(0, 10));

        assertThat(risultato.numeroRisultatiTotali()).isEqualTo(0);
        assertThat(risultato.risultati()).isEmpty();
    }

    @Test
    @DisplayName("trovaPendenzaPerIdentificativo esclude una pendenza priva di opzionePagamento "
            + "(v2/migrazione) — bug gemello di cercaPendenze, stessa causa: il mapper della REST "
            + "API non sa rappresentarla (IllegalStateException, tradotta in 500); deve valere "
            + "come non trovata (404), non un errore interno")
    void trovaPendenzaPerIdentificativoEsclideLaPendenzaSenzaOpzionePagamento() {
        Long idApplicazione = idApplicazionePer("A2A-PENDENZA-V2-GET");

        Pendenza pendenzaV2 = new Pendenza();
        pendenzaV2.setIdApplicazione(idApplicazione);
        pendenzaV2.setIdDominio(idDominioPer(DOMINIO_1));
        pendenzaV2.setIdPendenza("pendenza-v2-get");
        pendenzaV2.setIdTipoPendenza(1L);
        pendenzaV2.setIdTipoVersamento(1L);
        pendenzaV2.setImporto(10.00);
        pendenzaV2.setNumeroAvviso("300000000000000v3");
        pendenzaV2.setDataCreazione(java.time.OffsetDateTime.now());
        pendenzaV2.setDataUltimoAggiornamento(java.time.OffsetDateTime.now());
        em.persistAndFlush(pendenzaV2);

        assertThat(service.trovaPendenzaPerIdentificativo("A2A-PENDENZA-V2-GET", "pendenza-v2-get")).isEmpty();
    }

    @Test
    @DisplayName("crea rifiuta un numeroAvviso gia' usato da un'altra pendenza dello stesso dominio "
            + "(controllo applicativo, replica VER_025 del legacy: versamenti non ha un vincolo UNIQUE per questo)")
    void creaRifiutaNumeroAvvisoDuplicatoNelloStessoDominio() {
        PosizioneDebitoria prima = new PosizioneDebitoria();
        prima.setIdApplicazione(idApplicazionePer("A2A-NAV-DUPLICATO"));
        prima.setCodDocumento("pos-nav-dup-1");
        prima.setIdDominio(idDominioPer(DOMINIO_1));
        prima.setDescrizione("test");
        prima.addPdDebitore(pdDiProva());
        Pendenza pendenzaPrima = opzioneConPendenza(prima, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "1")
                .getPendenze().get(0);
        pendenzaPrima.setNumeroAvviso("300000000000000042");
        pendenzaPrima.setIuv("300000000000000042");
        service.crea(DatiPosizioneDebitoria.da(prima));

        PosizioneDebitoria seconda = new PosizioneDebitoria();
        seconda.setIdApplicazione(idApplicazionePer("A2A-NAV-DUPLICATO"));
        seconda.setCodDocumento("pos-nav-dup-2");
        seconda.setIdDominio(idDominioPer(DOMINIO_1)); // stesso dominio della prima
        seconda.setDescrizione("test");
        seconda.addPdDebitore(pdDiProva());
        Pendenza pendenzaSeconda = opzioneConPendenza(seconda, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "2")
                .getPendenze().get(0);
        pendenzaSeconda.setNumeroAvviso("300000000000000042"); // stesso NAV, stesso dominio: rifiutato
        pendenzaSeconda.setIuv("300000000000000099");

        assertThatThrownBy(() -> service.crea(DatiPosizioneDebitoria.da(seconda)))
                .isInstanceOf(ValidazioneNonSuperataException.class)
                .hasMessageContaining("300000000000000042")
                .satisfies(caso(CasoRifiuto.NUMERO_AVVISO_GIA_USATO));
    }

    @Test
    @DisplayName("crea rifiuta un numeroAvviso che corrisponde GIA' a piu' di una pendenza dello stesso "
            + "dominio (caso reale: dati migrati da v2, dove le rate di un piano rateale con avviso "
            + "cumulativo condividono legittimamente lo stesso NAV — il percorso di scrittura v3-nativo "
            + "non puo' produrre questa situazione da solo, la validazione dell'aggregato in "
            + "ValidatorePosizioneDebitoria la rifiuta gia' per le pendenze della stessa richiesta) con "
            + "l'errore applicativo, non con un'eccezione di persistenza non gestita")
    void creaRifiutaNumeroAvvisoCheCorrispondeGiaAPiuDiUnaPendenza() {
        Long idApplicazione = idApplicazionePer("A2A-NAV-CONDIVISO");
        Long idDominio = idDominioPer(DOMINIO_1);
        String numeroAvvisoCondiviso = "300000000000000077";

        // Due pendenze "migrate" (senza opzionePagamento, come una riga v2 reale) con lo stesso
        // idDominio+numeroAvviso: persistite direttamente, bypassando le validazioni del
        // servizio — e' esattamente cosi' che questa situazione puo' esistere in produzione
        // (mai attraverso il percorso di scrittura v3-nativo).
        for (String suffisso : new String[] { "rata1", "rata2" }) {
            Pendenza pendenzaMigrata = new Pendenza();
            pendenzaMigrata.setIdApplicazione(idApplicazione);
            pendenzaMigrata.setIdDominio(idDominio);
            pendenzaMigrata.setIdPendenza("pendenza-nav-condiviso-" + suffisso);
            pendenzaMigrata.setIdTipoPendenza(1L);
            pendenzaMigrata.setIdTipoVersamento(1L);
            pendenzaMigrata.setImporto(10.00);
            pendenzaMigrata.setNumeroAvviso(numeroAvvisoCondiviso);
            pendenzaMigrata.setDataCreazione(java.time.OffsetDateTime.now());
            pendenzaMigrata.setDataUltimoAggiornamento(java.time.OffsetDateTime.now());
            em.persistAndFlush(pendenzaMigrata);
        }

        PosizioneDebitoria terza = new PosizioneDebitoria();
        terza.setIdApplicazione(idApplicazione);
        terza.setCodDocumento("pos-nav-condiviso-terza");
        terza.setIdDominio(idDominio); // stesso dominio delle due pendenze migrate
        terza.setDescrizione("test");
        terza.addPdDebitore(pdDiProva());
        Pendenza pendenzaTerza = opzioneConPendenza(terza, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "3")
                .getPendenze().get(0);
        pendenzaTerza.setNumeroAvviso(numeroAvvisoCondiviso); // gia' usato da 2 pendenze, non da 1

        assertThatThrownBy(() -> service.crea(DatiPosizioneDebitoria.da(terza)))
                .isInstanceOf(ValidazioneNonSuperataException.class)
                .hasMessageContaining(numeroAvvisoCondiviso);
    }

    @Test
    @DisplayName("crea ammette lo stesso codDocumento+idApplicazione su due domini diversi (vincolo legacy "
            + "unique_documenti_1 a tre colonne, confermato dal lead il 2026-10-23: l'identita' pubblica "
            + "idPosizioneDebitoria e' l'IUPD, idA2A+idDominio+codDocumento, quindi due posizioni con lo "
            + "stesso codDocumento+idApplicazione ma dominio diverso hanno IUPD diversi e non sono affatto "
            + "un duplicato pubblico)")
    void creaAmmetteStessoCodDocumentoEApplicazioneSuDominiDiversi() {
        Long idApplicazione = idApplicazionePer("A2A-POS-DUPLICATA");

        PosizioneDebitoria prima = new PosizioneDebitoria();
        prima.setIdApplicazione(idApplicazione);
        prima.setCodDocumento("pos-duplicata");
        prima.setIdDominio(idDominioPer(DOMINIO_1));
        prima.setDescrizione("test");
        prima.addPdDebitore(pdDiProva());
        opzioneConPendenza(prima, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "1");
        service.crea(DatiPosizioneDebitoria.da(prima));

        PosizioneDebitoria seconda = new PosizioneDebitoria();
        seconda.setIdApplicazione(idApplicazione);
        seconda.setCodDocumento("pos-duplicata"); // stesso codDocumento+idApplicazione, dominio diverso
        seconda.setIdDominio(idDominioPer(DOMINIO_2));
        seconda.setDescrizione("test");
        seconda.addPdDebitore(pdDiProva());
        opzioneConPendenza(seconda, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "2");

        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(seconda));

        assertThat(salvata.getId()).isNotNull();
        assertThat(service.idPosizioneDebitoriaPubblica(prima))
                .isNotEqualTo(service.idPosizioneDebitoriaPubblica(salvata));
    }

    @Test
    @DisplayName("crea non traduce la violazione di un NOT NULL in risorsa gia' esistente")
    void creaNonTraduceLaViolazioneDiUnVincoloDiverso() {
        PosizioneDebitoria posizione = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        posizione.getOpzioniPagamento().get(0).getPendenze().get(0).setIdTipoVersamento(null);
        assertThatThrownBy(() -> service.crea(DatiPosizioneDebitoria.da(posizione)))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class)
                .isNotInstanceOf(RisorsaGiaEsistenteException.class);
    }

    @Test
    @DisplayName("crea traduce in RisorsaGiaEsistenteException il duplicato rilevato solo al flush "
            + "(violazione di unique_documenti_1, il vincolo legacy a tre colonne) quando il controllo "
            + "preliminare existsBy... non vede ancora il duplicato gia' presente — simula due richieste "
            + "concorrenti che lo superano entrambe, con uno spy, l'unico modo deterministico di "
            + "riprodurlo a un solo thread")
    void creaTraduceLaViolazioneDiUniqueDocumenti1RilevataSoloAlFlush() {
        Long idApplicazione = idApplicazionePer("A2A-RACE-STESSO-DOMINIO");

        PosizioneDebitoria prima = new PosizioneDebitoria();
        prima.setIdApplicazione(idApplicazione);
        prima.setCodDocumento("pos-race-stesso-dominio");
        prima.setIdDominio(idDominioPer(DOMINIO_1));
        prima.setDescrizione("test");
        prima.addPdDebitore(pdDiProva());
        opzioneConPendenza(prima, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "1");
        service.crea(DatiPosizioneDebitoria.da(prima));

        PosizioneDebitoria seconda = new PosizioneDebitoria();
        seconda.setIdApplicazione(idApplicazione);
        seconda.setCodDocumento("pos-race-stesso-dominio"); // stesso idA2A+idPosizioneDebitoria
        seconda.setIdDominio(idDominioPer(DOMINIO_1)); // stesso dominio della prima: viola anche unique_documenti_1
        seconda.setDescrizione("test");
        seconda.addPdDebitore(pdDiProva());
        opzioneConPendenza(seconda, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "2");

        // Forza il controllo preliminare a non vedere il duplicato gia' presente, simulando
        // due richieste concorrenti che lo superano entrambe (vedi bug del 2026-09-26).
        Mockito.doReturn(false).when(posizioneDebitoriaRepository)
                .existsByIdApplicazioneAndIdDominioAndCodDocumento(idApplicazione, 1L, "pos-race-stesso-dominio");

        assertThatThrownBy(() -> service.crea(DatiPosizioneDebitoria.da(seconda)))
                .isInstanceOf(RisorsaGiaEsistenteException.class)
                .hasMessageContaining("pos-race-stesso-dominio");
    }

    @Test
    @DisplayName("crea non fallisce se il chiamante non valorizza affatto i campi debitore su Pendenza: "
            + "sono placeholder fissi (debitoreIdentificativo/debitoreAnagrafica/srcDebitoreIdentificativo), "
            + "non un dato funzionale richiesto al chiamante — bug del lead, 2026-09-26: "
            + "srcDebitoreIdentificativo era rimasto escluso dal placeholder introdotto per gli altri due")
    void creaValorizzaIPlaceholderDebitoreSenzaRichiederliAlChiamante() {
        PosizioneDebitoria posizione = new PosizioneDebitoria();
        posizione.setIdApplicazione(idApplicazionePer("A2A-SENZA-CAMPI-DEBITORE"));
        posizione.setCodDocumento("pos-senza-campi-debitore");
        posizione.setIdDominio(idDominioPer(DOMINIO_1));
        posizione.setDescrizione("test");
        posizione.addPdDebitore(pdDiProva());

        OpzionePagamento opzione = new OpzionePagamento();
        opzione.setTipologia(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        posizione.getPdDebitori().get(0).addOpzionePagamento(opzione);

        // Costruita come farebbe il bean converter del livello API: nessun setDebitoreXxx/
        // setSrcDebitoreIdentificativo, quelli non fanno parte dello schema Pendenza dello
        // YAML v3 (il debitore vero sta su pdDebitori).
        Pendenza pendenza = new Pendenza();
        pendenza.setIdApplicazione(posizione.getIdApplicazione());
        pendenza.setIdPendenza("pendenza-senza-campi-debitore");
        pendenza.setIdTipoPendenza(1L);
        pendenza.setIdTipoVersamento(1L);
        pendenza.setImporto(10.00);
        pendenza.setNumeroAvviso("300000000000000077");
        pendenza.setIuv("300000000000000077");
        opzione.addPendenza(pendenza);

        pendenza.addVocePendenza(voceDiProva("voce-senza-campi-debitore", 10.00));

        PosizioneDebitoria creata = service.crea(DatiPosizioneDebitoria.da(posizione));
        Pendenza pendenzaCreata = creata.getOpzioniPagamento().get(0).getPendenze().get(0);

        assertThat(pendenzaCreata.getDebitoreIdentificativo()).isEqualTo("VEDERE_DEBITORI");
        assertThat(pendenzaCreata.getDebitoreAnagrafica()).isEqualTo("Vedere tabella debitori");
        assertThat(pendenzaCreata.getSrcDebitoreIdentificativo()).isEqualTo("VEDERE_DEBITORI");
    }

    // ── aggiornaPendenza ─────────────────────────────────────────────────────

    @Test
    @DisplayName("aggiornaPendenza marca dataUltimoAggiornamento sulla pendenza e dataUltimaModificaAca "
            + "(bug: aggiorna() marcava solo la posizione/ACA, non il timestamp della pendenza stessa)")
    void aggiornaPendenzaMarcaDataUltimoAggiornamentoEAca() throws InterruptedException {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        em.flush();
        azzeraMarcatureAca(posizione);
        OffsetDateTime originale = posizione.getOpzioniPagamento().get(0).getPendenze().get(0)
                .getDataUltimoAggiornamento();
        em.flush();
        em.clear();
        Thread.sleep(5);

        Pendenza aggiornata = aggiornaPendenzaDaDati(codApplicazioneDi(posizione), "pendenza-1", p -> {
        });

        assertThat(aggiornata.getDataUltimoAggiornamento()).isAfter(originale);
        assertThat(aggiornata.getDataUltimaModificaAca()).isNotNull();
    }

    @Test
    @DisplayName("aggiornaPendenza rifiuta se lo stato non e' NON_ESEGUITO ne' ANNULLATO")
    void aggiornaPendenzaRifiutaStatoNonCompatibile() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        posizione.getOpzioniPagamento().get(0).getPendenze().get(0).setStato(StatoPendenza.ESEGUITO);

        assertThatThrownBy(() -> aggiornaPendenzaDaDati(codApplicazioneDi(posizione), "pendenza-1", p -> {
        })).isInstanceOf(TransizioneStatoNonAmmessaException.class);
    }

    @Test
    @DisplayName("aggiornaPendenza solleva RisorsaNonTrovataException per una pendenza inesistente")
    void aggiornaPendenzaRisorsaInesistente() {
        assertThatThrownBy(() -> aggiornaPendenzaDaDati("A2A-INESISTENTE", "pendenza-inesistente", p -> {
        })).isInstanceOf(RisorsaNonTrovataException.class);
    }

    /**
     * A differenza del legacy ({@code VersamentoUtils.validazioneSemanticaAggiornamento},
     * {@code VER_005}/{@code VER_006}, che rifiuta sempre una riduzione) questo endpoint v3
     * ammette la rimozione di una voce esistente — richiesta esplicita, non un mirror.
     * Verificato con una chiamata diretta al service (nessun {@code PatchOp}/JSON), come
     * farebbe un futuro consumatore diretto della libreria (es. console-api).
     */
    @Test
    @DisplayName("aggiornaPendenza permette la rimozione di una voce esistente, purche' ne resti almeno una")
    void aggiornaPendenzaPermetteRimozioneVoceEsistente() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        em.flush();
        em.clear();

        aggiornaPendenzaDaDati(codApplicazioneDi(posizione), "pendenza-1", p -> {
            VocePendenza extra = voceDiProva("voce-extra", 5.00);
            extra.setIndice(2);
            p.addVocePendenza(extra);
            p.setImporto(15.00);
        });
        em.flush();
        em.clear();

        Pendenza aggiornata = aggiornaPendenzaDaDati(codApplicazioneDi(posizione), "pendenza-1", p -> {
            p.getVoci().removeIf(v -> "voce-1".equals(v.getIdVocePendenza()));
            p.setImporto(5.00);
        });

        assertThat(aggiornata.getVoci()).hasSize(1);
        assertThat(aggiornata.getVoci().get(0).getIdVocePendenza()).isEqualTo("voce-extra");
    }

    /**
     * Stesso scenario di {@link #aggiornaPendenzaPermetteRimozioneVoceEsistente}, ma la voce da
     * rimuovere e' gia' referenziata da una {@link Rendicontazione} (FK fisica
     * {@code idSingoloVersamento}, vedi Javadoc di {@link PosizioneDebitoriaService#aggiornaPendenza}):
     * rimuoverla attribuirebbe quello storico alla voce che ne riusasse la riga. Nessun
     * {@link it.govpay.pendenze.entity.Pagamento} e nessun cambio di stato della pendenza qui
     * (resta {@code NON_ESEGUITO}): il controllo non e' legato all'esecuzione del pagamento, una
     * rendicontazione anomala puo' arrivare anche senza.
     */
    @Test
    @DisplayName("aggiornaPendenza rifiuta la rimozione di una voce gia' referenziata da una rendicontazione, "
            + "anche senza alcun pagamento associato e con la pendenza ancora NON_ESEGUITO")
    void aggiornaPendenzaRifiutaRimozioneVoceGiaRendicontata() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        Long idVoce1 = posizione.getOpzioniPagamento().get(0).getPendenze().get(0).getVoci().get(0).getId();
        String iuvPendenza = posizione.getOpzioniPagamento().get(0).getPendenze().get(0).getIuv();
        em.flush();
        em.clear();

        FlussoRendicontazione flusso = new FlussoRendicontazione();
        flusso.setIdDominio(idDominioPer(DOMINIO_1));
        flusso.setCodDominio("DOM-REND-VOCE");
        flusso.setCodFlusso("flusso-rend-voce");
        flusso.setDataOraFlusso(OffsetDateTime.now());
        flusso.setIur("flusso-iur-rend-voce");
        flusso.setDataAcquisizione(OffsetDateTime.now());
        flusso.setDataRegolamento(OffsetDateTime.now());
        flusso.setCodPsp("PSP-1");
        flusso.setNumeroPagamenti(1L);
        flusso.setImportoTotale(10.00);
        flusso.setStato(StatoFlussoRendicontazione.ACCETTATA);
        flusso.setRevisione(1L);
        flusso.setObsoleto(false);
        em.persistAndFlush(flusso);

        Rendicontazione rendicontazione = new Rendicontazione();
        rendicontazione.setFlusso(flusso);
        rendicontazione.setIuv(iuvPendenza);
        rendicontazione.setIur("iur-rend-voce");
        rendicontazione.setImportoPagato(10.00);
        rendicontazione.setEsito(0);
        rendicontazione.setData(OffsetDateTime.now());
        rendicontazione.setStato(StatoRendicontazione.OK);
        rendicontazione.setIdSingoloVersamento(idVoce1);
        em.persistAndFlush(rendicontazione);
        em.clear();

        aggiornaPendenzaDaDati(codApplicazioneDi(posizione), "pendenza-1", p -> {
            VocePendenza extra = voceDiProva("voce-extra", 5.00);
            extra.setIndice(2);
            p.addVocePendenza(extra);
            p.setImporto(15.00);
        });
        em.flush();
        em.clear();

        assertThatThrownBy(() -> aggiornaPendenzaDaDati(codApplicazioneDi(posizione), "pendenza-1", p -> {
            p.getVoci().removeIf(v -> "voce-1".equals(v.getIdVocePendenza()));
            p.setImporto(5.00);
        }))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class)
                .hasMessageContaining("rendicontazione");
    }

    /**
     * Il minimo di una voce residua non e' verificato dal confronto prima/dopo di
     * {@code aggiornaPendenza} (vedi test sopra), ma resta comunque garantito a valle da
     * {@code ValidatorePosizioneDebitoria.validaPendenza} (cardinalita' 1-5), eseguito da
     * {@link PosizioneDebitoriaService#aggiorna} prima del salvataggio.
     */
    @Test
    @DisplayName("aggiornaPendenza rifiuta comunque la rimozione dell'ultima voce residua "
            + "(cardinalita' minima, garantita dal validatore di libreria)")
    void aggiornaPendenzaRifiutaRimozioneUltimaVoce() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        em.flush();
        em.clear();

        assertThatThrownBy(() -> aggiornaPendenzaDaDati(codApplicazioneDi(posizione), "pendenza-1", p -> {
            p.getVoci().clear();
            p.setImporto(0.00);
        })).isInstanceOf(ValidazioneNonSuperataException.class);
    }

    @Test
    @DisplayName("aggiornaPendenza rifiuta il cambio di tributo di una voce esistente, anche chiamando il "
            + "service direttamente")
    void aggiornaPendenzaRifiutaCambioTributoVoceEsistente() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        em.flush();
        em.clear();

        assertThatThrownBy(() -> aggiornaPendenzaDaDati(codApplicazioneDi(posizione), "pendenza-1",
                p -> p.getVoci().get(0).setIdTributo(99L)))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class)
                .hasMessageContaining("non puo' cambiare il riferimento")
                .satisfies(caso(CasoRifiuto.TRIBUTO_VOCE_MODIFICATO));
    }

    /**
     * Stesso controllo gia' presente in {@code PosizioneDebitoriaMapper#applicaPutPendenza}
     * (mirror VER_024), qui duplicato nel service perche' valga anche per un chiamante diretto
     * della libreria, non solo per il percorso REST — vedi Javadoc di
     * {@link PosizioneDebitoriaService#aggiornaPendenza}.
     */
    @Test
    @DisplayName("aggiornaPendenza rifiuta il cambio di numeroAvviso gia' assegnato, anche chiamando il "
            + "service direttamente")
    void aggiornaPendenzaRifiutaCambioNumeroAvvisoGiaAssegnato() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        String numeroAvvisoOriginale = posizione.getOpzioniPagamento().get(0).getPendenze().get(0).getNumeroAvviso();
        em.flush();
        em.clear();

        assertThatThrownBy(() -> aggiornaPendenzaDaDati(codApplicazioneDi(posizione), "pendenza-1",
                p -> p.setNumeroAvviso("999999999999999999")))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class)
                .hasMessageContaining("numeroAvviso")
                .hasMessageContaining(numeroAvvisoOriginale)
                .satisfies(caso(CasoRifiuto.NUMERO_AVVISO_MODIFICATO));
    }

    @Test
    @DisplayName("aggiornaPendenza rifiuta un numeroAvviso duplicato nel dominio quando lo assegna per la "
            + "prima volta (originale assente) — stesso controllo applicativo di crea/aggiungiPendenza, non "
            + "bypassato da questo percorso")
    void aggiornaPendenzaRifiutaNumeroAvvisoDuplicatoAllaPrimaAssegnazione() {
        String numeroAvvisoEsistente = "300000000000000001";

        PosizioneDebitoria conNav = new PosizioneDebitoria();
        conNav.setIdApplicazione(idApplicazionePer("A2A-NAV-PRIMA-ASSEGNAZIONE-1"));
        conNav.setCodDocumento("pos-nav-prima-assegnazione-1");
        conNav.setIdDominio(idDominioPer(DOMINIO_1));
        conNav.setDescrizione("test");
        conNav.addPdDebitore(pdDiProva());
        opzioneConPendenza(conNav, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "1")
                .getPendenze().get(0).setNumeroAvviso(numeroAvvisoEsistente);
        service.crea(DatiPosizioneDebitoria.da(conNav));

        PosizioneDebitoria senzaNav = new PosizioneDebitoria();
        senzaNav.setIdApplicazione(idApplicazionePer("A2A-NAV-PRIMA-ASSEGNAZIONE-2"));
        senzaNav.setCodDocumento("pos-nav-prima-assegnazione-2");
        senzaNav.setIdDominio(idDominioPer(DOMINIO_1)); // stesso dominio della prima
        senzaNav.setDescrizione("test");
        senzaNav.addPdDebitore(pdDiProva());
        opzioneConPendenza(senzaNav, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "2"); // NAV iniziale diverso
        PosizioneDebitoria creata = service.crea(DatiPosizioneDebitoria.da(senzaNav));
        Pendenza pendenzaSenzaNav = creata.getOpzioniPagamento().get(0).getPendenze().get(0);
        pendenzaSenzaNav.setNumeroAvviso(null); // simula un dato storico senza NAV ancora assegnato
        em.flush();
        em.clear();

        assertThatThrownBy(() -> aggiornaPendenzaDaDati(codApplicazioneDi(creata), pendenzaSenzaNav.getIdPendenza(),
                p -> p.setNumeroAvviso(numeroAvvisoEsistente)))
                .isInstanceOf(ValidazioneNonSuperataException.class)
                .hasMessageContaining(numeroAvvisoEsistente)
                .satisfies(caso(CasoRifiuto.NUMERO_AVVISO_GIA_USATO));
    }

    /**
     * Il confronto prima/dopo e' indicizzato per {@code idVocePendenza}, non per l'{@code id}
     * di database (vedi Javadoc di {@link PosizioneDebitoriaService#aggiornaPendenza}): se
     * fosse indicizzato per {@code id}, questo test fallirebbe, perche' qui si muta la STESSA
     * istanza gestita (stesso {@code id} di database) facendole cambiare sia
     * {@code idVocePendenza} sia {@code idTributo} — esattamente quello che fa
     * {@code PosizioneDebitoriaMapper#sostituisciVoci} in govpay-pendenze-api per riusare la
     * riga di una voce rimossa invece di una coppia DELETE+INSERT (necessario per evitare una
     * collisione transitoria sul vincolo di unicita' DB, visto che Hibernate esegue gli insert
     * prima dei delete nello stesso flush). Dal punto di vista di idVocePendenza questo e' a
     * tutti gli effetti "la vecchia voce rimossa, una nuova voce aggiunta" — ammesso.
     */
    @Test
    @DisplayName("aggiornaPendenza permette di riusare la stessa voce gestita per un'identita' diversa "
            + "(stesso id di database, idVocePendenza e tributo diversi) — e' rimozione+aggiunta, non un "
            + "cambio di riferimento sulla stessa voce")
    void aggiornaPendenzaPermetteRiusoDellaStessaVocePerUnaIdentitaDiversa() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        em.flush();
        em.clear();

        Pendenza aggiornata = aggiornaPendenzaDaDati(codApplicazioneDi(posizione), "pendenza-1", p -> {
            VocePendenza riusata = p.getVoci().get(0);
            riusata.setIdVocePendenza("voce-riusata");
            riusata.setIdTributo(99L);
        });

        assertThat(aggiornata.getVoci()).hasSize(1);
        assertThat(aggiornata.getVoci().get(0).getIdVocePendenza()).isEqualTo("voce-riusata");
        assertThat(aggiornata.getVoci().get(0).getIdTributo()).isEqualTo(99L);
    }

    /**
     * Verifica che il limite sia garantito dal validatore di libreria, non solo dalla bean
     * validation del DTO REST: nessun {@code PatchOp}/JSON qui, solo una chiamata diretta a
     * {@code aggiornaPendenza} con importi negativi su voce e pendenza, somma coerente tra
     * loro — esattamente il caso che il solo controllo di coerenza (somma voci = importo)
     * lascia passare, perche' due importi negativi possono comunque somare correttamente.
     */
    @Test
    @DisplayName("aggiornaPendenza rifiuta importi negativi su voce/pendenza anche con somma coerente, "
            + "chiamando il service direttamente (non solo tramite il mapper REST)")
    void aggiornaPendenzaRifiutaImportiNegativiAncheConSommaCoerente() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        em.flush();
        em.clear();

        assertThatThrownBy(() -> aggiornaPendenzaDaDati(codApplicazioneDi(posizione), "pendenza-1", p -> {
            p.getVoci().get(0).setImporto(-10.00);
            p.setImporto(-10.00);
        })).isInstanceOf(ValidazioneNonSuperataException.class);
    }

    @Test
    @DisplayName("aggiornaPendenza permette di aggiungere una voce nuova senza toccare quelle esistenti")
    void aggiornaPendenzaPermetteAggiuntaVoceNuova() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        em.flush();
        em.clear();

        Pendenza aggiornata = aggiornaPendenzaDaDati(codApplicazioneDi(posizione), "pendenza-1", p -> {
            VocePendenza nuova = voceDiProva("voce-nuova", 5.00);
            nuova.setIndice(2);
            p.addVocePendenza(nuova);
            p.setImporto(15.00);
        });

        assertThat(aggiornata.getVoci()).hasSize(2);
    }

    // ── Fixture ──────────────────────────────────────────────────────────────

    private VocePendenza voceDiProva(String idVocePendenza, double importo) {
        VocePendenza voce = new VocePendenza();
        voce.setIdVocePendenza(idVocePendenza);
        voce.setImporto(importo);
        voce.setDescrizione("test");
        voce.setStato(StatoVocePendenza.NON_ESEGUITO);
        voce.setIdTributo(42L);
        return voce;
    }

    private void azzeraMarcatureAca(PosizioneDebitoria posizione) {
        posizione.setDataUltimaModificaAca(null);
        for (OpzionePagamento opzione : posizione.getOpzioniPagamento()) {
            for (Pendenza pendenza : opzione.getPendenze()) {
                pendenza.setDataUltimaModificaAca(null);
            }
        }
    }

    private PosizioneDebitoria posizioneConUnaOpzione(TipologiaOpzionePagamento tipologia) {
        PosizioneDebitoria posizione = new PosizioneDebitoria();
        String suffisso = UUID.randomUUID().toString().substring(0, 8);
        posizione.setIdApplicazione(idApplicazionePer("A2A-" + suffisso));
        posizione.setCodDocumento("pos-" + suffisso);
        posizione.setIdDominio(idDominioPer(DOMINIO_1));
        posizione.setDescrizione("test");
        posizione.addPdDebitore(pdDiProva());
        opzioneConPendenza(posizione, tipologia, "1");
        return posizione;
    }

    private PdDebitore pdDiProva() {
        return pdDebitore(TipoSoggetto.F, "RSSMRA80A01H501U", "Mario Rossi");
    }

    private PdDebitore pdDiProva2() {
        return pdDebitore(TipoSoggetto.F, "VRDGNN80A01H501W", "Giovanna Verdi");
    }

    private PdDebitore pdDebitore(TipoSoggetto tipo, String identificativo, String anagrafica) {
        Debitore debitore = new Debitore();
        debitore.setTipo(tipo);
        debitore.setIdentificativo(identificativo);
        debitore.setAnagrafica(anagrafica);
        PdDebitore pd = new PdDebitore();
        pd.setDebitore(debitore);
        return pd;
    }

    private OpzionePagamento opzioneConPendenza(PosizioneDebitoria posizione, TipologiaOpzionePagamento tipologia,
            String suffisso) {
        return opzioneConPendenza(posizione.getPdDebitori().get(0), tipologia, suffisso);
    }

    private OpzionePagamento opzioneConPendenza(PdDebitore pdDebitore, TipologiaOpzionePagamento tipologia,
            String suffisso) {
        OpzionePagamento opzione = new OpzionePagamento();
        opzione.setTipologia(tipologia);
        pdDebitore.addOpzionePagamento(opzione);
        opzioneConPendenza(opzione, suffisso);
        return opzione;
    }

    private Pendenza opzioneConPendenza(OpzionePagamento opzione, String suffisso) {
        Pendenza pendenza = new Pendenza();
        pendenza.setIdApplicazione(opzione.getPosizioneDebitoria().getIdApplicazione());
        pendenza.setIdPendenza("pendenza-" + suffisso);
        pendenza.setIdTipoPendenza(1L);
        pendenza.setIdTipoVersamento(1L);
        pendenza.setImporto(10.00);
        pendenza.setNumeroAvviso("30000000000000000" + suffisso);
        pendenza.setIuv("30000000000000000" + suffisso);
        pendenza.setSrcIuv("30000000000000000" + suffisso);
        pendenza.setDebitoreIdentificativo("RSSMRA80A01H501U");
        pendenza.setDebitoreAnagrafica("Mario Rossi");
        pendenza.setSrcDebitoreIdentificativo("RSSMRA80A01H501U");
        pendenza.setStato(StatoPendenza.NON_ESEGUITO);
        opzione.addPendenza(pendenza);

        VocePendenza voce = new VocePendenza();
        voce.setIdVocePendenza("voce-" + suffisso);
        voce.setImporto(10.00);
        voce.setDescrizione("test");
        voce.setIndice(1);
        voce.setStato(StatoVocePendenza.NON_ESEGUITO);
        voce.setIdTributo(42L);
        pendenza.addVocePendenza(voce);

        return pendenza;
    }

    @Test
    @DisplayName("i comandi di creazione copiano i dati e non importano stati, UUID o riferimenti JPA")
    void creaDaComandoIsolatoDallaFixture() {
        PosizioneDebitoria sorgente = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        OpzionePagamento opzione = sorgente.getOpzioniPagamento().get(0);
        Pendenza pendenza = opzione.getPendenze().get(0);
        opzione.setStato(StatoOpzionePagamento.ATTIVATA);
        opzione.setIdOpzionePagamento(UUID.randomUUID());
        pendenza.setStato(StatoPendenza.ESEGUITO);
        pendenza.getVoci().get(0).setStato(StatoVocePendenza.ESEGUITO);
        DatiPosizioneDebitoria comando = DatiPosizioneDebitoria.da(sorgente);
        pendenza.setImporto(123.00);
        pendenza.getVoci().clear();

        PosizioneDebitoria creata = service.crea(comando);
        OpzionePagamento salvata = creata.getOpzioniPagamento().get(0);
        assertThat(sorgente.getId()).isNull();
        assertThat(salvata.getIdOpzionePagamento()).isNotEqualTo(opzione.getIdOpzionePagamento());
        assertThat(salvata.getStato()).isEqualTo(StatoOpzionePagamento.DISPONIBILE);
        assertThat(salvata.getPendenze().get(0).getStato()).isEqualTo(StatoPendenza.NON_ESEGUITO);
        assertThat(salvata.getPendenze().get(0).getImporto()).isEqualTo(10.00);
        assertThat(salvata.getPendenze().get(0).getVoci()).hasSize(1);
        assertThat(salvata.getPendenze().get(0).getVoci().get(0).getStato())
                .isEqualTo(StatoVocePendenza.NON_ESEGUITO);
    }

    @Test
    void aggiunteInizializzanoStatiEApplicazioneDalProprietario() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(
                posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        OpzionePagamento datiOpzione = nuovaOpzioneStandalone(999L, TipologiaOpzionePagamento.SOLUZIONE_UNICA, "nuova");
        datiOpzione.setStato(StatoOpzionePagamento.ANNULLATA);
        datiOpzione.getPendenze().get(0).setStato(StatoPendenza.ANNULLATO);
        OpzionePagamento aggiunta = service.aggiungiOpzionePagamento(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione), perMario(datiOpzione)).get(0);
        Pendenza datiPendenza = nuovaPendenzaStandalone(999L, "seconda");
        datiPendenza.setStato(StatoPendenza.ESEGUITO);
        Pendenza pendenza = service.aggiungiPendenza(codApplicazioneDi(posizione),
                service.idPosizioneDebitoriaPubblica(posizione), aggiunta.getIdOpzionePagamento(), DatiPendenza.da(datiPendenza));
        assertThat(aggiunta.getStato()).isEqualTo(StatoOpzionePagamento.DISPONIBILE);
        assertThat(aggiunta.getPendenze()).allSatisfy(p -> {
            assertThat(p.getStato()).isEqualTo(StatoPendenza.NON_ESEGUITO);
            assertThat(p.getIdApplicazione()).isEqualTo(posizione.getIdApplicazione());
        });
        assertThat(pendenza.getIdDominio()).isEqualTo(posizione.getIdDominio());
    }

    @Test
    void aggiornamentoParzialeDistingueAssenzaERimozione() {
        PosizioneDebitoria sorgente = posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        LocalDate data = LocalDate.of(2026, 10, 1);
        sorgente.setDataPubblicazione(data);
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(sorgente));
        service.aggiorna(codApplicazioneDi(posizione), service.idPosizioneDebitoriaPubblica(posizione),
                new AggiornamentoPosizioneDebitoria(ModificaCampo.imposta("nuova descrizione"),
                        ModificaCampo.invariato()));
        assertThat(posizione.getDataPubblicazione()).isEqualTo(data);
        service.aggiorna(codApplicazioneDi(posizione), service.idPosizioneDebitoriaPubblica(posizione),
                new AggiornamentoPosizioneDebitoria(ModificaCampo.invariato(), ModificaCampo.imposta(null)));
        assertThat(posizione.getDataPubblicazione()).isNull();
        assertThat(posizione.getDescrizione()).isEqualTo("nuova descrizione");
    }

    @Test
    void aggiornamentoRifiutaUnoStatoPersistitoIncoerente() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(
                posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        // Simula dati gia' disallineati, scritti fuori dal service.
        posizione.getOpzioniPagamento().get(0).getPendenze().get(0).setStato(StatoPendenza.ESEGUITO);
        em.flush();
        assertThatThrownBy(() -> service.aggiorna(codApplicazioneDi(posizione), service.idPosizioneDebitoriaPubblica(posizione),
                AggiornamentoPosizioneDebitoria.nessunaModifica()))
                .isInstanceOf(ValidazioneNonSuperataException.class).hasMessageContaining("stato");
    }

    @Test
    void putMantieneStatoIdentitaEIuvEDerivaIlMergeNellaLibreria() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(
                posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        service.annulla(codApplicazioneDi(posizione), service.idPosizioneDebitoriaPubblica(posizione),
                posizione.getOpzioniPagamento().get(0).getIdOpzionePagamento());
        Pendenza originale = posizione.getOpzioniPagamento().get(0).getPendenze().get(0);
        Long id = originale.getId();
        Long idVoce = originale.getVoci().get(0).getId();
        String iuv = originale.getIuv();
        String nav = originale.getNumeroAvviso();
        Pendenza dati = ApplicatoreComandi.pendenza(DatiPendenza.da(originale));
        dati.setNumeroAvviso(null); // omissione nel PUT conserva quello gia' assegnato
        dati.setStato(StatoPendenza.ESEGUITO); // non fa parte del comando
        dati.setIuv("non-scrivibile"); // non fa parte del comando
        dati.getVoci().get(0).setDescrizione("aggiornata");
        Pendenza aggiornata = service.aggiornaPendenza(codApplicazioneDi(posizione), originale.getIdPendenza(),
                AggiornamentoPendenza.da(dati));
        assertThat(aggiornata.getId()).isEqualTo(id);
        assertThat(aggiornata.getIuv()).isEqualTo(iuv);
        assertThat(aggiornata.getNumeroAvviso()).isEqualTo(nav);
        assertThat(aggiornata.getStato()).isEqualTo(StatoPendenza.ANNULLATO);
        assertThat(aggiornata.getOpzionePagamento().getStato()).isEqualTo(StatoOpzionePagamento.ANNULLATA);
        assertThat(aggiornata.getVoci().get(0).getId()).isEqualTo(idVoce);
        assertThat(aggiornata.getVoci().get(0).getDescrizione()).isEqualTo("aggiornata");
    }

    @Test
    @DisplayName("aggiornaPendenza identifica il cambio di IBAN di accredito di una voce esistente")
    void aggiornaPendenzaIdentificaIlCambioIbanDiAccredito() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        em.flush();
        em.clear();

        assertThatThrownBy(() -> aggiornaPendenzaDaDati(codApplicazioneDi(posizione), "pendenza-1",
                p -> p.getVoci().get(0).setIdIbanAccredito(99L)))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class)
                .satisfies(caso(CasoRifiuto.IBAN_ACCREDITO_VOCE_MODIFICATO));
    }

    @Test
    @DisplayName("aggiornaPendenza identifica una voce ripetuta nella richiesta")
    void aggiornaPendenzaIdentificaLaVoceRipetuta() {
        PosizioneDebitoria posizione = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        em.flush();
        em.clear();

        assertThatThrownBy(() -> aggiornaPendenzaDaDati(codApplicazioneDi(posizione), "pendenza-1",
                p -> p.addVocePendenza(ApplicatoreComandi.pendenza(DatiPendenza.da(p)).getVoci().get(0))))
                .isInstanceOf(ValidazioneNonSuperataException.class)
                .satisfies(caso(CasoRifiuto.VOCE_DUPLICATA));
    }

    @Test
    @DisplayName("aggiornaPendenza identifica uno stato che non consente l'aggiornamento")
    void aggiornaPendenzaIdentificaLoStatoNonAggiornabile() {
        PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizioneConUnaOpzione(TipologiaOpzionePagamento.SOLUZIONE_UNICA)));
        service.registraEsitoPendenza(codApplicazioneDi(salvata), "pendenza-1", StatoPendenza.ESEGUITO);

        assertThatThrownBy(() -> aggiornaPendenzaDaDati(codApplicazioneDi(salvata), "pendenza-1", p -> { }))
                .isInstanceOf(TransizioneStatoNonAmmessaException.class)
                .satisfies(caso(CasoRifiuto.STATO_NON_AGGIORNABILE));
    }

    @Test
    @DisplayName("aggiornaNotificaSend identifica un sendNav senza la notifica SEND abilitata")
    void aggiornaNotificaSendIdentificaIlNavSenzaNotifica() {
        PosizioneDebitoria salvata = pianoConQuotaSend();

        assertThatThrownBy(() -> aggiornaNotificaSend(salvata, ModificaCampo.imposta(false),
                ModificaCampo.imposta(NAV_SEND_ESTERNO)))
                .isInstanceOf(ValidazioneNonSuperataException.class)
                .satisfies(caso(CasoRifiuto.NAV_SEND_SENZA_NOTIFICA));
    }

    private static java.util.List<DatiOpzionePagamentoDebitore> perMario(OpzionePagamento opzione) {
        return java.util.List.of(new DatiOpzionePagamentoDebitore("RSSMRA80A01H501U", DatiOpzionePagamento.da(opzione)));
    }

    /** Prepara un comando da una COPIA non gestita: il service non riceve callback o entity. */
    private Pendenza aggiornaPendenzaDaDati(String idA2A, String idPendenza,
            java.util.function.Consumer<Pendenza> preparaDati) {
        Pendenza copia = service.trovaPendenzaPerIdentificativo(idA2A, idPendenza)
                .map(p -> ApplicatoreComandi.pendenza(DatiPendenza.da(p)))
                .orElseGet(Pendenza::new);
        preparaDati.accept(copia);
        return service.aggiornaPendenza(idA2A, idPendenza, AggiornamentoPendenza.da(copia));
    }
}
