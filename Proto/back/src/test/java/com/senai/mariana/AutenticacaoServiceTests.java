package com.senai.mariana;

import com.senai.mariana.auth.AutenticacaoService;
import com.senai.mariana.auth.AutenticacaoService.Situacao;
import com.senai.mariana.auth.Totp;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;

class AutenticacaoServiceTests {

    private static final String SENHA = "uma-senha-bem-longa";
    private static final String CHAVE = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";

    private final Relogio relogio = new Relogio(Instant.parse("2026-12-03T12:00:00Z"));
    private final AutenticacaoService servico = new AutenticacaoService(SENHA, CHAVE, Duration.ofDays(7), relogio);

    private String codigo(long deslocamentoPassos) {
        long passo = Totp.passo(relogio.millis() / 1000) + deslocamentoPassos;
        return Totp.codigo(Totp.decodificarBase32(CHAVE), passo);
    }

    @Test
    void senhaECodigoCorretosAbremSessao() {
        AutenticacaoService.Resultado r = servico.entrar(SENHA, codigo(0), "1.1.1.1");
        assertEquals(Situacao.OK, r.situacao());
        assertTrue(servico.sessaoValida(r.cookie()));
    }

    @Test
    void precisaDosDoisFatores() {
        assertEquals(Situacao.INVALIDO, servico.entrar(SENHA, "000000".equals(codigo(0)) ? "111111" : "000000", "1.1.1.1").situacao());
        assertEquals(Situacao.INVALIDO, servico.entrar("senha-errada-123", codigo(0), "1.1.1.2").situacao());
        assertEquals(Situacao.INVALIDO, servico.entrar(null, null, "1.1.1.3").situacao());
    }

    @Test
    void aceitaRelogioDoCelularUmPassoFora() {
        assertEquals(Situacao.OK, servico.entrar(SENHA, codigo(-1), "1.1.1.1").situacao());
        relogio.avancar(Duration.ofSeconds(Totp.PASSO_SEGUNDOS * 3));
        assertEquals(Situacao.OK, servico.entrar(SENHA, codigo(1), "1.1.1.1").situacao());
        relogio.avancar(Duration.ofSeconds(Totp.PASSO_SEGUNDOS * 3));
        assertEquals(Situacao.INVALIDO, servico.entrar(SENHA, codigo(2), "1.1.1.1").situacao());
    }

    @Test
    void codigoNaoPodeSerReusado() {
        String c = codigo(0);
        assertEquals(Situacao.OK, servico.entrar(SENHA, c, "1.1.1.1").situacao());
        assertEquals(Situacao.INVALIDO, servico.entrar(SENHA, c, "2.2.2.2").situacao());
    }

    @Test
    void bloqueiaPorIpDepoisDeCincoErros() {
        for (int i = 0; i < 5; i++) {
            assertEquals(Situacao.INVALIDO, servico.entrar("errada-errada", "123456", "6.6.6.6").situacao());
        }
        AutenticacaoService.Resultado bloqueado = servico.entrar(SENHA, codigo(0), "6.6.6.6");
        assertEquals(Situacao.BLOQUEADO, bloqueado.situacao());
        assertTrue(bloqueado.esperarSegundos() > 0);
        // outro IP ainda entra
        assertEquals(Situacao.OK, servico.entrar(SENHA, codigo(0), "7.7.7.7").situacao());
        // depois da janela, libera
        relogio.avancar(Duration.ofMinutes(16));
        assertEquals(Situacao.OK, servico.entrar(SENHA, codigo(0), "6.6.6.6").situacao());
    }

    @Test
    void bloqueioGeralContraTentativasDeVariosIps() {
        for (int i = 0; i < 20; i++) {
            servico.entrar("errada-errada", "123456", "8.8.8." + i);
        }
        assertEquals(Situacao.BLOQUEADO, servico.entrar(SENHA, codigo(0), "9.9.9.9").situacao());
        relogio.avancar(Duration.ofMinutes(61));
        assertEquals(Situacao.OK, servico.entrar(SENHA, codigo(0), "9.9.9.9").situacao());
    }

    @Test
    void sessaoExpiraEnaoAceitaAdulteracao() {
        String cookie = servico.entrar(SENHA, codigo(0), "1.1.1.1").cookie();
        assertFalse(servico.sessaoValida(cookie.substring(0, cookie.length() - 2) + "AA"));
        assertFalse(servico.sessaoValida("lixo"));
        assertFalse(servico.sessaoValida(null));
        relogio.avancar(Duration.ofDays(7).plusSeconds(1));
        assertFalse(servico.sessaoValida(cookie));
    }

    @Test
    void trocarSenhaOuChaveInvalidaAsSessoes() {
        String cookie = servico.entrar(SENHA, codigo(0), "1.1.1.1").cookie();
        AutenticacaoService outraSenha = new AutenticacaoService("outra-senha-longa", CHAVE, Duration.ofDays(7), relogio);
        AutenticacaoService outraChave = new AutenticacaoService(SENHA, "JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP", Duration.ofDays(7), relogio);
        assertFalse(outraSenha.sessaoValida(cookie));
        assertFalse(outraChave.sessaoValida(cookie));
    }

    @Test
    void semConfiguracaoOuComValoresFracosOLoginFicaDesligado() {
        assertFalse(new AutenticacaoService("", CHAVE, Duration.ofDays(7), relogio).configurado());
        assertFalse(new AutenticacaoService("curta", CHAVE, Duration.ofDays(7), relogio).configurado());
        assertFalse(new AutenticacaoService(SENHA, "", Duration.ofDays(7), relogio).configurado());
        assertFalse(new AutenticacaoService(SENHA, "ABCDEFGH", Duration.ofDays(7), relogio).configurado());
        assertFalse(new AutenticacaoService(SENHA, "nao-e-base32!", Duration.ofDays(7), relogio).configurado());
        AutenticacaoService desligado = new AutenticacaoService("", "", Duration.ofDays(7), relogio);
        assertEquals(Situacao.NAO_CONFIGURADO, desligado.entrar(SENHA, codigo(0), "1.1.1.1").situacao());
        assertFalse(desligado.sessaoValida("qualquer.coisa"));
    }

    private static final class Relogio extends Clock {
        private Instant agora;
        Relogio(Instant inicio) { this.agora = inicio; }
        void avancar(Duration d) { agora = agora.plus(d); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return agora; }
    }
}
