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
 * Envio de e-mail por API HTTP (o plano gratuito do Render bloqueia SMTP;
 * HTTPS na porta 443 passa). Dois provedores, escolhidos pela chave presente
 * no Render:
 *
 * - Resend (RESEND_API_KEY), o mais simples: sem domínio próprio, envia de
 *   onboarding@resend.dev e só para o e-mail da conta Resend.
 * - Brevo (BREVO_API_KEY): o remetente precisa estar verificado na Brevo;
 *   sem remetente configurado, usa o próprio e-mail de destino (o e-mail da
 *   conta Brevo já vem verificado).
 *
 * O remetente é opcional (variável BACKUP_EMAIL_REMETENTE); a tela só pede o
 * e-mail de destino.
 *
 * Se as duas chaves existirem, usa a Resend. Destino e remetente vêm da tela
 * Configurações.
 */
@Service
public class EmailService {

    /** Resultado do envio: enviado, ou o motivo da falha. */
    public record Envio(boolean enviado, String erro) {
    }

    static final String REMETENTE_PADRAO_RESEND = "onboarding@resend.dev";
    private static final String NOME_REMETENTE = "Registro de Atrasos";
    private static final Logger log = LoggerFactory.getLogger(EmailService.class);
    private static final URI API_BREVO = URI.create("https://api.brevo.com/v3/smtp/email");
    private static final URI API_RESEND = URI.create("https://api.resend.com/emails");

    private final String chaveBrevo;
    private final String chaveResend;
    private final ConfiguracaoService config;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    private final ObjectMapper json = new ObjectMapper();

    public EmailService(@Value("${backup.brevo-api-key:}") String chaveBrevo,
                        @Value("${backup.resend-api-key:}") String chaveResend,
                        ConfiguracaoService config) {
        this.chaveBrevo = chaveBrevo == null ? "" : chaveBrevo.trim();
        this.chaveResend = chaveResend == null ? "" : chaveResend.trim();
        this.config = config;
    }

    /** "Resend", "Brevo" ou vazio, conforme a chave configurada no Render. */
    public String provedor() {
        if (!chaveResend.isEmpty()) return "Resend";
        if (!chaveBrevo.isEmpty()) return "Brevo";
        return "";
    }

    public boolean chaveApiConfigurada() {
        return !provedor().isEmpty();
    }

    public boolean configurado() {
        // Basta o destino: o remetente tem padrão nos dois provedores.
        return chaveApiConfigurada() && config != null && config.emailDestino().contains("@");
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
        String provedor = provedor();
        try {
            HttpRequest req = "Resend".equals(provedor)
                    ? requisicaoResend(assunto, html, nomeAnexo, anexo)
                    : requisicaoBrevo(assunto, html, nomeAnexo, anexo);
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() / 100 == 2) return new Envio(true, null);
            String erro = provedor + " respondeu " + resp.statusCode() + ": " + resumir(resp.body());
            log.warn("Falha ao enviar e-mail de backup: {}", erro);
            return new Envio(false, erro);
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            log.warn("Falha ao enviar e-mail de backup", e);
            return new Envio(false, "Falha de conexão com a " + provedor + ": " + e.getClass().getSimpleName());
        }
    }

    /** Corpo para a API da Resend (separado para teste). */
    Map<String, Object> corpoResend(String assunto, String html, String nomeAnexo, byte[] anexo) {
        String remetente = config.emailRemetente().contains("@") ? config.emailRemetente() : REMETENTE_PADRAO_RESEND;
        return Map.of(
                "from", NOME_REMETENTE + " <" + remetente + ">",
                "to", List.of(config.emailDestino()),
                "subject", assunto,
                "html", html,
                "attachments", List.of(Map.of("filename", nomeAnexo,
                        "content", Base64.getEncoder().encodeToString(anexo))));
    }

    /** Corpo para a API da Brevo (separado para teste). */
    Map<String, Object> corpoBrevo(String assunto, String html, String nomeAnexo, byte[] anexo) {
        return Map.of(
                "sender", Map.of("name", NOME_REMETENTE, "email",
                        config.emailRemetente().contains("@") ? config.emailRemetente() : config.emailDestino()),
                "to", List.of(Map.of("email", config.emailDestino())),
                "subject", assunto,
                "htmlContent", html,
                "attachment", List.of(Map.of("name", nomeAnexo,
                        "content", Base64.getEncoder().encodeToString(anexo))));
    }

    private HttpRequest requisicaoResend(String assunto, String html, String nomeAnexo, byte[] anexo) {
        return HttpRequest.newBuilder(API_RESEND)
                .timeout(Duration.ofSeconds(60))
                .header("Authorization", "Bearer " + chaveResend)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(corpoResend(assunto, html, nomeAnexo, anexo))))
                .build();
    }

    private HttpRequest requisicaoBrevo(String assunto, String html, String nomeAnexo, byte[] anexo) {
        return HttpRequest.newBuilder(API_BREVO)
                .timeout(Duration.ofSeconds(60))
                .header("api-key", chaveBrevo)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(corpoBrevo(assunto, html, nomeAnexo, anexo))))
                .build();
    }

    private static String resumir(String texto) {
        if (texto == null) return "";
        return texto.length() > 200 ? texto.substring(0, 200) : texto;
    }
}
