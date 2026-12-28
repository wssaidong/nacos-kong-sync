-- V10:订阅生命周期状态列(issue 34 方案 A)。NULL 即引擎托管的常规状态;
-- 清理失败显式落为 'cleaning_failed',引擎停止、绑定保留,等待 resume 决策。
ALTER TABLE subscriptions ADD COLUMN state TEXT;
