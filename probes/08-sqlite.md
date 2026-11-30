# 实测项 8:SQLite 存储层行为(WAL 并发 / kill -9 / 迁移可重复)

- 日期:2026-11-30 本地时间 09:15-09:17
- 环境:macOS + OrbStack 宿主机直接跑 JVM(不涉及容器);Java 21
- 驱动:`org.xerial:sqlite-jdbc:3.53.4.0`
- PRAGMA:`journal_mode=WAL`,`busy_timeout=5000`,`synchronous=FULL`
- 探针:`probes/src/main/java/nks/probes/SqliteProbe.java`
- 原始输出:`probes/raw/08-sqlite.txt`

## 命令

```bash
java -cp ... SqliteProbe wal <db>          # 1 写线程(20行/事务)+ 2 读线程,并发 5 秒
java -cp ... SqliteProbe migrate <db>      # 同一迁移脚本连跑两遍 + 故意重复 ALTER
java -cp ... SqliteProbe child-writer <db> # 子进程每批 10 行提交(100ms/批)
kill -9 <child-pid>                        # 出现第一条 commit 后杀
java -cp ... SqliteProbe verify <db>       # 重开验证行数 / 撕裂批次
```

## 关键实测结果(完整数据见 raw 文件)

| 场景 | 结果 |
| --- | --- |
| WAL 并发 5s(1写+2读) | 写 140,040 行、读 818 次,**busyOnWrite=0 busyOnRead=0** |
| 迁移连跑两遍 | 两遍均无错(run1=6ms, run2=1ms);故意重复 `ADD COLUMN` 报 `duplicate column name`(预期,可捕获转幂等) |
| kill -9 写入进程 | 提交过 3 批(30 行)后 kill -9,重开全部可读,**无撕裂批次**(每批恰好 10 行) |

## 结论

1. 【实测确认】WAL 模式下单写多读并发无 BUSY 冲突,读写互不阻塞,吞吐足够同步引擎使用。
2. 【实测确认】事务边界完整:kill -9 不丢已提交事务,不产生半批数据;未提交的内存态丢失(预期)。
3. 【实测确认】`CREATE TABLE IF NOT EXISTS` + 幂等 upsert 可让迁移重复执行无错;裸 `ALTER ADD COLUMN` 重复执行会报错,迁移器需显式检查列存在性(catch `duplicate column name` 或先查 `PRAGMA table_info`)。

## 对 design.md 的影响

- 设计文档采用 SQLite 做状态存储的前提(WAL 并发安全、崩溃不丢已提交数据、迁移可重复)全部成立,**无需修改**。
- 建议补充一条实现约束(属实现层,不改设计结论):迁移器对 `ADD COLUMN` 类语句必须先查 `PRAGMA table_info` 判断列是否存在,不能依赖 SQLite 报错回滚。
- design.md 如引用了本项预期,无需改动;如未写明「迁移必须幂等」的约束,可在实现章节补充。
