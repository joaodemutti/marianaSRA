package com.senai.mariana;

import com.senai.mariana.controllers.CarteirinhaController;
import com.senai.mariana.controllers.PresencaController;
import com.senai.mariana.models.Aluno;
import com.senai.mariana.models.Turma;
import com.senai.mariana.repositories.AlunoRepository;
import com.senai.mariana.repositories.RegistroAtrasoRepository;
import com.senai.mariana.repositories.TurmaRepository;
import com.senai.mariana.services.TokenPontoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class TokenPontoTests {

    @Autowired
    private CarteirinhaController carteirinhaController;

    @Autowired
    private PresencaController presencaController;

    @Autowired
    private TokenPontoService tokenPontoService;

    @Autowired
    private AlunoRepository alunoRepository;

    @Autowired
    private TurmaRepository turmaRepository;

    @Autowired
    private RegistroAtrasoRepository registroAtrasoRepository;

    private Aluno ana;

    @BeforeEach
    void criarAluno() {
        Turma turma = turmaRepository.save(new Turma("Técnico", "Desenvolvimento de Sistemas", "3A"));
        ana = alunoRepository.save(new Aluno("26100001", "Ana Souza", "52998224725", turma));
    }

    private String tokenDaBusca() {
        ResponseEntity<Map<String, Object>> busca = carteirinhaController.buscarPorCpf(Map.of("cpf", "52998224725"), req());
        String setCookie = busca.getHeaders().getFirst(org.springframework.http.HttpHeaders.SET_COOKIE);
        return setCookie.substring("mariana_ponto=".length(), setCookie.indexOf(';'));
    }

    private ResponseEntity<Map<String, Object>> registrar(String token, String tipo) {
        Map<String, String> dados = new HashMap<>();
        dados.put("tipo", tipo);
        return presencaController.registrarPonto(dados, comToken(token));
    }

    @Test
    void registraComOTokenDaIdentificacao() {
        ResponseEntity<Map<String, Object>> resposta = registrar(tokenDaBusca(), "Saída Adiantada");
        assertEquals(HttpStatus.OK, resposta.getStatusCode());
        assertEquals("Ana Souza", resposta.getBody().get("nome"));
        assertEquals("Saída Adiantada", resposta.getBody().get("tipo"));
        assertEquals(1, registroAtrasoRepository.count());
        assertEquals(ana.getId(), registroAtrasoRepository.findAll().get(0).getAluno().getId());
    }

    @Test
    void tokenSoPodeSerUsadoUmaVez() {
        String token = tokenDaBusca();
        assertEquals(HttpStatus.OK, registrar(token, "Atraso").getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, registrar(token, "Atraso").getStatusCode());
        assertEquals(1, registroAtrasoRepository.count());
    }

    @Test
    void semTokenOuComTokenAdulteradoNaoRegistra() {
        assertEquals(HttpStatus.UNAUTHORIZED, registrar(null, "Atraso").getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, registrar("", "Atraso").getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, registrar("abc.def", "Atraso").getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, presencaController.registrarPonto(null, comToken(null)).getStatusCode());
        // Token no corpo (como antes) não vale mais: só o cookie
        assertEquals(HttpStatus.UNAUTHORIZED, presencaController.registrarPonto(
                Map.of("token", tokenDaBusca(), "tipo", "Atraso"), comToken(null)).getStatusCode());

        // Troca o aluno dentro do token sem refazer a assinatura
        String token = tokenDaBusca();
        String[] partes = token.split("\\.");
        String carga = new String(java.util.Base64.getUrlDecoder().decode(partes[0]));
        String outraCarga = (ana.getId() + 1) + carga.substring(carga.indexOf('.'));
        String falsificado = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(outraCarga.getBytes()) + "." + partes[1];
        assertEquals(HttpStatus.UNAUTHORIZED, registrar(falsificado, "Atraso").getStatusCode());
        assertEquals(0, registroAtrasoRepository.count());
    }

    @Test
    void tokenDeOutraInstanciaNaoVale() {
        // Outra chave (ex.: depois de reiniciar o servidor)
        String deOutraChave = new TokenPontoService().emitir(ana.getId());
        assertEquals(HttpStatus.UNAUTHORIZED, registrar(deOutraChave, "Atraso").getStatusCode());
    }

    @Test
    void tokenExpira() {
        MutableClock relogio = new MutableClock(Instant.parse("2026-12-03T12:00:00Z"));
        TokenPontoService servico = new TokenPontoService(relogio);
        String token = servico.emitir(7);
        relogio.avancar(TokenPontoService.VALIDADE.plusSeconds(1));
        assertTrue(servico.consumir(token).isEmpty());

        String valido = servico.emitir(7);
        relogio.avancar(Duration.ofMinutes(4));
        assertEquals(7, servico.consumir(valido).orElseThrow());
    }

    private static final class MutableClock extends Clock {
        private Instant agora;
        MutableClock(Instant inicio) { this.agora = inicio; }
        void avancar(Duration d) { agora = agora.plus(d); }
        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return agora; }
    }

    /** Requisição com IP aleatório, para o limite por IP não interferir entre testes. */
    private static org.springframework.mock.web.MockHttpServletRequest req() {
        org.springframework.mock.web.MockHttpServletRequest r = new org.springframework.mock.web.MockHttpServletRequest();
        r.setRemoteAddr("10.9." + (int) (Math.random() * 250) + "." + (int) (Math.random() * 250));
        return r;
    }

    /** Requisição com o cookie HttpOnly do token de ponto (como o navegador envia). */
    static org.springframework.mock.web.MockHttpServletRequest comToken(String token) {
        org.springframework.mock.web.MockHttpServletRequest r = new org.springframework.mock.web.MockHttpServletRequest();
        if (token != null) r.setCookies(new jakarta.servlet.http.Cookie(com.senai.mariana.services.TokenPontoService.COOKIE, token));
        return r;
    }
}
