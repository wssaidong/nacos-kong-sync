package io.github.wssaidong.nacossync.cli;

import io.github.wssaidong.nacossync.client.NksApiClient;

/**
 * 客户端工厂:生产环境用真实实现,测试可注入。
 */
@FunctionalInterface
public interface ClientFactory {

    ClientFactory DEFAULT = NksApiClient::new;

    NksApiClient create(String server, String apiKey);
}
