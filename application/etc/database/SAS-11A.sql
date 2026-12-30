-- Effective-dated membership: a symbol belongs to an index on date D when
-- ic_valid_from <= D AND (ic_valid_to IS NULL OR ic_valid_to > D). ic_valid_to is exclusive.
CREATE TABLE IF NOT EXISTS stock_analysis.index_constituent (
    ic_index_id INTEGER NOT NULL REFERENCES stock_analysis.index(id_index),
    ic_symbol VARCHAR(20) NOT NULL,
    ic_company_name VARCHAR(200) NOT NULL,
    ic_industry VARCHAR(100) NOT NULL,
    ic_isin VARCHAR(12) NOT NULL,
    ic_valid_from DATE NOT NULL,
    ic_valid_to DATE,
    row_create_dt TIMESTAMP DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'UTC'),
    PRIMARY KEY (ic_index_id, ic_symbol, ic_valid_from),
    CHECK (ic_valid_to IS NULL OR ic_valid_to > ic_valid_from)
);

CREATE INDEX IF NOT EXISTS index_constituent_symbol_idx
    ON stock_analysis.index_constituent (ic_symbol);
