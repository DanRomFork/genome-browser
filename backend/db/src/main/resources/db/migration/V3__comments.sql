-- Comments: threads, their anchors and their comments.
-- Thread and comment ids are client-generated UUIDs (D12); anchor ids are database identities, never exposed.
-- Times are supplied by the application; no column defaults to now().
-- Lock order for comment writes: app_user row, then thread row, then comment rows (account writes take the
-- login-key advisory lock before app_user and never lock threads or comments).

CREATE EXTENSION IF NOT EXISTS btree_gist;

-- Lets anchor_version reference a sequence together with its assembly.
ALTER TABLE sequence ADD CONSTRAINT sequence_id_assembly_id_key UNIQUE (id, assembly_id);

CREATE TABLE thread (
  id                uuid        PRIMARY KEY,
  created_by        bigint      NOT NULL REFERENCES app_user (id),
  created_at        timestamptz NOT NULL,
  last_activity_at  timestamptz NOT NULL,
  -- Derived from the thread's comments; rewritten in the same transaction as every comment write.
  status            text        NOT NULL CHECK (status IN ('visible', 'hidden', 'deleted')),
  comment_count     integer     NOT NULL CHECK (comment_count >= 0),     -- visible comments
  preview           text        CHECK (char_length(preview) BETWEEN 1 AND 140),
  preview_author_id bigint      REFERENCES app_user (id),                -- author of the first visible comment
  -- Feature context: a label supplied by the client (system design 5.3); all four or none.
  feature_set_id    bigint      REFERENCES annotation_set (id),
  feature_id        text        CHECK (feature_id ~ '^[!-~]{1,255}$'),
  feature_type      text        CHECK (feature_type ~ '^[!-~]{1,64}$'),
  feature_label     text        CHECK (char_length(feature_label) BETWEEN 1 AND 200),
  CONSTRAINT thread_activity_after_creation CHECK (created_at <= last_activity_at),
  -- A thread is visible exactly while it has a visible comment.
  CONSTRAINT thread_visible_iff_comments CHECK (
    (status = 'visible') = (comment_count > 0)
    AND (status = 'visible') = (preview IS NOT NULL)
    AND (preview IS NULL) = (preview_author_id IS NULL)
  ),
  CONSTRAINT thread_feature_context_complete
    CHECK (num_nulls(feature_set_id, feature_id, feature_type, feature_label) IN (0, 4))
);
CREATE INDEX thread_created_by ON thread (created_by);
CREATE INDEX thread_preview_author_id ON thread (preview_author_id);
-- Lookup of the threads on a feature.
CREATE INDEX thread_feature ON thread (feature_set_id, feature_id) WHERE feature_set_id IS NOT NULL;
-- Thread list per assembly, most recent activity first (keyset pagination).
CREATE INDEX thread_activity ON thread (last_activity_at DESC, id DESC) WHERE status = 'visible';

CREATE TABLE anchor_version (
  id             bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  thread_id      uuid        NOT NULL REFERENCES thread (id),
  assembly_id    bigint      NOT NULL REFERENCES assembly (id),
  sequence_id    bigint      NOT NULL,
  -- [start, end), 0-based. end <= sequence length is checked by the domain.
  span           int8range   NOT NULL CONSTRAINT anchor_span_bounded
                   CHECK (NOT isempty(span) AND NOT lower_inf(span) AND NOT upper_inf(span) AND lower(span) >= 0),
  method         text        NOT NULL CHECK (method IN ('original', 'liftover')),
  created_at     timestamptz NOT NULL,
  is_current     boolean     NOT NULL,
  -- Copy of thread.status = 'visible', kept by the trigger below, so the region index covers visibility.
  thread_visible boolean     NOT NULL,
  FOREIGN KEY (sequence_id, assembly_id) REFERENCES sequence (id, assembly_id)
);
-- At most one current anchor per thread and assembly (system design 5.2), and one original anchor per thread.
CREATE UNIQUE INDEX anchor_one_current ON anchor_version (thread_id, assembly_id) WHERE is_current;
CREATE UNIQUE INDEX anchor_one_original ON anchor_version (thread_id) WHERE method = 'original';
-- Plain index for the status trigger and "all anchors of a thread": the partial unique indexes above can't serve `thread_id = ?`.
CREATE INDEX anchor_thread_id ON anchor_version (thread_id);
-- The region query (system design 5.1).
CREATE INDEX anchor_region ON anchor_version USING gist (sequence_id, span) WHERE is_current AND thread_visible;

CREATE FUNCTION thread_sync_anchor_visibility() RETURNS trigger
  LANGUAGE plpgsql
  AS $$
BEGIN
  UPDATE anchor_version SET thread_visible = (NEW.status = 'visible') WHERE thread_id = NEW.id;
  RETURN NULL;
END
$$;
CREATE TRIGGER thread_status_to_anchors
  AFTER UPDATE OF status ON thread
  FOR EACH ROW WHEN (OLD.status IS DISTINCT FROM NEW.status)
  EXECUTE FUNCTION thread_sync_anchor_visibility();

CREATE TABLE comment (
  id         uuid        PRIMARY KEY,
  -- Insertion order; comments of a thread are shown in seq order. Never exposed.
  seq        bigint      GENERATED ALWAYS AS IDENTITY UNIQUE,
  thread_id  uuid        NOT NULL REFERENCES thread (id),
  author_id  bigint      NOT NULL REFERENCES app_user (id),
  -- Stored as typed. The domain also rejects blank bodies and control characters other than tab and line breaks.
  body       text        NOT NULL CHECK (char_length(body) BETWEEN 1 AND 10000),
  status     text        NOT NULL CHECK (status IN ('visible', 'hidden', 'deleted')),
  created_at timestamptz NOT NULL,
  hidden_at  timestamptz,
  deleted_at timestamptz,
  CONSTRAINT comment_deleted_at CHECK ((status = 'deleted') = (deleted_at IS NOT NULL)),
  CONSTRAINT comment_hidden_at CHECK (status <> 'hidden' OR hidden_at IS NOT NULL)
);
CREATE INDEX comment_thread ON comment (thread_id, seq);
-- The per-user rate limit counts recent comments.
CREATE INDEX comment_author_created ON comment (author_id, created_at);
