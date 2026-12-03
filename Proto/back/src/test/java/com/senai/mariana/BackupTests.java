package com.senai.mariana;

import com.senai.mariana.models.Aluno;
import com.senai.mariana.models.BackupExecucao;
import com.senai.mariana.models.RegistroAtraso;
import com.senai.mariana.models.Turma;
import com.senai.mariana.repositories.*;
import com.senai.mariana.services.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class BackupTests {

    private static final String SENHA = "senha-do-arquivo";

    @Autowired private PlanilhaBackupService planilha;
    @Autowired private ImportacaoPlanilhaService importacao;
    @Autowired private AlunoRepository alunos;
    @Autowired private TurmaRepository turmas;
    @Autowired private RegistroAtrasoRepository registros;
    @Autowired private BackupExecucaoRepository execucoes;
    @Autowired private TransactionTemplate transacao;

    private EmailFalso email;
    private Relogio relogio;
    private Aluno ana;
    private Aluno bruno;

    /** E-mail de mentira: guarda os anexos e pode simular falha. */
    static class EmailFalso extends EmailService {
        final List<byte[]> anexos = new ArrayList<>();
        boolean configurado = true;
        boolean falhar = false;
        EmailFalso() { super("chave", "", null); }
        @Override public boolean configurado() { return configurado; }
        @Override public Envio enviar(String assunto, String html, String nome, byte[] anexo) {
            if (falhar) return new Envio(false, "Brevo respondeu 500");
            anexos.add(anexo);
            return new Envio(true, null);
        }
    }

    static final class Relogio extends Clock {
        Instant agora = Instant.parse("2026-12-03T15:00:00Z");
        void avancar(Duration d) { agora = agora.plus(d); }
        @Override public ZoneId getZone() { return ZoneId.of("America/Sao_Paulo"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return agora; }
    }

    /** Configuração fixa, sem banco. */
    static class ConfigFalsa extends ConfiguracaoService {
        final String senha;
        ConfigFalsa(String senha) { super(null, null, "", "", "", 7, 7); this.senha = senha; }
        @Override public String senhaArquivo() { return senha; }
        @Override public boolean senhaArquivoIlegivel() { return false; }
        @Override public String emailDestino() { return "destino@exemplo.com"; }
        @Override public String emailRemetente() { return "remetente@exemplo.com"; }
        @Override public int retencaoDias() { return 7; }
        @Override public int intervaloDias() { return 7; }
    }

    private BackupService servico(String senha, boolean automatico) {
        BackupService s = new BackupService(planilha, email, execucoes, registros, alunos, turmas, transacao,
                new ConfigFalsa(senha), automatico);
        s.usarRelogio(relogio);
        return s;
    }

    private RegistroAtraso registro(Aluno aluno, LocalDate data, String hora, String tipo) {
        RegistroAtraso r = new RegistroAtraso();
        r.setAluno(aluno);
        r.setDataRegistro(data);
        r.setHorarioRegistro(LocalTime.parse(hora));
        r.setTipo(tipo);
        r.setOrigemRegistro("Manual");
        return registros.save(r);
    }

    @BeforeEach
    void preparar() {
        email = new EmailFalso();
        relogio = new Relogio();
        Turma turma = turmas.save(new Turma("Técnico", "Desenvolvimento de Sistemas", "3A"));
        ana = new Aluno("26100001", "Ana Souza", "52998224725", turma);
        ana.setCodigoCarteirinha("90000000002100822270");
        ana = alunos.save(ana);
        bruno = alunos.save(new Aluno("26100002", "Bruno Lima", "01234567890", turma));
        registro(ana, LocalDate.of(2026, 11, 20), "07:40", "Atraso");
        registro(bruno, LocalDate.of(2026, 12, 3), "11:15", "Saída Adiantada");
    }

    private Map<String, Object> importar(byte[] arquivo, String senha) throws Exception {
        return importacao.importar(new MockMultipartFile("file", "backup.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", arquivo), senha);
    }

    @Test
    void planilhaCriptografadaRestauraTudoEReimportarNaoDuplica() throws Exception {
        PlanilhaBackupService.Exportacao exp = planilha.exportar(SENHA);
        assertTrue(exp.criptografado());
        // Arquivo criptografado do Office (contêiner OLE2), não um .xlsx aberto
        assertEquals((byte) 0xD0, exp.arquivo()[0]);
        assertEquals((byte) 0xCF, exp.arquivo()[1]);

        // Apaga tudo e restaura do arquivo
        registros.deleteAllInBatch();
        alunos.deleteAllInBatch();
        turmas.deleteAllInBatch();

        Map<String, Object> resumo = importar(exp.arquivo(), SENHA);
        assertEquals(2, resumo.get("inseridos"));
        assertEquals(2, resumo.get("registrosInseridos"));
        assertTrue(((List<?>) resumo.get("erros")).isEmpty(), resumo.toString());
        Aluno anaRestaurada = alunos.findByCpf("52998224725").orElseThrow();
        assertEquals("90000000002100822270", anaRestaurada.getCodigoCarteirinha());
        assertEquals("01234567890", alunos.findByMatricula("26100002").orElseThrow().getCpf());
        assertTrue(registros.existsByAlunoIdAndDataRegistroAndHorarioRegistroAndTipo(
                anaRestaurada.getId(), LocalDate.of(2026, 11, 20), LocalTime.of(7, 40), "Atraso"));

        // De novo: nada muda
        Map<String, Object> repetida = importar(exp.arquivo(), SENHA);
        assertEquals(0, repetida.get("inseridos"));
        assertEquals(0, repetida.get("atualizados"));
        assertEquals(2, repetida.get("semAlteracao"));
        assertEquals(0, repetida.get("registrosInseridos"));
        assertEquals(2, repetida.get("registrosExistentes"));
        assertEquals(2, registros.count());
    }

    @Test
    void arquivoProtegidoExigeSenhaCorreta() throws Exception {
        byte[] arquivo = planilha.exportar(SENHA).arquivo();
        IllegalArgumentException semSenha = assertThrows(IllegalArgumentException.class, () -> importar(arquivo, null));
        assertTrue(semSenha.getMessage().contains("protegida por senha"));
        IllegalArgumentException errada = assertThrows(IllegalArgumentException.class, () -> importar(arquivo, "outra-senha"));
        assertEquals("Senha da planilha incorreta.", errada.getMessage());
    }

    @Test
    void semSenhaAPlanilhaSaiAbertaEtambemImporta() throws Exception {
        PlanilhaBackupService.Exportacao exp = planilha.exportar(null);
        assertFalse(exp.criptografado());
        assertEquals('P', exp.arquivo()[0]); // ZIP do .xlsx
        assertEquals(2, importar(exp.arquivo(), null).get("semAlteracao"));
    }

    @Test
    void backupManualEnviaEApagaSoOQueEntrouNoBackup() throws Exception {
        BackupService backup = servico(SENHA, false);
        BackupService.Resultado r = backup.gerar(BackupService.MANUAL);
        assertEquals("enviado", r.execucao().getEmail());
        assertEquals(1, email.anexos.size());
        assertArrayEquals(r.exportacao().arquivo(), email.anexos.get(0));

        // Registro feito depois do backup não pode ser perdido
        RegistroAtraso depois = registro(ana, LocalDate.of(2026, 12, 3), "13:00", "Atraso");

        BackupExecucao apagado = backup.apagar(r.execucao().getId(), "registros");
        assertEquals(2, apagado.getRegistrosApagados());
        assertEquals(List.of(depois.getId()), registros.findAll().stream().map(RegistroAtraso::getId).toList());
        assertEquals(2, alunos.count());

        BackupService.LimpezaRecusada repetir = assertThrows(BackupService.LimpezaRecusada.class,
                () -> backup.apagar(r.execucao().getId(), "registros"));
        assertTrue(repetir.getMessage().contains("já foram apagados"));
    }

    @Test
    void apagarTudoSoSeNadaMudouDepoisDoBackup() throws Exception {
        BackupService backup = servico(SENHA, false);
        BackupService.Resultado r = backup.gerar(BackupService.MANUAL);
        registro(bruno, LocalDate.of(2026, 12, 3), "14:00", "Atraso");
        assertThrows(BackupService.LimpezaRecusada.class, () -> backup.apagar(r.execucao().getId(), "tudo"));
        assertEquals(2, alunos.count());

        BackupService.Resultado novo = backup.gerar(BackupService.MANUAL);
        backup.apagar(novo.execucao().getId(), "tudo");
        assertEquals(0, alunos.count());
        assertEquals(0, registros.count());
        assertEquals(0, turmas.count());
    }

    @Test
    void naoApagaBackupAntigo() throws Exception {
        BackupService backup = servico(SENHA, false);
        BackupService.Resultado r = backup.gerar(BackupService.MANUAL);
        relogio.avancar(Duration.ofMinutes(31));
        assertThrows(BackupService.LimpezaRecusada.class, () -> backup.apagar(r.execucao().getId(), "registros"));
        assertEquals(2, registros.count());
    }

    @Test
    void semSenhaOuSemEmailNaoEnvia() throws Exception {
        BackupService.Resultado semSenha = servico("", false).gerar(BackupService.MANUAL);
        assertEquals("nao_configurado", semSenha.execucao().getEmail());
        assertTrue(semSenha.execucao().getEmailErro().contains("senha das planilhas"));
        assertFalse(semSenha.exportacao().criptografado());

        email.configurado = false;
        assertEquals("nao_configurado", servico(SENHA, false).gerar(BackupService.MANUAL).execucao().getEmail());
        assertTrue(email.anexos.isEmpty());
    }

    @Test
    void automaticoApagaSoRegistrosVencidosDepoisDoEnvio() throws Exception {
        BackupService backup = servico(SENHA, true);
        backup.verificarAutomatico();
        assertEquals(1, email.anexos.size());
        // 20/11 tem mais de 7 dias em 03/12; o de 03/12 fica
        List<RegistroAtraso> restantes = registros.findAll();
        assertEquals(1, restantes.size());
        assertEquals(LocalDate.of(2026, 12, 3), restantes.get(0).getDataRegistro());

        // Dentro da semana não roda de novo
        relogio.avancar(Duration.ofDays(3));
        backup.verificarAutomatico();
        assertEquals(1, email.anexos.size());

        // Passada a semana, roda
        relogio.avancar(Duration.ofDays(5));
        backup.verificarAutomatico();
        assertEquals(2, email.anexos.size());
    }

    @Test
    void automaticoComFalhaNoEmailNaoApagaNadaETentaNoDiaSeguinte() throws Exception {
        BackupService backup = servico(SENHA, true);
        email.falhar = true;
        backup.verificarAutomatico();
        assertEquals(2, registros.count());
        assertEquals("falhou", execucoes.findFirstByTipoOrderByGeradoEmDesc(BackupService.AUTOMATICO).orElseThrow().getEmail());

        email.falhar = false;
        relogio.avancar(Duration.ofHours(2));
        backup.verificarAutomatico();
        assertTrue(email.anexos.isEmpty(), "não deve tentar de novo antes de 24h");

        relogio.avancar(Duration.ofHours(23));
        backup.verificarAutomatico();
        assertEquals(1, email.anexos.size());
        assertEquals(1, registros.count());
    }

    @Test
    void automaticoDesligadoSemEmailOuSenha() throws Exception {
        servico("", true).verificarAutomatico();
        email.configurado = false;
        servico(SENHA, true).verificarAutomatico();
        assertTrue(email.anexos.isEmpty());
        assertEquals(2, registros.count());
        assertTrue(execucoes.findAll().isEmpty());
    }
}
