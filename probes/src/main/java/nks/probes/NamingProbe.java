package nks.probes;

import com.alibaba.nacos.api.naming.NamingFactory;
import com.alibaba.nacos.api.naming.NamingMaintainFactory;
import com.alibaba.nacos.api.naming.NamingMaintainService;
import com.alibaba.nacos.api.naming.NamingService;
import com.alibaba.nacos.api.naming.listener.Event;
import com.alibaba.nacos.api.naming.listener.EventListener;
import com.alibaba.nacos.api.naming.listener.NamingEvent;
import com.alibaba.nacos.api.naming.pojo.Instance;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 实测项 1/3/5/6:gRPC 客户端生命周期探针(订阅回调、注册注销、退订、重启重连)。
 *
 * 启动参数:
 *   --server host:port --ns NS --user U --pass P --svcs s1,s2 [--ephemeral true]
 *
 * stdin 命令(一行一个):
 *   reg <svc> <ip> <port> [weight]     注册临时实例
 *   dereg <svc> <ip> <port>            注销
 *   weight <svc> <ip> <port> <w>       改权重
 *   enable <svc> <ip> <port> true|false  改 enabled
 *   healthy <svc> <ip> <port> true|false 试图改健康状态(记录服务端是否接受)
 *   unsub <svc> / resub <svc>          退订 / 重订
 *   list [svc]                         主动拉一次实例
 *   snap                               打印线程数 + 线程名 + 堆用量
 *   quit                               shutDown 后退出
 *
 * 回调打印:事件类型、服务、实例摘要、回调线程名。
 */
public final class NamingProbe {

    private static final long T0 = System.currentTimeMillis();

    public static void main(String[] args) throws Exception {
        Map<String, String> a = Argz.parse(args);
        String server = a.getOrDefault("server", "localhost:18848");
        String ns = a.getOrDefault("ns", "public");
        String user = a.getOrDefault("user", "");
        String pass = a.getOrDefault("pass", "");
        List<String> svcs = List.of(a.getOrDefault("svcs", "nks-probe-a").split(","));

        Properties p = new Properties();
        p.put("serverAddr", server);
        p.put("namespace", ns);
        if (!user.isEmpty()) {
            p.put("username", user);
            p.put("password", pass);
        }
        Out.p("creating NamingService server=%s ns=%s user=%s svcs=%s (client=%s)",
                server, ns, user.isEmpty() ? "<none>" : user, svcs,
                NamingProbe.class.getPackage().getImplementationVersion() == null
                        ? "see classpath" : "n/a");
        NamingService naming = null;
        long createStart = System.currentTimeMillis();
        try {
            naming = NamingFactory.createNamingService(p);
            Out.p("NamingService created in %dms", System.currentTimeMillis() - createStart);
        } catch (Throwable t) {
            Out.p("NamingService CREATE FAILED after %dms: %s",
                    System.currentTimeMillis() - createStart, t);
            Throwable r = root(t);
            Out.p("root cause: %s: %s", r.getClass().getName(), r.getMessage());
        }

        final NamingService nsSvc = naming;
        final NamingMaintainService maintain = naming == null
                ? null : NamingMaintainFactory.createMaintainService(p);
        if (naming != null) {
            for (String svc : svcs) {
                subscribe(naming, svc.trim(), "DEFAULT_GROUP");
            }
        }

        try (BufferedReader in = new BufferedReader(new InputStreamReader(System.in))) {
            String line;
            while ((line = in.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) continue;
                if (line.equals("quit")) break;
                try {
                    handle(nsSvc, maintain, line);
                } catch (Throwable t) {
                    Out.p("cmd [%s] FAILED: %s", line, root(t));
                }
            }
        }
        if (nsSvc != null) {
            long s = System.currentTimeMillis();
            try {
                nsSvc.shutDown();
                Out.p("shutDown ok in %dms", System.currentTimeMillis() - s);
            } catch (Throwable t) {
                Out.p("shutDown failed: %s", root(t));
            }
        }
        Out.p("bye");
    }

    private static void subscribe(NamingService naming, String svc, String group) {
        AtomicInteger seq = new AtomicInteger();
        EventListener l = (Event e) -> {
            int n = seq.incrementAndGet();
            long ms = System.currentTimeMillis() - T0;
            if (e instanceof NamingEvent ev) {
                List<Instance> hosts = ev.getInstances();
                Out.p("EVENT #%d %sms svc=%s group=%s hosts=%d %s",
                        n, ms, ev.getServiceName(), ev.getGroupName(),
                        hosts == null ? 0 : hosts.size(), summarize(hosts));
                Out.p("  thread=%s", Thread.currentThread().getName());
            } else {
                Out.p("EVENT #%d %sms type=%s %s", n, ms, e.getClass().getName(), e);
            }
        };
        try {
            naming.subscribe(svc, group, l);
            Out.p("subscribed svc=%s", svc);
        } catch (Throwable t) {
            Out.p("subscribe svc=%s FAILED: %s", svc, root(t));
        }
    }

