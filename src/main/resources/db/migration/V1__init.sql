-- V1:初始表结构(设计第 6 节)。迁移器按版本号顺序执行,已执行版本记入 schema_migrations。
CREATE TABLE IF NOT EXISTS schema_migrations (
    version    INTEGER PRIMARY KEY,
    filename   TEXT    NOT NULL,
    applied_at TEXT    NOT NULL DEFAULT (datetime('now'))
);

CREATE TABLE IF NOT EXISTS kong_clusters (
    name        TEXT PRIMARY KEY,
    admin_url   TEXT NOT NULL,
    auth_header TEXT,
    secret_env  TEXT,
    readonly    INTEGER NOT NULL DEFAULT 0,
    options     TEXT    NOT NULL DEFAULT '{}',
    version     TEXT,
    created_at  TEXT    NOT NULL DEFAULT (datetime('now')),
    updated_at  TEXT    NOT NULL DEFAULT (datetime('now'))
);

CREATE TABLE IF NOT EXISTS registries (
    name              TEXT PRIMARY KEY,
    addresses         TEXT    NOT NULL,
    version           TEXT,
    transport         TEXT    NOT NULL DEFAULT 'auto',
    poll_interval_sec INTEGER NOT NULL DEFAULT 10,
    username          TEXT,
    secret_env        TEXT,
    options           TEXT    NOT NULL DEFAULT '{}',
    created_at        TEXT    NOT NULL DEFAULT (datetime('now')),
    updated_at        TEXT    NOT NULL DEFAULT (datetime('now'))
);

CREATE TABLE IF NOT EXISTS subscriptions (
    name             TEXT PRIMARY KEY,
    kong_cluster     TEXT    NOT NULL,
    registry         TEXT    NOT NULL,
    namespace        TEXT    NOT NULL DEFAULT 'public',
    group_name       TEXT    NOT NULL DEFAULT 'DEFAULT_GROUP',
    services         TEXT    NOT NULL,
    adopt_existing   INTEGER NOT NULL DEFAULT 0,
    upstream_config  TEXT    NOT NULL DEFAULT '{}',
    empty_grace_sec  INTEGER NOT NULL DEFAULT 300,
    enabled          INTEGER NOT NULL DEFAULT 1,
    created_at       TEXT    NOT NULL DEFAULT (datetime('now')),
    updated_at       TEXT    NOT NULL DEFAULT (datetime('now'))
);

-- upstream 名在一个 Kong 集群里唯一,不同 Kong 集群可以同名(设计第 6、11 节)
CREATE TABLE IF NOT EXISTS subscription_services (
    subscription TEXT NOT NULL,
    service      TEXT NOT NULL,
    kong_cluster TEXT NOT NULL,
    upstream     TEXT NOT NULL,
    PRIMARY KEY (subscription, service)
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_sub_services_cluster_upstream
    ON subscription_services (kong_cluster, upstream);
