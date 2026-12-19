CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE TABLE mills (
    id              BIGSERIAL PRIMARY KEY,
    code            VARCHAR(64) UNIQUE NOT NULL,
    name            VARCHAR(255) NOT NULL,
    country         VARCHAR(64),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE catalogues (
    id              BIGSERIAL PRIMARY KEY,
    mill_id         BIGINT NOT NULL REFERENCES mills(id),
    code            VARCHAR(128) NOT NULL,
    name            VARCHAR(255) NOT NULL,
    season          VARCHAR(64),
    source_type     VARCHAR(32) NOT NULL, -- WEB_PORTAL, PDF, CSV, JSON
    source_url      TEXT,
    UNIQUE (mill_id, code)
);

CREATE TABLE fabrics (
    id                  BIGSERIAL PRIMARY KEY,
    catalogue_id        BIGINT NOT NULL REFERENCES catalogues(id),
    sku_code            VARCHAR(128) NOT NULL,
    source_url          TEXT,
    raw_image_path      TEXT NOT NULL,
    cropped_image_path  TEXT NOT NULL,
    content_hash        VARCHAR(64) NOT NULL,

    -- Normalized specifications
    composition_text    VARCHAR(255) NOT NULL,
    weight_gsm          INTEGER,
    weight_glm          INTEGER,
    width_cm            INTEGER,
    garment_types       TEXT[] NOT NULL DEFAULT '{}',

    -- Visual & colour attributes (VLM + deterministic)
    base_color          VARCHAR(64),
    base_color_label    VARCHAR(128),
    accent_colors       TEXT[] NOT NULL DEFAULT '{}',
    pattern_type        VARCHAR(64),
    is_patterned        BOOLEAN,
    weave_texture       VARCHAR(64),

    -- Descriptions & full-text search
    raw_description     TEXT,
    visual_summary      TEXT,
    search_tsv          TSVECTOR,

    -- Embeddings (dimensions come from fabric.embedding.* via Flyway placeholders)
    text_embedding      VECTOR(${text_embedding_dim}),
    image_embedding     VECTOR(${image_embedding_dim}),
    embedding_version   VARCHAR(64) NOT NULL,
    image_embedding_version VARCHAR(64),

    active              BOOLEAN NOT NULL DEFAULT TRUE,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (catalogue_id, sku_code)
);

CREATE TABLE fabric_compositions (
    id              BIGSERIAL PRIMARY KEY,
    fabric_id       BIGINT NOT NULL REFERENCES fabrics(id) ON DELETE CASCADE,
    fiber_code      VARCHAR(32) NOT NULL,
    percentage      NUMERIC(5,2) NOT NULL CHECK (percentage > 0 AND percentage <= 100)
);

CREATE TABLE ingestion_jobs (
    id                  BIGSERIAL PRIMARY KEY,
    mill_code           VARCHAR(64) NOT NULL,
    catalogue_code      VARCHAR(128),
    dry_run             BOOLEAN NOT NULL DEFAULT FALSE,
    force_reembed       BOOLEAN NOT NULL DEFAULT FALSE,
    status              VARCHAR(16) NOT NULL, -- PENDING, RUNNING, COMPLETED, FAILED
    items_processed     INTEGER NOT NULL DEFAULT 0,
    items_inserted      INTEGER NOT NULL DEFAULT 0,
    items_updated       INTEGER NOT NULL DEFAULT 0,
    items_skipped       INTEGER NOT NULL DEFAULT 0,
    enrichment_errors   INTEGER NOT NULL DEFAULT 0,
    error_log           TEXT[] NOT NULL DEFAULT '{}',
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    started_at          TIMESTAMPTZ,
    finished_at         TIMESTAMPTZ
);

-- Indexes
CREATE INDEX idx_fabrics_search_tsv ON fabrics USING GIN (search_tsv);
CREATE INDEX idx_fabrics_base_color ON fabrics (base_color);
CREATE INDEX idx_fabrics_pattern_type ON fabrics (pattern_type);
CREATE INDEX idx_fabrics_weight_gsm ON fabrics (weight_gsm);
CREATE INDEX idx_fabrics_garment_types ON fabrics USING GIN (garment_types);
CREATE INDEX idx_fabrics_accent_colors ON fabrics USING GIN (accent_colors);
CREATE INDEX idx_fabrics_sku_trgm ON fabrics USING GIN (sku_code gin_trgm_ops);
CREATE INDEX idx_fabric_comp_fiber_pct ON fabric_compositions (fiber_code, percentage);
CREATE INDEX idx_fabric_comp_fabric ON fabric_compositions (fabric_id);

-- HNSW vector indexes for cosine distance
CREATE INDEX idx_fabrics_text_embedding ON fabrics USING hnsw (text_embedding vector_cosine_ops);
CREATE INDEX idx_fabrics_image_embedding ON fabrics USING hnsw (image_embedding vector_cosine_ops);
