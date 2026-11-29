package com.recurringflex.userservice.dto;

public class AuthResponse {
    // Short-lived JWT access token; send as "Authorization: Bearer <token>"
    private String token;
    // Opaque, single-use token for POST /api/users/refresh
    private String refreshToken;
    private String tokenType = "Bearer";
    // Access token lifetime in seconds
    private long expiresIn;
    private String username;
    private String role;
    private String message;

    public AuthResponse() {}

    public AuthResponse(String token, String refreshToken, long expiresIn, String username, String role, String message) {
        this.token = token;
        this.refreshToken = refreshToken;
        this.expiresIn = expiresIn;
        this.username = username;
        this.role = role;
        this.message = message;
    }

    public String getToken() { return token; }
    public void setToken(String token) { this.token = token; }
    public String getRefreshToken() { return refreshToken; }
    public void setRefreshToken(String refreshToken) { this.refreshToken = refreshToken; }
    public String getTokenType() { return tokenType; }
    public void setTokenType(String tokenType) { this.tokenType = tokenType; }
    public long getExpiresIn() { return expiresIn; }
    public void setExpiresIn(long expiresIn) { this.expiresIn = expiresIn; }
    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }
    public String getRole() { return role; }
    public void setRole(String role) { this.role = role; }
    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }
}
