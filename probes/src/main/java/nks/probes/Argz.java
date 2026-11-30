package nks.probes;

import java.util.LinkedHashMap;
import java.util.Map;

/** 简单 CLI 参数解析:--k v / --k。 */
final class Argz {
    private Argz() {}

    static Map<String, String> parse(String[] argv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < argv.length; i++) {
            if (argv[i].startsWith("--")) {
                String k = argv[i].substring(2);
                if (i + 1 < argv.length && !argv[i + 1].startsWith("--")) {
                    m.put(k, argv[i + 1]);
                } else {
                    m.put(k, "true");
                }
            }
        }
        return m;
    }
}
