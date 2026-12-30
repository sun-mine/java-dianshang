CREATE TABLE li_kb_settings(
 store_id varchar(64) primary key,
 version int not null default 0,
 upload_rate int not null default 12,
 search_rate int not null default 300,
 assist_rate int not null default 20,
 max_attempts int not null default 3,
 check (upload_rate between 1 and 60),
 check (search_rate between 1 and 600),
 check (assist_rate between 1 and 60),
 check (max_attempts between 1 and 5)
);
ALTER TABLE li_kb_job ADD max_attempts INT NOT NULL DEFAULT 3, ADD INDEX idx_kb_actor_jobs(store_id, actor, state);
ALTER TABLE li_kb_doc ADD INDEX idx_kb_doc_page(store_id,id);
ALTER TABLE li_kb_feedback ADD INDEX idx_kb_feedback_page(store_id,id);
CREATE TABLE li_kb_goods_import(
 store_id varchar(64) not null, file_hash char(64) not null, group_no int not null,
 goods_id varchar(64), created_at datetime not null default current_timestamp,
 primary key(store_id,file_hash,group_no)
);
