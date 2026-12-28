package io.github.wssaidong.nacossync.mcp;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.ConsoleAppender;
import org.slf4j.LoggerFactory;

/**
 * MCP/CLI 模式的日志重定向:stdout 是协议/输出通道,日志一律走 stderr(issue 24)。
 */
final class McpLogging {

    private McpLogging() {}

    static void routeLogsToStderr() {
        // stdout 是协议通道:logback 初始化的 status 噪音(native 下配置器缺失告警)必须禁言,
        // 否则 JSON-RPC 流被污染(issue 32);须在 LoggerFactory 首次触发初始化前设置。
        System.setProperty(
                ch.qos.logback.core.CoreConstants.STATUS_LISTENER_CLASS_KEY,
                ch.qos.logback.core.status.NopStatusListener.class.getName());
        if (!(LoggerFactory.getILoggerFactory() instanceof LoggerContext context)) {
            return;
        }
        Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        root.detachAndStopAllAppenders();
        PatternLayoutEncoder encoder = new PatternLayoutEncoder();
        encoder.setContext(context);
        encoder.setPattern("%d{HH:mm:ss.SSS} %-5level %logger{36} - %msg%n");
        encoder.start();
        ConsoleAppender<ILoggingEvent> appender = new ConsoleAppender<>();
        appender.setContext(context);
        appender.setTarget("System.err");
        appender.setEncoder(encoder);
        appender.start();
        root.setLevel(Level.WARN);
        root.addAppender(appender);
    }
}
