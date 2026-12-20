package it.govpay.pendenze.scadenza;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.List;

import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.JpaSort;

import org.hibernate.query.criteria.HibernateCriteriaBuilder;

import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Order;
import jakarta.persistence.criteria.Path;

/**
 * Ordinamento per scadenza effettiva di una pendenza: la prima tra la scadenza della pendenza
 * e quella della sua opzione di pagamento, come {@link Scadenze#risolviDataScadenzaEffettiva}.
 *
 * <p>Il valore e' un giorno: la scadenza della pendenza e' ridotta al giorno nel fuso del
 * database, senza conversioni di tipo. Le pendenze senza alcuna scadenza stanno sempre in fondo, in ordine crescente e
 * decrescente. A parita' di scadenza l'ordine e' deterministico grazie alla chiave primaria,
 * aggiunta come ultimo criterio.</p>
 *
 * <p>La variante JPQL ({@link #espandi}) serve alle query dei repository, la variante Criteria
 * ({@link #espressione}, {@link #ordini}) alle {@code Specification}.</p>
 */
public final class OrdinamentoScadenza {

    /** Nome logico del criterio, da usare in {@link Sort} per ordinare per scadenza effettiva. */
    public static final String SCADENZA_EFFETTIVA = "scadenzaEffettiva";

    private static final String PENDENZA = "p.dataScadenza";
    private static final String OPZIONE = "ope.dataScadenza";
    private static final String GIORNO_PENDENZA = giornoJpql(PENDENZA);
    private static final String GIORNO_OPZIONE = giornoJpql(OPZIONE);

    /**
     * Scadenza effettiva in JPQL come intero {@code aaaammgg}; alias {@code p} per la pendenza,
     * {@code ope} per la sua opzione (left join). Il giorno e' costruito con anno, mese e giorno,
     * senza convertire il tipo: un {@code cast} a data non toglie l'ora su tutti i database
     * (su Oracle il tipo {@code DATE} la conserva), il troncamento di Hibernate passa invece
     * per conversioni di testo e fuso diverse da dialetto a dialetto.
     */
    static final String ESPRESSIONE_JPQL = "case when " + PENDENZA + " is null then " + GIORNO_OPZIONE
            + " when " + OPZIONE + " is null then " + GIORNO_PENDENZA
            + " when " + GIORNO_OPZIONE + " < " + GIORNO_PENDENZA + " then " + GIORNO_OPZIONE
            + " else " + GIORNO_PENDENZA + " end";

    private static String giornoJpql(String percorso) {
        return "(year(" + percorso + ") * 10000 + month(" + percorso + ") * 100 + day(" + percorso + "))";
    }

    /** 1 se nessuna scadenza e' valorizzata, 0 altrimenti: ordinata per prima, manda in fondo le senza scadenza. */
    static final String SENZA_SCADENZA_JPQL = "(case when " + PENDENZA + " is null and " + OPZIONE
            + " is null then 1 else 0 end)";

    private OrdinamentoScadenza() {
    }

    /**
     * Traduce {@link #SCADENZA_EFFETTIVA} nelle espressioni JPQL e aggiunge {@code id} come
     * ultimo criterio, se non c'e' gia'. Gli altri criteri restano invariati.
     */
    public static Sort espandi(Sort sort) {
        List<Sort.Order> ordini = new ArrayList<>();
        boolean conId = false;
        for (Sort.Order ordine : sort) {
            if (SCADENZA_EFFETTIVA.equals(ordine.getProperty())) {
                ordini.add(JpaSort.unsafe(Sort.Direction.ASC, SENZA_SCADENZA_JPQL).getOrderFor(SENZA_SCADENZA_JPQL));
                ordini.add(JpaSort.unsafe(ordine.getDirection(), "(" + ESPRESSIONE_JPQL + ")")
                        .getOrderFor("(" + ESPRESSIONE_JPQL + ")"));
            } else {
                ordini.add(ordine);
                conId |= "id".equals(ordine.getProperty());
            }
        }
        if (!conId) {
            ordini.add(Sort.Order.asc("id"));
        }
        return Sort.by(ordini);
    }

    /**
     * Scadenza effettiva come espressione Criteria: un intero {@code aaaammgg}, {@code null} se
     * nessuna scadenza e' valorizzata. Anno, mese e giorno sono funzioni del
     * {@code CriteriaBuilder} di Hibernate.
     */
    public static Expression<Integer> espressione(CriteriaBuilder cb, Path<OffsetDateTime> scadenzaPendenza,
            Path<LocalDate> scadenzaOpzione) {
        Expression<Integer> giornoPendenza = giorno((HibernateCriteriaBuilder) cb, scadenzaPendenza);
        Expression<Integer> giornoOpzione = giorno((HibernateCriteriaBuilder) cb, scadenzaOpzione);
        return cb.<Integer>selectCase()
                .when(cb.isNull(scadenzaPendenza), giornoOpzione)
                .when(cb.isNull(scadenzaOpzione), giornoPendenza)
                .when(cb.lessThan(giornoOpzione, giornoPendenza), giornoOpzione)
                .otherwise(giornoPendenza);
    }

    private static Expression<Integer> giorno(HibernateCriteriaBuilder cb,
            Expression<? extends TemporalAccessor> data) {
        return cb.sum(cb.sum(cb.prod(cb.year(data), 10000), cb.prod(cb.month(data), 100)), cb.day(data));
    }

    /**
     * Criteri per scadenza effettiva: prima le pendenze con una scadenza, poi la scadenza nella
     * direzione richiesta; in fondo quelle senza scadenza in entrambe le direzioni.
     *
     * <p>Restituisce solo i due criteri della scadenza, a differenza di {@link #espandi}: il
     * chiamante deve aggiungere la chiave primaria come ultimo criterio, dopo tutti gli eventuali
     * altri ordinamenti richiesti, per rendere stabile la paginazione.</p>
     */
    public static List<Order> ordini(CriteriaBuilder cb, Path<OffsetDateTime> scadenzaPendenza,
            Path<LocalDate> scadenzaOpzione, boolean ascendente) {
        Expression<Integer> senzaScadenza = cb.<Integer>selectCase()
                .when(cb.and(cb.isNull(scadenzaPendenza), cb.isNull(scadenzaOpzione)), 1)
                .otherwise(0);
        Expression<Integer> effettiva = espressione(cb, scadenzaPendenza, scadenzaOpzione);
        return List.of(cb.asc(senzaScadenza), ascendente ? cb.asc(effettiva) : cb.desc(effettiva));
    }
}
