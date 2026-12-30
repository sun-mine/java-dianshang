-- 仅新增表。已发布版本只追加，调整规则时必须使用新的 revision。
CREATE TABLE li_kb_promise (
    store_id VARCHAR(64) NOT NULL,
    sku_id VARCHAR(64) NOT NULL,
    revision VARCHAR(64) NOT NULL,
    free_limit INT NOT NULL,
    evidence VARCHAR(1024) NOT NULL,
    PRIMARY KEY (store_id, sku_id, revision),
    CHECK (free_limit >= 0),
    CHECK (CHAR_LENGTH(TRIM(evidence)) > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

-- 首个场景为杯盖补寄。无绑定的历史订单交给人工，不能默认套用新承诺。
CREATE TABLE li_kb_binding (
    store_id VARCHAR(64) NOT NULL,
    item_sn VARCHAR(64) NOT NULL,
    sku_id VARCHAR(64) NOT NULL,
    revision VARCHAR(64) NOT NULL,
    used_count INT NOT NULL DEFAULT 0,
    PRIMARY KEY (store_id, item_sn),
    FOREIGN KEY (store_id, sku_id, revision) REFERENCES li_kb_promise(store_id, sku_id, revision),
    CHECK (used_count >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
