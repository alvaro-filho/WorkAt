package com.example.backend.repositories;

import com.example.backend.models.PasswordResetToken;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface PasswordResetTokenRepository extends JpaRepository<PasswordResetToken, Long> {

    Optional<PasswordResetToken> findByTokenHash(String tokenHash);

    /** Links ainda válidos (cada um vale 1 hora): serve de limite de pedidos por hora. */
    long countByUserAndExpiresAtAfter(com.example.backend.models.User user, java.time.LocalDateTime now);
}