    private static void handle(NamingService naming, NamingMaintainService maintain,
                               String line) throws Exception {
        String[] t = line.split("\\s+");
        switch (t[0]) {
            case "reg" -> {
                Instance i = new Instance();
                i.setIp(t[2]);
                i.setPort(Integer.parseInt(t[3]));
                i.setWeight(t.length > 4 ? Double.parseDouble(t[4]) : 1.0);
                i.setEphemeral(true);
                long s = System.currentTimeMillis();
                naming.registerInstance(t[1], "DEFAULT_GROUP", i);
                Out.p("reg %s %s:%s ok in %dms", t[1], t[2], t[3], System.currentTimeMillis() - s);
            }
            case "dereg" -> {
                long s = System.currentTimeMillis();
                naming.deregisterInstance(t[1], "DEFAULT_GROUP", t[2], Integer.parseInt(t[3]));
                Out.p("dereg %s %s:%s ok in %dms", t[1], t[2], t[3], System.currentTimeMillis() - s);
            }
            case "weight" -> {
                Instance i = new Instance();
                i.setIp(t[2]);
                i.setPort(Integer.parseInt(t[3]));
                i.setWeight(Double.parseDouble(t[4]));
                i.setEphemeral(true);
                long s = System.currentTimeMillis();
                maintain.updateInstance(t[1], "DEFAULT_GROUP", i);
                Out.p("weight %s %s:%s -> %s ok in %dms",
                        t[1], t[2], t[3], t[4], System.currentTimeMillis() - s);
            }
            case "enable" -> {
                Instance i = new Instance();
                i.setIp(t[2]);
                i.setPort(Integer.parseInt(t[3]));
                i.setEnabled(Boolean.parseBoolean(t[4]));
                i.setEphemeral(true);
                maintain.updateInstance(t[1], "DEFAULT_GROUP", i);
                Out.p("enable %s %s:%s -> %s ok", t[1], t[2], t[3], t[4]);
            }
            case "healthy" -> {
                Instance i = new Instance();
                i.setIp(t[2]);
                i.setPort(Integer.parseInt(t[3]));
                i.setHealthy(Boolean.parseBoolean(t[4]));
                i.setEphemeral(true);
                maintain.updateInstance(t[1], "DEFAULT_GROUP", i);
                Out.p("healthy %s %s:%s -> %s accepted by server", t[1], t[2], t[3], t[4]);
            }
            case "unsub" -> {
                naming.unsubscribe(t[1], "DEFAULT_GROUP",
                        (Event e) -> Out.p("unexpected event after unsub: %s", e));
                Out.p("unsubscribed svc=%s", t[1]);
            }
            case "list" -> {
                String svc = t.length > 1 ? t[1] : null;
                List<Instance> hosts = naming.getAllInstances(svc, "DEFAULT_GROUP");
                Out.p("getAllInstances %s -> %d %s", svc, hosts.size(), summarize(hosts));
            }
            case "snap" -> {
                var tm = ManagementFactory.getThreadMXBean();
                Out.p("threads=%d daemon=%d peak=%d heapUsedMB=%d heapMaxMB=%d",
                        tm.getThreadCount(), tm.getDaemonThreadCount(), tm.getPeakThreadCount(),
                        (ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed()) >> 20,
                        (ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getMax()) >> 20);
                for (ThreadInfo ti : tm.dumpAllThreads(false, false)) {
                    Out.raw("    T " + ti.getThreadName() + " " + ti.getThreadState());
                }
            }
            default -> Out.p("unknown cmd: %s", line);
        }
    }

    private static String summarize(List<Instance> hosts) {
        if (hosts == null || hosts.isEmpty()) return "[]";
        StringBuilder sb = new StringBuilder("[");
        for (Instance i : hosts) {
            sb.append(i.getIp()).append(':').append(i.getPort())
              .append(" w=").append(i.getWeight())
              .append(" healthy=").append(i.isHealthy())
              .append(" enabled=").append(i.isEnabled())
              .append("; ");
        }
        return sb.append(']').toString();
    }

    private static Throwable root(Throwable t) {
        Throwable c = t;
        while (c.getCause() != null && c.getCause() != c) c = c.getCause();
        return c;
    }
}
