package com.iflytek.dshhub.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.ComposedSchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.servers.Server;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;

import java.util.List;

/**
 * OpenAPI metadata configuration for generated API documentation.
 */
@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI dshhubOpenAPI() {
        return new OpenAPI()
                .components(new Components().addSchemas("PluginLabelSlug",
                        new StringSchema().pattern("^[a-z0-9][a-z0-9-]{0,63}$")))
                .info(new Info()
                        .title("DSHHub API")
                        .description("Skills Registry Platform")
                        .version("0.1.0-beta.7"))
                .servers(List.of(
                        new Server().url("http://localhost:8080").description("Local development")
                ));
    }

    @Bean
    public OpenApiCustomizer pluginSubmissionRequestSchemas() {
        return api -> {
            var path = api.getPaths().get("/api/v1/plugins/submissions");
            if (path == null || path.getPost() == null) {
                return;
            }
            var components = api.getComponents();
            components.addSchemas("NpmSubmissionRequest", submissionSchema(
                    List.of("npm"), "packageName", new StringSchema().maxLength(214)));
            components.addSchemas("GitSubmissionRequest", submissionSchema(
                    List.of("git"), "url", new StringSchema().maxLength(1000)));
            components.addSchemas("MultipartSubmissionRequest", submissionSchema(
                    List.of("zip", "folder"), "package", new StringSchema().format("binary")));

            var content = path.getPost().getRequestBody().getContent();
            content.get(MediaType.APPLICATION_JSON_VALUE).schema(new ComposedSchema()
                    .addOneOfItem(schemaRef("NpmSubmissionRequest"))
                    .addOneOfItem(schemaRef("GitSubmissionRequest")));
            content.get(MediaType.MULTIPART_FORM_DATA_VALUE).schema(schemaRef("MultipartSubmissionRequest"));
        };
    }

    private static Schema<?> submissionSchema(List<String> sources, String input, Schema<?> inputSchema) {
        return new ObjectSchema()
                .addProperty("namespace", new StringSchema())
                .addProperty("visibility", new StringSchema()._enum(List.of("PUBLIC", "NAMESPACE_ONLY", "PRIVATE")))
                .addProperty("sourceType", new StringSchema()._enum(sources))
                .addProperty(input, inputSchema)
                .required(List.of("namespace", "visibility", "sourceType", input));
    }

    private static Schema<?> schemaRef(String name) {
        return new Schema<>().$ref("#/components/schemas/" + name);
    }
}
