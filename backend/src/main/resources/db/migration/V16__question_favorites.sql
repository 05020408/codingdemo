ALTER TABLE questions
  ADD COLUMN favorite BOOLEAN NOT NULL DEFAULT FALSE,
  ADD INDEX ix_question_favorites(course_id,favorite,updated_at,id);

ALTER TABLE practice_sessions
  ADD COLUMN favorites_only BOOLEAN NOT NULL DEFAULT FALSE;
