package io.github.wssaidong.nacossync.sync;

import io.github.wssaidong.nacossync.domain.Instance;
import java.util.List;
import java.util.function.Consumer;

/**
 * 同步器看向注册中心的唯一入口(设计第 18 节)。watch 的回调只做信号;
 * listInstances 每次现拉原始实例,过滤放在同步器里。
 */
public interface InstanceSource extends AutoCloseable {

    void watch(String service, Consumer<String> changed);

    List<Instance> listInstances(String service);

    @Override
    void close();
}
