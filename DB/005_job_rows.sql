-- Existing jobs predate batch tracking. Leave their source unknown.
ALTER TABLE li_kb_job
    ADD COLUMN batch_id BIGINT NULL,
    ADD COLUMN sheet_row INT NULL,
    ADD UNIQUE KEY uk_kb_source_row (store_id,batch_id,sheet_row),
    ADD KEY idx_kb_batch_page (store_id,batch_id,id),
    ADD KEY idx_kb_job_page (store_id,id),
    ADD KEY idx_kb_job_errors (store_id,state,id);
