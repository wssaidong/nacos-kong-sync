package io.github.wssaidong.nacossync.notify;

/**
 * 告警投递出口(设计第 18 节风格):引擎与管理器只依赖此接口,测试用记录实现替换。
 */
public interface AlertNotifier {

    /** 只入队不阻塞(微秒级);队列满丢最旧并计数,绝不反压同步。 */
    void notify(AlertEvent event);
}
