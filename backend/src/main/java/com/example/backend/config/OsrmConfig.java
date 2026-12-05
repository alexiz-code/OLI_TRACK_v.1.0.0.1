package com.example.backend.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import reactor.netty.http.client.HttpClient;
import java.time.Duration;
import io.netty.channel.ChannelOption;

@Configuration
@EnableConfigurationProperties(OsrmProperties.class)
public class OsrmConfig {

    @Bean
    public WebClient osrmWebClient(OsrmProperties properties) {
        return WebClient.builder()
                .baseUrl(properties.getBaseUrl())
                .clientConnector(new ReactorClientHttpConnector(HttpClient.create()
                        .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, properties.getConnectTimeoutMs())
                        .responseTimeout(Duration.ofMillis(properties.getResponseTimeoutMs()))))
                .build();
    }

    @Bean
    @Qualifier("valhallaWebClient")
    public WebClient valhallaWebClient(OsrmProperties properties) {
        return WebClient.builder()
                .baseUrl(properties.getValhallaBaseUrl())
                .clientConnector(new ReactorClientHttpConnector(HttpClient.create()
                        .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, properties.getConnectTimeoutMs())
                        .responseTimeout(Duration.ofMillis(properties.getResponseTimeoutMs()))))
                .build();
    }
}
