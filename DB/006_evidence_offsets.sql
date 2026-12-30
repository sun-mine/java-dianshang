-- Java and browser strings use half-open UTF-16 ranges in the immutable revision body.
ALTER TABLE li_kb_chunk ADD COLUMN body_start INT NULL, ADD COLUMN body_end INT NULL;
