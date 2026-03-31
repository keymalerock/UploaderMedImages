package com.medical.gateway.config;

import com.medical.common.util.ClaimUtils;
import com.medical.gateway.security.TrustedIdentityResolver;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpMethod;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoders;
import org.springframework.security.web.server.SecurityWebFilterChain;

@Configuration
@EnableWebFluxSecurity
public class SecurityConfig {

    @Value("${application.security.auth.enabled:true}")
    private boolean authEnabled;

    @Value("${application.security.jwt.issuer-uri:}")
    private String issuerUri;

    @Value("${application.security.identity.tenant-claim:tenant_id}")
    private String tenantClaim;

    @Value("${gateway.base-path:}")
    private String basePath;

    @Bean
    @ConditionalOnMissingBean(SecurityWebFilterChain.class)
    public SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http,
                                                         ObjectProvider<ReactiveJwtDecoder> jwtDecoderProvider) {
        if (authEnabled) {
            ReactiveJwtDecoder jwtDecoder = jwtDecoderProvider.getIfAvailable();
            if (jwtDecoder == null) {
                throw new IllegalStateException(
                        "JWT issuer URI must be configured when application.security.auth.enabled=true");
            }

            return http
                    .csrf(ServerHttpSecurity.CsrfSpec::disable)
                    .authorizeExchange(exchanges -> exchanges
                            .pathMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                            .pathMatchers(basePath + "/actuator/health", basePath + "/actuator/info", basePath + "/actuator/prometheus", basePath + "/actuator/metrics/**").permitAll()
                            .anyExchange().authenticated()
                    )
                    .oauth2ResourceServer(oauth2 -> oauth2.jwt(jwt -> jwt.jwtDecoder(jwtDecoder)))
                    .build();
        }

        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .authorizeExchange(exchanges -> exchanges
                        .pathMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .pathMatchers(basePath + "/actuator/health", basePath + "/actuator/info").permitAll()
                        .anyExchange().permitAll()
                )
                .build();
    }

    @Bean
    @ConditionalOnProperty(prefix = "application.security.auth", name = "enabled", havingValue = "true")
    public ReactiveJwtDecoder reactiveJwtDecoder() {
        if (issuerUri == null || issuerUri.isBlank()) {
            throw new IllegalStateException(
                    "JWT issuer URI must be configured when application.security.auth.enabled=true");
        }

        ReactiveJwtDecoder jwtDecoder = ReactiveJwtDecoders.fromIssuerLocation(issuerUri);

        if (jwtDecoder instanceof NimbusReactiveJwtDecoder nimbusReactiveJwtDecoder) {
            OAuth2TokenValidator<Jwt> tenantValidator = jwt -> {
                String tenantId = ClaimUtils.normalizeClaimValue(ClaimUtils.resolveNestedClaim(jwt.getClaims(), tenantClaim));
                if (tenantId != null && TrustedIdentityResolver.TENANT_PATTERN.matcher(tenantId).matches()) {
                    return OAuth2TokenValidatorResult.success();
                }

                return OAuth2TokenValidatorResult.failure(new OAuth2Error(
                        "invalid_token",
                        "Token is missing a valid tenant claim '" + tenantClaim + "'",
                        null));
            };

            nimbusReactiveJwtDecoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                    JwtValidators.createDefaultWithIssuer(issuerUri),
                    tenantValidator));

            return nimbusReactiveJwtDecoder;
        }

        throw new IllegalStateException("Unsupported ReactiveJwtDecoder implementation: "
                + jwtDecoder.getClass().getName());
    }

}
