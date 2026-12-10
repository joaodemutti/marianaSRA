package com.senai.mariana;

import com.senai.mariana.auth.Totp;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Rotas protegidas contra um servidor real (inclui a normalização de caminhos do Tomcat). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ProtecaoRotasTests {

    @LocalServerPort
    private int porta;

    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    private HttpResponse<String> get(String caminho, String cookie) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + porta + caminho)).GET();
        if (cookie != null) b.header("Cookie", cookie);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String caminho, String json, String cookie) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + porta + caminho))
                .header("Content-Type", "application/json")
                .header("X-Forwarded-For", "203.0.113.7")
                .POST(HttpRequest.BodyPublishers.ofString(json));
        if (cookie != null) b.header("Cookie", cookie);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void administracaoFechadaETelaDePontoAberta() throws Exception {
        // Públicos
        for (String caminho : List.of("/", "/index.html", "/?modo=ao-vivo", "/ponto-ao-vivo.js", "/login.html", "/cadastro-autenticador.html", "/app.js", "/style.css",
                "/js/leitor-codigo-barras.js", "/vendor/barcode-detector-3.2.5/ponyfill.js")) {
            assertEquals(200, get(caminho, null).statusCode(), caminho);
        }
        assertEquals(200, get("/og-image.png", null).statusCode());
        for (String icone : List.of("/favicon.ico", "/favicon.png", "/apple-touch-icon.png")) {
            assertEquals(200, get(icone, null).statusCode(), icone);
        }
        // Páginas que antes guardavam dados no navegador mandam apagar o armazenamento local
        assertEquals("\"storage\"", get("/", null).headers().firstValue("Clear-Site-Data").orElse(""));
        assertTrue(get("/login.html", null).headers().firstValue("Clear-Site-Data").isEmpty());
        assertTrue(get("/index.html", null).body().contains("property=\"og:image\" content=\"https://mariana-sra.onrender.com/og-image.png\""));
        assertEquals(404, get("/api/carteirinha?codigo=nao-existe", null).statusCode());
        assertEquals(401, post("/api/frequencia/ponto", "{\"token\":\"x\"}", null).statusCode());

        // APIs da administração: 401 sem sessão
        for (String caminho : List.of("/api/alunos", "/api/turmas", "/api/frequencia/registrar",
                "/api/alunos;x=y", "/api//alunos", "/js/../api/alunos", "/api/alunos/", "/API/alunos")) {
            int status = get(caminho, null).statusCode();
            assertTrue(status == 401 || status == 400, caminho + " -> " + status);
        }
        assertEquals(401, post("/api/importacao/alunos", "{}", null).statusCode());
        assertEquals(401, post("/api/alunos/1/carteirinha/desvincular", "{}", null).statusCode());
        assertEquals(401, get("/api/configuracoes", null).statusCode());
        assertEquals(401, get("/api/backup/status", null).statusCode());
        assertEquals(302, get("/configuracoes.html", null).statusCode());
        // Cadastro de autenticador é público, mas exige a senha mestra
        assertEquals(401, post("/api/auth/autenticadores/iniciar", "{\"senha\":\"errada-errada\",\"nome\":\"x\"}", null).statusCode());

        // Páginas da administração: redireciona para o login guardando o destino
        HttpResponse<String> relatorio = get("/relatorio.html", null);
        assertEquals(302, relatorio.statusCode());
        assertTrue(relatorio.headers().firstValue("Location").orElse("").endsWith("/login.html?voltar=%2Frelatorio.html"));
        assertEquals(302, get("/importacao.html", null).statusCode());
        assertEquals(302, get("/relatorio.js", null).statusCode());
        // Painel: página, scripts e a leitura de planilhas só com sessão
        HttpResponse<String> painel = get("/painel.html", null);
        assertEquals(302, painel.statusCode());
        assertTrue(painel.headers().firstValue("Location").orElse("").endsWith("/login.html?voltar=%2Fpainel.html"));
        assertEquals(302, get("/painel.js", null).statusCode());
        assertEquals(302, get("/painel-graficos.js", null).statusCode());
        assertEquals(401, post("/api/painel/planilha", "{}", null).statusCode());

        // Login errado não abre
        assertEquals(401, post("/api/auth/login", "{\"senha\":\"errada-errada\",\"codigo\":\"123456\"}", null).statusCode());

        // Login certo abre a administração
        String codigo = Totp.codigo(Totp.decodificarBase32("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"),
                Totp.passo(System.currentTimeMillis() / 1000));
        HttpResponse<String> login = post("/api/auth/login",
                "{\"senha\":\"senha-de-teste-123\",\"codigo\":\"" + codigo + "\"}", null);
        assertEquals(200, login.statusCode(), login.body());
        String setCookie = login.headers().firstValue("Set-Cookie").orElseThrow();
        assertTrue(setCookie.contains("HttpOnly") && setCookie.contains("SameSite=Strict"), setCookie);
        String cookie = setCookie.split(";", 2)[0];

        assertEquals(200, get("/api/alunos", cookie).statusCode());
        HttpResponse<String> configuracoes = get("/api/configuracoes", cookie);
        assertEquals(200, configuracoes.statusCode());
        assertTrue(configuracoes.body().contains("Chave do Render (AUTH_TOTP_SECRET)"), configuracoes.body());
        HttpResponse<String> relatorioLogado = get("/relatorio.html", cookie);
        assertEquals(200, relatorioLogado.statusCode());
        assertEquals("no-store", relatorioLogado.headers().firstValue("Cache-Control").orElse(""));
        HttpResponse<String> painelLogado = get("/painel.html", cookie);
        assertEquals(200, painelLogado.statusCode());
        assertEquals("no-store", painelLogado.headers().firstValue("Cache-Control").orElse(""));
        assertTrue(painelLogado.body().contains("painel-graficos.js"));
        assertTrue(get("/api/auth/sessao", cookie).body().contains("\"autenticado\":true"));

        // Cookie adulterado não serve
        assertEquals(401, get("/api/alunos", cookie + "x").statusCode());

        // Sair apaga o cookie
        HttpResponse<String> sair = post("/api/auth/logout", "{}", cookie);
        assertTrue(sair.headers().firstValue("Set-Cookie").orElse("").contains("Max-Age=0"));
    }
}
