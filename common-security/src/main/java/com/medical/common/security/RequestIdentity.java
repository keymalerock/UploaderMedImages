package com.medical.common.security;

public record RequestIdentity(
        String tenantId,
        String userId
) {
}
