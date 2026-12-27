package io.github.wssaidong.nacossync.cli;

import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

/**
 * nks cluster 子命令(issue 24):只读 list。
 */
@Command(name = "cluster", description = "Kong 集群管理(只读)。", subcommands = ClusterCli.ListCmd.class)
public class ClusterCli {

    @Mixin
    CliHelp help = new CliHelp();

    @Command(name = "list", description = "列出已登记的 Kong 集群。")
    static final class ListCmd implements Runnable {

        @Spec
        CommandSpec spec;

        @Mixin
        CliHelp help = new CliHelp();

        @Override
        public void run() {
            NksCli.printJson(spec, ((NksCli) spec.root().userObject()).client().listKongClusters());
        }
    }
}
