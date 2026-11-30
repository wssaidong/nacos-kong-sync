package io.github.wssaidong.nacossync.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.alibaba.nacos.api.exception.NacosException;
import com.alibaba.nacos.api.naming.listener.EventListener;
import com.alibaba.nacos.api.naming.listener.NamingEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * 订阅/退订只当「变了」的信号:同键幂等、订阅失败清理并抛 NacosRequestException、回调异常被吞、全部退订才关客户端。
 */
class NacosNotifierTest {

    private final FakeHandle handle = new FakeHandle();

    @Test
    void subscribeRegistersListenerAndDeliversServiceName() {
        NacosNotifier notifier = new NacosNotifier(handle);
        List<String> received = new ArrayList<>();
        notifier.subscribe("demo-svc", "DEFAULT_GROUP", received::add);
        assertThat(handle.calls).containsExactly("subscribe:demo-svc@DEFAULT_GROUP");
        handle.listeners.get(0).onEvent(new NamingEvent("demo-svc", List.of()));
        assertThat(received).containsExactly("demo-svc");
    }

    @Test
    void subscribeSameKeyIsIdempotent() {
        NacosNotifier notifier = new NacosNotifier(handle);
        Consumer<String> consumer = name -> {};
        notifier.subscribe("demo-svc", "DEFAULT_GROUP", consumer);
        notifier.subscribe("demo-svc", "DEFAULT_GROUP", consumer);
        assertThat(handle.calls).hasSize(1);
    }

    @Test
    void subscribeDifferentConsumerIsDifferentKey() {
        NacosNotifier notifier = new NacosNotifier(handle);
        notifier.subscribe("demo-svc", "DEFAULT_GROUP", name -> {});
        notifier.subscribe("demo-svc", "DEFAULT_GROUP", name -> {});
        assertThat(handle.calls).hasSize(2);
    }

    @Test
    void subscribeFailureThrowsAndLeavesNoListener() {
        NacosNotifier notifier = new NacosNotifier(handle);
        handle.onSubscribe = new NacosException(500, "boom");
        assertThatThrownBy(() -> notifier.subscribe("demo-svc", "DEFAULT_GROUP", name -> {}))
                .isInstanceOf(NacosRequestException.class)
                .hasMessageContaining("demo-svc");
        assertThat(notifier.isEmpty()).isTrue();
    }

    @Test
    void unsubscribeRemovesListenerAndSecondCallIsNoop() {
        NacosNotifier notifier = new NacosNotifier(handle);
        Consumer<String> consumer = name -> {};
        notifier.subscribe("demo-svc", "DEFAULT_GROUP", consumer);
        notifier.unsubscribe("demo-svc", "DEFAULT_GROUP", consumer);
        assertThat(notifier.isEmpty()).isTrue();
        assertThat(handle.calls).contains("unsubscribe:demo-svc@DEFAULT_GROUP");
        handle.calls.clear();
        notifier.unsubscribe("demo-svc", "DEFAULT_GROUP", consumer);
        assertThat(handle.calls).isEmpty();
    }

    @Test
    void unsubscribeFailureIsSwallowed() {
        NacosNotifier notifier = new NacosNotifier(handle);
        Consumer<String> consumer = name -> {};
        notifier.subscribe("demo-svc", "DEFAULT_GROUP", consumer);
        handle.onUnsubscribe = new NacosException(500, "boom");
        assertThatCode(() -> notifier.unsubscribe("demo-svc", "DEFAULT_GROUP", consumer))
                .doesNotThrowAnyException();
        assertThat(notifier.isEmpty()).isTrue();
    }

    @Test
    void deliverQuietlySwallowsConsumerException() {
        NacosNotifier notifier = new NacosNotifier(handle);
        notifier.subscribe("demo-svc", "DEFAULT_GROUP", name -> {
            throw new IllegalStateException("callback bug");
        });
        assertThatCode(() -> handle.listeners.get(0).onEvent(new NamingEvent("demo-svc", List.of())))
                .doesNotThrowAnyException();
    }

    @Test
    void shutdownIfEmptyOnlyClosesWhenNothingSubscribed() {
        NacosNotifier notifier = new NacosNotifier(handle);
        Consumer<String> consumer = name -> {};
        notifier.subscribe("demo-svc", "DEFAULT_GROUP", consumer);
        assertThat(notifier.shutdownIfEmpty()).isFalse();
        assertThat(handle.calls).doesNotContain("close");
        notifier.unsubscribe("demo-svc", "DEFAULT_GROUP", consumer);
        assertThat(notifier.shutdownIfEmpty()).isTrue();
        assertThat(handle.calls).contains("close");
    }

    @Test
    void closeDelegatesAndSwallowsNacosException() {
        new NacosNotifier(handle).close();
        assertThat(handle.calls).containsExactly("close");
        handle.onClose = new NacosException(500, "boom");
        assertThatCode(() -> new NacosNotifier(handle).close()).doesNotThrowAnyException();
    }

    /** 记录调用的假 NamingServiceHandle,按需编排要抛的异常。 */
    private static final class FakeHandle implements NamingServiceHandle {

        final List<String> calls = new ArrayList<>();
        final List<EventListener> listeners = new ArrayList<>();
        NacosException onSubscribe;
        NacosException onUnsubscribe;
        NacosException onClose;

        @Override
        public void subscribe(String service, String group, EventListener listener) throws NacosException {
            calls.add("subscribe:" + service + "@" + group);
            if (onSubscribe != null) {
                throw onSubscribe;
            }
            listeners.add(listener);
        }

        @Override
        public void unsubscribe(String service, String group, EventListener listener) throws NacosException {
            calls.add("unsubscribe:" + service + "@" + group);
            if (onUnsubscribe != null) {
                throw onUnsubscribe;
            }
        }

        @Override
        public void close() throws NacosException {
            calls.add("close");
            if (onClose != null) {
                throw onClose;
            }
        }
    }
}
