package com.medical.gateway.security;

public record TrustedIdentity(
        String tenantId,
        String userId
) {
}
