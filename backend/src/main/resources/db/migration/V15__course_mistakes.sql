CREATE TABLE question_mistakes (
  question_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
  wrong_count INT NOT NULL,
  last_wrong_at DATETIME(3) NOT NULL,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  FOREIGN KEY (question_id) REFERENCES questions(id) ON DELETE CASCADE
) ENGINE=InnoDB;

INSERT INTO question_mistakes(question_id, wrong_count, last_wrong_at)
SELECT question_id, COUNT(*), MAX(COALESCE(rated_at, submitted_at))
FROM practice_items
WHERE outcome = 'INCORRECT' OR (outcome = 'RATED' AND self_rating IN ('UNFAMILIAR', 'PARTIAL'))
GROUP BY question_id;

ALTER TABLE practice_sessions
  ADD COLUMN mistake_scope VARCHAR(36) NOT NULL DEFAULT '';
