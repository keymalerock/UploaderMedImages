package com.medical.gateway.security;

import com.medical.common.util.ClaimUtils;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

import reactor.core.publisher.Mono;

@Component
public class TrustedIdentityResolver {

    public static final Pattern TENANT_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{2,64}$");
    public static final String TRUSTED_IDENTITY_ATTRIBUTE = TrustedIdentity.class.getName();

    private final String tenantHeader;
    private final String userHeader;
    private final boolean authEnabled;
    private final String tenantClaim;
    private final List<String> userClaims;

    public TrustedIdentityResolver(
            @Value("${application.security.auth.enabled:true}") boolean authEnabled,
            @Value("${application.security.identity.tenant-claim:tenant_id}") String tenantClaim,
            @Value("${application.security.identity.user-claims:preferred_username,email,client_id,azp,sub}") String userClaims,
            @Value("${application.security.identity.tenant-header:Tenant-Id}") String tenantHeader,
            @Value("${application.security.identity.user-header:X-User-ID}") String userHeader) {
        this.authEnabled = authEnabled;
        this.tenantClaim = tenantClaim;
        this.tenantHeader = tenantHeader;
        this.userHeader = userHeader;
        this.userClaims = Arrays.stream(userClaims.split(","))
                .map(String::trim)
                .filter(claim -> !claim.isBlank())
                .toList();
    }

    public Mono<TrustedIdentity> resolve(ServerWebExchange exchange) {
        if (!authEnabled) {
            return Mono.fromSupplier(() -> resolveFromHeaders(exchange));
        }

        return exchange.getPrincipal()
                .ofType(JwtAuthenticationToken.class)
                .switchIfEmpty(Mono.error(new TrustedIdentityException(
                        HttpStatus.UNAUTHORIZED,
                        "Missing authenticated JWT principal")))
                .map(this::resolveFromAuthentication);
    }

    public ServerWebExchange sanitizeForwardedRequest(ServerWebExchange exchange) {
        if (!authEnabled) {
            return exchange;
        }

        return exchange.mutate()
                .request(request -> request.headers(headers -> {
                    headers.remove(tenantHeader);
                    headers.remove(userHeader);
                }))
                .build();
    }

    private TrustedIdentity resolveFromAuthentication(JwtAuthenticationToken authentication) {
        Map<String, Object> claims = authentication.getToken().getClaims();
        String tenantId = ClaimUtils.normalizeClaimValue(ClaimUtils.resolveNestedClaim(claims, tenantClaim));
        validateTenant(tenantId, HttpStatus.FORBIDDEN,
                "Token is missing a valid tenant claim '" + tenantClaim + "'");

        for (String claimName : userClaims) {
            String claimValue = ClaimUtils.normalizeClaimValue(ClaimUtils.resolveNestedClaim(claims, claimName));
            if (claimValue != null) {
                return new TrustedIdentity(tenantId, claimValue);
            }
        }

        String subject = ClaimUtils.normalizeClaimValue(authentication.getToken().getSubject());
        if (subject != null) {
            return new TrustedIdentity(tenantId, subject);
        }

        String principalName = ClaimUtils.normalizeClaimValue(authentication.getName());
        if (principalName != null) {
            return new TrustedIdentity(tenantId, principalName);
        }

        throw new TrustedIdentityException(HttpStatus.FORBIDDEN,
                "Token is missing a usable user identity claim");
    }

    private TrustedIdentity resolveFromHeaders(ServerWebExchange exchange) {
        String tenantId = ClaimUtils.normalizeClaimValue(exchange.getRequest().getHeaders().getFirst(tenantHeader));
        validateTenant(tenantId, HttpStatus.BAD_REQUEST,
                "Missing or invalid tenant header '" + tenantHeader + "'");

        String userId = ClaimUtils.normalizeClaimValue(exchange.getRequest().getHeaders().getFirst(userHeader));
        if (userId == null) {
            userId = "anonymous";
        }

        return new TrustedIdentity(tenantId, userId);
    }

    private void validateTenant(String tenantId, HttpStatus status, String message) {
        if (tenantId == null || !TENANT_PATTERN.matcher(tenantId).matches()) {
            throw new TrustedIdentityException(status, message);
        }
    }

}
