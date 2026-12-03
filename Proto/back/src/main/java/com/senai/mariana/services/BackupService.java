package com.senai.mariana.services;

import com.senai.mariana.models.BackupExecucao;
import com.senai.mariana.repositories.AlunoRepository;
import com.senai.mariana.repositories.BackupExecucaoRepository;
import com.senai.mariana.repositories.RegistroAtrasoRepository;
import com.senai.mariana.repositories.TurmaRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Backup orientado a planilha: a nuvem guarda os dados só de passagem.
 *
 * - Manual (botão na administração): gera a planilha, baixa no navegador,
 *   envia por e-mail (se configurado) e oferece apagar da nuvem o que entrou
 *   no backup.
 * - Automático (semanal): gera, envia por e-mail e, só se o e-mail foi aceito,
 *   apaga os registros de ponto mais antigos que a retenção. Sem e-mail
 *   configurado nada é apagado automaticamente.
 *
 * A planilha vai criptografada com BACKUP_SENHA_ARQUIVO; sem essa senha o
 * e-mail não é enviado (CPFs não saem em anexo aberto).
 */
@Service
public class BackupService {

    public static final String MANUAL = "Manual";
    public static final String AUTOMATICO = "Automático";
    /** Prazo para escolher apagar a nuvem depois de um backup manual. */
    static final Duration PRAZO_PARA_APAGAR = Duration.ofMinutes(30);
    /** Depois de uma falha, o automático espera isso antes de tentar de novo. */
    static final Duration ESPERA_APOS_FALHA = Duration.ofHours(24);

    private static final Logger log = LoggerFactory.getLogger(BackupService.class);
    private static final DateTimeFormatter DATA_BR = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    /** Resultado de um backup: a execução registrada e o arquivo gerado. */
    public record Resultado(BackupExecucao execucao, PlanilhaBackupService.Exportacao exportacao) {
    }

    /** Pedido de limpeza recusado, com a mensagem para a tela. */
    public static class LimpezaRecusada extends RuntimeException {
        public LimpezaRecusada(String mensagem) {
            super(mensagem);
        }
    }

    private final PlanilhaBackupService planilha;
    private final EmailService email;
    private final BackupExecucaoRepository execucoes;
    private final RegistroAtrasoRepository registros;
    private final AlunoRepository alunos;
    private final TurmaRepository turmas;
    private final TransactionTemplate transacao;
    private final String senhaArquivo;
    private final int retencaoDias;
    private final int intervaloDias;
    private final boolean automaticoHabilitado;
    private Clock clock = Clock.system(PlanilhaBackupService.FUSO);

    public BackupService(PlanilhaBackupService planilha, EmailService email, BackupExecucaoRepository execucoes,
                         RegistroAtrasoRepository registros, AlunoRepository alunos, TurmaRepository turmas,
                         TransactionTemplate transacao,
                         @Value("${backup.senha-arquivo:}") String senhaArquivo,
                         @Value("${backup.retencao-dias:7}") int retencaoDias,
                         @Value("${backup.intervalo-dias:7}") int intervaloDias,
                         @Value("${backup.automatico.habilitado:true}") boolean automaticoHabilitado) {
        this.planilha = planilha;
        this.email = email;
        this.execucoes = execucoes;
        this.registros = registros;
        this.alunos = alunos;
        this.turmas = turmas;
        this.transacao = transacao;
        this.senhaArquivo = senhaArquivo == null ? "" : senhaArquivo;
        this.retencaoDias = Math.max(1, retencaoDias);
        this.intervaloDias = Math.max(1, intervaloDias);
        this.automaticoHabilitado = automaticoHabilitado;
    }

    /** Só para testes: controla o relógio. */
    public void usarRelogio(Clock clock) {
        this.clock = clock;
    }

    public boolean senhaConfigurada() {
        return senhaArquivo.length() >= 8;
    }

    public boolean emailPronto() {
        return email.configurado() && senhaConfigurada();
    }

