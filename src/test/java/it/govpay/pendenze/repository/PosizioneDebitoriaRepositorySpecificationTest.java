package it.govpay.pendenze.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.context.ActiveProfiles;

import it.govpay.pendenze.entity.Debitore;
import it.govpay.pendenze.entity.PdDebitore;
import it.govpay.pendenze.entity.PosizioneDebitoria;
import it.govpay.pendenze.model.TipoSoggetto;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;

/**
 * Issue #52: {@link PosizioneDebitoriaRepository} accetta {@link Specification} costruite dal
 * chiamante, come fa govpay-console-api per la lista delle posizioni.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@EntityScan(basePackages = {"it.govpay.pendenze.entity", "it.govpay.common.entity"})
@EnableJpaRepositories(basePackages = {"it.govpay.pendenze.repository", "it.govpay.common.repository"})
@ActiveProfiles("test")
class PosizioneDebitoriaRepositorySpecificationTest {

    private static final OffsetDateTime ADESSO =
            OffsetDateTime.of(2026, 12, 30, 10, 0, 0, 0, ZoneOffset.ofHours(1));

    private static final long DOMINIO_A = 1L;
    private static final long DOMINIO_B = 2L;
    private static final String MARIO = "RSSMRA80A01H501U";
    private static final String GIOVANNA = "VRDGNN80A01H501W";

    @Autowired
    private TestEntityManager em;

    @Autowired
    private PosizioneDebitoriaRepository repository;

    @Test
    @DisplayName("una Specification su idDominio e su un debitore attivo filtra le posizioni")
    void specificationSuDominioEDebitore() {
        // Mario e' il secondo debitore (in solido): la posizione si trova.
        em.persist(posizione(DOMINIO_A, "doc-a1", GIOVANNA, MARIO));
        // Stesso dominio, altro debitore: esclusa.
        em.persist(posizione(DOMINIO_A, "doc-a2", GIOVANNA));
        // Stesso debitore, altro dominio: esclusa.
        em.persist(posizione(DOMINIO_B, "doc-b1", MARIO));
        // Mario rimosso dalla posizione: esclusa.
        PosizioneDebitoria a3 = posizione(DOMINIO_A, "doc-a3", GIOVANNA, MARIO);
        a3.getPdDebitori().get(1).setDataRimozione(ADESSO);
        em.persist(a3);
        em.flush();
        em.clear();

        Specification<PosizioneDebitoria> spec = dominio(DOMINIO_A).and(debitoreAttivo(MARIO));

        List<PosizioneDebitoria> trovate = repository.findAll(spec);
        assertThat(trovate).extracting(PosizioneDebitoria::getCodDocumento).containsExactly("doc-a1");

        Page<PosizioneDebitoria> pagina = repository.findAll(dominio(DOMINIO_A),
                PageRequest.of(0, 10, Sort.by(Sort.Order.desc("dataCreazione"), Sort.Order.desc("id"))));
        assertThat(pagina.getTotalElements()).isEqualTo(3);
        assertThat(repository.count(spec)).isEqualTo(1);
    }

    private static Specification<PosizioneDebitoria> dominio(long idDominio) {
        return (root, query, cb) -> cb.equal(root.get("idDominio"), idDominio);
    }

    /** Come {@code DA_DEBITORE_ATTIVO}, con una subquery {@code exists} che non duplica le righe. */
    private static Specification<PosizioneDebitoria> debitoreAttivo(String identificativo) {
        return (root, query, cb) -> {
            Subquery<Long> sq = query.subquery(Long.class);
            Root<PdDebitore> d = sq.from(PdDebitore.class);
            sq.select(d.get("id")).where(
                    cb.equal(d.get("posizioneDebitoria"), root),
                    cb.equal(d.get("debitore").get("identificativo"), identificativo),
                    cb.isNull(d.get("dataRimozione")));
            return cb.exists(sq);
        };
    }

    private static PosizioneDebitoria posizione(long idDominio, String codDocumento, String... debitori) {
        PosizioneDebitoria posizione = new PosizioneDebitoria();
        posizione.setIdApplicazione(1L);
        posizione.setCodDocumento(codDocumento);
        posizione.setIdDominio(idDominio);
        posizione.setDescrizione("Posizione " + codDocumento);
        posizione.setDataPubblicazione(LocalDate.of(2026, 12, 30));
        posizione.setDataCreazione(ADESSO);
        posizione.setDataUltimoAggiornamento(ADESSO);
        for (int i = 0; i < debitori.length; i++) {
            Debitore debitore = new Debitore();
            debitore.setTipo(TipoSoggetto.F);
            debitore.setIdentificativo(debitori[i]);
            debitore.setAnagrafica("Debitore " + i);
            PdDebitore pd = new PdDebitore();
            pd.setPosizione(i);
            pd.setDebitore(debitore);
            posizione.addPdDebitore(pd);
        }
        return posizione;
    }
}
