CREATE TABLE course_chapters (
 id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 course_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 chapter_key VARCHAR(64) NOT NULL,
 title VARCHAR(200) NOT NULL,
 sort_order BIGINT NOT NULL,
 FOREIGN KEY(course_id) REFERENCES courses(id) ON DELETE CASCADE,
 UNIQUE KEY uq_chapter_key(course_id,chapter_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
ALTER TABLE materials ADD chapter_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL REFERENCES course_chapters(id);
ALTER TABLE focus_items ADD chapter_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL REFERENCES course_chapters(id);