    /** Gera a planilha, registra a execução e envia por e-mail se estiver tudo configurado. */
    public synchronized Resultado gerar(String tipo) throws IOException {
        PlanilhaBackupService.Exportacao exp = planilha.exportar(senhaConfigurada() ? senhaArquivo : null);

        BackupExecucao exec = new BackupExecucao();
        exec.setTipo(tipo);
        exec.setGeradoEm(clock.instant());
        exec.setAlunos(exp.alunos());
        exec.setRegistros(exp.registros());
        exec.setMaxRegistroId(exp.maxRegistroId());
        exec.setMaxAlunoId(exp.maxAlunoId());

        if (!email.configurado()) {
            exec.setEmail("nao_configurado");
        } else if (!senhaConfigurada()) {
            exec.setEmail("nao_configurado");
            exec.setEmailErro("Defina BACKUP_SENHA_ARQUIVO (8+ caracteres): a planilha só vai por e-mail criptografada.");
        } else {
            EmailService.Envio envio = email.enviar(assunto(tipo, exp), corpoEmail(tipo, exp), exp.nomeArquivo(), exp.arquivo());
            exec.setEmail(envio.enviado() ? "enviado" : "falhou");
            exec.setEmailErro(envio.erro());
        }
        return new Resultado(execucoes.save(exec), exp);
    }

    /**
     * Apaga da nuvem o que entrou num backup manual recente.
     * "registros": os registros de ponto do backup. "tudo": alunos, turmas,
     * carteirinhas e registros — só se nada mudou depois do backup.
     */
    public synchronized BackupExecucao apagar(long execucaoId, String escopo) {
        BackupExecucao exec = execucoes.findById(execucaoId)
                .orElseThrow(() -> new LimpezaRecusada("Backup não encontrado."));
        if (!MANUAL.equals(exec.getTipo())) throw new LimpezaRecusada("Só backups manuais podem ser apagados por aqui.");
        if (!"nada".equals(exec.getApagado())) throw new LimpezaRecusada("Os dados deste backup já foram apagados.");
        if (exec.getGeradoEm().plus(PRAZO_PARA_APAGAR).isBefore(clock.instant())) {
            throw new LimpezaRecusada("Este backup tem mais de 30 minutos. Faça um novo backup antes de apagar.");
        }

        return transacao.execute(status -> {
            if ("registros".equals(escopo)) {
                int apagados = exec.getMaxRegistroId() == null ? 0 : registros.apagarDoBackup(exec.getMaxRegistroId());
                exec.setApagado("registros");
                exec.setRegistrosApagados(apagados);
            } else if ("tudo".equals(escopo)) {
                boolean mudou = !java.util.Objects.equals(registros.findMaxId(), exec.getMaxRegistroId())
                        || registros.count() != exec.getRegistros()
                        || !java.util.Objects.equals(alunos.findMaxId(), exec.getMaxAlunoId())
                        || alunos.count() != exec.getAlunos();
                if (mudou) {
                    throw new LimpezaRecusada("Houve alterações depois do backup (novos registros ou alunos). "
                            + "Faça um novo backup antes de apagar tudo.");
                }
                int apagados = (int) registros.count();
                registros.deleteAllInBatch();
                alunos.deleteAllInBatch();
                turmas.deleteAllInBatch();
                exec.setApagado("tudo");
                exec.setRegistrosApagados(apagados);
            } else {
                throw new LimpezaRecusada("Escolha o que apagar: registros ou tudo.");
            }
            return execucoes.save(exec);
        });
    }

    /**
     * Backup automático. Roda de hora em hora enquanto a aplicação está no ar
     * (e logo depois de ela acordar), mas só faz o backup quando o último
     * enviado tem mais de {@code intervaloDias}. O Render gratuito dorme sem
     * acessos; o workflow do GitHub "acordar-render" garante que ela acorde.
     */
    @Scheduled(initialDelayString = "${backup.automatico.atraso-inicial-ms:120000}", fixedDelayString = "PT1H")
    public void verificarAutomatico() {
        if (!automaticoHabilitado || !emailPronto()) return;
        Instant agora = clock.instant();
        Optional<BackupExecucao> ultimoEnviado = execucoes.findFirstByTipoAndEmailOrderByGeradoEmDesc(AUTOMATICO, "enviado");
        if (ultimoEnviado.isPresent() && ultimoEnviado.get().getGeradoEm().plus(Duration.ofDays(intervaloDias)).isAfter(agora)) {
            return;
        }
        Optional<BackupExecucao> ultimaTentativa = execucoes.findFirstByTipoOrderByGeradoEmDesc(AUTOMATICO);
        if (ultimaTentativa.isPresent() && !"enviado".equals(ultimaTentativa.get().getEmail())
                && ultimaTentativa.get().getGeradoEm().plus(ESPERA_APOS_FALHA).isAfter(agora)) {
            return;
        }
        try {
            executarAutomatico();
        } catch (Exception e) {
            log.warn("Backup automático falhou", e);
        }
    }

