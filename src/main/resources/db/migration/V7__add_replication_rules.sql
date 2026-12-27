-- V7:复制规则(issue 27,方案 B):一条订阅向另一个 Kong 集群的 1→1 复制目标,
-- 可按集群覆盖 sync_policy;无规则的订阅行为与结构完全不变。
CREATE TABLE IF NOT EXISTS replication_rules (
    subscription    TEXT    NOT NULL,
    kong_cluster    TEXT    NOT NULL,
    config_override TEXT    NOT NULL DEFAULT '{}',
    enabled         INTEGER NOT NULL DEFAULT 1,
    created_at      TEXT    NOT NULL DEFAULT (datetime('now')),
    updated_at      TEXT    NOT NULL DEFAULT (datetime('now')),
    PRIMARY KEY (subscription, kong_cluster)
);

CREATE INDEX IF NOT EXISTS idx_replication_rules_cluster ON replication_rules (kong_cluster);
