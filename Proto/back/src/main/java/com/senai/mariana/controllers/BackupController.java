package com.senai.mariana.controllers;

import com.senai.mariana.auth.ClienteHttp;
import com.senai.mariana.auth.LimiteTentativas;
import com.senai.mariana.services.BackupService;
import com.senai.mariana.services.ConfiguracaoService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;

/** Backup da administração (protegido pelo login: não está na lista pública do filtro). */
@RestController
@RequestMapping("/api/backup")
public class BackupController {

    private static final MediaType XLSX =
            MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    private final BackupService backup;
    private final ConfiguracaoService config;
    private final LimiteTentativas errosDeSenha = new LimiteTentativas(5, Duration.ofMinutes(15), Clock.systemUTC());

    public BackupController(BackupService backup, ConfiguracaoService config) {
        this.backup = backup;
        this.config = config;
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        return backup.status();
    }

    /**
     * Backup manual: exige a senha das planilhas (a mesma que protege o
     * arquivo). Devolve a planilha para download e já envia por e-mail (se
     * configurado). Os cabeçalhos X-Backup-* trazem o id (para apagar a nuvem
     * em seguida) e o resultado do e-mail.
     */
    @PostMapping
    public ResponseEntity<?> fazerBackup(@RequestBody(required = false) Map<String, String> dados,
                                         HttpServletRequest req) throws Exception {
        if (!config.senhaArquivoConfigurada()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("status", "sem_senha", "mensagem",
                    "Defina a senha das planilhas em Configurações antes de fazer backup."));
        }
        String ip = ClienteHttp.ip(req);
        if (errosDeSenha.segundosBloqueado(ip) > 0) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of("status", "bloqueado", "mensagem",
                    "Muitas tentativas com a senha errada. Tente de novo em alguns minutos."));
        }
        if (!config.senhaArquivoConfere(dados == null ? null : dados.get("senhaArquivo"))) {
            errosDeSenha.registrarFalha(ip);
            // 403 e não 401: a pessoa está logada, só errou a senha (401 manda a tela para o login).
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("status", "senha_incorreta", "mensagem",
                    "Senha das planilhas incorreta."));
        }
        errosDeSenha.zerar(ip);
        BackupService.Resultado r = backup.gerar(BackupService.MANUAL);
        return ResponseEntity.ok()
                .contentType(XLSX)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(r.exportacao().nomeArquivo()).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("X-Backup-Id", String.valueOf(r.execucao().getId()))
                .header("X-Backup-Email", r.execucao().getEmail())
                .header("X-Backup-Email-Erro", r.execucao().getEmailErro() == null ? ""
                        : URLEncoder.encode(r.execucao().getEmailErro(), StandardCharsets.UTF_8))
                .header("X-Backup-Criptografado", String.valueOf(r.exportacao().criptografado()))
                .header("X-Backup-Alunos", String.valueOf(r.exportacao().alunos()))
                .header("X-Backup-Registros", String.valueOf(r.exportacao().registros()))
                .body(r.exportacao().arquivo());
    }

    /** Apaga da nuvem o que entrou no backup manual {id}: escopo "registros" ou "tudo". */
    @PostMapping("/{id}/apagar")
    public ResponseEntity<Map<String, Object>> apagar(@PathVariable long id,
                                                      @RequestBody(required = false) Map<String, String> dados) {
        try {
            String escopo = dados == null ? null : dados.get("escopo");
            return ResponseEntity.ok(BackupService.resumo(backup.apagar(id, escopo)));
        } catch (BackupService.LimpezaRecusada e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("status", "recusado", "mensagem", e.getMessage()));
        }
    }
}
