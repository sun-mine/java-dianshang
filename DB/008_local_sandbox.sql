-- The demo ledger never dispatches external payments, shipments, or refunds.
CREATE TABLE li_kb_sandbox (
 store_id varchar(64) NOT NULL,item_sn varchar(64) NOT NULL,amount_fen bigint NOT NULL,
 state varchar(32) NOT NULL,tracking varchar(80),updated_at datetime(3) DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 PRIMARY KEY(store_id,item_sn), CHECK(amount_fen>0));
CREATE TABLE li_kb_sandbox_event (
 store_id varchar(64) NOT NULL,event_id varchar(64) NOT NULL,item_sn varchar(64) NOT NULL,
 kind varchar(30) NOT NULL, amount_fen bigint NOT NULL,tracking varchar(80) NOT NULL, resulting_state varchar(32) NOT NULL,
 received_at datetime(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),PRIMARY KEY(store_id,event_id),
 KEY idx_sandbox_events(store_id,item_sn,received_at));
