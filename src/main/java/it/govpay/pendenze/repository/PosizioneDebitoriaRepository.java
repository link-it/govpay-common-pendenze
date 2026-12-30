package it.govpay.pendenze.repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import it.govpay.pendenze.entity.PosizioneDebitoria;

/**
 * Repository Spring Data per {@link PosizioneDebitoria}.
 *
 * <p>Estende {@link JpaSpecificationExecutor} per le ricerche libere dei back-office (es.
 * govpay-console-api), come {@link PendenzaRepository}: filtri, visibilita' per operatore e
 * paginazione restano nel chiamante (issue #52).</p>
 */
public interface PosizioneDebitoriaRepository extends JpaRepository<PosizioneDebitoria, Long>,
        JpaSpecificationExecutor<PosizioneDebitoria> {

    /** {@code from}+{@code where} condivisi dalle ricerche per debitore: solo debitori attivi (non rimossi). */
    String DA_DEBITORE_ATTIVO = "from PosizioneDebitoria p join p.pdDebitori d "
            + "where p.idApplicazione = :idApplicazione and d.debitore.identificativo = :idDebitore "
            + "and d.dataRimozione is null";

    /**
     * Cerca per la chiave logica reale a tre colonne (applicazione + dominio + business key).
     * {@code idA2A}/{@code idPosizioneDebitoria} (il pubblico IUPD) non sono colonne proprie di
     * {@code PosizioneDebitoria} — la decomposizione del secondo (via
     * {@code it.govpay.pendenze.identificativo.IdentificatorePosizioneDebitoria}) e la risoluzione
     * del primo sono compito del chiamante ({@code PosizioneDebitoriaService}), prima di arrivare
     * qui.
     *
     * <p><b>Non filtra per {@link PosizioneDebitoria#getDataPubblicazione()}</b> (non riaprire
     * senza rileggere §24/§27 di {@code proposta-modello-nativo-v3.md}): lo YAML v3 dice che una
     * posizione non ancora pubblicata "si comporta come se non esistesse per qualsiasi
     * ricerca/pagamento <i>esterno</i>... resta invece sempre visibile e gestibile per
     * l'applicazione che l'ha creata". Ogni chiamante di questo metodo (tramite
     * {@code PosizioneDebitoriaService}) e' sempre l'applicazione proprietaria, identificata da
     * {@code idApplicazione}/{@code idA2A} — mai un consumatore realmente esterno (es. la
     * verifica pagamento verso il Nodo dei Pagamenti, che non passa da questa API e non esiste
     * ancora come servizio). Filtrare qui avrebbe nascosto la posizione proprio a chi la spec
     * dice debba vederla sempre.</p>
     *
     * @param idApplicazione FK verso l'anagrafica esterna del gestionale responsabile
     * @param idDominio      FK verso l'anagrafica esterna del dominio creditore
     * @param codDocumento   business key scelta dal gestionale
     * @return la posizione, se esiste
     */
    Optional<PosizioneDebitoria> findByIdApplicazioneAndIdDominioAndCodDocumento(Long idApplicazione, Long idDominio,
            String codDocumento);

    /**
     * @param idApplicazione FK verso l'anagrafica esterna del gestionale responsabile
     * @param idDominio      FK verso l'anagrafica esterna del dominio creditore
     * @param codDocumento   business key scelta dal gestionale
     * @return {@code true} se esiste gia' una posizione con questa chiave logica
     */
    boolean existsByIdApplicazioneAndIdDominioAndCodDocumento(Long idApplicazione, Long idDominio,
            String codDocumento);

    /**
     * Ricerca per debitore ({@code GET /posizioni-debitorie/{idA2A}} dello YAML v3:
     * {@code idDebitore} e' l'unico criterio di ricerca ammesso, oltre a {@code idA2A}).
     * Trova la posizione se l'identificativo corrisponde a <b>qualunque</b> debitore in
     * {@code pdDebitori} attivi (i debitori rimossi logicamente non contano), non solo al primo. {@code distinct} evita duplicati se piu' debitori
     * della stessa posizione avessero — per un dato scorretto — lo stesso identificativo.
     *
     * <p>Non filtra per {@link PosizioneDebitoria#getDataPubblicazione()} — vedi Javadoc di
     * {@link #findByIdApplicazioneAndIdDominioAndCodDocumento}.</p>
     *
     * @param idApplicazione FK verso l'anagrafica esterna del gestionale responsabile
     * @param idDebitore     identificativo (codice fiscale/partita IVA) di un debitore
     * @param pageable       paginazione e ordinamento richiesti
     * @return la pagina di posizioni debitorie che rispettano il filtro
     */
    @Query(value = "select distinct p " + DA_DEBITORE_ATTIVO,
            countQuery = "select count(distinct p) " + DA_DEBITORE_ATTIVO)
    Page<PosizioneDebitoria> findDistinctByIdApplicazioneAndPdDebitori_Debitore_Identificativo(
            @Param("idApplicazione") Long idApplicazione, @Param("idDebitore") String idDebitore,
            Pageable pageable);

    /**
     * Come {@link #findDistinctByIdApplicazioneAndPdDebitori_Debitore_Identificativo}, ma senza
     * {@code COUNT(*)}: usata per la paginazione a offset con {@code total=false}. Un
     * {@code List} (invece di {@code Page}) con {@link Pageable} non fa eseguire a Spring Data
     * la query di conteggio — il chiamante passa {@code limit + 1} come dimensione di pagina
     * per determinare l'esistenza di una pagina successiva (vedi
     * {@link it.govpay.pendenze.criteri.PaginaSenzaConteggio}).
     */
    @Query("select distinct p " + DA_DEBITORE_ATTIVO)
    List<PosizioneDebitoria> findAllDistinctByIdApplicazioneAndPdDebitori_Debitore_Identificativo(
            @Param("idApplicazione") Long idApplicazione, @Param("idDebitore") String idDebitore,
            Pageable pageable);

    /**
     * Paginazione a cursore (keyset), ordinamento fisso {@code dataCreazione DESC, id DESC}
     * (non influenzato da {@code sort}, coerente con lo YAML v3). Il predicato keyset e'
     * omesso (tramite i parametri {@code null}) alla prima pagina, dove il chiamante non ha
     * ancora un cursore. Il chiamante passa {@code limit + 1} come {@code Pageable} per
     * determinare l'esistenza di una pagina successiva.
     *
     * @param cursorDataCreazione {@code dataCreazione} dell'ultimo elemento della pagina
     *                            precedente, o {@code null} alla prima pagina
     * @param cursorId            {@code id} dell'ultimo elemento della pagina precedente, o
     *                            {@code null} alla prima pagina
     */
    @Query("select distinct p from PosizioneDebitoria p join p.pdDebitori d "
            + "where p.idApplicazione = :idApplicazione and d.debitore.identificativo = :idDebitore "
            + "and d.dataRimozione is null "
            + "and (:cursorDataCreazione is null or p.dataCreazione < :cursorDataCreazione "
            + "or (p.dataCreazione = :cursorDataCreazione and p.id < :cursorId)) "
            + "order by p.dataCreazione desc, p.id desc")
    List<PosizioneDebitoria> findByIdApplicazioneAndPdDebitori_Debitore_IdentificativoDaCursore(
            @Param("idApplicazione") Long idApplicazione, @Param("idDebitore") String idDebitore,
            @Param("cursorDataCreazione") OffsetDateTime cursorDataCreazione, @Param("cursorId") Long cursorId,
            Pageable pageable);

    /**
     * Inizializza i debitori (e la loro anagrafica) di una posizione gia' caricata. Ha effetto solo se
     * chiamata nella stessa transazione in cui la posizione e' stata letta: la query
     * restituisce la stessa istanza gestita e ne riempie la collezione. Usata da
     * {@code PosizioneDebitoriaService#trovaPendenzaCompletaPerId}, dopo
     * {@link PendenzaRepository#findByIdConVociEOpzione}.
     *
     * @param posizione posizione gestita dal persistence context corrente
     * @return la stessa posizione, con i debitori caricati
     */
    @Query("select p from PosizioneDebitoria p left join fetch p.pdDebitori d left join fetch d.debitore where p = :posizione")
    PosizioneDebitoria caricaDebitori(@Param("posizione") PosizioneDebitoria posizione);

    /** Chiave interna della posizione con questa chiave logica, senza caricare l'aggregato. */
    @Query("select p.id from PosizioneDebitoria p where p.idApplicazione = :idApplicazione "
            + "and p.idDominio = :idDominio and p.codDocumento = :codDocumento")
    Optional<Long> findIdByChiave(@Param("idApplicazione") Long idApplicazione, @Param("idDominio") Long idDominio,
            @Param("codDocumento") String codDocumento);

    /** Chiave interna della posizione di una pendenza, senza caricare l'aggregato. */
    @Query("select v.opzionePagamento.pdDebitore.posizioneDebitoria.id from Pendenza v where v.id = :id")
    Optional<Long> findIdByIdPendenzaInterno(@Param("id") Long id);

    /** Come {@link #findIdByIdPendenzaInterno}, dall'identificativo della pendenza nel gestionale. */
    @Query("select v.opzionePagamento.pdDebitore.posizioneDebitoria.id from Pendenza v "
            + "where v.idApplicazione = :idApplicazione and v.idPendenza = :idPendenza")
    Optional<Long> findIdByPendenza(@Param("idApplicazione") Long idApplicazione,
            @Param("idPendenza") String idPendenza);

    /** Chiave interna della posizione di un'opzione di pagamento, senza caricare l'aggregato. */
    @Query("select o.pdDebitore.posizioneDebitoria.id from OpzionePagamento o "
            + "where o.idOpzionePagamento = :idOpzionePagamento")
    Optional<Long> findIdByOpzionePagamento(@Param("idOpzionePagamento") UUID idOpzionePagamento);
}
