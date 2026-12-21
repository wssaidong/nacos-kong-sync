-- V4:Kong Enterprise 非 default workspace 支持(gh-15)。空值表示 default workspace,行为不变。
ALTER TABLE kong_clusters ADD COLUMN workspace TEXT;
