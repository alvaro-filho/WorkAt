package com.example.backend.repositories;

import com.example.backend.models.EmailVerificationToken;
import com.example.backend.models.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.Optional;

public interface EmailVerificationTokenRepository extends JpaRepository<EmailVerificationToken, Long> {

    Optional<EmailVerificationToken> findByTokenHash(String tokenHash);

    long countByUserAndCreatedAtAfter(User user, LocalDateTime after);
}
