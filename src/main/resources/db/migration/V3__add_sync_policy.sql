-- V3:订阅级同步策略 JSON(权重策略、实例过滤、target tags、优雅摘流、upstream 漂移收敛)
ALTER TABLE subscriptions ADD COLUMN sync_policy TEXT NOT NULL DEFAULT '{}';
