CREATE TABLE questions (
 id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 course_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 origin VARCHAR(16) NOT NULL,
 source_key VARCHAR(160) COLLATE utf8mb4_bin NOT NULL,
 kind VARCHAR(16) NOT NULL,
 focus_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
 focus_label VARCHAR(2000) NULL,
 file_name VARCHAR(255) NULL,
 file_position VARCHAR(255) NULL,
 version INT NOT NULL DEFAULT 1,
 deleted BOOLEAN NOT NULL DEFAULT FALSE,
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 FOREIGN KEY(course_id) REFERENCES courses(id),
 UNIQUE KEY uq_question_source(course_id,origin,source_key),
 INDEX ix_question_course(course_id,deleted,updated_at,id),
 CHECK(origin IN ('MATERIAL','FOCUS','UPLOAD')),
 CHECK(kind IN ('SINGLE','SHORT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE question_versions (
 question_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 version INT NOT NULL,
 stem TEXT NOT NULL,
 options_json JSON NOT NULL,
 answer TEXT NOT NULL,
 explanation TEXT NOT NULL,
 PRIMARY KEY(question_id,version),
 FOREIGN KEY(question_id) REFERENCES questions(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE question_pages (
 question_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 slide_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 material_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 material_name VARCHAR(200) NOT NULL,
 page_no INT NOT NULL,
 PRIMARY KEY(question_id,slide_id),
 INDEX ix_question_material(material_id,question_id),
 FOREIGN KEY(question_id) REFERENCES questions(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
