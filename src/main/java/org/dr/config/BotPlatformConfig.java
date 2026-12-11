package org.dr.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.time.Duration;
import java.util.concurrent.Executor;

/**
 * Infrastructure configuration for the Native Bot Platform:
 * - Dedicated async thread pool for non-blocking bot dispatch (auto-reply + webhooks)
 * - Dedicated {@link RestClient} with strict 5-second connect/read timeouts for external webhooks
 */
@Configuration
@EnableAsync
public class BotPlatformConfig {

    public static final String BOT_DISPATCH_EXECUTOR = "botDispatchExecutor";
    public static final String BOT_WEBHOOK_REST_CLIENT = "botWebhookRestClient";

    @Bean(name = BOT_DISPATCH_EXECUTOR)
    public Executor botDispatchExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(16);
        executor.setQueueCapacity(200);
        executor.setThreadNamePrefix("bot-dispatch-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(10);
        executor.initialize();
        return executor;
    }

    @Bean(name = BOT_WEBHOOK_REST_CLIENT)
    public RestClient botWebhookRestClient(RestClient.Builder builder) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory() {
            @Override
            protected void prepareConnection(HttpURLConnection connection, String httpMethod) throws IOException {
                super.prepareConnection(connection, httpMethod);
                connection.setInstanceFollowRedirects(false);
            }
        };
        requestFactory.setConnectTimeout((int) Duration.ofSeconds(5).toMillis());
        requestFactory.setReadTimeout((int) Duration.ofSeconds(5).toMillis());
        return builder
                .requestFactory(requestFactory)
                .build();
    }
}
