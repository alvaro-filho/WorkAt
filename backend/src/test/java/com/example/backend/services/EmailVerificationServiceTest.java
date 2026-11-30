package com.example.backend.services;

import com.example.backend.models.EmailVerificationToken;
import com.example.backend.models.Role;
import com.example.backend.models.User;
import com.example.backend.repositories.EmailVerificationTokenRepository;
import com.example.backend.repositories.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class EmailVerificationServiceTest {

    private EmailVerificationTokenRepository tokens;
    private MailService mail;
    private EmailVerificationService service;
    private User user;

    @BeforeEach
    void setUp() {
        tokens = mock(EmailVerificationTokenRepository.class);
        mail = mock(MailService.class);
        service = new EmailVerificationService(tokens, mock(UserRepository.class), mail, "https://work-at-chi.vercel.app/");
        user = new User();
        user.setId(5L);
        user.setUsername("nova");
        user.setFullName("Nova");
        user.setEmail("nova@test.test");
        user.setRole(Role.ARTIST);
        user.setEmailVerified(false);
        when(tokens.save(any(EmailVerificationToken.class))).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void sendMailsALinkToTheSitePage() {
        service.send(user);
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(mail).send(eq("nova@test.test"), eq("Nova"), anyString(), anyString(), text.capture());
        assertTrue(text.getValue().contains("https://work-at-chi.vercel.app/verificar-email?token="));
    }

    @Test
    void alreadyVerifiedGetsNothing() {
        user.setEmailVerified(true);
        service.send(user);
        verifyNoInteractions(mail);
    }

    @Test
    void resendHasAnHourlyLimit() {
        when(tokens.countByUserAndCreatedAtAfter(eq(user), any())).thenReturn(3L);
        ResponseStatusException error = assertThrows(ResponseStatusException.class, () -> service.resend(user));
        assertEquals(429, error.getStatusCode().value());
    }

    @Test
    void confirmMarksTheAccountOnceAndRejectsOldLinks() {
        EmailVerificationToken row = new EmailVerificationToken();
        row.setUser(user);
        row.setExpiresAt(LocalDateTime.now().plusHours(1));
        when(tokens.findByTokenHash(EmailVerificationService.sha256("abc"))).thenReturn(Optional.of(row));

        service.confirm("abc");
        assertTrue(user.isEmailVerified());
        assertNotNull(row.getUsedAt());
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> service.confirm("abc")).getStatusCode().value());

        EmailVerificationToken old = new EmailVerificationToken();
        old.setUser(user);
        old.setExpiresAt(LocalDateTime.now().minusMinutes(1));
        when(tokens.findByTokenHash(EmailVerificationService.sha256("velho"))).thenReturn(Optional.of(old));
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> service.confirm("velho")).getStatusCode().value());
    }
}
