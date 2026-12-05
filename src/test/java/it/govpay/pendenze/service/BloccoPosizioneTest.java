package it.govpay.pendenze.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import it.govpay.common.entity.ApplicazioneEntity;
import it.govpay.common.entity.DominioEntity;
import it.govpay.common.persistence.config.DatabaseTimezoneAutoConfiguration;
import it.govpay.common.repository.ApplicazioneRepository;
import it.govpay.common.repository.DominioRepository;
import it.govpay.pendenze.comando.AggiornamentoPendenza;
import it.govpay.pendenze.comando.DatiPosizioneDebitoria;
import it.govpay.pendenze.config.PendenzeAutoConfiguration;
import it.govpay.pendenze.entity.Debitore;
import it.govpay.pendenze.entity.OpzionePagamento;
import it.govpay.pendenze.entity.PdDebitore;
import it.govpay.pendenze.entity.Pendenza;
import it.govpay.pendenze.entity.PosizioneDebitoria;
import it.govpay.pendenze.entity.VocePendenza;
import it.govpay.pendenze.exception.ModificaConcorrenteException;
import it.govpay.pendenze.exception.TransizioneStatoNonAmmessaException;
import it.govpay.pendenze.model.StatoPendenza;
import it.govpay.pendenze.model.StatoVocePendenza;
import it.govpay.pendenze.model.TipoSoggetto;
import it.govpay.pendenze.model.TipologiaOpzionePagamento;
import it.govpay.pendenze.repository.PendenzaRepository;
import it.govpay.pendenze.repository.PosizioneDebitoriaRepository;

/**
 * Verifica il blocco della posizione debitoria con transazioni reali, concluse con commit.
 */
