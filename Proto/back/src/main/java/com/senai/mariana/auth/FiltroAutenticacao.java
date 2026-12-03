package com.senai.mariana.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

/**
 * Fecha tudo por padrão: só a tela de ponto (e o que ela usa) e o login são
 * públicos. O resto (relatório, importação e suas APIs) exige sessão.
 * Páginas sem sessão vão para o login; APIs respondem 401.
 */
@Component
public class FiltroAutenticacao extends OncePerRequestFilter {

    private static final Set<String> PUBLICOS = Set.of(
            // tela de ponto
            "/", "/index.html", "/style.css", "/config.js", "/app.js", "/leitor-ponto.js", "/ponto-ao-vivo.js",
            "/images.jpg",
            "/og-image.png", // prévia de compartilhamento (lida por robôs sem login)
            "/favicon.ico", "/favicon.png", "/apple-touch-icon.png",
            // login e cadastro de app autenticador (exige a senha mestra)
            "/login.html", "/login.js", "/cadastro-autenticador.html", "/cadastro-autenticador.js",
            // APIs da tela de ponto (devolvem só nome e token de uso único)
            "/api/carteirinha", "/api/carteirinha/cpf", "/api/carteirinha/vincular", "/api/carteirinha/vincular-manual", "/api/frequencia/ponto",
            // APIs de login
            "/api/auth/login", "/api/auth/logout", "/api/auth/sessao",
            "/api/auth/autenticadores/iniciar", "/api/auth/autenticadores/confirmar"
    );
    private static final List<String> PREFIXOS_PUBLICOS = List.of("/js/", "/vendor/");
    /**
     * Páginas que, em versões antigas, guardavam registros com nome e CPF no
     * localStorage. O cabeçalho Clear-Site-Data manda o navegador apagar o
     * armazenamento local do site (não mexe nos cookies), sem JavaScript.
     */
    private static final Set<String> LIMPAR_ARMAZENAMENTO = Set.of("/", "/index.html", "/relatorio.html");

    private final AutenticacaoService autenticacao;

    public FiltroAutenticacao(AutenticacaoService autenticacao) {
        this.autenticacao = autenticacao;
    }

    static boolean publico(String caminho) {
        return PUBLICOS.contains(caminho) || PREFIXOS_PUBLICOS.stream().anyMatch(caminho::startsWith);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse resp, FilterChain chain)
            throws ServletException, IOException {
        // Caminho já normalizado pelo Tomcat (sem "..", ";parametros" e com %xx decodificado).
        String caminho = req.getServletPath() + (req.getPathInfo() == null ? "" : req.getPathInfo());
        if (LIMPAR_ARMAZENAMENTO.contains(caminho)) {
            resp.setHeader("Clear-Site-Data", "\"storage\"");
        }

        if (publico(caminho)) {
            chain.doFilter(req, resp);
            return;
        }
        // Conteúdo protegido nunca vai para o cache do navegador: senão, depois de
        // sair, a página reabriria do cache sem passar por aqui.
        resp.setHeader("Cache-Control", "no-store");
        if (autenticacao.sessaoValida(ClienteHttp.cookie(req, AutenticacaoService.COOKIE_SESSAO))) {
            chain.doFilter(req, resp);
            return;
        }

        if (caminho.toLowerCase(java.util.Locale.ROOT).startsWith("/api/")) {
            resp.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            resp.setContentType("application/json;charset=UTF-8");
            resp.getWriter().write("{\"status\":\"nao_autenticado\",\"mensagem\":\"Faça login para continuar.\"}");
            return;
        }
        String destino = caminho + (req.getQueryString() == null ? "" : "?" + req.getQueryString());
        resp.sendRedirect("/login.html?voltar=" + URLEncoder.encode(destino, StandardCharsets.UTF_8));
    }
}
