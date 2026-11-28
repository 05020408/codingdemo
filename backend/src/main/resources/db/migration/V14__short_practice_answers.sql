ALTER TABLE practice_sessions
  ADD COLUMN kind VARCHAR(16) NOT NULL DEFAULT 'SINGLE',
  ADD CONSTRAINT ck_practice_kind CHECK (kind IN ('SINGLE','SHORT'));

ALTER TABLE practice_items
  DROP CHECK practice_items_chk_1,
  ADD CONSTRAINT ck_practice_outcome CHECK (outcome IN
    ('PENDING','SKIPPED','CORRECT','INCORRECT','UNGRADED','REVEALED','RATED')),
  ADD COLUMN answer_text TEXT NULL,
  ADD COLUMN draft_version INT NOT NULL DEFAULT 0,
  ADD COLUMN draft_saved_at DATETIME(3) NULL,
  ADD COLUMN self_rating VARCHAR(16) NULL,
  ADD COLUMN rated_at DATETIME(3) NULL,
  ADD CONSTRAINT ck_practice_rating CHECK (
    (outcome='RATED' AND self_rating IS NOT NULL AND self_rating IN ('UNFAMILIAR','PARTIAL','MASTERED') AND rated_at IS NOT NULL)
    OR (outcome<>'RATED' AND self_rating IS NULL AND rated_at IS NULL)
  );
