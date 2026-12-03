package com.senai.mariana.auth;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AutenticacaoService autenticacao;

    public AuthController(AutenticacaoService autenticacao) {
        this.autenticacao = autenticacao;
    }

    @PostMapping("/login")
    public ResponseEntity<Map<String, Object>> entrar(@RequestBody(required = false) Map<String, String> dados,
                                                      HttpServletRequest req) {
        String senha = dados == null ? null : dados.get("senha");
        String codigo = dados == null ? null : dados.get("codigo");
        AutenticacaoService.Resultado r = autenticacao.entrar(senha, codigo, ClienteHttp.ip(req));

        return switch (r.situacao()) {
            case OK -> ResponseEntity.ok()
                    .header(HttpHeaders.SET_COOKIE, cookie(r.cookie(), autenticacao.duracaoSessao(), req).toString())
                    .body(Map.of("status", "ok"));
            case INVALIDO -> ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("status", "invalido", "mensagem", "Senha ou código inválido."));
            case BLOQUEADO -> ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .header(HttpHeaders.RETRY_AFTER, String.valueOf(r.esperarSegundos()))
                    .body(Map.of("status", "bloqueado", "mensagem",
                            "Muitas tentativas. Tente novamente em " + minutos(r.esperarSegundos()) + "."));
            case NAO_CONFIGURADO -> ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("status", "nao_configurado", "mensagem",
                            "Login não configurado no servidor (AUTH_SENHA e AUTH_TOTP_SECRET)."));
        };
    }

    @PostMapping("/logout")
    public ResponseEntity<Map<String, Object>> sair(HttpServletRequest req) {
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO, req).toString())
                .body(Map.of("status", "ok"));
    }

    @GetMapping("/sessao")
    public Map<String, Object> sessao(HttpServletRequest req) {
        return Map.of(
                "autenticado", autenticacao.sessaoValida(ClienteHttp.cookie(req, AutenticacaoService.COOKIE_SESSAO)),
                "configurado", autenticacao.configurado());
    }

    private static ResponseCookie cookie(String valor, Duration duracao, HttpServletRequest req) {
        return ResponseCookie.from(AutenticacaoService.COOKIE_SESSAO, valor)
                .httpOnly(true)
                .secure(ClienteHttp.https(req))
                .sameSite("Strict")
                .path("/")
                .maxAge(duracao)
                .build();
    }

    private static String minutos(long segundos) {
        long m = Math.max(1, (segundos + 59) / 60);
        return m == 1 ? "1 minuto" : m + " minutos";
    }
}
