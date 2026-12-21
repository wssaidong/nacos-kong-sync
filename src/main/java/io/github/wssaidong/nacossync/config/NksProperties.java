package io.github.wssaidong.nacossync.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 组件配置(设计第 13 节):全部可由环境变量覆盖。
 */
@ConfigurationProperties(prefix = "nks")
public class NksProperties {

    private String apiKey = "";
    private String dataDir = "./data";
    private String secretDir = "";
    private int listTtlSec = 60;
    private int maxTargetEvents = 10000;

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey == null ? "" : apiKey;
    }

    public String getDataDir() {
        return dataDir;
    }

    public void setDataDir(String dataDir) {
        this.dataDir = dataDir == null || dataDir.isBlank() ? "./data" : dataDir;
    }

    public String getSecretDir() {
        return secretDir;
    }

    public void setSecretDir(String secretDir) {
        this.secretDir = secretDir == null ? "" : secretDir;
    }

    public int getListTtlSec() {
        return listTtlSec;
    }

    public void setListTtlSec(int listTtlSec) {
        this.listTtlSec = listTtlSec <= 0 ? 60 : listTtlSec;
    }

    public int getMaxTargetEvents() {
        return maxTargetEvents;
    }

    public void setMaxTargetEvents(int maxTargetEvents) {
        this.maxTargetEvents = maxTargetEvents <= 0 ? 10000 : maxTargetEvents;
    }
}
