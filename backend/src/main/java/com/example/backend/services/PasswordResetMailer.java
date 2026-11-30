package com.example.backend.services;

import com.example.backend.models.User;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Entrega do link de nova senha: por e-mail (Brevo) quando configurado; senão, o link vai para o log do backend
 * (útil em desenvolvimento e como plano B).
 */
@Component
public class PasswordResetMailer {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetMailer.class);

    /** Opcional (testes constroem sem ele). */
    private MailService mail;

    @Autowired(required = false)
    public void setMail(MailService mail) {
        this.mail = mail;
    }

    public void send(User user, String link) {
        boolean sent = mail != null && mail.send(user.getEmail(), user.getFullName(), "Crie uma nova senha na WorkAt",
                MailService.layout("Nova senha",
                        "Oi, " + user.getFullName() + "! Recebemos um pedido para trocar a senha da sua conta @"
                                + user.getUsername() + ". O link vale por 1 hora e funciona uma vez só.",
                        "Criar nova senha", link,
                        "Se não foi você, pode ignorar este e-mail: sua senha continua a mesma."),
                "Oi, " + user.getFullName() + "! Para criar uma nova senha na WorkAt, abra este link (vale 1 hora): "
                        + link + "\n\nSe não foi você, ignore este e-mail.");
        if (!sent) {
            log.info("Link de nova senha para {} (e-mail não enviado, só no log): {}", user.getUsername(), link);
        }
    }
}
