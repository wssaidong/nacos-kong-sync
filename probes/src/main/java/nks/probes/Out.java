package nks.probes;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

/** 探针输出:每行带毫秒时间戳,方便算时差。 */
final class Out {
    private static final DateTimeFormatter F = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    private Out() {}

    static String now() {
        return LocalTime.now().format(F);
    }

    static void p(String fmt, Object... args) {
        System.out.printf("[%s] %s%n", now(), fmt.formatted(args));
    }

    static void raw(String line) {
        System.out.println(line);
    }
}
