package io.github.wssaidong.nacossync.cli;

import io.github.wssaidong.nacossync.client.RequestBodies;
import java.util.ArrayList;
import java.util.List;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;
import tools.jackson.databind.JsonNode;

/**
 * nks subscription 子命令(issue 24):list/get/create/update/delete/status/events/sync。
 */
@Command(
        name = "subscription",
        description = "订阅管理。",
        subcommands = {
            SubscriptionCli.ListCmd.class,
            SubscriptionCli.GetCmd.class,
            SubscriptionCli.CreateCmd.class,
            SubscriptionCli.UpdateCmd.class,
            SubscriptionCli.DeleteCmd.class,
            SubscriptionCli.ResumeCmd.class,
            SubscriptionCli.StatusCmd.class,
            SubscriptionCli.EventsCmd.class,
            SubscriptionCli.SyncCmd.class,
            SubscriptionCli.TargetsCli.class
        })
public class SubscriptionCli {

    @Mixin
    CliHelp help = new CliHelp();

    @Command(name = "list", description = "列出订阅。")
    static final class ListCmd implements Runnable {

        @Spec
        CommandSpec spec;

        @Mixin
        CliHelp help = new CliHelp();

        @Option(names = "--kong", description = "按 Kong 集群名过滤。")
        String kong;

        @Option(names = "--registry", description = "按注册中心名过滤。")
        String registry;

        @Override
        public void run() {
            NksCli.printJson(spec, root().client().listSubscriptions(kong, registry));
        }

        private NksCli root() {
            return (NksCli) spec.root().userObject();
        }
    }

    @Command(name = "get", description = "查看订阅详情。")
    static final class GetCmd implements Runnable {

        @Spec
        CommandSpec spec;

        @Mixin
        CliHelp help = new CliHelp();

        @Parameters(paramLabel = "NAME", description = "订阅名。")
        String name;

        @Override
        public void run() {
            NksCli.printJson(spec, root().client().getSubscription(name));
        }

        private NksCli root() {
            return (NksCli) spec.root().userObject();
        }
    }

    abstract static class WriteCmd implements Runnable {

        @Spec
        CommandSpec spec;

        @Mixin
        CliHelp help = new CliHelp();

        @Option(names = "--name", description = "订阅名。")
        String name;

        @Option(names = "--kong-cluster", description = "Kong 集群名。")
        String kongCluster;

        @Option(names = "--registry", description = "注册中心名。")
        String registry;

        @Option(names = "--namespace", description = "命名空间(默认 public)。")
        String namespace;

        @Option(names = "--group", description = "分组。")
        String group;

        @Option(names = "--services", description = "服务清单:逗号分隔,或 JSON 数组/对象字符串。")
        String services;

        @Option(names = "--adopt-existing", arity = "0..1", fallbackValue = "true", description = "接管既有 upstream。")
        Boolean adoptExisting;

        @Option(names = "--empty-grace-sec", description = "空列表宽限期(秒)。")
        Integer emptyGraceSec;

        @Option(names = "--enabled", arity = "0..1", fallbackValue = "true", description = "是否启用(默认 true)。")
        Boolean enabled;

        @Option(names = "--upstream-config", description = "upstream 配置 JSON 字符串。")
        String upstreamConfig;

        @Option(names = "--sync-policy", description = "同步策略 JSON 字符串。")
        String syncPolicy;

        @Option(names = "--notifications", description = "订阅级告警 webhook 配置 JSON 字符串,空数组即清除。")
        String notifications;

        JsonNode body() {
            return RequestBodies.subscription()
                    .name(name)
                    .kongCluster(kongCluster)
                    .registry(registry)
                    .namespace(namespace)
                    .group(group)
                    .services(services)
                    .adoptExisting(adoptExisting)
                    .emptyGraceSec(emptyGraceSec)
                    .enabled(enabled)
                    .upstreamConfig(upstreamConfig)
                    .syncPolicy(syncPolicy)
                    .notifications(notifications)
                    .build();
        }

        NksCli root() {
            return (NksCli) spec.root().userObject();
        }

