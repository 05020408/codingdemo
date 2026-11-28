CREATE TABLE practice_sessions (
 course_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 origin_filter VARCHAR(16) NOT NULL,
 material_filter VARCHAR(36) NOT NULL,
 focus_filter VARCHAR(36) NOT NULL,
 requested_count INT NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 finished_at DATETIME(3) NULL,
 PRIMARY KEY(course_id,id),
 INDEX ix_practice_history(course_id,created_at,id),
 FOREIGN KEY(course_id) REFERENCES courses(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE practice_items (
 course_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 practice_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 position_no INT NOT NULL,
 question_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 version INT NOT NULL,
 outcome VARCHAR(12) NOT NULL DEFAULT 'PENDING',
 selected_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
 submitted_at DATETIME(3) NULL,
 PRIMARY KEY(course_id,practice_id,position_no),
 UNIQUE KEY uq_practice_question(course_id,practice_id,question_id),
 FOREIGN KEY(course_id,practice_id) REFERENCES practice_sessions(course_id,id) ON DELETE CASCADE,
 FOREIGN KEY(question_id,version) REFERENCES question_versions(question_id,version),
 CHECK(outcome IN ('PENDING','SKIPPED','CORRECT','INCORRECT','UNGRADED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
