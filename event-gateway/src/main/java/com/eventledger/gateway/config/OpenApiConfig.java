package com.eventledger.gateway.config;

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
                        .title("Event Ledger – Gateway API")
                        .description("""
                                Public-facing API for submitting and querying financial ledger events.

                                **Authentication:** obtain a Bearer JWT from `POST /auth/token`, then pass it
                                as `Authorization: Bearer <token>` on all `/events` requests.

                                **Idempotency:** re-submitting an event with the same `eventId` returns `200`
                                with the original data — the event is never applied twice.
                                """)
                        .version("1.0.0"))
                .components(new Components()
                        .addSecuritySchemes("bearerAuth",
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.HTTP)
                                        .scheme("bearer")
                                        .bearerFormat("JWT")
                                        .description("JWT token obtained from POST /auth/token")));
    }
}
