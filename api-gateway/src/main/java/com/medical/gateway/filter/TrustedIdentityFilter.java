package com.medical.gateway.filter;

import com.medical.gateway.security.TrustedIdentity;
import com.medical.gateway.security.TrustedIdentityException;
import com.medical.gateway.security.TrustedIdentityResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;

@Component
public class TrustedIdentityFilter extends AbstractGatewayFilterFactory<TrustedIdentityFilter.Config> {

    private static final Logger log = LoggerFactory.getLogger(TrustedIdentityFilter.class);

    private final TrustedIdentityResolver trustedIdentityResolver;

    public TrustedIdentityFilter(TrustedIdentityResolver trustedIdentityResolver) {
        super(Config.class);
        this.trustedIdentityResolver = trustedIdentityResolver;
    }

    @Override
    public GatewayFilter apply(Config config) {
        return (exchange, chain) -> trustedIdentityResolver.resolve(exchange)
                .flatMap(identity -> chain.filter(storeIdentity(exchange, identity)))
                .onErrorResume(TrustedIdentityException.class,
                        error -> onError(exchange, error.getMessage(), error.getStatus().value()));
    }

    private ServerWebExchange storeIdentity(ServerWebExchange exchange, TrustedIdentity identity) {
        ServerWebExchange sanitizedExchange = trustedIdentityResolver.sanitizeForwardedRequest(exchange);
        sanitizedExchange.getAttributes().put(TrustedIdentityResolver.TRUSTED_IDENTITY_ATTRIBUTE, identity);
        return sanitizedExchange;
    }

    private Mono<Void> onError(ServerWebExchange exchange, String message, int status) {
        log.warn("Identity resolution failed: {}", message);
        exchange.getResponse().setStatusCode(HttpStatusCode.valueOf(status));
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        HttpStatus resolved = HttpStatus.resolve(status);
        String reason = resolved != null ? resolved.getReasonPhrase() : "Error";
        byte[] body = ("{\"error\":\"" + reason + "\"}").getBytes(StandardCharsets.UTF_8);
        DataBuffer buffer = exchange.getResponse().bufferFactory().wrap(body);
        return exchange.getResponse().writeWith(Mono.just(buffer));
    }

    public static class Config {
    }
}
