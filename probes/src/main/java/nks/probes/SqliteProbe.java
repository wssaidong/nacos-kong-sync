package nks.probes;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 实测项 8:SQLite 存储层行为(WAL 并发读写、kill -9 不丢数据、迁移可重复执行)。
 *
 * 子命令:
 *   wal <db>           1 写线程 + 2 读线程并发跑 5 秒,记 BUSY 错误和吞吐
 *   migrate <db>       同一迁移脚本连跑两遍,第二遍必须无错且 schema 不变
 *   child-writer <db>  供 kill -9 测试用:循环写批次(每批 10 行,事务提交后打印)
 *   verify <db>        读回:行数、最大 id、每个批次的行数是否完整
 */
public final class SqliteProbe {

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage: SqliteProbe <wal|migrate|child-writer|verify> <db>");
            System.exit(2);
        }
        switch (args[0]) {
            case "wal" -> wal(args[1]);
            case "migrate" -> migrate(args[1]);
            case "child-writer" -> childWriter(args[1]);
            case "verify" -> verify(args[1]);
            default -> throw new IllegalArgumentException(args[0]);
        }
    }

    private static Connection open(String db) throws Exception {
        Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
        try (Statement s = c.createStatement()) {
            s.execute("PRAGMA journal_mode=WAL");
            s.execute("PRAGMA busy_timeout=5000");
            s.execute("PRAGMA synchronous=FULL");
        }
        return c;
    }

    // ---------- WAL 并发 ----------

    private static void wal(String db) throws Exception {
        try (Connection c = open(db)) {
            exec(c, "DROP TABLE IF EXISTS probe_wal");
            exec(c, "CREATE TABLE probe_wal(id INTEGER PRIMARY KEY, batch INTEGER, note TEXT)");
        }
        AtomicBoolean stop = new AtomicBoolean(false);
        AtomicInteger busyWrites = new AtomicInteger();
        AtomicInteger writes = new AtomicInteger();
        AtomicInteger reads = new AtomicInteger();
        AtomicInteger readErrs = new AtomicInteger();
        List<Thread> threads = new ArrayList<>();
        Thread w = Thread.ofPlatform().name("probe-writer").start(() -> {
            try (Connection c = open(db)) {
                c.setAutoCommit(false);
                int batch = 0;
                while (!stop.get()) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO probe_wal(batch, note) VALUES(?, ?)")) {
                        for (int i = 0; i < 20; i++) {
                            ps.setInt(1, batch);
                            ps.setString(2, "w" + i);
                            ps.addBatch();
                        }
                        ps.executeBatch();
                        c.commit();
                        batch++;
                        writes.addAndGet(20);
                    } catch (Exception e) {
                        if (String.valueOf(e).contains("BUSY")) busyWrites.incrementAndGet();
                        else throw new RuntimeException(e);
                    }
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        threads.add(w);
        for (int r = 0; r < 2; r++) {
            Thread t = Thread.ofPlatform().name("probe-reader-" + r).start(() -> {
                while (!stop.get()) {
                    try (Connection c = open(db);
                         Statement s = c.createStatement();
                         ResultSet rs = s.executeQuery("SELECT COUNT(*), MAX(id) FROM probe_wal")) {
                        rs.next();
                        reads.incrementAndGet();
                    } catch (Exception e) {
                        if (String.valueOf(e).contains("BUSY")) readErrs.incrementAndGet();
                        else throw new RuntimeException(e);
                    }
                }
            });
            threads.add(t);
        }
        Thread.sleep(5000);
        stop.set(true);
        for (Thread t : threads) t.join();
        Out.p("WAL 5s: writes=%d readQueries=%d busyOnWrite=%d busyOnRead=%d",
                writes.get(), reads.get(), busyWrites.get(), readErrs.get());
    }

    // ---------- 迁移重复执行 ----------

    private static void migrate(String db) throws Exception {
        String[] script = {
                """
                CREATE TABLE IF NOT EXISTS subscriptions(
                  id TEXT PRIMARY KEY, registry TEXT NOT NULL, namespace TEXT NOT NULL,
                  service TEXT NOT NULL, upstream TEXT NOT NULL, state TEXT NOT NULL)
                """,
                """
                CREATE TABLE IF NOT EXISTS meta(
                  k TEXT PRIMARY KEY, v TEXT NOT NULL)
                """,
                "INSERT INTO meta(k, v) VALUES('schema_version', '1') " +
                        "ON CONFLICT(k) DO UPDATE SET v='1'",
        };
        try (Connection c = open(db)) {
            String colsBefore = columns(c, "subscriptions");
            for (int run = 1; run <= 2; run++) {
                long t0 = System.currentTimeMillis();
                for (String sql : script) {
                    exec(c, sql);
                }
                Out.p("migration run %d ok in %dms", run, System.currentTimeMillis() - t0);
            }
            String colsAfter = columns(c, "subscriptions");
            exec(c, "ALTER TABLE subscriptions ADD COLUMN extra_col TEXT");
            try {
                exec(c, "ALTER TABLE subscriptions ADD COLUMN extra_col TEXT");
                Out.p("duplicate ALTER ADD COLUMN: NO ERROR (sqlite allows duplicate col?)");
            } catch (Exception e) {
                Out.p("duplicate ALTER ADD COLUMN errors as expected: %s", e.getMessage().trim());
            }
            Out.p("columns before=%s after=%s", colsBefore, colsAfter);
            try (Statement s = c.createStatement();
                 ResultSet rs = s.executeQuery("SELECT v FROM meta WHERE k='schema_version'")) {
                rs.next();
                Out.p("schema_version=%s (idempotent upsert ok)", rs.getString(1));
            }
        }
    }

    private static String columns(Connection c, String table) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rs.next()) {
                if (!sb.isEmpty()) sb.append(',');
                sb.append(rs.getString("name"));
            }
        }
        return sb.toString();
    }

    // ---------- kill -9 子进程写入 ----------

    private static void childWriter(String db) throws Exception {
        try (Connection c = open(db)) {
            exec(c, "CREATE TABLE IF NOT EXISTS probe_kill(id INTEGER PRIMARY KEY, batch INTEGER, seq INTEGER)");
            c.setAutoCommit(false);
            int batch = 0;
            while (true) {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO probe_kill(batch, seq) VALUES(?, ?)")) {
                    for (int i = 0; i < 10; i++) {
                        ps.setInt(1, batch);
                        ps.setInt(2, i);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                    c.commit();
                }
                batch++;
                System.out.println("committed batch " + batch);
                System.out.flush();
                Thread.sleep(100);
            }
        }
    }

    private static void verify(String db) throws Exception {
        try (Connection c = open(db);
             Statement s = c.createStatement()) {
            try (ResultSet rs = s.executeQuery("SELECT COUNT(*), COALESCE(MAX(id),-1) FROM probe_kill")) {
                rs.next();
                Out.p("rows=%d maxId=%d", rs.getLong(1), rs.getLong(2));
            }
            try (ResultSet rs = s.executeQuery(
                    "SELECT batch, COUNT(*) FROM probe_kill GROUP BY batch HAVING COUNT(*) <> 10")) {
                boolean bad = false;
                while (rs.next()) {
                    bad = true;
                    Out.p("TORN batch %d rows=%d", rs.getInt(1), rs.getInt(2));
                }
                if (!bad) Out.p("no torn batches: every committed batch has exactly 10 rows");
            }
            try (ResultSet rs = s.executeQuery("SELECT DISTINCT batch FROM probe_kill ORDER BY batch")) {
                List<Integer> batches = new ArrayList<>();
                while (rs.next()) batches.add(rs.getInt(1));
                Out.p("batches present=%s", batches);
            }
        }
    }

    private static void exec(Connection c, String sql) throws Exception {
        try (Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }
}
