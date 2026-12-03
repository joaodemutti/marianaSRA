package com.senai.mariana;

import com.senai.mariana.controllers.CarteirinhaController;
import com.senai.mariana.models.Aluno;
import com.senai.mariana.models.Turma;
import com.senai.mariana.repositories.AlunoRepository;
import com.senai.mariana.repositories.TurmaRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class CarteirinhaTests {

    private static final String CODIGO_QR = "90000000002100822270";

    @Autowired
    private CarteirinhaController carteirinhaController;

    @Autowired
    private com.senai.mariana.controllers.ImportacaoController importacaoController;

    @Autowired
    private AlunoRepository alunoRepository;

    @Autowired
    private TurmaRepository turmaRepository;

    private Aluno ana;
    private Aluno bruno;

    @BeforeEach
    void criarAlunos() {
        Turma turma = turmaRepository.save(new Turma("Técnico", "Desenvolvimento de Sistemas", "3A"));
        ana = alunoRepository.save(new Aluno("26100001", "Ana Souza", "52998224725", turma));
        bruno = alunoRepository.save(new Aluno("26100002", "Bruno Lima", "01234567890", turma));
    }

    @Test
    void codigoNaoVinculadoRetornaNaoEncontrado() {
        ResponseEntity<Map<String, Object>> resposta = carteirinhaController.buscar(CODIGO_QR, req());
        assertEquals(HttpStatus.NOT_FOUND, resposta.getStatusCode());
        assertEquals("nao_encontrado", resposta.getBody().get("status"));
        assertNull(resposta.getBody().get("aluno"));
    }

    @Test
    void vinculaPeloCpfEDepoisEncontraPeloCodigo() {
        ResponseEntity<Map<String, Object>> vinculo = carteirinhaController.vincular(
                Map.of("codigo", CODIGO_QR, "cpf", "52998224725"), req());
        assertEquals(HttpStatus.OK, vinculo.getStatusCode());
        assertEquals("vinculado", vinculo.getBody().get("status"));

        ResponseEntity<Map<String, Object>> busca = carteirinhaController.buscar(" " + CODIGO_QR + " ", req());
        assertEquals(HttpStatus.OK, busca.getStatusCode());
        assertEquals("encontrado", busca.getBody().get("status"));
        // Resposta pública: só o nome do aluno e o token de ponto
        assertEquals(Map.of("nome", "Ana Souza"), busca.getBody().get("aluno"));
        assertEquals(java.util.Set.of("status", "mensagem", "aluno"), busca.getBody().keySet());
        // O token vai só no cookie HttpOnly, restrito ao endereço de registro
        String cookie = busca.getHeaders().getFirst(org.springframework.http.HttpHeaders.SET_COOKIE);
        assertNotNull(cookie);
        assertTrue(cookie.startsWith("mariana_ponto=") && cookie.contains("HttpOnly") && cookie.contains("SameSite=Strict")
                && cookie.contains("Path=/api/frequencia/ponto") && cookie.contains("Max-Age=300"), cookie);
    }

    @Test
    void aceitaCpfComZerosExtrasOuFaltandoComoNoCodigoDeBarras() {
        // ITF com zero extra à esquerda
        assertEquals(HttpStatus.OK, carteirinhaController.vincular(
                Map.of("codigo", "A1", "cpf", "052998224725"), req()).getStatusCode());
        // CPF que começa com zero, lido sem o zero
        assertEquals(HttpStatus.OK, carteirinhaController.vincular(
                Map.of("codigo", "B2", "cpf", "1234567890"), req()).getStatusCode());
        assertEquals("B2", alunoRepository.findById(bruno.getId()).orElseThrow().getCodigoCarteirinha());
    }

    @Test
    void cpfSemAlunoRetornaAlunoNaoEncontrado() {
        ResponseEntity<Map<String, Object>> resposta = carteirinhaController.vincular(
                Map.of("codigo", CODIGO_QR, "cpf", "11144477735"), req());
        assertEquals(HttpStatus.NOT_FOUND, resposta.getStatusCode());
        assertEquals("aluno_nao_encontrado", resposta.getBody().get("status"));
    }

    @Test
    void codigoDeBarrasQueNaoECpfEhRecusado() {
        ResponseEntity<Map<String, Object>> resposta = carteirinhaController.vincular(
                Map.of("codigo", CODIGO_QR, "cpf", "MAT-2026-0042"), req());
        assertEquals(HttpStatus.BAD_REQUEST, resposta.getStatusCode());
        assertEquals("cpf_invalido", resposta.getBody().get("status"));
    }

    @Test
    void carteirinhaDeOutroAlunoNaoEhRoubada() {
        carteirinhaController.vincular(Map.of("codigo", CODIGO_QR, "cpf", "52998224725"), req());
        ResponseEntity<Map<String, Object>> resposta = carteirinhaController.vincular(
                Map.of("codigo", CODIGO_QR, "cpf", "01234567890"), req());
        assertEquals(HttpStatus.CONFLICT, resposta.getStatusCode());
        assertEquals(CODIGO_QR, alunoRepository.findById(ana.getId()).orElseThrow().getCodigoCarteirinha());
    }

    @Test
    void trocarCarteirinhaSoPelaAdministracao() {
        carteirinhaController.vincular(Map.of("codigo", CODIGO_QR, "cpf", "52998224725"), req());

        // Pela tela pública, quem sabe o CPF não consegue trocar o vínculo
        ResponseEntity<Map<String, Object>> troca = carteirinhaController.vincular(
                Map.of("codigo", "90000000009999999999", "cpf", "52998224725"), req());
        assertEquals(HttpStatus.CONFLICT, troca.getStatusCode());
        assertEquals("aluno_ja_vinculado", troca.getBody().get("status"));
        assertEquals(HttpStatus.OK, carteirinhaController.buscar(CODIGO_QR, req()).getStatusCode());

        // A administração desvincula; aí a carteirinha nova pode ser vinculada
        assertEquals(HttpStatus.OK, importacaoController.desvincularCarteirinha(ana.getId()).getStatusCode());
        assertEquals(HttpStatus.OK, carteirinhaController.vincular(
                Map.of("codigo", "90000000009999999999", "cpf", "52998224725"), req()).getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND, carteirinhaController.buscar(CODIGO_QR, req()).getStatusCode());
        assertEquals(HttpStatus.OK, carteirinhaController.buscar("90000000009999999999", req()).getStatusCode());
    }

    @Test
    void muitasLeiturasSemSucessoBloqueiamOIp() {
        org.springframework.mock.web.MockHttpServletRequest mesmoIp = req();
        for (int i = 0; i < 30; i++) {
            assertEquals(HttpStatus.NOT_FOUND, carteirinhaController.buscar("900000000000000000" + i, mesmoIp).getStatusCode());
        }
        // Bloqueado, inclusive para um código válido
        carteirinhaController.vincular(Map.of("codigo", CODIGO_QR, "cpf", "52998224725"), req());
        ResponseEntity<Map<String, Object>> bloqueado = carteirinhaController.buscar(CODIGO_QR, mesmoIp);
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, bloqueado.getStatusCode());
        assertNull(bloqueado.getBody().get("aluno"));
        // Outro IP segue normal
        assertEquals(HttpStatus.OK, carteirinhaController.buscar(CODIGO_QR, req()).getStatusCode());
    }

    @Test
    void codigoDeBarrasSozinhoIdentificaSemVincularQr() {
        ResponseEntity<Map<String, Object>> resposta = carteirinhaController.buscarPorCpf(Map.of("cpf", "052998224725"), req());
        assertEquals(HttpStatus.OK, resposta.getStatusCode());
        assertEquals("Ana Souza", ((Map<?, ?>) resposta.getBody().get("aluno")).get("nome"));
        assertFalse(resposta.getBody().toString().contains("52998224725"));
        assertNull(alunoRepository.findById(ana.getId()).orElseThrow().getCodigoCarteirinha());

        assertEquals(HttpStatus.NOT_FOUND, carteirinhaController.buscarPorCpf(Map.of("cpf", "11144477735"), req()).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, carteirinhaController.buscarPorCpf(Map.of("cpf", "abc"), req()).getStatusCode());
    }

    @Test
    void codigoVazioEhInvalido() {
        assertEquals(HttpStatus.BAD_REQUEST, carteirinhaController.buscar("  ", req()).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, carteirinhaController.vincular(Map.of("cpf", "52998224725"), req()).getStatusCode());
    }

    @Test
    void vinculoManualExigeCodigoDoAutenticadorAntesDeQualquerConsulta() {
        // Código errado: recusado sem revelar se o CPF existe
        ResponseEntity<Map<String, Object>> errado = carteirinhaController.vincularManual(
                Map.of("codigo", CODIGO_QR, "cpf", "111.444.777-35", "codigoAutenticador", "abcdef"), req());
        assertEquals(HttpStatus.FORBIDDEN, errado.getStatusCode());
        assertEquals("codigo_autenticador_invalido", errado.getBody().get("status"));
        assertNull(errado.getHeaders().getFirst(org.springframework.http.HttpHeaders.SET_COOKIE));
        assertEquals(HttpStatus.FORBIDDEN, carteirinhaController.vincularManual(
                Map.of("codigo", CODIGO_QR, "cpf", "52998224725"), req()).getStatusCode());
        assertNull(alunoRepository.findById(ana.getId()).orElseThrow().getCodigoCarteirinha());

        // CPF incompleto nem chega ao autenticador
        assertEquals(HttpStatus.BAD_REQUEST, carteirinhaController.vincularManual(
                Map.of("codigo", CODIGO_QR, "cpf", "5299822472", "codigoAutenticador", codigoDoApp()), req()).getStatusCode());
    }

    @Test
    void vinculoManualComCodigoDoAppVinculaETrocaCarteirinhaAntiga() {
        ana.setCodigoCarteirinha("CARTEIRINHA-ANTIGA");
        alunoRepository.save(ana);

        ResponseEntity<Map<String, Object>> resposta = carteirinhaController.vincularManual(
                Map.of("codigo", CODIGO_QR, "cpf", "529.982.247-25", "codigoAutenticador", codigoDoApp()), req());
        assertEquals(HttpStatus.OK, resposta.getStatusCode());
        assertEquals("vinculado", resposta.getBody().get("status"));
        assertEquals(java.util.Set.of("status", "mensagem", "aluno"), resposta.getBody().keySet());
        assertNotNull(resposta.getHeaders().getFirst(org.springframework.http.HttpHeaders.SET_COOKIE));
        assertEquals(CODIGO_QR, alunoRepository.findById(ana.getId()).orElseThrow().getCodigoCarteirinha());

        // O mesmo código do app não vale duas vezes
        assertEquals(HttpStatus.FORBIDDEN, carteirinhaController.vincularManual(
                Map.of("codigo", "OUTRO", "cpf", "01234567890", "codigoAutenticador", codigoDoApp()), req()).getStatusCode());
    }

    /** Código do app da chave de teste (passo seguinte, para não colidir com outro teste no mesmo passo). */
    private static String codigoDoApp() {
        return com.senai.mariana.auth.Totp.codigo(
                com.senai.mariana.auth.Totp.decodificarBase32("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"),
                com.senai.mariana.auth.Totp.passo(System.currentTimeMillis() / 1000) + 1);
    }

    /** Requisição com IP aleatório, para o limite por IP não interferir entre testes. */
    private static org.springframework.mock.web.MockHttpServletRequest req() {
        org.springframework.mock.web.MockHttpServletRequest r = new org.springframework.mock.web.MockHttpServletRequest();
        r.setRemoteAddr("10.9." + (int) (Math.random() * 250) + "." + (int) (Math.random() * 250));
        return r;
    }
}
