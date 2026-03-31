package com.medical.gateway.filter;

import com.medical.gateway.security.TrustedIdentity;
import com.medical.gateway.security.TrustedIdentityResolver;
import static com.medical.common.util.LogSanitizer.sanitizeForLog;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;

@Component
public class TenantValidationFilter extends AbstractGatewayFilterFactory<TenantValidationFilter.Config> {

    private static final Logger log = LoggerFactory.getLogger(TenantValidationFilter.class);

    public TenantValidationFilter() {
        super(Config.class);
    }

    @Override
    public GatewayFilter apply(Config config) {
        return (exchange, chain) -> {
            TrustedIdentity trustedIdentity = exchange.getAttribute(TrustedIdentityResolver.TRUSTED_IDENTITY_ATTRIBUTE);
            String tenantId = trustedIdentity != null ? trustedIdentity.tenantId() : null;

            if (tenantId == null || tenantId.isBlank()) {
                return onError(exchange, "Missing trusted tenant identity", HttpStatus.FORBIDDEN);
            }

            if (!TrustedIdentityResolver.TENANT_PATTERN.matcher(tenantId).matches()) {
                return onError(exchange,
                        "Invalid trusted tenant ID format. Must be 2-64 alphanumeric characters, hyphens, or underscores.",
                        HttpStatus.FORBIDDEN);
            }

            return chain.filter(exchange);
        };
    }

    private Mono<Void> onError(ServerWebExchange exchange, String message, HttpStatus status) {
        log.warn("Tenant validation failed: {}", sanitizeForLog(message));
        exchange.getResponse().setStatusCode(status);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        byte[] body = ("{\"error\":\"" + status.getReasonPhrase() + "\"}").getBytes(StandardCharsets.UTF_8);
        DataBuffer buffer = exchange.getResponse().bufferFactory().wrap(body);
        return exchange.getResponse().writeWith(Mono.just(buffer));
    }

    public static class Config {
    }
}
