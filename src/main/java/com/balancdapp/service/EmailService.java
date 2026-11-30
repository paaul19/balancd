package com.balancdapp.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

@Service
public class EmailService {

    @Value("${resend.api.url}")
    private String resendApiUrl;

    @Value("${resend.api.key}")
    private String resendApiKey;

    @Value("${resend.from.email}")
    private String fromEmail;

    private final RestTemplate restTemplate = new RestTemplate();

    public void sendVerificationEmail(String toEmail, String verificationLink) throws IOException {
        String subject = "Verifica tu cuenta en balanc*d";
        String htmlContent = loadTemplate("templates/email/verification.html").replace("${verificationLink}", verificationLink);
        send(toEmail, subject, htmlContent);
    }

    public void sendPasswordResetEmail(String toEmail, String resetLink) throws IOException {
        String subject = "Restablece tu contraseña en balanc*d";
        String htmlContent = loadTemplate("templates/email/password-reset.html").replace("${resetLink}", resetLink);
        send(toEmail, subject, htmlContent);
    }

    /** Hallazgo M5: confirmación de cambio de email, enviada a la dirección NUEVA. */
    public void sendEmailChangeConfirmation(String toEmail, String confirmLink) throws IOException {
        String subject = "Confirma tu nuevo correo en balanc*d";
        String htmlContent = loadTemplate("templates/email/email-change.html").replace("${confirmLink}", confirmLink);
        send(toEmail, subject, htmlContent);
    }

    /** Imagen incrustada en el correo; se referencia en el HTML como src="cid:{cid}". */
    public record ImagenInline(String cid, byte[] png) {}

    /**
     * Correo con imágenes incrustadas.
     * @param claveIdempotencia Resend descarta los reenvíos con la misma clave durante 24 h.
     */
    public void enviarConImagenes(String toEmail, String subject, String html, java.util.List<ImagenInline> imagenes, String claveIdempotencia) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(resendApiKey);
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", claveIdempotencia);
        java.util.List<Map<String, String>> adjuntos = imagenes.stream().map(i -> Map.of(
                "filename", i.cid() + ".png",
                "content", java.util.Base64.getEncoder().encodeToString(i.png()),
                "content_type", "image/png",
                "content_id", i.cid())).toList();
        Map<String, Object> body = Map.of("from", fromEmail, "to", toEmail, "subject", subject, "html", html, "attachments", adjuntos);
        restTemplate.postForEntity(resendApiUrl, new HttpEntity<>(body, headers), String.class);
    }

    private void send(String toEmail, String subject, String htmlContent) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(resendApiKey);
        headers.setContentType(MediaType.APPLICATION_JSON);

        Map<String, Object> body = Map.of(
                "from", fromEmail,
                "to", toEmail,
                "subject", subject,
                "html", htmlContent
        );

        HttpEntity<Map<String, Object>> request = new HttpEntity<>(body, headers);
        var response = restTemplate.postForEntity(resendApiUrl, request, String.class);
        System.out.println("STATUS: " + response.getStatusCode());
        System.out.println("BODY: " + response.getBody());
    }

    private String loadTemplate(String path) throws IOException {
        ClassPathResource resource = new ClassPathResource(path);
        byte[] bytes = resource.getInputStream().readAllBytes();
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
