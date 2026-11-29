package com.recurringflex.userservice.service;

import com.recurringflex.userservice.dto.*;
import com.recurringflex.userservice.entity.User;
import com.recurringflex.userservice.exception.InvalidCredentialsException;
import com.recurringflex.userservice.exception.ResourceNotFoundException;
import com.recurringflex.userservice.repository.UserRepository;
import com.recurringflex.userservice.security.JwtUtil;
import com.recurringflex.userservice.security.RefreshTokenService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class UserService {

    // Same message for unknown user and wrong password, so usernames cannot be enumerated
    private static final String INVALID_CREDENTIALS = "Invalid username or password";

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JwtUtil jwtUtil;

    @Autowired
    private RefreshTokenService refreshTokenService;

    public UserResponse register(RegisterRequest request) {
        // Check if username already exists
        if (userRepository.existsByUsername(request.getUsername())) {
            throw new RuntimeException("Username already exists: " + request.getUsername());
        }

        // Check if email already exists
        if (userRepository.existsByEmail(request.getEmail())) {
            throw new RuntimeException("Email already exists: " + request.getEmail());
        }

        User user = new User();
        user.setUsername(request.getUsername());
        user.setEmail(request.getEmail());
        user.setPassword(passwordEncoder.encode(request.getPassword()));
        // Self-registration can never grant ADMIN
        user.setRole("USER");

        User savedUser = userRepository.save(user);

        return mapToResponse(savedUser);
    }

    public AuthResponse login(AuthRequest request) {
        User user = userRepository.findByUsername(request.getUsername())
                .orElseThrow(() -> new InvalidCredentialsException(INVALID_CREDENTIALS));

        if (!passwordEncoder.matches(request.getPassword(), user.getPassword())) {
            throw new InvalidCredentialsException(INVALID_CREDENTIALS);
        }

        return issueTokens(user, "Login successful");
    }

    // Exchanges a refresh token for a new access token + refresh token (the old one is used up)
    public AuthResponse refresh(String refreshToken) {
        Long userId = refreshTokenService.consume(refreshToken);
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new InvalidCredentialsException(RefreshTokenService.INVALID_REFRESH_TOKEN));
        return issueTokens(user, "Token refreshed");
    }

    // Ends every session of the user. The gateway also rejects the access token used for this call.
    public void logout(Long userId) {
        refreshTokenService.revokeAll(userId);
    }

    private AuthResponse issueTokens(User user, String message) {
        String accessToken = jwtUtil.generateToken(
                user.getId().toString(),
                user.getUsername(),
                user.getRole()
        );
        String refreshToken = refreshTokenService.issue(user.getId());
        return new AuthResponse(accessToken, refreshToken, jwtUtil.getExpirationSeconds(),
                user.getUsername(), user.getRole(), message);
    }

    public List<UserResponse> getAllUsers() {
        return userRepository.findAll().stream().map(this::mapToResponse).toList();
    }

    public UserResponse getUserById(Long id) {
        return mapToResponse(findUser(id));
    }

    public UserResponse getUserByUsername(String username) {
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + username));
        return mapToResponse(user);
    }

    public UserResponse updateUser(Long id, UpdateUserRequest request) {
        User user = findUser(id);

        if (request.getEmail() != null && !request.getEmail().equalsIgnoreCase(user.getEmail())) {
            if (userRepository.existsByEmail(request.getEmail())) {
                throw new RuntimeException("Email already exists: " + request.getEmail());
            }
            user.setEmail(request.getEmail());
        }
        boolean credentialsChanged = false;
        if (request.getPassword() != null) {
            user.setPassword(passwordEncoder.encode(request.getPassword()));
            credentialsChanged = true;
        }
        if (request.getRole() != null && !request.getRole().equalsIgnoreCase(user.getRole())) {
            user.setRole(request.getRole().toUpperCase());
            credentialsChanged = true;
        }

        User saved = userRepository.save(user);
        // A new password or role must not keep old sessions alive: they have to log in again
        if (credentialsChanged) {
            refreshTokenService.revokeAll(saved.getId());
        }
        return mapToResponse(saved);
    }

    public void deleteUser(Long id) {
        User user = findUser(id);
        refreshTokenService.revokeAll(user.getId());
        userRepository.delete(user);
    }

    private User findUser(Long id) {
        return userRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + id));
    }

    private UserResponse mapToResponse(User user) {
        return new UserResponse(
                user.getId(),
                user.getUsername(),
                user.getEmail(),
                user.getRole(),
                user.getCreatedAt()
        );
    }
}