@DataJpaTest(properties = "govpay.pendenze.attesa-massima-blocco=3s")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ImportAutoConfiguration({ PendenzeAutoConfiguration.class, DatabaseTimezoneAutoConfiguration.class })
@Import(PosizioneDebitoriaService.class)
@EntityScan(basePackages = {"it.govpay.pendenze.entity", "it.govpay.common.entity"})
@EnableJpaRepositories(basePackages = {"it.govpay.pendenze.repository", "it.govpay.common.repository"})
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class BloccoPosizioneTest {

    private static final AtomicInteger PROGRESSIVO = new AtomicInteger();

    @Autowired
    private PosizioneDebitoriaService service;
    @Autowired
    private PosizioneDebitoriaRepository posizioni;
    @Autowired
    private PendenzaRepository pendenze;
    @Autowired
    private ApplicazioneRepository applicazioni;
    @Autowired
    private DominioRepository domini;
    @Autowired
    private PlatformTransactionManager transactionManager;

    private final ExecutorService altro = Executors.newSingleThreadExecutor();
    private TransactionTemplate tx;
    private String idA2A;
    private String rata1;
    private String rata2;
    private Long idPosizione;
    private String idPosizioneDebitoria;
    private UUID idOpzione;

    @BeforeEach
    void creaPosizioneConDueRate() {
        tx = new TransactionTemplate(transactionManager);
        int n = PROGRESSIVO.incrementAndGet();
        idA2A = "BLOCCO-" + n;
        rata1 = "b" + n + "-1";
        rata2 = "b" + n + "-2";
        tx.executeWithoutResult(stato -> {
            Long idApplicazione = applicazioni.saveAndFlush(ApplicazioneEntity.builder()
                    .codApplicazione(idA2A).autoIuv(true).firmaRicevuta("N").trusted(true)
                    .idUtenza(9000L + n).build()).getId();
            Long idDominio = domini.saveAndFlush(DominioEntity.builder()
                    .codDominio(String.format("9%010d", n)).abilitato(true).ragioneSociale("test").auxDigit(0)
                    .intermediato(false).scaricaFr(false).build()).getId();

            PosizioneDebitoria posizione = new PosizioneDebitoria();
            posizione.setIdApplicazione(idApplicazione);
            posizione.setIdDominio(idDominio);
            posizione.setCodDocumento("doc-" + n);
            posizione.setDescrizione("test");
            Debitore debitore = new Debitore();
            debitore.setTipo(TipoSoggetto.F);
            debitore.setIdentificativo("RSSMRA80A01H501U");
            debitore.setAnagrafica("Mario Rossi");
            PdDebitore pd = new PdDebitore();
            pd.setDebitore(debitore);
            posizione.addPdDebitore(pd);
            OpzionePagamento opzione = new OpzionePagamento();
            opzione.setTipologia(TipologiaOpzionePagamento.PIANO_RATEALE);
            pd.addOpzionePagamento(opzione);
            aggiungiRata(opzione, rata1, n * 10 + 1);
            aggiungiRata(opzione, rata2, n * 10 + 2);

            PosizioneDebitoria salvata = service.crea(DatiPosizioneDebitoria.da(posizione));
            idPosizione = salvata.getId();
            idPosizioneDebitoria = service.idPosizioneDebitoriaPubblica(salvata);
            idOpzione = salvata.getOpzioniPagamento().get(0).getIdOpzionePagamento();
        });
    }

    @AfterEach
    void chiudi() {
        altro.shutdownNow();
    }

    @Test
    @DisplayName("il blocco richiede una transazione gia' aperta dal chiamante")
    void ilBloccoRichiedeUnaTransazione() {
        assertThatThrownBy(() -> service.bloccaPosizione(idA2A, idPosizioneDebitoria))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    @DisplayName("una posizione inesistente non blocca nulla")
    void posizioneInesistente() {
        assertThat(tx.<Boolean>execute(s -> service.bloccaPosizioneDellaPendenza(idA2A, "assente"))).isFalse();
    }

    @Test
    @DisplayName("due aggiornamenti di rate diverse si accodano e sono conservati entrambi")
    void aggiornamentiDiRateDiverseSiAccodano() throws Exception {
        inCorsa(() -> aggiorna(rata1, "prima"), () -> aggiorna(rata2, "seconda")).get(10, TimeUnit.SECONDS);

        assertThat(causale(rata1)).contains("prima");
        assertThat(causale(rata2)).contains("seconda");
    }

    @Test
    @DisplayName("dopo l'attesa lo stato e' rivalidato e l'operazione rifiutata non scrive nulla")
    void dopoLAttesaLoStatoERivalidato() {
        String causaleIniziale = causale(rata1);

        Future<?> seconda = inCorsa(
                () -> service.registraEsitoPendenza(idA2A, rata1, StatoPendenza.ESEGUITO),
                () -> aggiorna(rata1, "tardiva"));

        assertThatThrownBy(() -> seconda.get(10, TimeUnit.SECONDS))
                .hasCauseInstanceOf(TransizioneStatoNonAmmessaException.class);
        assertThat(causale(rata1)).isEqualTo(causaleIniziale);
    }

    @Test
    @DisplayName("oltre l'attesa massima il blocco fallisce come modifica concorrente")
    void oltreLAttesaMassima() throws Exception {
        CountDownLatch preso = new CountDownLatch(1);
        CountDownLatch rilascia = new CountDownLatch(1);
        ExecutorService titolare = Executors.newSingleThreadExecutor();
        try {
            Future<?> primo = titolare.submit(() -> tx.executeWithoutResult(s -> {
                service.bloccaPosizione(idA2A, idPosizioneDebitoria);
                preso.countDown();
                attendi(rilascia);
            }));
            assertThat(preso.await(5, TimeUnit.SECONDS)).isTrue();
            long inizio = System.nanoTime();

            Future<?> secondo = altro.submit(() -> tx.executeWithoutResult(s -> aggiorna(rata2, "in attesa")));

            assertThatThrownBy(() -> secondo.get(15, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(ModificaConcorrenteException.class);
            assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - inizio)).isBetween(2500L, 8000L);
            rilascia.countDown();
            primo.get(5, TimeUnit.SECONDS);
        } finally {
            rilascia.countDown();
            titolare.shutdownNow();
        }
    }

    @Test
    @DisplayName("ogni scrittura avanza la versione della posizione, anche con il blocco gia' acquisito")
    void ogniScritturaAvanzaLaVersione() {
        verificaAvanzamento(() -> aggiorna(rata1, "nuova"));
        verificaAvanzamento(() -> service.registraImportoSend(idA2A, rata1, 2.5, OffsetDateTime.now()));
        verificaAvanzamento(() -> service.annulla(idA2A, idPosizioneDebitoria, idOpzione));
        verificaAvanzamento(() -> service.ripristina(idA2A, idPosizioneDebitoria, idOpzione));
        verificaAvanzamento(() -> service.ripristina(idA2A, idPosizioneDebitoria, idOpzione));
        verificaAvanzamento(() -> service.annulla(idA2A, idPosizioneDebitoria, idOpzione));
        verificaAvanzamento(() -> service.registraEsitoPendenzaSuOpzioneAnnullataDaCanaleConcorrente(idA2A, rata1,
                StatoPendenza.ESEGUITO, "ricevuta su opzione annullata"));
    }

    private void verificaAvanzamento(Runnable scrittura) {
        long prima = versione();
        tx.executeWithoutResult(s -> {
            service.bloccaPosizione(idA2A, idPosizioneDebitoria);
            scrittura.run();
        });
        assertThat(versione()).isGreaterThan(prima);
    }

    private long versione() {
        return tx.execute(s -> posizioni.findById(idPosizione).orElseThrow().getVersione());
    }

    private String causale(String idPendenza) {
        return tx.execute(s -> CausaleVersamentoCodec.decode(service
                .trovaPendenzaPerIdentificativo(idA2A, idPendenza).orElseThrow().getCausaleVersamento()));
    }

    private Object aggiorna(String idPendenza, String causale) {
        service.bloccaPosizioneDellaPendenza(idA2A, idPendenza);
        AggiornamentoPendenza base = AggiornamentoPendenza.da(
                service.trovaPendenzaPerIdentificativo(idA2A, idPendenza).orElseThrow());
        return service.aggiornaPendenza(idA2A, idPendenza, new AggiornamentoPendenza(base.idPendenza(),
                base.idTipoPendenza(), base.idTipoVersamento(), base.codificaIuvTipoPendenza(), base.importo(),
                base.numeroAvviso(), base.dataValidita(), base.dataScadenzaAvviso(), base.voci(), causale));
    }

    /**
     * Esegue {@code prima} in una transazione che resta aperta finche' {@code seconda}, avviata in
     * un'altra transazione, e' in attesa; poi conclude con commit la prima.
     */
    private Future<?> inCorsa(Supplier<?> prima, Supplier<?> seconda) {
        Future<?>[] concorrente = new Future<?>[1];
        tx.executeWithoutResult(s -> {
            prima.get();
            concorrente[0] = altro.submit(() -> tx.executeWithoutResult(x -> seconda.get()));
            assertThatThrownBy(() -> concorrente[0].get(700, TimeUnit.MILLISECONDS))
                    .isInstanceOf(TimeoutException.class);
        });
        return concorrente[0];
    }

    private static void attendi(CountDownLatch latch) {
        try {
            latch.await(20, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void aggiungiRata(OpzionePagamento opzione, String idPendenza, int numero) {
        String iuv = String.format("3%017d", numero);
        Pendenza pendenza = new Pendenza();
        pendenza.setIdApplicazione(opzione.getPosizioneDebitoria().getIdApplicazione());
        pendenza.setIdPendenza(idPendenza);
        pendenza.setIdTipoPendenza(1L);
        pendenza.setIdTipoVersamento(1L);
        pendenza.setImporto(10.00);
        pendenza.setNumeroAvviso(iuv);
        pendenza.setIuv(iuv);
        pendenza.setSrcIuv(iuv);
        pendenza.setDebitoreIdentificativo("RSSMRA80A01H501U");
        pendenza.setDebitoreAnagrafica("Mario Rossi");
        pendenza.setSrcDebitoreIdentificativo("RSSMRA80A01H501U");
        pendenza.setStato(StatoPendenza.NON_ESEGUITO);
        opzione.addPendenza(pendenza);
        VocePendenza voce = new VocePendenza();
        voce.setIdVocePendenza(idPendenza + "-v");
        voce.setImporto(10.00);
        voce.setDescrizione("test");
        voce.setIndice(1);
        voce.setStato(StatoVocePendenza.NON_ESEGUITO);
        voce.setIdTributo(42L);
        pendenza.addVocePendenza(voce);
    }
}
