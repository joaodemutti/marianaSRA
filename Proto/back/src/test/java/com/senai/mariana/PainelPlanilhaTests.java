package com.senai.mariana;

import com.senai.mariana.controllers.PainelController;
import com.senai.mariana.models.Aluno;
import com.senai.mariana.models.RegistroAtraso;
import com.senai.mariana.models.Turma;
import com.senai.mariana.repositories.AlunoRepository;
import com.senai.mariana.repositories.RegistroAtrasoRepository;
import com.senai.mariana.repositories.TurmaRepository;
import com.senai.mariana.services.PlanilhaBackupService;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Painel: planilha de backup lida só para análise (nada gravado, sem CPF na resposta). */
@SpringBootTest
@Transactional
class PainelPlanilhaTests {

    private static final String SENHA = "senha-do-arquivo";
    private static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    @Autowired private PainelController painel;
    @Autowired private PlanilhaBackupService planilha;
    @Autowired private AlunoRepository alunos;
    @Autowired private TurmaRepository turmas;
    @Autowired private RegistroAtrasoRepository registros;

    @BeforeEach
    void preparar() {
        Turma turma = turmas.save(new Turma("Técnico", "Desenvolvimento de Sistemas", "3A"));
        Aluno ana = alunos.save(new Aluno("26100001", "Ana Souza", "52998224725", turma));
        registro(ana, LocalDate.of(2026, 11, 3), "07:12", "Atraso", "Voz");
        registro(ana, LocalDate.of(2026, 11, 4), "11:05", "Saída Adiantada", "Manual");
    }

    private void registro(Aluno aluno, LocalDate data, String hora, String tipo, String origem) {
        RegistroAtraso r = new RegistroAtraso();
        r.setAluno(aluno);
        r.setDataRegistro(data);
        r.setHorarioRegistro(LocalTime.parse(hora));
        r.setTipo(tipo);
        r.setOrigemRegistro(origem);
        registros.save(r);
    }

    private static MockMultipartFile arquivo(String nome, byte[] bytes) {
        return new MockMultipartFile("file", nome, XLSX, bytes);
    }

    @Test
    @SuppressWarnings("unchecked")
    void lePlanilhaDeBackupSemGravarNadaNemDevolverCpf() throws IOException {
        byte[] backup = planilha.exportar(SENHA).arquivo();
        long antes = registros.count();

        ResponseEntity<Map<String, Object>> resposta = painel.lerPlanilha(arquivo("backup.xlsx", backup), SENHA);

        assertEquals(HttpStatus.OK, resposta.getStatusCode());
        Map<String, Object> corpo = resposta.getBody();
        assertEquals("backup.xlsx", corpo.get("arquivo"));
        List<Map<String, Object>> lidos = ((List<Map<String, Object>>) corpo.get("registros")).stream()
                .filter(r -> "26100001".equals(r.get("matricula")))
                .sorted(Comparator.comparing(r -> (String) r.get("data")))
                .toList();
        assertEquals(2, lidos.size());
        Map<String, Object> primeiro = lidos.get(0);
        assertEquals("Ana Souza", primeiro.get("nome"));
        assertEquals("3A", primeiro.get("turma"));
        assertEquals("Desenvolvimento de Sistemas", primeiro.get("curso"));
        assertEquals("Técnico", primeiro.get("tipoCurso"));
        assertEquals("2026-11-03", primeiro.get("data"));
        assertEquals("07:12", primeiro.get("horario"));
        assertEquals("Atraso", primeiro.get("tipo"));
        assertEquals("Voz", primeiro.get("origemRegistro"));
        assertEquals("Saída Adiantada", lidos.get(1).get("tipo"));
        assertEquals("Manual", lidos.get(1).get("origemRegistro"));

        // CPF não sai do servidor, e nada foi gravado
        assertFalse(corpo.toString().contains("52998224725"));
        assertFalse(corpo.toString().contains("529.982.247-25"));
        assertEquals(antes, registros.count());
    }

    @Test
    void recusaSenhaErradaArquivoSemRegistrosECsv() throws IOException {
        byte[] backup = planilha.exportar(SENHA).arquivo();
        ResponseEntity<Map<String, Object>> errada = painel.lerPlanilha(arquivo("backup.xlsx", backup), "outra-senha");
        assertEquals(HttpStatus.BAD_REQUEST, errada.getStatusCode());
        assertEquals("Senha da planilha incorreta.", errada.getBody().get("mensagem"));

        // Planilha só de alunos (sem a aba Registros)
        ByteArrayOutputStream saida = new ByteArrayOutputStream();
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            wb.createSheet("Alunos").createRow(0).createCell(0).setCellValue("Nº de Matrícula");
            wb.write(saida);
        }
        ResponseEntity<Map<String, Object>> semRegistros = painel.lerPlanilha(arquivo("alunos.xlsx", saida.toByteArray()), null);
        assertEquals(HttpStatus.BAD_REQUEST, semRegistros.getStatusCode());
        assertTrue(String.valueOf(semRegistros.getBody().get("mensagem")).contains("aba Registros"));

        ResponseEntity<Map<String, Object>> csv = painel.lerPlanilha(new MockMultipartFile("file", "alunos.csv", "text/csv",
                "Nome;CPF\nAna;52998224725".getBytes(StandardCharsets.UTF_8)), null);
        assertEquals(HttpStatus.BAD_REQUEST, csv.getStatusCode());

        assertEquals(HttpStatus.BAD_REQUEST, painel.lerPlanilha(null, null).getStatusCode());
    }
}
