-- Personal knowledge base RAG schema (PostgreSQL 16 + pgvector 0.8+ + pg_trgm)
-- Vector dimension is fixed at 1024 here; it must match kb.ai.embedding-dim.
-- Changing the embedding model or dimension requires rebuilding chunks/vectors.

CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE TABLE IF NOT EXISTS sys_user (
    id            BIGINT PRIMARY KEY,
    username      VARCHAR(64) NOT NULL UNIQUE,
    password_hash VARCHAR(100) NOT NULL,
    display_name  VARCHAR(100),
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS kb_space (
    id              BIGINT PRIMARY KEY,
    user_id         BIGINT NOT NULL REFERENCES sys_user(id),
    name            VARCHAR(120) NOT NULL,
    description     VARCHAR(500),
    embedding_model VARCHAR(120) NOT NULL,
    embedding_dim   INTEGER NOT NULL DEFAULT 1024,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted         SMALLINT NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_kb_space_user ON kb_space (user_id) WHERE deleted = 0;

CREATE TABLE IF NOT EXISTS kb_document (
    id              BIGINT PRIMARY KEY,
    kb_id           BIGINT NOT NULL REFERENCES kb_space(id),
    user_id         BIGINT NOT NULL,
    file_name       VARCHAR(255) NOT NULL,
    file_ext        VARCHAR(16) NOT NULL,
    content_type    VARCHAR(120),
    file_size       BIGINT NOT NULL,
    file_md5        CHAR(32) NOT NULL,
    storage_path    VARCHAR(500) NOT NULL,
    parse_status    SMALLINT NOT NULL DEFAULT 0,
    retry_count     INTEGER NOT NULL DEFAULT 0,
    error_msg       VARCHAR(1000),
    chunk_count     INTEGER NOT NULL DEFAULT 0,
    task_updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted         SMALLINT NOT NULL DEFAULT 0,
    CONSTRAINT ck_kb_document_parse_status CHECK (parse_status IN (0, 1, 2, 3))
);

-- MD5 idempotency only among non-deleted documents of the same knowledge base.
CREATE UNIQUE INDEX IF NOT EXISTS uk_kb_document_md5
    ON kb_document (kb_id, file_md5) WHERE deleted = 0;
CREATE INDEX IF NOT EXISTS idx_kb_document_kb
    ON kb_document (kb_id, deleted, parse_status);
CREATE INDEX IF NOT EXISTS idx_kb_document_task
    ON kb_document (parse_status, task_updated_at) WHERE deleted = 0;

CREATE TABLE IF NOT EXISTS kb_document_chunk (
    id              BIGINT PRIMARY KEY,
    kb_id           BIGINT NOT NULL,
    doc_id          BIGINT NOT NULL,
    parent_chunk_id BIGINT,
    chunk_type      SMALLINT NOT NULL,
    chunk_index     INTEGER NOT NULL,
    token_count     INTEGER NOT NULL,
    content         TEXT NOT NULL,
    metadata        JSONB NOT NULL DEFAULT '{}'::jsonb,
    embedding       vector(1024),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uk_chunk_doc_index UNIQUE (doc_id, chunk_index),
    CONSTRAINT ck_chunk_type CHECK (chunk_type IN (0, 1)),
    CONSTRAINT ck_chunk_parent CHECK (
        (chunk_type = 0 AND parent_chunk_id IS NULL) OR
        (chunk_type = 1 AND parent_chunk_id IS NOT NULL)
    )
);

CREATE INDEX IF NOT EXISTS idx_chunk_kb_type
    ON kb_document_chunk (kb_id, chunk_type);
CREATE INDEX IF NOT EXISTS idx_chunk_parent
    ON kb_document_chunk (parent_chunk_id) WHERE parent_chunk_id IS NOT NULL;

-- HNSW cosine index; partial so parent chunks (embedding IS NULL) are skipped.
CREATE INDEX IF NOT EXISTS idx_chunk_embedding_hnsw
    ON kb_document_chunk USING hnsw (embedding vector_cosine_ops)
    WITH (m = 16, ef_construction = 64)
    WHERE embedding IS NOT NULL;

-- pg_trgm keyword branch, child chunks only.
CREATE INDEX IF NOT EXISTS idx_chunk_content_trgm
    ON kb_document_chunk USING gin (content gin_trgm_ops)
    WHERE chunk_type = 1;

CREATE TABLE IF NOT EXISTS chat_session (
    id         BIGINT PRIMARY KEY,
    user_id    BIGINT NOT NULL REFERENCES sys_user(id),
    title      VARCHAR(200) NOT NULL DEFAULT '新对话',
    kb_ids     BIGINT[] NOT NULL DEFAULT '{}',
    summary    TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted    SMALLINT NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_chat_session_user
    ON chat_session (user_id, deleted, updated_at DESC);

CREATE TABLE IF NOT EXISTS chat_message (
    id                BIGINT PRIMARY KEY,
    session_id        BIGINT NOT NULL REFERENCES chat_session(id),
    user_id           BIGINT NOT NULL,
    role              VARCHAR(16) NOT NULL,
    content           TEXT NOT NULL DEFAULT '',
    status            VARCHAR(16) NOT NULL DEFAULT 'success',
    citations         JSONB,
    model             VARCHAR(120),
    prompt_tokens     INTEGER,
    completion_tokens INTEGER,
    total_tokens      INTEGER,
    first_token_ms    BIGINT,
    total_ms          BIGINT,
    error_msg         VARCHAR(1000),
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_chat_message_status CHECK (status IN ('generating', 'success', 'cancelled', 'failed'))
);

CREATE INDEX IF NOT EXISTS idx_chat_message_session
    ON chat_message (session_id, id);
CREATE INDEX IF NOT EXISTS idx_chat_message_generating
    ON chat_message (status) WHERE status = 'generating';
