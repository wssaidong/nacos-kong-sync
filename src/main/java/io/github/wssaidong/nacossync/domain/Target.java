package io.github.wssaidong.nacossync.domain;

/**
 * Kong 上的一条 target 记录。id 是列表接口返回的记录 id,PATCH 和 DELETE 都用它;
 * target 是 Kong 归一化后的地址,直接当比较键。
 */
public record Target(String id, String target, int weight) {}