        List<String> missingRequired() {
            List<String> missing = new ArrayList<>();
            if (name == null) {
                missing.add("--name");
            }
            if (kongCluster == null) {
                missing.add("--kong-cluster");
            }
            if (registry == null) {
                missing.add("--registry");
            }
            if (services == null || services.isBlank()) {
                missing.add("--services");
            }
            return missing;
        }
    }

    @Command(name = "create", description = "新增订阅。")
    static final class CreateCmd extends WriteCmd {

        @Override
        public void run() {
            List<String> missing = missingRequired();
            if (!missing.isEmpty()) {
                throw new CliException("缺少必填选项: " + String.join(", ", missing));
            }
            NksCli.printJson(spec, root().client().createSubscription(body()));
        }
    }

    @Command(name = "update", description = "更新订阅(仅提交指定字段,其余保持不变)。")
    static final class UpdateCmd extends WriteCmd {

        @Parameters(index = "0", paramLabel = "NAME", description = "订阅名。")
        String positionalName;

        @Override
        public void run() {
            String target = name != null && !name.isBlank() ? name : positionalName;
            if (target == null || target.isBlank()) {
                throw new CliException("缺少必填的订阅名,用法: nks subscription update NAME");
            }
            NksCli.printJson(spec, root().client().updateSubscription(target, body()));
        }
    }

    @Command(name = "delete", description = "删除订阅;--cleanup 连带清理 upstream,--dry-run 只预演。")
    static final class DeleteCmd implements Runnable {

        @Spec
        CommandSpec spec;

        @Mixin
        CliHelp help = new CliHelp();

        @Parameters(paramLabel = "NAME", description = "订阅名。")
        String name;

        @Option(names = "--cleanup", description = "同时清理本工具创建的 upstream。")
        boolean cleanup;

        @Option(names = "--dry-run", description = "仅预演清理,不实际删除(需搭配 --cleanup)。")
        boolean dryRun;

        @Override
        public void run() {
            NksCli.printJson(spec, root().client().deleteSubscription(name, cleanup, dryRun));
        }

        private NksCli root() {
            return (NksCli) spec.root().userObject();
        }
    }

    /** 清理失败恢复(issue 34 方案 A):resume_sync 恢复同步保留绑定,continue_cleanup 继续清理直到删除。 */
    @Command(name = "resume", description = "恢复 cleaning_failed 状态的订阅。")
    static final class ResumeCmd implements Runnable {

        @Spec
        CommandSpec spec;

        @Mixin
        CliHelp help = new CliHelp();

        @Parameters(paramLabel = "NAME", description = "订阅名。")
        String name;

        @Option(
                names = "--action",
                required = true,
                description = "恢复动作:resume_sync(重启引擎继续同步,保留绑定)或 continue_cleanup(继续清理直到完成并删除)。")
        String action;

        @Override
        public void run() {
            NksCli.printJson(spec, root().client().resumeSubscription(name, action));
        }

        private NksCli root() {
            return (NksCli) spec.root().userObject();
        }
    }

    @Command(name = "status", description = "查看订阅同步状态。")
    static final class StatusCmd implements Runnable {

        @Spec
        CommandSpec spec;

        @Mixin
        CliHelp help = new CliHelp();

        @Parameters(paramLabel = "NAME", description = "订阅名。")
        String name;

        @Override
        public void run() {
            NksCli.printJson(spec, root().client().subscriptionStatus(name));
        }

        private NksCli root() {
            return (NksCli) spec.root().userObject();
        }
    }

    @Command(name = "events", description = "查看订阅的 target 变更事件。")
    static final class EventsCmd implements Runnable {

        @Spec
        CommandSpec spec;

        @Mixin
        CliHelp help = new CliHelp();

        @Parameters(paramLabel = "NAME", description = "订阅名。")
        String name;

        @Option(names = "--service", description = "按服务名过滤。")
        String service;

        @Option(names = "--cluster", description = "按目标 Kong 集群名过滤。")
        String cluster;

        @Option(names = "--limit", description = "最多返回条数。")
        Integer limit;

        @Override
        public void run() {
            NksCli.printJson(spec, root().client().subscriptionEvents(name, service, cluster, limit));
        }

        private NksCli root() {
            return (NksCli) spec.root().userObject();
        }
    }

    @Command(name = "sync", description = "立即触发一次全量对账。")
    static final class SyncCmd implements Runnable {

        @Spec
        CommandSpec spec;

