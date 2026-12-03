package com.senai.mariana.auth;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.util.LinkedHashMap;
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
        AutenticacaoService.Resultado r = autenticacao.entrar(campo(dados, "codigo"), ClienteHttp.ip(req));
        return responder(r, req, "Código inválido.");
    }

    /** Passo 1 do cadastro: confere a senha mestra e devolve o QR Code e a chave para o app. */
    @PostMapping("/autenticadores/iniciar")
    public ResponseEntity<Map<String, Object>> iniciarCadastro(@RequestBody(required = false) Map<String, String> dados,
                                                               HttpServletRequest req) {
        AutenticacaoService.CadastroIniciado c = autenticacao.iniciarCadastro(campo(dados, "senha"), campo(dados, "nome"),
                ClienteHttp.ip(req));
        if (c.situacao() != AutenticacaoService.Situacao.OK) {
            return responder(new AutenticacaoService.Resultado(c.situacao(), c.esperarSegundos(), null), req,
                    "Senha mestra incorreta.");
        }
        Map<String, Object> corpo = new LinkedHashMap<>();
        corpo.put("status", "ok");
        corpo.put("id", c.id());
        corpo.put("chave", c.chave());
        corpo.put("otpauth", c.otpauth());
        corpo.put("qrSvg", QrCodeSvg.gerar(c.otpauth()));
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(corpo);
    }

    /** Passo 2 do cadastro: confirma com um código do app; já entra na administração. */
    @PostMapping("/autenticadores/confirmar")
    public ResponseEntity<Map<String, Object>> confirmarCadastro(@RequestBody(required = false) Map<String, String> dados,
                                                                 HttpServletRequest req) {
        AutenticacaoService.Resultado r = autenticacao.confirmarCadastro(campo(dados, "id"), campo(dados, "codigo"),
                ClienteHttp.ip(req));
        return responder(r, req, "Código inválido. Confira se o app mostra o código de \"Registro de Atrasos\".");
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
                "configurado", autenticacao.configurado(),
                "existeAutenticador", autenticacao.configurado() && autenticacao.existeAutenticador());
    }

    private ResponseEntity<Map<String, Object>> responder(AutenticacaoService.Resultado r, HttpServletRequest req,
                                                          String mensagemInvalido) {
        return switch (r.situacao()) {
            case OK -> ResponseEntity.ok()
                    .header(HttpHeaders.SET_COOKIE, cookie(r.cookie(), autenticacao.duracaoSessao(), req).toString())
                    .body(Map.of("status", "ok"));
            case INVALIDO -> ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("status", "invalido", "mensagem", mensagemInvalido));
            case SEM_AUTENTICADOR -> ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("status", "sem_autenticador", "mensagem",
                            "Nenhum app autenticador cadastrado. Cadastre um para entrar."));
            case CADASTRO_EXPIRADO -> ResponseEntity.status(HttpStatus.GONE)
                    .body(Map.of("status", "cadastro_expirado", "mensagem",
                            "O cadastro expirou. Comece de novo."));
            case BLOQUEADO -> ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .header(HttpHeaders.RETRY_AFTER, String.valueOf(r.esperarSegundos()))
                    .body(Map.of("status", "bloqueado", "mensagem",
                            "Muitas tentativas. Tente novamente em " + minutos(r.esperarSegundos()) + "."));
            case NAO_CONFIGURADO -> ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("status", "nao_configurado", "mensagem",
                            "Senha mestra não configurada no servidor (AUTH_SENHA)."));
        };
    }

    private static String campo(Map<String, String> dados, String nome) {
        return dados == null ? null : dados.get(nome);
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
