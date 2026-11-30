package com.iflytek.dshhub.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.servers.Server;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * OpenAPI metadata configuration for generated API documentation.
 */
@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI dshhubOpenAPI() {
        return new OpenAPI()
                .info(new Info()
                        .title("DSHHub API")
                        .description("Skills Registry Platform")
                        .version("0.1.0-beta.7"))
                .servers(List.of(
                        new Server().url("http://localhost:8080").description("Local development")
                ));
    }
}
