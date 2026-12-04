ALTER TABLE focus_items
    ADD COLUMN creation_origin VARCHAR(12) NULL,
    ADD CONSTRAINT ck_focus_creation_origin CHECK (creation_origin IN ('MANUAL','SUMMARY'));

-- A recommendation can attach evidence to an existing manual focus. Only use
-- records of creation (or fields written exclusively by that path) as proof.
UPDATE focus_items f
SET creation_origin = 'MANUAL'
WHERE f.deleted_at IS NULL AND (f.original_input IS NULL OR EXISTS (
    SELECT 1 FROM idempotency_requests r
    WHERE r.resource_id = f.course_id AND r.status = 'COMPLETED' AND (
        (r.operation = 'CREATE_FOCUS' AND JSON_UNQUOTE(JSON_EXTRACT(r.response_body, '$.id')) = f.id)
        OR (r.operation = 'BATCH_FOCUS' AND JSON_CONTAINS(r.response_body, JSON_QUOTE(f.id), '$.ids'))
    )
));

UPDATE focus_items
SET creation_origin = 'SUMMARY'
WHERE creation_origin IS NULL AND deleted_at IS NULL
  AND (summary_item_no IS NOT NULL OR locate_method = 'SUMMARY');
