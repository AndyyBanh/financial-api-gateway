package com.financialapigateway.gatewayservice.service;

import com.financialapigateway.gatewayservice.security.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
public class JwtServiceTest {

    @InjectMocks
    private JwtService jwtService;

    @BeforeEach
    void setUp() {
        // Not real key
        ReflectionTestUtils.setField(jwtService, "secretKey", "ZmluYW5jaWFsLWFwaS1nYXRld2F5LXNlY3JldC1rZXktZm9yLXRlc3Rpbmctb25seQ==");
        ReflectionTestUtils.setField(jwtService, "expiration", 3600000L);
    }

    @Test
    void shouldGenerateToken() {
        Authentication auth = mock(Authentication.class);
        when(auth.getName()).thenReturn("alice@test.com");

        String token = this.jwtService.generateToken(auth, UUID.randomUUID());

        assertNotNull(token);
        assertTrue(this.jwtService.validateToken(token));
    }

    @Test
    void shouldExtractEmailFromToken() {
        Authentication auth = mock(Authentication.class);
        when(auth.getName()).thenReturn("alice@test.com");

        String token = this.jwtService.generateToken(auth, UUID.randomUUID());

        assertEquals("alice@test.com", this.jwtService.getEmailFromJWT(token));
    }

    @Test
    void shouldRejectTamperedToken() {
        String tamperedToken = "this.is.not.valid.jwt";
        assertFalse(this.jwtService.validateToken(tamperedToken));
    }

    @Test
    void shouldRejectExpiredToken() {
        ReflectionTestUtils.setField(jwtService, "expiration", -1000L);

        Authentication auth = mock(Authentication.class);
        when(auth.getName()).thenReturn("alice@test.com");
        String token = this.jwtService.generateToken(auth, UUID.randomUUID());

        assertFalse(this.jwtService.validateToken(token));
    }

    @Test
    void shouldPutRoleClaimInToken() {
        Authentication auth = mock(Authentication.class);
        when(auth.getName()).thenReturn("alice@test.com");
        doReturn(List.of(new SimpleGrantedAuthority("ROLE_USER"))).when(auth).getAuthorities();

        String token = this.jwtService.generateToken(auth, UUID.randomUUID());

        assertEquals("USER", this.jwtService.parseClaims(token).get(JwtService.ROLE_CLAIM, String.class));
    }

    @Test
    void shouldPutUserIdClaimInToken() {
        UUID userId = UUID.randomUUID();
        Authentication auth = mock(Authentication.class);
        when(auth.getName()).thenReturn("alice@test.com");

        String token = this.jwtService.generateToken(auth, userId);

        assertEquals(userId.toString(), this.jwtService.parseClaims(token).get(JwtService.USER_ID_CLAIM, String.class));
    }

    @Test
    void shouldLeaveOutRoleClaimWhenNoRole() {
        Authentication auth = mock(Authentication.class);
        when(auth.getName()).thenReturn("alice@test.com");

        String token = this.jwtService.generateToken(auth, UUID.randomUUID());

        assertNull(this.jwtService.parseClaims(token).get(JwtService.ROLE_CLAIM));
    }
}
