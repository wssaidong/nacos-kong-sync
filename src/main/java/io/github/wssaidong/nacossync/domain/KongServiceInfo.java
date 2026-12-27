package io.github.wssaidong.nacossync.domain;

/**
 * Kong 上已存在的 service 摘要(解绑清理的引用检查用,issue 22):host 等于 upstream 名即被引用。
 */
public record KongServiceInfo(String id, String name, String host) {}
