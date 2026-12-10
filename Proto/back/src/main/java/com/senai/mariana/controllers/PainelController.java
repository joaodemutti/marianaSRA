package com.senai.mariana.controllers;

import com.senai.mariana.services.ImportacaoPlanilhaService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Painel da administração (rota protegida: exige sessão, como todo /api/ que
 * não é da tela de ponto). Os indicadores são calculados na própria página a
 * partir de /api/frequencia/registrar e /api/alunos; aqui fica só a leitura de
 * planilhas de backup para analisar períodos que já saíram da nuvem.
 */
@RestController
@RequestMapping("/api/painel")
public class PainelController {

    private final ImportacaoPlanilhaService planilhas;

    public PainelController(ImportacaoPlanilhaService planilhas) {
        this.planilhas = planilhas;
    }

    /** Lê uma planilha de backup e devolve alunos (sem CPF) e registros; nada é gravado. */
    @PostMapping("/planilha")
    public ResponseEntity<Map<String, Object>> lerPlanilha(@RequestParam(value = "file", required = false) MultipartFile arquivo,
                                                           @RequestParam(value = "senha", required = false) String senha) {
        try {
            return ResponseEntity.ok(planilhas.lerParaAnalise(arquivo, senha));
        } catch (IllegalArgumentException e) {
            return erro(e.getMessage());
        } catch (IOException | RuntimeException e) {
            return erro("Não foi possível ler a planilha. Confira se é um arquivo de backup do sistema.");
        }
    }

    private static ResponseEntity<Map<String, Object>> erro(String mensagem) {
        Map<String, Object> corpo = new LinkedHashMap<>();
        corpo.put("status", "erro");
        corpo.put("mensagem", mensagem);
        return ResponseEntity.badRequest().body(corpo);
    }
}
