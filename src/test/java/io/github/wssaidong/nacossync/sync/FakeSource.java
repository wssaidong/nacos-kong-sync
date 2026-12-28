package io.github.wssaidong.nacossync.sync;

import io.github.wssaidong.nacossync.domain.Instance;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * SyncEngineTest 用的假实例来源:内存实例表 + watch 回调记录。
 */
class FakeSource implements InstanceSource {
    List<Instance> instances = List.of();
    List<String> services = List.of();
    final Map<String, List<Instance>> instancesByService = new LinkedHashMap<>();
    final List<String> unwatched = new CopyOnWriteArrayList<>();
    RuntimeException failure;
    Error fatalFailure;
    int listCalls;
    final List<String> watched = new CopyOnWriteArrayList<>();
    final Map<String, Consumer<String>> callbacks = new LinkedHashMap<>();
    boolean closed;

    @Override
    public void watch(String service, Consumer<String> changed) {
        watched.add(service);
        callbacks.put(service, changed);
    }

    @Override
    public List<Instance> listInstances(String service) {
        listCalls++;
        if (fatalFailure != null) {
            throw fatalFailure;
        }
        if (failure != null) {
            throw failure;
        }
        if (instancesByService.containsKey(service)) {
            return instancesByService.get(service);
        }
        return instances;
    }

    @Override
    public List<String> listServices() {
        return services;
    }

    void triggerCallback(String service) {
        callbacks.get(service).accept(service);
    }

    @Override
    public void unwatch(String service) {
        unwatched.add(service);
        callbacks.remove(service);
        watched.remove(service);
    }

    @Override
    public void close() {
        closed = true;
    }
}
