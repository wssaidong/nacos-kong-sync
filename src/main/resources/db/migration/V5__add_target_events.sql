-- V5:target 变更历史事件表(gh-19):记录 target 的增、删、权重变更;保留行数由 nks.max-target-events 控制
CREATE TABLE IF NOT EXISTS target_events (
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    subscription  TEXT    NOT NULL,
    service       TEXT,
    upstream      TEXT    NOT NULL,
    action        TEXT    NOT NULL,
    target        TEXT    NOT NULL,
    target_id     TEXT,
    weight_before INTEGER,
    weight_after  INTEGER,
    created_at    TEXT    NOT NULL DEFAULT (datetime('now'))
);

CREATE INDEX IF NOT EXISTS idx_target_events_subscription ON target_events (subscription, id);
