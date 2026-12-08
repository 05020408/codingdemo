ALTER TABLE focus_items
  ADD study_topic VARCHAR(160),
  ADD study_goal TEXT,
  ADD self_check TEXT;

CREATE TABLE chapter_focus_batches (
  chapter_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  snapshot CHAR(64) NOT NULL,
  part_no INT NOT NULL,
  suggestions JSON NOT NULL,
  PRIMARY KEY(chapter_id,snapshot,part_no),
  FOREIGN KEY(chapter_id) REFERENCES course_chapters(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
