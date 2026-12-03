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
        ResponseEntity<Map<String, Object>> resposta = carteirinhaController.buscar(CODIGO_QR);
        assertEquals(HttpStatus.NOT_FOUND, resposta.getStatusCode());
        assertEquals("nao_encontrado", resposta.getBody().get("status"));
        assertNull(resposta.getBody().get("aluno"));
    }

    @Test
    void vinculaPeloCpfEDepoisEncontraPeloCodigo() {
        ResponseEntity<Map<String, Object>> vinculo = carteirinhaController.vincular(
                Map.of("codigo", CODIGO_QR, "cpf", "52998224725"));
        assertEquals(HttpStatus.OK, vinculo.getStatusCode());
        assertEquals("vinculado", vinculo.getBody().get("status"));

        ResponseEntity<Map<String, Object>> busca = carteirinhaController.buscar(" " + CODIGO_QR + " ");
        assertEquals(HttpStatus.OK, busca.getStatusCode());
        assertEquals("encontrado", busca.getBody().get("status"));
        Map<?, ?> aluno = (Map<?, ?>) busca.getBody().get("aluno");
        assertEquals("Ana Souza", aluno.get("nome"));
        assertEquals("26100001", aluno.get("matricula"));
        assertEquals("3A", aluno.get("turma"));
        // CPF nunca sai completo
        assertEquals("***.982.247-**", aluno.get("cpfMascarado"));
        assertFalse(busca.getBody().toString().contains("52998224725"));
    }

    @Test
    void aceitaCpfComZerosExtrasOuFaltandoComoNoCodigoDeBarras() {
        // ITF com zero extra à esquerda
        assertEquals(HttpStatus.OK, carteirinhaController.vincular(
                Map.of("codigo", "A1", "cpf", "052998224725")).getStatusCode());
        // CPF que começa com zero, lido sem o zero
        assertEquals(HttpStatus.OK, carteirinhaController.vincular(
                Map.of("codigo", "B2", "cpf", "1234567890")).getStatusCode());
        assertEquals("B2", alunoRepository.findById(bruno.getId()).orElseThrow().getCodigoCarteirinha());
    }

    @Test
    void cpfSemAlunoRetornaAlunoNaoEncontrado() {
        ResponseEntity<Map<String, Object>> resposta = carteirinhaController.vincular(
                Map.of("codigo", CODIGO_QR, "cpf", "11144477735"));
        assertEquals(HttpStatus.NOT_FOUND, resposta.getStatusCode());
        assertEquals("aluno_nao_encontrado", resposta.getBody().get("status"));
    }

    @Test
    void codigoDeBarrasQueNaoECpfEhRecusado() {
        ResponseEntity<Map<String, Object>> resposta = carteirinhaController.vincular(
                Map.of("codigo", CODIGO_QR, "cpf", "MAT-2026-0042"));
        assertEquals(HttpStatus.BAD_REQUEST, resposta.getStatusCode());
        assertEquals("cpf_invalido", resposta.getBody().get("status"));
    }

    @Test
    void carteirinhaDeOutroAlunoNaoEhRoubada() {
        carteirinhaController.vincular(Map.of("codigo", CODIGO_QR, "cpf", "52998224725"));
        ResponseEntity<Map<String, Object>> resposta = carteirinhaController.vincular(
                Map.of("codigo", CODIGO_QR, "cpf", "01234567890"));
        assertEquals(HttpStatus.CONFLICT, resposta.getStatusCode());
        assertEquals(CODIGO_QR, alunoRepository.findById(ana.getId()).orElseThrow().getCodigoCarteirinha());
    }

    @Test
    void carteirinhaNovaSubstituiAAnterior() {
        carteirinhaController.vincular(Map.of("codigo", CODIGO_QR, "cpf", "52998224725"));
        carteirinhaController.vincular(Map.of("codigo", "90000000009999999999", "cpf", "52998224725"));
        assertEquals(HttpStatus.NOT_FOUND, carteirinhaController.buscar(CODIGO_QR).getStatusCode());
        assertEquals(HttpStatus.OK, carteirinhaController.buscar("90000000009999999999").getStatusCode());
    }

    @Test
    void codigoDeBarrasSozinhoIdentificaSemVincularQr() {
        ResponseEntity<Map<String, Object>> resposta = carteirinhaController.buscarPorCpf(Map.of("cpf", "052998224725"));
        assertEquals(HttpStatus.OK, resposta.getStatusCode());
        assertEquals("Ana Souza", ((Map<?, ?>) resposta.getBody().get("aluno")).get("nome"));
        assertFalse(resposta.getBody().toString().contains("52998224725"));
        assertNull(alunoRepository.findById(ana.getId()).orElseThrow().getCodigoCarteirinha());

        assertEquals(HttpStatus.NOT_FOUND, carteirinhaController.buscarPorCpf(Map.of("cpf", "11144477735")).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, carteirinhaController.buscarPorCpf(Map.of("cpf", "abc")).getStatusCode());
    }

    @Test
    void codigoVazioEhInvalido() {
        assertEquals(HttpStatus.BAD_REQUEST, carteirinhaController.buscar("  ").getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, carteirinhaController.vincular(Map.of("cpf", "52998224725")).getStatusCode());
    }
}
