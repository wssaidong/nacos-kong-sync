-- V2:通配符自动发现 Nacos 服务(Higress 风格服务发现)
ALTER TABLE subscriptions ADD COLUMN discover_all INTEGER NOT NULL DEFAULT 0;
