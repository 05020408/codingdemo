ALTER TABLE material_summary_versions ADD COLUMN checklist_sources JSON NULL;
ALTER TABLE focus_items
  ADD COLUMN summary_version_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
  ADD COLUMN summary_item_no INT NULL,
  ADD CONSTRAINT fk_focus_summary FOREIGN KEY (summary_version_id) REFERENCES material_summary_versions(id) ON DELETE SET NULL,
  ADD UNIQUE KEY uq_summary_focus (summary_version_id,summary_item_no);
