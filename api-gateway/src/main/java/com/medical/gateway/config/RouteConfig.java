package com.medical.gateway.config;

import com.medical.gateway.filter.PacsAuditFilter;
import com.medical.gateway.filter.RateLimitFilter;
import com.medical.gateway.filter.TenantValidationFilter;
import com.medical.gateway.filter.TrustedIdentityFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RouteConfig {

    @Value("${gateway.base-path:}")
    private String basePath;

    @Value("${uploader-service.url}")
    private String uploaderServiceUrl;

    @Value("${downloader-service.url}")
    private String downloaderServiceUrl;

    private final TrustedIdentityFilter trustedIdentityFilter;
    private final TenantValidationFilter tenantValidationFilter;
    private final RateLimitFilter rateLimitFilter;
    private final PacsAuditFilter pacsAuditFilter;

    public RouteConfig(TrustedIdentityFilter trustedIdentityFilter,
                       TenantValidationFilter tenantValidationFilter,
                       RateLimitFilter rateLimitFilter,
                       PacsAuditFilter pacsAuditFilter) {
        this.trustedIdentityFilter = trustedIdentityFilter;
        this.tenantValidationFilter = tenantValidationFilter;
        this.rateLimitFilter = rateLimitFilter;
        this.pacsAuditFilter = pacsAuditFilter;
    }

    @Bean
    public RouteLocator customRouteLocator(RouteLocatorBuilder builder) {
        return builder.routes()

                .route("file-upload-route", r -> r
                        .path(basePath + "/api/v1/files/upload", basePath + "/api/v1/files/upload/batch")
                        .and()
                        .method("POST")
                        .filters(f -> f
                                .rewritePath(basePath + "(?<segment>/?.*)", "${segment}")
                                .filter(trustedIdentityFilter.apply(new TrustedIdentityFilter.Config()))
                                .filter(rateLimitFilter.apply(new RateLimitFilter.Config()))
                                .filter(tenantValidationFilter.apply(new TenantValidationFilter.Config()))
                        )
                        .metadata("response-timeout", 600000)
                        .metadata("connect-timeout", 10000)
                        .uri(uploaderServiceUrl))

                .route("file-read-route", r -> r
                        .path(basePath + "/api/v1/files", basePath + "/api/v1/files/**")
                        .and()
                        .method("GET")
                        .filters(f -> f
                                .rewritePath(basePath + "(?<segment>/?.*)", "${segment}")
                                .filter(trustedIdentityFilter.apply(new TrustedIdentityFilter.Config()))
                                .filter(rateLimitFilter.apply(new RateLimitFilter.Config()))
                                .filter(tenantValidationFilter.apply(new TenantValidationFilter.Config()))
                        )
                        .metadata("response-timeout", 300000)
                        .metadata("connect-timeout", 10000)
                        .uri(downloaderServiceUrl))

                .route("pacs-query-route", r -> r
                        .path(basePath + "/api/v1/pacs/**")
                        .filters(f -> f
                                .rewritePath(basePath + "(?<segment>/?.*)", "${segment}")
                                .filter(trustedIdentityFilter.apply(new TrustedIdentityFilter.Config()))
                                .filter(rateLimitFilter.apply(new RateLimitFilter.Config()))
                                .filter(tenantValidationFilter.apply(new TenantValidationFilter.Config()))
                                .filter(pacsAuditFilter.apply(new PacsAuditFilter.Config()))
                        )
                        .metadata("response-timeout", 600000)
                        .metadata("connect-timeout", 10000)
                        .uri(downloaderServiceUrl))

                .build();
    }
}
