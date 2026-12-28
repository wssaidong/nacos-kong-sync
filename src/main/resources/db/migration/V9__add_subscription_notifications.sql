-- 订阅级告警通知 webhook(issue 29):JSON 数组,缺省 '[]' 即未配置、行为与响应结构完全不变。
ALTER TABLE subscriptions ADD COLUMN notifications TEXT NOT NULL DEFAULT '[]';
