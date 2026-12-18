package io.github.wssaidong.nacossync.api;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 写操作审计日志:来源 IP、动作、对象、结果(设计第 12 节)。
 */
@Component
public class AuditLogger {

    private static final Logger AUDIT = LoggerFactory.getLogger("audit");

    public void log(String action, String target, String result) {
        AUDIT.info("audit ip={} action={} target={} result={}", clientIp(), action, target, result);
    }

    private static String clientIp() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            HttpServletRequest request = attributes.getRequest();
            String forwarded = request.getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                return forwarded.split(",")[0].trim();
            }
            return request.getRemoteAddr();
        }
        return "unknown";
    }
}
