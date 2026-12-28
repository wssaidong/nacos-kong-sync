package io.github.wssaidong.nacossync.mcp;

import io.github.wssaidong.nacossync.api.ApiKeyFilter;
import io.github.wssaidong.nacossync.client.NksApiClient;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema.Implementation;
import io.modelcontextprotocol.spec.McpSchema.ServerCapabilities;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 主应用 /mcp 端点(issue 31):官方 SDK streamable HTTP transport 与 --mcp stdio 并存,
 * 工具面共用 NksMcpTools;工具调用走本地 REST 同层(带生效 key 的 loopback),不触碰 .nks-lock。
 * 绑定端口到 WebServerInitializedEvent 才确定,故 MCP server 在该事件里组装挂上 transport。
 */
@Configuration
class McpHttpConfig implements ApplicationListener<WebServerInitializedEvent> {

    @Bean
    HttpServletStreamableServerTransportProvider mcpTransportProvider() {
        return HttpServletStreamableServerTransportProvider.builder()
                .jsonMapper(McpJsonDefaults.getMapper())
                .build();
    }

    @Bean
    ServletRegistrationBean<HttpServletStreamableServerTransportProvider> mcpServletRegistration(
            HttpServletStreamableServerTransportProvider provider) {
        return new ServletRegistrationBean<>(provider, "/mcp");
    }

    @Override
    public void onApplicationEvent(WebServerInitializedEvent event) {
        ApplicationContext context = event.getApplicationContext();
        HttpServletStreamableServerTransportProvider provider =
                context.getBean(HttpServletStreamableServerTransportProvider.class);
        NksApiClient client = new NksApiClient(
                "http://localhost:" + event.getWebServer().getPort(),
                context.getBean(ApiKeyFilter.class).effectiveKey());
        McpServer.sync(provider)
                .serverInfo(new Implementation(McpMode.SERVER_NAME, McpMode.version()))
                .capabilities(ServerCapabilities.builder().tools(true).build())
                .tools(NksMcpTools.build(client))
                .build();
    }
}
