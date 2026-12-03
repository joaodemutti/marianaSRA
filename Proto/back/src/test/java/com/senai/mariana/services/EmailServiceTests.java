package com.senai.mariana.services;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class EmailServiceTests {

    /** Configuração só com os e-mails. */
    static class Config extends ConfiguracaoService {
        final String destino;
        final String remetente;
        Config(String destino, String remetente) {
            super(null, null, "", "", "", 7, 7);
            this.destino = destino;
            this.remetente = remetente;
        }
        @Override public String emailDestino() { return destino; }
        @Override public String emailRemetente() { return remetente; }
    }

    @Test
    void brevoTemPrioridadePorqueEntregaEmQualquerEmail() {
        assertEquals("Brevo", new EmailService("brevo", "re_x", new Config("eu@exemplo.com", "")).provedor());
    }

    @Test
    void resendDispensaRemetente() {
        EmailService resend = new EmailService("", "re_x", new Config("eu@exemplo.com", ""));
        assertEquals("Resend", resend.provedor());
        assertTrue(resend.configurado());

        Map<String, Object> corpo = resend.corpoResend("Assunto", "<p>oi</p>", "backup.xlsx", new byte[]{1, 2, 3});
        assertEquals("Registro de Atrasos <onboarding@resend.dev>", corpo.get("from"));
        assertEquals(List.of("eu@exemplo.com"), corpo.get("to"));
        assertEquals(List.of(Map.of("filename", "backup.xlsx", "content", "AQID")), corpo.get("attachments"));

        EmailService comRemetente = new EmailService("", "re_x", new Config("eu@exemplo.com", "backup@meudominio.com"));
        assertEquals("Registro de Atrasos <backup@meudominio.com>",
                comRemetente.corpoResend("a", "b", "c", new byte[0]).get("from"));
    }

    @Test
    void brevoUsaODestinoComoRemetenteSeNaoHouverOutro() {
        EmailService semRemetente = new EmailService("brevo", "", new Config("eu@exemplo.com", ""));
        assertEquals("Brevo", semRemetente.provedor());
        assertTrue(semRemetente.configurado());
        assertEquals(Map.of("name", "Registro de Atrasos", "email", "eu@exemplo.com"),
                semRemetente.corpoBrevo("a", "b", "c", new byte[0]).get("sender"));
        EmailService brevo = new EmailService("brevo", "", new Config("eu@exemplo.com", "remetente@exemplo.com"));
        assertTrue(brevo.configurado());
        Map<String, Object> corpo = brevo.corpoBrevo("a", "b", "backup.xlsx", new byte[]{1, 2, 3});
        assertEquals(Map.of("name", "Registro de Atrasos", "email", "remetente@exemplo.com"), corpo.get("sender"));
        assertEquals(List.of(Map.of("name", "backup.xlsx", "content", "AQID")), corpo.get("attachment"));
    }

    @Test
    void semChaveOuSemDestinoNaoEnvia() {
        EmailService semChave = new EmailService("", "", new Config("eu@exemplo.com", "r@exemplo.com"));
        assertEquals("", semChave.provedor());
        assertFalse(semChave.configurado());
        assertFalse(semChave.enviar("a", "b", "c", new byte[0]).enviado());
        assertFalse(new EmailService("", "re_x", new Config("", "")).configurado());
    }
}
