-- Comment edits (D28). comment.body is always the current text and comment.revision its number. An edit first
-- copies the version it replaces into comment_revision, so that table holds every earlier version and never the
-- current one. Times are supplied by the application.

ALTER TABLE comment
  ADD COLUMN revision  integer NOT NULL DEFAULT 1 CONSTRAINT comment_revision_min CHECK (revision >= 1),
  ADD COLUMN edited_at timestamptz,
  -- edited_at is the time of the latest edit; an edit moves it forward only (GREATEST in the update).
  ADD CONSTRAINT comment_edited_iff_revised CHECK ((revision = 1) = (edited_at IS NULL)),
  ADD CONSTRAINT comment_edited_after_creation CHECK (edited_at >= created_at);

CREATE TABLE comment_revision (
  comment_id uuid        NOT NULL REFERENCES comment (id),
  revision   integer     NOT NULL CHECK (revision >= 1),
  -- Stored as typed, with the same rule as comment.body.
  body       text        NOT NULL CHECK (char_length(body) BETWEEN 1 AND 10000),
  -- When this version was written: the comment's created_at for revision 1, otherwise the edit that made it.
  created_at timestamptz NOT NULL,
  PRIMARY KEY (comment_id, revision)
);

-- The history is append-only.
CREATE FUNCTION comment_revision_is_final() RETURNS trigger
  LANGUAGE plpgsql
  AS $$
  BEGIN
    RAISE EXCEPTION 'comment_revision rows cannot be modified or deleted'
      USING ERRCODE = 'P0001';
  END
  $$;

CREATE TRIGGER comment_revision_is_final
  BEFORE UPDATE OR DELETE ON comment_revision
  FOR EACH ROW EXECUTE FUNCTION comment_revision_is_final();
