package com.recurringflex.userservice.config;

import com.recurringflex.userservice.entity.User;
import com.recurringflex.userservice.repository.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AdminSeederTest {

    private static final String STRONG = "password";

    @Mock
    private UserRepository userRepository;

    @Mock
    private PasswordEncoder passwordEncoder;

    private AdminSeeder seeder(String password) {
        return new AdminSeeder("admin", "admin@test.local", password, userRepository, passwordEncoder);
    }

    @Test
    @DisplayName("Creates the ADMIN account with a hashed password when it does not exist")
    void createsAdmin() {
        when(userRepository.existsByUsername("admin")).thenReturn(false);
        when(passwordEncoder.encode(STRONG)).thenReturn("hashed");

        seeder(STRONG).run();

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(captor.capture());
        assertEquals("ADMIN", captor.getValue().getRole());
        assertEquals("hashed", captor.getValue().getPassword());
    }

    @Test
    @DisplayName("Refuses to start with a missing or short admin password")
    void rejectsWeakPassword() {
        assertThrows(IllegalStateException.class, () -> seeder("short"));
        assertThrows(IllegalStateException.class, () -> seeder(null));
    }

    @Test
    @DisplayName("An existing admin account is left unchanged")
    void keepsExistingAdmin() {
        when(userRepository.existsByUsername("admin")).thenReturn(true);

        seeder(STRONG).run();

        verify(userRepository, never()).save(any());
        verifyNoInteractions(passwordEncoder);
    }
}