        @Mixin
        CliHelp help = new CliHelp();

        @Parameters(paramLabel = "NAME", description = "订阅名。")
        String name;

        @Option(names = "--services", split = ",", description = "仅对账指定服务(逗号分隔)。")
        List<String> services;

        @Override
        public void run() {
            JsonNode body = services == null ? null : RequestBodies.servicesBody(services);
            NksCli.printJson(spec, root().client().syncSubscription(name, body));
        }

        private NksCli root() {
            return (NksCli) spec.root().userObject();
        }
    }

    /** 复制目标管理(issue 27):list/add/update/remove,作用于单个订阅。 */
    @Command(
            name = "targets",
            description = "订阅复制目标(多集群容灾复制规则)管理。",
            subcommands = {
                SubscriptionCli.TargetsCli.ListCmd.class,
                SubscriptionCli.TargetsCli.AddCmd.class,
                SubscriptionCli.TargetsCli.UpdateCmd.class,
                SubscriptionCli.TargetsCli.RemoveCmd.class
            })
    static class TargetsCli {

        @Command(name = "list", description = "列出订阅的复制目标。")
        static final class ListCmd implements Runnable {

            @Spec
            CommandSpec spec;

            @Mixin
            CliHelp help = new CliHelp();

            @Parameters(paramLabel = "NAME", description = "订阅名。")
            String name;

            @Override
            public void run() {
                NksCli.printJson(spec, root().client().listReplicationTargets(name));
            }

            private NksCli root() {
                return (NksCli) spec.root().userObject();
            }
        }

        @Command(name = "add", description = "为订阅增加一个复制目标 Kong 集群。")
        static final class AddCmd implements Runnable {

            @Spec
            CommandSpec spec;

            @Mixin
            CliHelp help = new CliHelp();

            @Parameters(paramLabel = "NAME", description = "订阅名。")
            String name;

            @Option(names = "--kong-cluster", required = true, description = "目标 Kong 集群名。")
            String kongCluster;

            @Option(names = "--sync-policy", description = "该目标的 sync_policy JSON 字符串(覆盖订阅策略)。")
            String syncPolicy;

            @Option(names = "--enabled", arity = "0..1", fallbackValue = "true", description = "是否启用(默认 true)。")
            Boolean enabled;

            @Override
            public void run() {
                NksCli.printJson(
                        spec,
                        root().client()
                                .addReplicationTarget(
                                        name, RequestBodies.replicationTargetBody(kongCluster, syncPolicy, enabled)));
            }

            private NksCli root() {
                return (NksCli) spec.root().userObject();
            }
        }

        @Command(name = "update", description = "更新订阅的复制目标(仅提交指定字段)。")
        static final class UpdateCmd implements Runnable {

            @Spec
            CommandSpec spec;

            @Mixin
            CliHelp help = new CliHelp();

            @Parameters(paramLabel = "NAME", description = "订阅名。")
            String name;

            @Parameters(paramLabel = "CLUSTER", index = "1", description = "目标 Kong 集群名。")
            String cluster;

            @Option(names = "--sync-policy", description = "该目标的 sync_policy JSON 字符串。")
            String syncPolicy;

            @Option(names = "--enabled", arity = "0..1", fallbackValue = "true", description = "是否启用。")
            Boolean enabled;

            @Override
            public void run() {
                NksCli.printJson(
                        spec,
                        root().client()
                                .updateReplicationTarget(
                                        name, cluster, RequestBodies.replicationTargetBody(null, syncPolicy, enabled)));
            }

            private NksCli root() {
                return (NksCli) spec.root().userObject();
            }
        }

        @Command(name = "remove", description = "移除订阅的复制目标。")
        static final class RemoveCmd implements Runnable {

            @Spec
            CommandSpec spec;

            @Mixin
            CliHelp help = new CliHelp();

            @Parameters(paramLabel = "NAME", description = "订阅名。")
            String name;

            @Parameters(paramLabel = "CLUSTER", index = "1", description = "目标 Kong 集群名。")
            String cluster;

            @Override
            public void run() {
                NksCli.printJson(spec, root().client().deleteReplicationTarget(name, cluster));
            }

            private NksCli root() {
                return (NksCli) spec.root().userObject();
            }
        }
    }
}
