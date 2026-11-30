package io.github.wssaidong.nacossync.registry;

import com.alibaba.nacos.api.exception.NacosException;
import com.alibaba.nacos.api.naming.listener.EventListener;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 一个(注册中心, namespace)一个客户端,subscribe/unsubscribe 只当「变了」的信号。
 * 监听器只把服务名交给消费者,自己 catch 住所有异常:回调跑在 SDK 的共享线程上,抛出去会打断事件分发。
 */
public final class NacosNotifier implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(NacosNotifier.class);

    private final NamingServiceHandle namingService;
    private final Map<ListenerKey, EventListener> listeners = new ConcurrentHashMap<>();

    private record ListenerKey(String service, String group, Consumer<String> consumer) {}

    public NacosNotifier(NamingServiceHandle namingService) {
        this.namingService = namingService;
    }

    public synchronized void subscribe(String service, String group, Consumer<String> onChange) {
        ListenerKey key = new ListenerKey(service, group, onChange);
        if (listeners.containsKey(key)) {
            return;
        }
        EventListener listener = event -> deliverQuietly(key);
        listeners.put(key, listener);
        try {
            namingService.subscribe(service, group, listener);
        } catch (NacosException e) {
            listeners.remove(key);
            throw new NacosRequestException("subscribe [" + service + "] failed", e);
        }
    }

    public synchronized void unsubscribe(String service, String group, Consumer<String> onChange) {
        EventListener listener = listeners.remove(new ListenerKey(service, group, onChange));
        if (listener == null) {
            return;
        }
        try {
            namingService.unsubscribe(service, group, listener);
        } catch (NacosException e) {
            LOGGER.warn("unsubscribe [{}] failed: {}", service, e.getMessage());
        }
    }

    public synchronized boolean isEmpty() {
        return listeners.isEmpty();
    }

    /** 这个(注册中心, namespace)上的服务全没了才关客户端。返回是否真的关了。 */
    public synchronized boolean shutdownIfEmpty() {
        if (!listeners.isEmpty()) {
            return false;
        }
        close();
        return true;
    }

    @Override
    public synchronized void close() {
        try {
            namingService.close();
        } catch (NacosException e) {
            LOGGER.warn("naming client shutdown failed: {}", e.getMessage());
        }
    }

    @SuppressWarnings("IllegalCatch")
    private void deliverQuietly(ListenerKey key) {
        try {
            key.consumer().accept(key.service());
        } catch (Exception e) {
            LOGGER.warn("change callback for [{}] threw, ignored", key.service(), e);
        }
    }
}
