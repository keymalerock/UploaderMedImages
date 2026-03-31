package com.medical.gateway.filter;

import static com.medical.common.util.LogSanitizer.sanitizeForLog;

import com.medical.common.util.ClientIpResolver;
import com.medical.gateway.security.TrustedIdentity;
import com.medical.gateway.security.TrustedIdentityResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

@Component
public class PacsAuditFilter extends AbstractGatewayFilterFactory<PacsAuditFilter.Config> {

    private static final Logger auditLog = LoggerFactory.getLogger("PACS_AUDIT");

    public PacsAuditFilter() {
        super(Config.class);
    }

    @Override
    public GatewayFilter apply(Config config) {
        return (exchange, chain) -> {
            TrustedIdentity trustedIdentity = exchange.getAttribute(TrustedIdentityResolver.TRUSTED_IDENTITY_ATTRIBUTE);
            String path = exchange.getRequest().getPath().value();
            String method = exchange.getRequest().getMethod().name();
            String clientIp = ClientIpResolver.resolve(exchange);
            String userId = trustedIdentity != null ? trustedIdentity.userId() : null;
            boolean hasAuth = exchange.getRequest().getHeaders().containsKey(HttpHeaders.AUTHORIZATION);
            String authPresent = hasAuth ? "yes" : "no";

            auditLog.info("PACS_ACCESS method={} path={} clientIp={} userId={} authPresent={}",
                    method, sanitizeForLog(path), sanitizeForLog(clientIp), sanitizeForLog(userId), authPresent);

            return chain.filter(exchange);
        };
    }

    public static class Config {
    }
}
