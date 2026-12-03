package com.senai.mariana.controllers;

import com.senai.mariana.auth.AutenticacaoService;
import com.senai.mariana.auth.ClienteHttp;
import com.senai.mariana.services.ConfiguracaoService;
import com.senai.mariana.services.EmailService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/** Configurações da administração (protegido pelo login). */
@RestController
@RequestMapping("/api/configuracoes")
public class ConfiguracaoController {

    private final ConfiguracaoService config;
    private final EmailService email;
    private final AutenticacaoService autenticacao;

    public ConfiguracaoController(ConfiguracaoService config, EmailService email, AutenticacaoService autenticacao) {
        this.config = config;
        this.email = email;
        this.autenticacao = autenticacao;
    }

    @GetMapping
    public Map<String, Object> ler(HttpServletRequest req) {
        Map<String, Object> m = new LinkedHashMap<>(config.paraTela());
        m.put("chaveApiEmail", email.chaveApiConfigurada());
        m.put("provedorEmail", email.provedor());
        m.put("autenticadores", autenticacao.listar());
        m.put("autenticadorAtual", autenticacao.sessao(ClienteHttp.cookie(req, AutenticacaoService.COOKIE_SESSAO)).orElse(null));
        return m;
    }

    /** Salva e-mail de destino e prazos do backup: exige a senha mestra (quem muda o destino recebe os backups). */
    @PutMapping
    public ResponseEntity<Map<String, Object>> salvar(@RequestBody(required = false) Map<String, Object> dados,
                                                      HttpServletRequest req) {
        Object mestra = dados == null ? null : dados.get("senhaMestra");
        ResponseEntity<Map<String, Object>> recusa = recusaSenhaMestra(mestra instanceof String m ? m : null, req);
        if (recusa != null) return recusa;
        try {
            config.atualizar(dados);
            return ResponseEntity.ok(ler(req));
        } catch (ConfiguracaoService.ConfiguracaoInvalida e) {
            return ResponseEntity.badRequest().body(Map.of("status", "invalido", "mensagem", e.getMessage()));
        }
    }

    /** null se a senha mestra conferiu; senão, a resposta de recusa. */
    private ResponseEntity<Map<String, Object>> recusaSenhaMestra(String senhaMestra, HttpServletRequest req) {
        return switch (autenticacao.conferirSenhaMestra(senhaMestra, ClienteHttp.ip(req))) {
            case OK -> null;
            case BLOQUEADO -> ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("status", "bloqueado", "mensagem", "Muitas tentativas erradas. Tente mais tarde."));
            case NAO_CONFIGURADO -> ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("status", "nao_configurado", "mensagem", "Senha mestra não configurada no servidor."));
            // 403 e não 401: a pessoa está logada, só errou a senha (401 manda a tela para o login).
            default -> ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("status", "invalido", "mensagem", "Senha mestra incorreta."));
        };
    }

    /** Troca a senha das planilhas de backup: exige a senha mestra. */
    @PostMapping("/senha-planilhas")
    public ResponseEntity<Map<String, Object>> trocarSenhaPlanilhas(@RequestBody(required = false) Map<String, String> dados,
                                                                    HttpServletRequest req) {
        String mestra = dados == null ? null : dados.get("senhaMestra");
        String nova = dados == null ? null : dados.get("novaSenha");
        ResponseEntity<Map<String, Object>> recusa = recusaSenhaMestra(mestra, req);
        if (recusa != null) return recusa;
        try {
            config.trocarSenhaArquivo(nova);
            return ResponseEntity.ok(Map.of("status", "ok", "mensagem", "Senha das planilhas trocada."));
        } catch (ConfiguracaoService.ConfiguracaoInvalida e) {
            return ResponseEntity.badRequest().body(Map.of("status", "invalido", "mensagem", e.getMessage()));
        }
    }

    /** Remove um app autenticador (corta o acesso de quem o usa, inclusive sessões abertas). */
    @DeleteMapping("/autenticadores/{id}")
    public ResponseEntity<Map<String, Object>> removerAutenticador(@PathVariable int id) {
        return autenticacao.remover(id)
                ? ResponseEntity.ok(Map.of("status", "removido"))
                : ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("status", "nao_encontrado"));
    }
}
