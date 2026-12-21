-- V6:注册中心类型(issue 13):nacos(默认)或 http(通用 HTTP 实例来源)
ALTER TABLE registries ADD COLUMN type TEXT NOT NULL DEFAULT 'nacos';
