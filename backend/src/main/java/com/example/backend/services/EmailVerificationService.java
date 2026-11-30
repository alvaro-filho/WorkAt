package com.example.backend.services;

import com.example.backend.models.EmailVerificationToken;
import com.example.backend.models.User;
import com.example.backend.repositories.EmailVerificationTokenRepository;
import com.example.backend.repositories.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Verificação de e-mail da conta nova: manda um link (24 horas, uma vez) no cadastro, reenvia com limite
 * (3 por hora) e confirma. Sem e-mail configurado, o link vai para o log. Enquanto não confirma, a conta entra e
 * navega, mas não publica, não comenta e não se candidata (a trava fica no SecurityGate).
 */
@Service
public class EmailVerificationService {

    private static final Logger log = LoggerFactory.getLogger(EmailVerificationService.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    static final int RESENDS_PER_HOUR = 3;

    private final EmailVerificationTokenRepository tokens;
    private final UserRepository users;
    private final MailService mail;
    private final String publicUrl;

    public EmailVerificationService(EmailVerificationTokenRepository tokens, UserRepository users, MailService mail,
                                    @Value("${app.public-url:http://localhost:8081}") String publicUrl) {
        this.tokens = tokens;
        this.users = users;
        this.mail = mail;
        this.publicUrl = publicUrl.endsWith("/") ? publicUrl.substring(0, publicUrl.length() - 1) : publicUrl;
    }

    /** Manda o link de confirmação (no cadastro). Conta já confirmada não recebe nada. */
    @Transactional
    public void send(User user) {
        if (user.isEmailVerified()) {
            return;
        }
        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        EmailVerificationToken row = new EmailVerificationToken();
        row.setUser(user);
        row.setTokenHash(sha256(token));
        row.setExpiresAt(LocalDateTime.now().plusHours(24));
        tokens.save(row);
        String link = publicUrl + "/verificar-email?token=" + token;
        boolean sent = mail.send(user.getEmail(), user.getFullName(), "Confirme seu e-mail na WorkAt",
                MailService.layout("Confirme seu e-mail",
                        "Oi, " + user.getFullName() + "! Falta só confirmar este e-mail para a conta @" + user.getUsername()
                                + " poder publicar, comentar e se candidatar a Chamadas. O link vale por 24 horas.",
                        "Confirmar e-mail", link,
                        "Se você não criou uma conta na WorkAt, pode ignorar este e-mail."),
                "Oi, " + user.getFullName() + "! Confirme seu e-mail na WorkAt abrindo este link (vale 24 horas): "
                        + link + "\n\nSe você não criou uma conta, ignore este e-mail.");
        if (!sent) {
            log.info("Link de confirmação de e-mail para {} (e-mail não enviado, só no log): {}", user.getUsername(), link);
        }
    }

    /** Reenviar (botão no aviso): no máximo 3 por hora. */
    @Transactional
    public void resend(User user) {
        if (user.isEmailVerified()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Seu e-mail já está confirmado.");
        }
        if (tokens.countByUserAndCreatedAtAfter(user, LocalDateTime.now().minusHours(1)) >= RESENDS_PER_HOUR) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Já mandamos alguns e-mails na última hora. Confira o spam e tente de novo mais tarde.");
        }
        send(user);
    }

    /** Confirma pelo link. Devolve a conta confirmada. */
    @Transactional
    public User confirm(String token) {
        EmailVerificationToken row = token == null || token.isBlank() ? null
                : tokens.findByTokenHash(sha256(token.trim())).orElse(null);
        if (row == null || row.getUsedAt() != null || row.getExpiresAt().isBefore(LocalDateTime.now())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Este link de confirmação não vale mais. Entre na sua conta e peça um novo.");
        }
        row.setUsedAt(LocalDateTime.now());
        tokens.save(row);
        User user = row.getUser();
        markVerified(user);
        return user;
    }

    @Transactional
    public void markVerified(User user) {
        if (!user.isEmailVerified()) {
            user.setEmailVerified(true);
            user.setEmailVerifiedAt(LocalDateTime.now());
            users.save(user);
        }
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
