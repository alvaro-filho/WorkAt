package com.example.backend.services;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Envio de e-mail pela API do Brevo (HTTPS). O Render grátis bloqueia SMTP, por isso não dá para mandar pelo
 * Gmail direto. Sem BREVO_API_KEY e ARTHUB_MAIL_FROM configurados, nada é enviado (send devolve false) e quem
 * chamou decide o que fazer (o link de nova senha, por exemplo, vai para o log).
 */
@Service
public class MailService {

    private static final Logger log = LoggerFactory.getLogger(MailService.class);
    private static final URI BREVO = URI.create("https://api.brevo.com/v3/smtp/email");

    private final String apiKey;
    private final String fromEmail;
    private final String fromName;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ObjectMapper json = new ObjectMapper();

    public MailService(@Value("${app.mail.brevo-api-key:}") String apiKey,
                       @Value("${app.mail.from:}") String fromEmail,
                       @Value("${app.mail.from-name:WorkAt}") String fromName) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.fromEmail = fromEmail == null ? "" : fromEmail.trim();
        this.fromName = fromName == null || fromName.isBlank() ? "WorkAt" : fromName.trim();
        log.info(configured() ? "E-mail: envio pelo Brevo, remetente {}" : "E-mail: não configurado (BREVO_API_KEY e "
                + "ARTHUB_MAIL_FROM); links ficam só no log", this.fromEmail);
    }

    public boolean configured() {
        return !apiKey.isEmpty() && !fromEmail.isEmpty();
    }

    /** Manda um e-mail. Devolve true se o Brevo aceitou; nunca lança exceção (falha vira log). */
    public boolean send(String toEmail, String toName, String subject, String html, String text) {
        if (!configured() || toEmail == null || toEmail.isBlank()) {
            return false;
        }
        try {
            String body = json.writeValueAsString(Map.of(
                    "sender", Map.of("name", fromName, "email", fromEmail),
                    "to", List.of(Map.of("email", toEmail, "name", toName == null || toName.isBlank() ? toEmail : toName)),
                    "subject", subject,
                    "htmlContent", html,
                    "textContent", text));
            HttpRequest request = HttpRequest.newBuilder(BREVO)
                    .timeout(Duration.ofSeconds(15))
                    .header("api-key", apiKey)
                    .header("accept", "application/json")
                    .header("content-type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 == 2) {
                return true;
            }
            log.warn("Brevo recusou o e-mail (HTTP {}): {}", response.statusCode(), shorten(response.body()));
        } catch (Exception e) {
            log.warn("Não deu para falar com o Brevo: {}", e.getMessage());
        }
        return false;
    }

    /** Corpo de e-mail simples, com um botão, no visual do site. */
    public static String layout(String title, String paragraph, String buttonLabel, String link, String footer) {
        return "<div style=\"font-family:Arial,sans-serif;max-width:520px;margin:0 auto;padding:24px;color:#1f2937\">"
                + "<h2 style=\"margin:0 0 12px\">" + escape(title) + "</h2>"
                + "<p style=\"line-height:1.5\">" + escape(paragraph) + "</p>"
                + "<p style=\"margin:24px 0\"><a href=\"" + escape(link) + "\" style=\"background:#7c3aed;color:#fff;"
                + "padding:12px 20px;border-radius:999px;text-decoration:none;font-weight:bold\">" + escape(buttonLabel)
                + "</a></p>"
                + "<p style=\"font-size:13px;color:#6b7280;line-height:1.5\">Se o botão não funcionar, copie este link: "
                + "<br>" + escape(link) + "</p>"
                + "<p style=\"font-size:13px;color:#6b7280\">" + escape(footer) + "</p>"
                + "<p style=\"font-size:12px;color:#9ca3af\">WorkAt · portfólio e produção artística</p></div>";
    }

    private static String escape(String text) {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private static String shorten(String text) {
        return text == null ? "" : text.length() > 300 ? text.substring(0, 300) : text;
    }
}
