package com.senai.mariana;

import com.senai.mariana.auth.AutenticacaoService;
import com.senai.mariana.auth.AutenticacaoService.Situacao;
import com.senai.mariana.auth.SenhaMestra;
import com.senai.mariana.auth.Totp;
import com.senai.mariana.repositories.AutenticadorRepository;
import com.senai.mariana.repositories.FalhaLoginRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class AutenticacaoServiceTests {

    private static final String MESTRA = "uma-senha-mestra-longa";

    @Autowired
    private AutenticadorRepository repositorio;

    @Autowired
    private FalhaLoginRepository falhas;

    private Relogio relogio;
    private AutenticacaoService servico;

    @BeforeEach
    void preparar() {
        repositorio.deleteAll(); // desfeito no fim do teste (@Transactional)
        falhas.deleteAll();
        relogio = new Relogio(Instant.parse("2026-12-03T12:00:00Z"));
        servico = novoServico(MESTRA);
    }

    private AutenticacaoService novoServico(String mestra) {
        return new AutenticacaoService(new SenhaMestra(mestra), repositorio, falhas, Duration.ofDays(7), relogio, "");
    }

    private String codigo(String chave, long deslocamento) {
        return Totp.codigo(Totp.decodificarBase32(chave), Totp.passo(relogio.millis() / 1000) + deslocamento);
    }

    /** Um código de 6 dígitos que certamente não é o atual de nenhuma das chaves. */
    private String codigoErrado(String... chaves) {
        for (int n = 0; ; n++) {
            String c = String.format("%06d", n);
            boolean usado = false;
            for (String chave : chaves) {
                for (int d = -1; d <= 1; d++) usado |= c.equals(codigo(chave, d));
            }
            if (!usado) return c;
        }
    }

    /** Cadastra um autenticador e devolve a chave dele. */
    private String cadastrar(String nome) {
        AutenticacaoService.CadastroIniciado c = servico.iniciarCadastro(MESTRA, nome, "1.1.1.1");
        assertEquals(Situacao.OK, c.situacao());
        assertEquals(Situacao.OK, servico.confirmarCadastro(c.id(), codigo(c.chave(), 0), "1.1.1.1").situacao());
        relogio.avancar(Duration.ofSeconds(90)); // próximo login usa outro código
        return c.chave();
    }

    @Test
    void base32IdaEVolta() {
        byte[] dados = new byte[20];
        new java.util.Random(1).nextBytes(dados);
        assertArrayEquals(dados, Totp.decodificarBase32(Totp.codificarBase32(dados)));
        assertEquals("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", Totp.codificarBase32("12345678901234567890".getBytes()));
    }

    @Test
    void cadastroExigeSenhaMestraEConfirmacaoComCodigo() {
        assertEquals(Situacao.INVALIDO, servico.iniciarCadastro("errada-errada-1", "João", "2.2.2.2").situacao());

        AutenticacaoService.CadastroIniciado c = servico.iniciarCadastro(MESTRA, "João", "1.1.1.1");
        assertTrue(c.otpauth().startsWith("otpauth://totp/Registro%20de%20Atrasos:Jo%C3%A3o?secret=" + c.chave()));
        assertEquals(32, c.chave().length()); // 160 bits

        assertEquals(Situacao.INVALIDO, servico.confirmarCadastro(c.id(), codigoErrado(c.chave()), "1.1.1.1").situacao());
        assertEquals(0, repositorio.count());
        AutenticacaoService.Resultado ok = servico.confirmarCadastro(c.id(), codigo(c.chave(), 0), "1.1.1.1");
        assertEquals(Situacao.OK, ok.situacao());
        assertTrue(servico.sessaoValida(ok.cookie()));
        assertEquals(1, repositorio.count());
        // segredo não fica em texto no banco
        assertFalse(repositorio.findAll().get(0).getSegredoCifrado().contains(c.chave()));
        // o mesmo cadastro não pode ser confirmado de novo
        assertEquals(Situacao.CADASTRO_EXPIRADO, servico.confirmarCadastro(c.id(), codigo(c.chave(), 0), "1.1.1.1").situacao());
    }

    @Test
    void cadastroExpira() {
        AutenticacaoService.CadastroIniciado c = servico.iniciarCadastro(MESTRA, "Murilo", "1.1.1.1");
        relogio.avancar(Duration.ofMinutes(11));
        assertEquals(Situacao.CADASTRO_EXPIRADO, servico.confirmarCadastro(c.id(), codigo(c.chave(), 0), "1.1.1.1").situacao());
    }

    @Test
    void loginSoComOCodigoDeQualquerAutenticadorCadastrado() {
        assertEquals(Situacao.SEM_AUTENTICADOR, servico.entrar("123456", "1.1.1.1").situacao());
        String chaveJoao = cadastrar("João");
        String chaveThiago = cadastrar("Thiago");

        AutenticacaoService.Resultado joao = servico.entrar(codigo(chaveJoao, 0), "1.1.1.1");
        assertEquals(Situacao.OK, joao.situacao());
        AutenticacaoService.Resultado thiago = servico.entrar(codigo(chaveThiago, 0), "1.1.1.1");
        assertEquals(Situacao.OK, thiago.situacao());
        assertNotEquals(servico.sessao(joao.cookie()), servico.sessao(thiago.cookie()));

        relogio.avancar(Duration.ofSeconds(90));
        assertEquals(Situacao.INVALIDO, servico.entrar(codigoErrado(chaveJoao, chaveThiago), "1.1.1.2").situacao());
        assertEquals(Situacao.INVALIDO, servico.entrar("abc", "1.1.1.3").situacao());
        assertEquals(Situacao.INVALIDO, servico.entrar(null, "1.1.1.3").situacao());
    }

    @Test
    void codigoNaoPodeSerReusadoEaceitaUmPassoDeDiferenca() {
        String chave = cadastrar("João");
        String c = codigo(chave, -1);
        assertEquals(Situacao.OK, servico.entrar(c, "1.1.1.1").situacao());
        assertEquals(Situacao.INVALIDO, servico.entrar(c, "2.2.2.2").situacao());
        relogio.avancar(Duration.ofSeconds(90));
        assertEquals(Situacao.OK, servico.entrar(codigo(chave, 1), "1.1.1.1").situacao());
        relogio.avancar(Duration.ofSeconds(90));
        assertEquals(Situacao.INVALIDO, servico.entrar(codigo(chave, 2), "1.1.1.1").situacao());
    }

    @Test
    void removerAutenticadorDerrubaAsSessoesDele() {
        String chave = cadastrar("João");
        AutenticacaoService.Resultado r = servico.entrar(codigo(chave, 0), "1.1.1.1");
        int id = servico.sessao(r.cookie()).orElseThrow();
        assertTrue(servico.remover(id));
        assertFalse(servico.sessaoValida(r.cookie()));
        relogio.avancar(Duration.ofSeconds(90));
        assertEquals(Situacao.SEM_AUTENTICADOR, servico.entrar(codigo(chave, 0), "1.1.1.1").situacao());
    }

    @Test
    void trocarASenhaMestraInvalidaSessoesEAutenticadores() {
        String chave = cadastrar("João");
        String cookie = servico.entrar(codigo(chave, 0), "1.1.1.1").cookie();
        AutenticacaoService outra = novoServico("outra-senha-mestra-longa");
        assertFalse(outra.sessaoValida(cookie));
        relogio.avancar(Duration.ofSeconds(90));
        assertEquals(Situacao.INVALIDO, outra.entrar(codigo(chave, 0), "1.1.1.1").situacao());
        assertEquals(false, outra.listar().get(0).get("legivel"));
    }

    @Test
    void bloqueiaPorIpEContinuaBloqueadoDepoisDeReiniciar() {
        String chave = cadastrar("João");
        String errado = codigoErrado(chave);
        for (int i = 0; i < 5; i++) assertEquals(Situacao.INVALIDO, servico.entrar(errado, "6.6.6.6").situacao());
        AutenticacaoService.Resultado bloqueado = servico.entrar(codigo(chave, 0), "6.6.6.6");
        assertEquals(Situacao.BLOQUEADO, bloqueado.situacao());
        assertTrue(bloqueado.esperarSegundos() > 0 && bloqueado.esperarSegundos() <= 15 * 60, "espera=" + bloqueado.esperarSegundos());
        assertEquals(Situacao.BLOQUEADO, servico.iniciarCadastro(MESTRA, "x", "6.6.6.6").situacao());

        // "Reinício" do servidor: os erros estão no banco, o bloqueio continua
        assertEquals(Situacao.BLOQUEADO, novoServico(MESTRA).entrar(codigo(chave, 0), "6.6.6.6").situacao());
        // Outro IP entra
        assertEquals(Situacao.OK, servico.entrar(codigo(chave, 0), "7.7.7.7").situacao());
        relogio.avancar(Duration.ofMinutes(16));
        assertEquals(Situacao.OK, servico.entrar(codigo(chave, 0), "6.6.6.6").situacao());
    }

    @Test
    void bloqueioGeralPorHoraEPorDia() {
        String chave = cadastrar("João");
        // 10 erros de IPs diferentes na hora: bloqueia todo mundo até a hora passar
        for (int i = 0; i < 10; i++) servico.entrar(codigoErrado(chave), "8.8.8." + i);
        assertEquals(Situacao.BLOQUEADO, servico.entrar(codigo(chave, 0), "9.9.9.9").situacao());
        relogio.avancar(Duration.ofMinutes(61));
        assertEquals(Situacao.OK, servico.entrar(codigo(chave, 0), "9.9.9.9").situacao());

        // Mais 10 por hora em três horas: 30 no dia bloqueia até completar 24 h do primeiro erro
        relogio.avancar(Duration.ofMinutes(1));
        for (int hora = 0; hora < 2; hora++) {
            for (int i = 0; i < 10; i++) servico.entrar(codigoErrado(chave), "5.5." + hora + "." + i);
            relogio.avancar(Duration.ofMinutes(61));
        }
        AutenticacaoService.Resultado dia = servico.entrar(codigo(chave, 0), "4.4.4.4");
        assertEquals(Situacao.BLOQUEADO, dia.situacao());
        assertTrue(dia.esperarSegundos() > 3600, "bloqueio diário dura mais que uma hora");
        relogio.avancar(Duration.ofHours(21));
        assertEquals(Situacao.OK, servico.entrar(codigo(chave, 0), "4.4.4.4").situacao());
    }

    @Test
    void sessaoExpiraENaoAceitaAdulteracao() {
        String chave = cadastrar("João");
        String cookie = servico.entrar(codigo(chave, 0), "1.1.1.1").cookie();
        assertFalse(servico.sessaoValida(cookie.substring(0, cookie.length() - 2) + "AA"));
        assertFalse(servico.sessaoValida("lixo"));
        assertFalse(servico.sessaoValida(null));
        relogio.avancar(Duration.ofDays(7).plusSeconds(1));
        assertFalse(servico.sessaoValida(cookie));
    }

    @Test
    void semSenhaMestraTudoFechado() {
        AutenticacaoService fechado = novoServico("curta");
        assertFalse(fechado.configurado());
        assertEquals(Situacao.NAO_CONFIGURADO, fechado.entrar("123456", "1.1.1.1").situacao());
        assertEquals(Situacao.NAO_CONFIGURADO, fechado.iniciarCadastro("curta", "x", "1.1.1.1").situacao());
        assertFalse(fechado.sessaoValida("qualquer.coisa"));
    }

    @Test
    void chaveAntigaDoRenderViraAutenticador() {
        String antiga = "JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP";
        AutenticacaoService comLegada = new AutenticacaoService(new SenhaMestra(MESTRA), repositorio, falhas,
                Duration.ofDays(7), relogio, antiga);
        comLegada.importarChaveLegada();
        comLegada.importarChaveLegada(); // não duplica
        assertEquals(1, repositorio.count());
        assertEquals(Situacao.OK, comLegada.entrar(codigo(antiga, 0), "1.1.1.1").situacao());
        Map<String, Object> item = comLegada.listar().get(0);
        assertEquals("Chave do Render (AUTH_TOTP_SECRET)", item.get("nome"));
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
