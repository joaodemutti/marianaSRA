package com.senai.mariana.services;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * Envio de e-mail pela API HTTP da Brevo (o plano gratuito do Render bloqueia
 * SMTP; HTTPS na porta 443 passa).
 *
 * A chave da API vem de BREVO_API_KEY (Render). Destino e remetente (endereço
 * verificado como remetente na Brevo) são editáveis na tela Configurações.
 */
@Service
public class EmailService {

    /** Resultado do envio: enviado, ou o motivo da falha. */
    public record Envio(boolean enviado, String erro) {
    }

    private static final Logger log = LoggerFactory.getLogger(EmailService.class);
    private static final URI API_BREVO = URI.create("https://api.brevo.com/v3/smtp/email");

    private final String chaveApi;
    private final ConfiguracaoService config;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    private final ObjectMapper json = new ObjectMapper();

    public EmailService(@Value("${backup.brevo-api-key:}") String chaveApi, ConfiguracaoService config) {
        this.chaveApi = chaveApi == null ? "" : chaveApi.trim();
        this.config = config;
    }

    public boolean chaveApiConfigurada() {
        return !chaveApi.isEmpty();
    }

    public boolean configurado() {
        return chaveApiConfigurada() && config != null
                && config.emailDestino().contains("@") && config.emailRemetente().contains("@");
    }

    /** Destino com parte do endereço oculta, para mostrar na tela. */
    public String destinoMascarado() {
        String destino = config == null ? "" : config.emailDestino();
        int arroba = destino.indexOf('@');
        if (arroba < 1) return "";
        return destino.charAt(0) + "***" + destino.substring(arroba);
    }

    public Envio enviar(String assunto, String html, String nomeAnexo, byte[] anexo) {
        if (!configurado()) return new Envio(false, "E-mail não configurado.");
        try {
            Map<String, Object> corpo = Map.of(
                    "sender", Map.of("name", "Registro de Atrasos", "email", config.emailRemetente()),
                    "to", List.of(Map.of("email", config.emailDestino())),
                    "subject", assunto,
                    "htmlContent", html,
                    "attachment", List.of(Map.of("name", nomeAnexo,
                            "content", Base64.getEncoder().encodeToString(anexo))));
            HttpRequest req = HttpRequest.newBuilder(API_BREVO)
                    .timeout(Duration.ofSeconds(60))
                    .header("api-key", chaveApi)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(corpo)))
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() / 100 == 2) return new Envio(true, null);
            String erro = "Brevo respondeu " + resp.statusCode() + ": " + resumir(resp.body());
            log.warn("Falha ao enviar e-mail de backup: {}", erro);
            return new Envio(false, erro);
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            log.warn("Falha ao enviar e-mail de backup", e);
            return new Envio(false, "Falha de conexão com a Brevo: " + e.getClass().getSimpleName());
        }
    }

    private static String resumir(String texto) {
        if (texto == null) return "";
        return texto.length() > 200 ? texto.substring(0, 200) : texto;
    }
}
