-- ---------------------------------------------------------------------------
-- Ampliamento di documenti.descrizione e sintesi di un documento per ogni
-- versamento "orfano" (id_documento NULL).
--
-- Stesse motivazioni/precondizioni di postgresql/migrazione/05_documenti_orfani.sql
-- (leggere quel file per il dettaglio) — qui solo la sintassi MySQL.
--
-- La causale e' in chiaro: dalla 3.10 il core la salva come testo e la patch
-- 3.10.0 converte il vecchio formato "01 " + base64 (link-it/govpay#929). Se
-- manca o e' vuota la descrizione e' il codice della pendenza, come nella
-- patch 3.11.0 del core.
-- ---------------------------------------------------------------------------

ALTER TABLE documenti MODIFY COLUMN descrizione VARCHAR(1024) NOT NULL COMMENT 'Descrizione del documento';

-- id non specificato: AUTO_INCREMENT lo assegna da solo.
INSERT INTO documenti (id_dominio, id_applicazione, cod_documento, descrizione,
                       id_unita_operativa, data_creazione, data_ultimo_aggiornamento)
SELECT
    v.id_dominio,
    v.id_applicazione,
    CONCAT('MIGR-', v.id),
    COALESCE(NULLIF(v.causale_versamento, ''), v.cod_versamento_ente),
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
JOIN documenti d ON d.cod_documento = CONCAT('MIGR-', v.id)
SET v.id_documento = d.id
WHERE v.id_documento IS NULL;
