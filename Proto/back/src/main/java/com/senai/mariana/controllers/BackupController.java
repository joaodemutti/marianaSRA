package com.senai.mariana.controllers;

import com.senai.mariana.services.BackupService;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Backup da administração (protegido pelo login: não está na lista pública do filtro). */
@RestController
@RequestMapping("/api/backup")
public class BackupController {

    private static final MediaType XLSX =
            MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    private final BackupService backup;

    public BackupController(BackupService backup) {
        this.backup = backup;
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        return backup.status();
    }

    /**
     * Backup manual: devolve a planilha para download e já envia por e-mail
     * (se configurado). Os cabeçalhos X-Backup-* trazem o id (para apagar a
     * nuvem em seguida) e o resultado do e-mail.
     */
    @PostMapping
    public ResponseEntity<byte[]> fazerBackup() throws Exception {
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
