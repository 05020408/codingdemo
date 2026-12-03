CREATE TABLE chapter_recommendations (
 chapter_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 snapshot CHAR(64) NOT NULL,
 materials JSON NOT NULL,
 suggestions JSON NOT NULL,
 PRIMARY KEY(chapter_id,snapshot),
 FOREIGN KEY(chapter_id) REFERENCES course_chapters(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE chapter_focus_sources (
 focus_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 version_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 source_no INT NOT NULL,
 recommendation_key CHAR(64) NOT NULL,
 evidence MEDIUMTEXT NOT NULL,
 PRIMARY KEY(focus_id,version_id,source_no,recommendation_key),
 FOREIGN KEY(focus_id) REFERENCES focus_items(id) ON DELETE CASCADE,
 FOREIGN KEY(version_id) REFERENCES material_summary_versions(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
