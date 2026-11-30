package nks.probes;

import com.alibaba.nacos.api.naming.NamingFactory;
import com.alibaba.nacos.api.naming.NamingService;
import com.alibaba.nacos.api.naming.pojo.Instance;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * 实测项 2:建 N 个 (注册中心, namespace) 组合的 NamingService,量线程 / 堆。
 * 连接数(TCP)由外部 lsof 观测,本类只负责把客户端建起来并持有。
 *
 * 启动参数:
 *   --pairs localhost:18848:public,localhost:18848:ns1,...   逗号分隔的 server:ns 组合
 *   --svc-prefix nks-res                                     每个客户端注册一个实例到 <prefix>-<i>
 *
 * stdin:snap 打线程/堆,quit 退出(shutDown 全部)。
 */
public final class ResourceProbe {

    public static void main(String[] args) throws Exception {
        Map<String, String> a = Argz.parse(args);
        String user = a.getOrDefault("user", "");
        String pass = a.getOrDefault("pass", "");
        List<String[]> pairs = new ArrayList<>();
        for (String s : a.getOrDefault("pairs", "").split(",")) {
            String[] parts = s.split(":");
            if (parts.length >= 2) pairs.add(new String[]{parts[0] + ":" + parts[1], parts[2]});
        }
        String prefix = a.getOrDefault("svc-prefix", "nks-res");

        ThreadMXBean tm = ManagementFactory.getThreadMXBean();
        MemoryMXBean mm = ManagementFactory.getMemoryMXBean();
        Out.p("baseline threads=%d heapUsedMB=%d", tm.getThreadCount(), mm.getHeapMemoryUsage().getUsed() >> 20);

        List<NamingService> services = new ArrayList<>();
        for (int i = 0; i < pairs.size(); i++) {
            String[] pair = pairs.get(i);
            Properties p = new Properties();
            p.put("serverAddr", pair[0]);
            p.put("namespace", pair[1]);
            if (!user.isEmpty()) {
                p.put("username", user);
                p.put("password", pass);
            }
            long s = System.currentTimeMillis();
            try {
                NamingService ns = NamingFactory.createNamingService(p);
                services.add(ns);
                Instance inst = new Instance();
                inst.setIp("10.66.0." + (i + 1));
                inst.setPort(20000 + i);
                inst.setEphemeral(true);
                ns.registerInstance(prefix + "-" + i, "DEFAULT_GROUP", inst);
                Out.p("client[%d] server=%s ns=%s created+registered in %dms threads=%d",
                        i, pair[0], pair[1], System.currentTimeMillis() - s, tm.getThreadCount());
            } catch (Throwable t) {
                Out.p("client[%d] server=%s ns=%s FAILED in %dms: %s",
                        i, pair[0], pair[1], System.currentTimeMillis() - s, t);
            }
        }
        Out.p("all created threads=%d heapUsedMB=%d heapCommittedMB=%d",
                tm.getThreadCount(), mm.getHeapMemoryUsage().getUsed() >> 20,
                mm.getHeapMemoryUsage().getCommitted() >> 20);

        try (BufferedReader in = new BufferedReader(new InputStreamReader(System.in))) {
            String line;
            while ((line = in.readLine()) != null) {
                line = line.trim();
                if (line.equals("quit")) break;
                if (line.equals("snap")) {
                    Out.p("threads=%d daemon=%d peak=%d heapUsedMB=%d heapCommittedMB=%d",
                            tm.getThreadCount(), tm.getDaemonThreadCount(), tm.getPeakThreadCount(),
                            mm.getHeapMemoryUsage().getUsed() >> 20,
                            mm.getHeapMemoryUsage().getCommitted() >> 20);
                    for (ThreadInfo ti : tm.dumpAllThreads(false, false)) {
                        Out.raw("    T " + ti.getThreadName());
                    }
                }
                if (line.equals("list")) {
                    for (int i = 0; i < services.size(); i++) {
                        try {
                            Out.p("client[%d] instances=%d", i,
                                    services.get(i).getAllInstances(prefix + "-" + i, "DEFAULT_GROUP").size());
                        } catch (Throwable t) {
                            Out.p("client[%d] getAllInstances FAILED: %s", i, t);
                        }
                    }
                }
            }
        }
        long s = System.currentTimeMillis();
        for (NamingService ns : services) {
            try {
                ns.shutDown();
            } catch (Throwable t) {
                Out.p("shutDown failed: %s", t);
            }
        }
        Out.p("all shutDown in %dms, threads=%d", System.currentTimeMillis() - s, tm.getThreadCount());
    }
}
