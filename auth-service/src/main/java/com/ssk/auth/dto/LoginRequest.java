package com.ssk.auth.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * Credentials in the request BODY — never in the URL. Query-string passwords
 * leak into browser history, proxy logs, and access logs.
 */
public record LoginRequest(
        @NotBlank(message = "username is required") String username,
        @NotBlank(message = "tenantId is required") String tenantId,
        @NotBlank(message = "password is required") String password
) {
}
