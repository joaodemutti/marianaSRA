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

    @PutMapping
    public ResponseEntity<Map<String, Object>> salvar(@RequestBody(required = false) Map<String, Object> dados,
                                                      HttpServletRequest req) {
        try {
            config.atualizar(dados);
            return ResponseEntity.ok(ler(req));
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
