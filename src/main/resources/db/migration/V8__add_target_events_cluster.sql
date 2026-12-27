-- V8:target_events 增加目标集群维度(issue 27):记录事件发生在哪个 Kong 集群,旧数据为 NULL
ALTER TABLE target_events ADD COLUMN cluster TEXT;

CREATE INDEX IF NOT EXISTS idx_target_events_subscription_cluster ON target_events (subscription, cluster, id);
