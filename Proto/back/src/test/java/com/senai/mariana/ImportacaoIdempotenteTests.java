package com.senai.mariana;

import com.senai.mariana.controllers.CarteirinhaController;
import com.senai.mariana.controllers.PresencaController;
import com.senai.mariana.models.Aluno;
import com.senai.mariana.repositories.AlunoRepository;
import com.senai.mariana.repositories.RegistroAtrasoRepository;
import com.senai.mariana.repositories.TurmaRepository;
import com.senai.mariana.services.ImportacaoPlanilhaService;
import com.senai.mariana.services.TokenPontoService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class ImportacaoIdempotenteTests {

    private static final String CABECALHO = "Nº de Matrícula;Nome;CPF;Tipo de Curso;Curso;Turma\n";
    private static final String PLANILHA = CABECALHO
            + "26100001;Ana Souza;529.982.247-25;Técnico;Desenvolvimento de Sistemas;3A\n"
            + "26100002;Bruno  Lima ;012.345.678-90;Técnico;Desenvolvimento de Sistemas;3A\n"
            + "26100003;Carla Dias;111.444.777-35;Técnico;Mecatrônica;2B\n";

    @Autowired
    private ImportacaoPlanilhaService importacao;

    @Autowired
    private CarteirinhaController carteirinhaController;

    @Autowired
    private PresencaController presencaController;

    @Autowired
    private AlunoRepository alunoRepository;

    @Autowired
    private TurmaRepository turmaRepository;

    @Autowired
    private RegistroAtrasoRepository registroAtrasoRepository;

    @Autowired
    private TokenPontoService tokenPontoService;

    private Map<String, Object> importar(String csv) throws Exception {
        return importacao.importar(new MockMultipartFile("file", "alunos.csv", "text/csv",
                csv.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void reimportarAMesmaPlanilhaNaoAlteraNada() throws Exception {
        Map<String, Object> primeira = importar(PLANILHA);
        assertEquals(3, primeira.get("inseridos"));
        assertEquals(2, primeira.get("turmasCriadas"));

        // Dados que não vêm da planilha precisam sobreviver à reimportação.
        carteirinhaController.vincular(Map.of("codigo", "90000000002100822270", "cpf", "52998224725"), req());
        Integer anaId = alunoRepository.findByMatricula("26100001").orElseThrow().getId();
        presencaController.registrarPonto(Map.of("tipo", "Atraso"), TokenPontoTests.comToken(tokenPontoService.emitir(anaId)));
        List<String> antes = retrato();

        for (int i = 0; i < 2; i++) {
            Map<String, Object> repetida = importar(PLANILHA);
            assertEquals(3, repetida.get("linhasLidas"));
            assertEquals(0, repetida.get("inseridos"));
            assertEquals(0, repetida.get("atualizados"));
            assertEquals(3, repetida.get("semAlteracao"));
            assertEquals(0, repetida.get("turmasCriadas"));
            assertTrue(((List<?>) repetida.get("erros")).isEmpty());
        }

        assertEquals(antes, retrato());
        assertEquals(3, alunoRepository.count());
        assertEquals(2, turmaRepository.count());
        assertEquals(1, registroAtrasoRepository.count());
        assertEquals("Bruno Lima", alunoRepository.findByCpf("01234567890").orElseThrow().getNome());
    }

    @Test
    void mudancaRealEhAplicadaUmaVezSo() throws Exception {
        importar(PLANILHA);
        String alterada = PLANILHA.replace("Carla Dias;111.444.777-35;Técnico;Mecatrônica;2B",
                "Carla Dias Moura;111.444.777-35;Técnico;Mecatrônica;3B");

        Map<String, Object> primeira = importar(alterada);
        assertEquals(1, primeira.get("atualizados"));
        assertEquals(2, primeira.get("semAlteracao"));
        assertEquals(1, primeira.get("turmasCriadas"));

        Map<String, Object> segunda = importar(alterada);
        assertEquals(0, segunda.get("atualizados"));
        assertEquals(3, segunda.get("semAlteracao"));
        assertEquals(0, segunda.get("turmasCriadas"));

        Aluno carla = alunoRepository.findByCpf("11144477735").orElseThrow();
        assertEquals("Carla Dias Moura", carla.getNome());
        assertEquals("3B", carla.getTurma().getCodigoTurma());
    }

    @Test
    void alunoRepetidoNaPlanilhaUsaSoAPrimeiraLinha() throws Exception {
        String comRepetidos = PLANILHA
                + "26100009;Ana Souza (outra matrícula);529.982.247-25;Técnico;Desenvolvimento de Sistemas;3A\n"
                + "26100002;Bruno (outro CPF);987.654.321-00;Técnico;Desenvolvimento de Sistemas;3A\n";

        for (int i = 0; i < 2; i++) {
            Map<String, Object> resumo = importar(comRepetidos);
            List<?> erros = (List<?>) resumo.get("erros");
            assertEquals(2, erros.size());
            assertTrue(erros.get(0).toString().contains("linha 2"), erros.toString());
            assertTrue(erros.get(1).toString().contains("linha 3"), erros.toString());
        }

        assertEquals(3, alunoRepository.count());
        assertEquals("26100001", alunoRepository.findByCpf("52998224725").orElseThrow().getMatricula());
        assertEquals("01234567890", alunoRepository.findByMatricula("26100002").orElseThrow().getCpf());
    }

    /** Estado dos alunos para comparar antes e depois. */
    private List<String> retrato() {
        return alunoRepository.findAllWithTurma().stream()
                .map(a -> String.join("|", String.valueOf(a.getId()), a.getMatricula(), a.getNome(), a.getCpf(),
                        String.valueOf(a.getCodigoCarteirinha()), String.valueOf(a.getTurma().getId()),
                        String.valueOf(a.getCriadoEm())))
                .toList();
    }

    /** Requisição com IP aleatório, para o limite por IP não interferir entre testes. */
    private static org.springframework.mock.web.MockHttpServletRequest req() {
        org.springframework.mock.web.MockHttpServletRequest r = new org.springframework.mock.web.MockHttpServletRequest();
        r.setRemoteAddr("10.9." + (int) (Math.random() * 250) + "." + (int) (Math.random() * 250));
        return r;
    }
}
