package com.medical.common.util;

import java.util.Collection;
import java.util.Map;

/**
 * Utilities for resolving and normalizing JWT claim values.
 */
public final class ClaimUtils {

    private ClaimUtils() {
    }

    /** Resolves a claim from a JWT claims map. Supports dot-notation for nested claims. */
    @SuppressWarnings("unchecked")
    public static Object resolveNestedClaim(Map<String, Object> claims, String claimName) {
        if (!claimName.contains(".")) {
            return claims.get(claimName);
        }

        String[] parts = claimName.split("\\.");
        Object current = claims;
        for (String part : parts) {
            if (current instanceof Map<?, ?> map) {
                current = map.get(part);
            } else {
                return null;
            }
        }
        return current;
    }

    /** Normalizes a claim value to a trimmed non-blank string, or null if blank/empty. */
    public static String normalizeClaimValue(Object value) {
        if (value == null) {
            return null;
        }

        if (value instanceof Collection<?> col) {
            if (col.isEmpty()) {
                return null;
            }
            value = col.iterator().next();
        }

        String str = value.toString().trim();
        return str.isBlank() ? null : str;
    }
}
