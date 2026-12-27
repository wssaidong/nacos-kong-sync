package io.github.wssaidong.nacossync.sync;

import io.github.wssaidong.nacossync.notify.AlertEvent;
import io.github.wssaidong.nacossync.notify.AlertEventType;
import io.github.wssaidong.nacossync.notify.AlertNotifier;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

/**
 * 引擎/管理器测试用的告警记录器:只记录事件,不做队列与去重。
 */
public final class RecordingAlerts implements AlertNotifier {

    public final List<AlertEvent> events = new CopyOnWriteArrayList<>();

    @Override
    public void notify(AlertEvent event) {
        events.add(event);
    }

    public List<AlertEvent> of(AlertEventType type) {
        return events.stream().filter(event -> event.type() == type).collect(Collectors.toList());
    }
}
