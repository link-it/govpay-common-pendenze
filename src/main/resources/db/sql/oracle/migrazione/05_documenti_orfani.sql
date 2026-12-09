-- ---------------------------------------------------------------------------
-- Ampliamento di documenti.descrizione e sintesi di un documento per ogni
-- versamento "orfano" (id_documento NULL).
--
-- Stesse motivazioni/precondizioni di postgresql/migrazione/05_documenti_orfani.sql
-- (leggere quel file per il dettaglio) — qui solo la sintassi Oracle.
--
-- La causale e' in chiaro: dalla 3.10 il core la salva come testo e la patch
-- 3.10.0 converte il vecchio formato "01 " + base64 (link-it/govpay#929). Se
-- manca o e' vuota la descrizione e' il codice della pendenza, come nella
-- patch 3.11.0 del core.
-- ---------------------------------------------------------------------------

ALTER TABLE documenti MODIFY (descrizione VARCHAR2(1024 CHAR));

-- Oracle non distingue una stringa vuota da NULL: basta NVL.
INSERT INTO documenti (id, id_dominio, id_applicazione, cod_documento, descrizione,
                       id_unita_operativa, data_creazione, data_ultimo_aggiornamento)
SELECT
    seq_documenti.NEXTVAL,
    v.id_dominio,
    v.id_applicazione,
    'MIGR-' || v.id,
    NVL(v.causale_versamento, v.cod_versamento_ente),
    -- Il documento e il suo unico versamento hanno lo stesso beneficiario e le
    -- stesse date: la UO si copia com'e' (l'id della UO EC resta l'id della UO EC).
    -- Le date ACA del documento restano NULL: non si ricavano dalle date dei
    -- versamenti (vedi 06).
    v.id_uo,
    v.data_creazione,
    v.data_ora_ultimo_aggiornamento
FROM versamenti v
WHERE v.id_documento IS NULL;

UPDATE versamenti v
SET id_documento = (
    SELECT d.id FROM documenti d WHERE d.cod_documento = 'MIGR-' || v.id
)
WHERE v.id_documento IS NULL;
