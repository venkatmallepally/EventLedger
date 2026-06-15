package com.eventledger.account.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI openApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Event Ledger – Account Service API")
                        .description("""
                                Internal API for account balance management. Called only by the Event Gateway.

                                **Authentication:** every request must carry the `X-Internal-Api-Key` header.
                                Requests without a valid key are rejected with `401 Unauthorized`.
                                """)
                        .version("1.0.0"))
                .components(new Components()
                        .addSecuritySchemes("apiKey",
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.APIKEY)
                                        .in(SecurityScheme.In.HEADER)
                                        .name("X-Internal-Api-Key")
                                        .description("Shared secret between Event Gateway and Account Service")));
    }
}
