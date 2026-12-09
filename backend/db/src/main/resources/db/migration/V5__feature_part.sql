-- From B6.4 the server checks a thread's feature and writes its label (D37). Earlier contexts were
-- client-supplied and never checked, so they are dropped.
UPDATE thread SET feature_set_id = NULL, feature_id = NULL, feature_type = NULL, feature_label = NULL
  WHERE feature_set_id IS NOT NULL;
ALTER TABLE thread RENAME COLUMN feature_type TO feature_part;
ALTER TABLE thread DROP CONSTRAINT thread_feature_type_check;
ALTER TABLE thread ADD CONSTRAINT thread_feature_part
  CHECK (feature_part IN ('gene', 'transcript', 'exon', 'intron'));
