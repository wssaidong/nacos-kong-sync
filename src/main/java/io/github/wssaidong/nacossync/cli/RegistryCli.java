package io.github.wssaidong.nacossync.cli;

import io.github.wssaidong.nacossync.client.RequestBodies;
import java.util.List;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * nks registry 子命令(issue 24):list / notify。
 */
@Command(
        name = "registry",
        description = "注册中心管理。",
        subcommands = {RegistryCli.ListCmd.class, RegistryCli.NotifyCmd.class})
public class RegistryCli {

    @Mixin
    CliHelp help = new CliHelp();

    @Command(name = "list", description = "列出注册中心。")
    static final class ListCmd implements Runnable {

        @Spec
        CommandSpec spec;

        @Mixin
        CliHelp help = new CliHelp();

        @Override
        public void run() {
            NksCli.printJson(spec, ((NksCli) spec.root().userObject()).client().listRegistries());
        }
    }

    @Command(name = "notify", description = "通知实例变更,按服务维度触发全量对账。")
    static final class NotifyCmd implements Runnable {

        @Spec
        CommandSpec spec;

        @Mixin
        CliHelp help = new CliHelp();

        @Parameters(paramLabel = "NAME", description = "注册中心名。")
        String name;

        @Option(names = "--services", split = ",", description = "受影响服务(逗号分隔,缺省为全部)。")
        List<String> services;

        @Override
        public void run() {
            var body = services == null ? null : RequestBodies.servicesBody(services);
            NksCli.printJson(spec, ((NksCli) spec.root().userObject()).client().notifyRegistry(name, body));
        }
    }
}
