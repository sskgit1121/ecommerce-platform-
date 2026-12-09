package com.ssk.auth.controller;

import com.ssk.auth.dto.AuthResponse;
import com.ssk.auth.dto.LoginRequest;
import com.ssk.auth.dto.RegisterRequest;
import com.ssk.auth.service.AuthService;
import com.ssk.dto.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@Validated
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/register")
    public ResponseEntity<ApiResponse<AuthResponse>> register(@Valid @RequestBody RegisterRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.created("User registered", authService.register(request)));
    }

    @PostMapping("/login/mock")
    public ResponseEntity<ApiResponse<AuthResponse>> login(@Valid @RequestBody LoginRequest request) {
        return ResponseEntity.ok(ApiResponse.ok("Login successful",
                authService.login(request.username(), request.tenantId(), request.password(), false)));
    }

    @PostMapping("/login/asymmetric")
    public ResponseEntity<ApiResponse<AuthResponse>> loginAsymmetric(@Valid @RequestBody LoginRequest request) {
        return ResponseEntity.ok(ApiResponse.ok("Login successful",
                authService.login(request.username(), request.tenantId(), request.password(), true)));
    }

    @GetMapping("/certs")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getPublicCerts() {
        return ResponseEntity.ok(ApiResponse.ok(authService.getPublicCerts()));
    }

    @GetMapping("/certs/raw")
    public ResponseEntity<Map<String, Object>> getPublicJwks() {
        return ResponseEntity.ok(authService.getPublicCerts());
    }
}
