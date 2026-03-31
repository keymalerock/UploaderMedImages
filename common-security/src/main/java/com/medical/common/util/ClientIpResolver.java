package com.medical.common.util;

import org.springframework.web.server.ServerWebExchange;

/** Resolves the client IP from X-Forwarded-For (first hop) or remote address. */
public final class ClientIpResolver {

    private ClientIpResolver() {
    }

    public static String resolve(ServerWebExchange exchange) {
        String forwarded = exchange.getRequest().getHeaders().getFirst("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        var remoteAddress = exchange.getRequest().getRemoteAddress();
        return remoteAddress != null ? remoteAddress.getAddress().getHostAddress() : "unknown";
    }
}