    /** Gera, envia e, se o e-mail foi aceito, apaga os registros vencidos que entraram no backup. */
    public synchronized BackupExecucao executarAutomatico() throws IOException {
        Resultado r = gerar(AUTOMATICO);
        BackupExecucao exec = r.execucao();
        if ("enviado".equals(exec.getEmail()) && exec.getMaxRegistroId() != null) {
            LocalDate limite = LocalDate.now(clock).minusDays(retencaoDias);
            Integer apagados = transacao.execute(s -> registros.apagarDoBackupAntesDe(exec.getMaxRegistroId(), limite));
            if (apagados != null && apagados > 0) {
                exec.setApagado("registros");
                exec.setRegistrosApagados(apagados);
                execucoes.save(exec);
            }
            log.info("Backup automático enviado; {} registros com mais de {} dias apagados.", apagados, retencaoDias);
        } else {
            log.warn("Backup automático sem envio ({}): nada foi apagado. {}", exec.getEmail(),
                    exec.getEmailErro() == null ? "" : exec.getEmailErro());
        }
        return exec;
    }

    public Map<String, Object> status() {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("emailConfigurado", email.configurado());
        s.put("emailDestino", email.destinoMascarado());
        s.put("senhaArquivoConfigurada", senhaConfigurada());
        s.put("automaticoAtivo", automaticoHabilitado && emailPronto());
        s.put("retencaoDias", retencaoDias);
        s.put("intervaloDias", intervaloDias);
        s.put("alunos", alunos.count());
        s.put("registros", registros.count());
        LocalDate maisAntigo = registros.findMinData();
        s.put("registroMaisAntigo", maisAntigo == null ? null : maisAntigo.format(DATA_BR));
        s.put("historico", execucoes.findTop10ByOrderByGeradoEmDesc().stream().map(BackupService::resumo).toList());
        return s;
    }

    public static Map<String, Object> resumo(BackupExecucao e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", e.getId());
        m.put("tipo", e.getTipo());
        m.put("geradoEm", e.getGeradoEm().atZone(PlanilhaBackupService.FUSO).format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")));
        m.put("alunos", e.getAlunos());
        m.put("registros", e.getRegistros());
        m.put("email", e.getEmail());
        m.put("emailErro", e.getEmailErro());
        m.put("apagado", e.getApagado());
        m.put("registrosApagados", e.getRegistrosApagados());
        return m;
    }

    private static String assunto(String tipo, PlanilhaBackupService.Exportacao exp) {
        return "Backup " + tipo.toLowerCase() + " - Registro de Atrasos - " + exp.nomeArquivo().replace(".xlsx", "");
    }

    private String corpoEmail(String tipo, PlanilhaBackupService.Exportacao exp) {
        return "<p>Backup " + tipo.toLowerCase() + " do Registro de Atrasos.</p>"
                + "<ul><li>Alunos: " + exp.alunos() + "</li><li>Registros de ponto: " + exp.registros() + "</li></ul>"
                + "<p>A planilha em anexo está protegida pela senha configurada em <b>BACKUP_SENHA_ARQUIVO</b>. "
                + "Para restaurar, importe o arquivo na tela \"Importar Alunos\" (importar de novo não duplica nada).</p>"
                + (AUTOMATICO.equals(tipo)
                    ? "<p>Registros com mais de " + retencaoDias + " dias que estão neste backup serão apagados da nuvem.</p>"
                    : "");
    }
}
