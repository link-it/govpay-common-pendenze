package it.govpay.pendenze.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.context.ActiveProfiles;

import it.govpay.pendenze.criteri.OffsetPageRequest;
import it.govpay.pendenze.entity.Debitore;
import it.govpay.pendenze.entity.OpzionePagamento;
import it.govpay.pendenze.entity.PdDebitore;
import it.govpay.pendenze.entity.Pendenza;
import it.govpay.pendenze.entity.PosizioneDebitoria;
import it.govpay.pendenze.model.StatoOpzionePagamento;
import it.govpay.pendenze.model.StatoPendenza;
import it.govpay.pendenze.model.TipoSoggetto;
import it.govpay.pendenze.model.TipologiaOpzionePagamento;
import it.govpay.pendenze.scadenza.OrdinamentoScadenza;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Order;
import jakarta.persistence.criteria.Root;

/**
 * Ordinamento per scadenza effettiva delle pendenze: la prima tra la scadenza della pendenza e
 * quella dell'opzione, giorno per giorno, senza scadenza in fondo e a parita' per chiave primaria.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@EntityScan(basePackages = {"it.govpay.pendenze.entity", "it.govpay.common.entity"})
@EnableJpaRepositories(basePackages = {"it.govpay.pendenze.repository", "it.govpay.common.repository"})
@ActiveProfiles("test")
class OrdinamentoScadenzaEffettivaTest {

    private static final OffsetDateTime ADESSO = OffsetDateTime.of(2029, 11, 8, 10, 0, 0, 0, ZoneOffset.ofHours(1));
    private static final OffsetDateTime OGGI_INIZIO = OffsetDateTime.of(2029, 11, 8, 0, 0, 0, 0, ZoneOffset.ofHours(1));
    private static final LocalDate OGGI = LocalDate.of(2029, 11, 8);

    @Autowired
    private TestEntityManager em;
    @Autowired
    private PendenzaRepository pendenzaRepository;

    /**
     * a: pendenza 12/01 e opzione 02/01; b: 08/01 e 16/01; c: solo pendenza 05/01; d: solo opzione
     * 03/01; g: 08/01 e 08/01 (coincide con b); h: senza opzione, pendenza 20/01; e, f: nessuna scadenza;
     * i: solo pendenza 31/12/2029 (anno precedente); j: pendenza 01/02/2030 e opzione 01/03/2030 (mese
     * diverso, giorno piu' basso). Inserite in questo ordine, che e' anche l'ordine delle chiavi primarie.
     */
    private void scenario() {
        pendenza("a", giorno(12), giorno(2));
        pendenza("b", giorno(8), giorno(16));
        pendenza("c", giorno(5), null);
        pendenza("d", null, giorno(3));
        pendenza("g", giorno(8), giorno(8));
        pendenzaSenzaOpzione("h", giorno(20));
        pendenza("e", null, null);
        pendenza("f", null, null);
        pendenza("i", LocalDate.of(2029, 12, 31), null);
        pendenza("j", LocalDate.of(2030, 2, 1), LocalDate.of(2030, 3, 1));
        em.flush();
        em.clear();
    }

    private static LocalDate giorno(int giornoDiGennaio) {
        return LocalDate.of(2030, 1, giornoDiGennaio);
    }

    private List<String> ordinate(Sort sort, boolean conConteggio, int perPagina) {
        List<String> ids = new ArrayList<>();
        for (long offset = 0;; offset += perPagina) {
            Pageable pageable = OffsetPageRequest.of(offset, perPagina + (conConteggio ? 0 : 1),
                    OrdinamentoScadenza.espandi(sort));
            List<Pendenza> pagina = conConteggio
                    ? pendenzaRepository.cercaFiltrate(1L, null, null, null, null, null, null, null, null, null,
                            null, OGGI_INIZIO, null, null, OGGI, pageable).getContent()
                    : pendenzaRepository.cercaFiltrateSenzaConteggio(1L, null, null, null, null, null, null, null,
                            null, null, null, OGGI_INIZIO, null, null, OGGI, pageable);
            pagina.stream().limit(perPagina).forEach(p -> ids.add(p.getIdPendenza()));
            if (pagina.size() < perPagina + (conConteggio ? 0 : 1) || pagina.isEmpty()) {
                return ids;
            }
        }
    }

    private static final Sort CRESCENTE = Sort.by(Sort.Order.asc(OrdinamentoScadenza.SCADENZA_EFFETTIVA));
    private static final Sort DECRESCENTE = Sort.by(Sort.Order.desc(OrdinamentoScadenza.SCADENZA_EFFETTIVA));

    @Test
    @DisplayName("Crescente: la scadenza piu' vicina tra pendenza e opzione, a parita' la chiave, senza scadenza in fondo")
    void crescente() {
        scenario();

        assertThat(ordinate(CRESCENTE, true, 100)).containsExactly("i", "a", "d", "c", "b", "g", "h", "j", "e", "f");
    }

    @Test
    @DisplayName("Decrescente: la scadenza piu' lontana per prima, senza scadenza ancora in fondo, a parita' la chiave crescente")
    void decrescente() {
        scenario();

        assertThat(ordinate(DECRESCENTE, true, 100)).containsExactly("j", "h", "b", "g", "c", "d", "a", "i", "e", "f");
    }

    @Test
    @DisplayName("Con e senza conteggio, anche una pendenza per pagina: stesso ordine, nessun salto o ripetizione")
    void paginazioneStabile() {
        scenario();

        for (Sort sort : List.of(CRESCENTE, DECRESCENTE)) {
            List<String> attesa = ordinate(sort, true, 100);
            assertThat(attesa).hasSize(10);
            assertThat(ordinate(sort, true, 1)).isEqualTo(attesa);
            assertThat(ordinate(sort, false, 1)).isEqualTo(attesa);
            assertThat(ordinate(sort, true, 3)).isEqualTo(attesa);
            assertThat(ordinate(sort, false, 3)).isEqualTo(attesa);
        }
    }

    @Test
    @DisplayName("Dopo un altro criterio richiesto, la chiave primaria e' l'ultimo")
    void chiaveDopoGliAltriCriteri() {
        scenario();

        Sort sort = Sort.by(Sort.Order.desc("importo"), Sort.Order.asc(OrdinamentoScadenza.SCADENZA_EFFETTIVA));

        assertThat(ordinate(sort, true, 100)).containsExactly("i", "a", "d", "c", "b", "g", "h", "j", "e", "f");
    }

    @Test
    @DisplayName("La stessa regola con Criteria API: stesso ordine della query JPQL")
    void criteriaApiComeLaQuery() {
        scenario();

        for (boolean ascendente : new boolean[] {true, false}) {
            CriteriaBuilder cb = em.getEntityManager().getCriteriaBuilder();
            CriteriaQuery<Pendenza> query = cb.createQuery(Pendenza.class);
            Root<Pendenza> root = query.from(Pendenza.class);
            var opzione = root.join("opzionePagamento", JoinType.LEFT);
            List<Order> ordini = new ArrayList<>(OrdinamentoScadenza.ordini(cb, root.get("dataScadenza"),
                    opzione.get("dataScadenza"), ascendente));
            ordini.add(cb.asc(root.get("id")));
            List<String> ids = em.getEntityManager().createQuery(query.select(root).orderBy(ordini))
                    .getResultList().stream().map(Pendenza::getIdPendenza).toList();

            assertThat(ids).isEqualTo(ordinate(ascendente ? CRESCENTE : DECRESCENTE, true, 100));
        }
    }

    private void pendenza(String idPendenza, LocalDate scadenzaPendenza, LocalDate scadenzaOpzione) {
        PosizioneDebitoria posizione = new PosizioneDebitoria();
        posizione.setIdApplicazione(1L);
        posizione.setCodDocumento("doc-" + idPendenza);
        posizione.setIdDominio(1L);
        posizione.setDescrizione("test");
        posizione.setDataPubblicazione(OGGI);
        posizione.setDataCreazione(ADESSO);
        posizione.setDataUltimoAggiornamento(ADESSO);
        Debitore debitore = new Debitore();
        debitore.setTipo(TipoSoggetto.F);
        debitore.setIdentificativo("RSSMRA80A01H501U");
        debitore.setAnagrafica("Debitore");
        PdDebitore pd = new PdDebitore();
        pd.setPosizione(0);
        pd.setDebitore(debitore);
        posizione.addPdDebitore(pd);
        OpzionePagamento opzione = new OpzionePagamento();
        opzione.setIdOpzionePagamento(UUID.randomUUID());
        opzione.setTipologia(TipologiaOpzionePagamento.SOLUZIONE_UNICA);
        opzione.setStato(StatoOpzionePagamento.DISPONIBILE);
        opzione.setDataCreazione(ADESSO);
        opzione.setDataUltimoAggiornamento(ADESSO);
        opzione.setDataScadenza(scadenzaOpzione);
        pd.addOpzionePagamento(opzione);
        opzione.addPendenza(nuovaPendenza(idPendenza, scadenzaPendenza));
        em.persist(posizione);
        em.flush();
    }

    private void pendenzaSenzaOpzione(String idPendenza, LocalDate scadenzaPendenza) {
        em.persist(nuovaPendenza(idPendenza, scadenzaPendenza));
        em.flush();
    }

    private Pendenza nuovaPendenza(String idPendenza, LocalDate scadenza) {
        Pendenza pendenza = new Pendenza();
        pendenza.setIdDominio(1L);
        pendenza.setIdApplicazione(1L);
        pendenza.setIdPendenza(idPendenza);
        pendenza.setIdTipoPendenza(1L);
        pendenza.setIdTipoVersamento(1L);
        pendenza.setNumeroRata(1);
        pendenza.setImporto(100.50);
        String numero = "3000000000" + String.format("%08d", Math.abs(idPendenza.hashCode()) % 100000000);
        pendenza.setNumeroAvviso(numero);
        pendenza.setIuv(numero);
        pendenza.setSrcIuv(numero);
        pendenza.setStato(StatoPendenza.NON_ESEGUITO);
        pendenza.setDataCreazione(ADESSO);
        pendenza.setDataUltimoAggiornamento(ADESSO);
        pendenza.setDataScadenza(scadenza == null ? null
                : OffsetDateTime.of(scadenza.atTime(12, 0), ZoneOffset.ofHours(1)));
        return pendenza;
    }
}
