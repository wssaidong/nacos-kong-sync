package io.github.wssaidong.nacossync.registry;

/**
 * 一次 HTTP 响应:状态码和原始 body。
 */
public record NacosHttpResult(int status, String body) {}
