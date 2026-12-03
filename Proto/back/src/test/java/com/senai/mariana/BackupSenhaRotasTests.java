package com.senai.mariana;

import com.senai.mariana.auth.Totp;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.*;

/** Senha das planilhas: troca exige a senha mestra; o backup exige a senha das planilhas. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BackupSenhaRotasTests {

    private static final String MESTRA = "senha-de-teste-123"; // test/resources/application.properties

    @LocalServerPort
    private int porta;

    private final HttpClient http = HttpClient.newHttpClient();
    private final ObjectMapper json = new ObjectMapper();

    private HttpResponse<byte[]> post(String caminho, String corpo, String cookie, String ip) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + porta + caminho))
                .header("Content-Type", "application/json")
                .header("X-Forwarded-For", ip)
                .POST(HttpRequest.BodyPublishers.ofString(corpo));
        if (cookie != null) b.header("Cookie", cookie);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpResponse<String> put(String corpo, String cookie, String ip) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + porta + "/api/configuracoes"))
                .header("Content-Type", "application/json").header("Cookie", cookie).header("X-Forwarded-For", ip)
                .PUT(HttpRequest.BodyPublishers.ofString(corpo)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String caminho, String cookie) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + porta + caminho))
                .header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private String texto(HttpResponse<byte[]> r) {
        return new String(r.body(), java.nio.charset.StandardCharsets.UTF_8);
    }

    /** Cadastra um app próprio pela API e devolve o cookie de sessão. */
    private String entrar() throws Exception {
        HttpResponse<byte[]> inicio = post("/api/auth/autenticadores/iniciar",
                "{\"senha\":\"" + MESTRA + "\",\"nome\":\"Teste backup\"}", null, "198.51.100.1");
        assertEquals(200, inicio.statusCode(), texto(inicio));
        JsonNode c = json.readTree(inicio.body());
        String codigo = Totp.codigo(Totp.decodificarBase32(c.get("chave").asText()), Totp.passo(System.currentTimeMillis() / 1000));
        HttpResponse<byte[]> fim = post("/api/auth/autenticadores/confirmar",
                "{\"id\":\"" + c.get("id").asText() + "\",\"codigo\":\"" + codigo + "\"}", null, "198.51.100.1");
        assertEquals(200, fim.statusCode(), texto(fim));
        return fim.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
    }

    @Test
    void senhaDasPlanilhasProtegeOBackupESoMudaComASenhaMestra() throws Exception {
        String cookie = entrar();
        String ip = "198.51.100.2";

        // Trocar exige a senha mestra
        assertEquals(403, post("/api/configuracoes/senha-planilhas",
                "{\"senhaMestra\":\"errada-errada-1\",\"novaSenha\":\"senha-das-planilhas\"}", cookie, ip).statusCode());
        assertEquals(400, post("/api/configuracoes/senha-planilhas",
                "{\"senhaMestra\":\"" + MESTRA + "\",\"novaSenha\":\"curta\"}", cookie, ip).statusCode());
        assertEquals(200, post("/api/configuracoes/senha-planilhas",
                "{\"senhaMestra\":\"" + MESTRA + "\",\"novaSenha\":\"senha-das-planilhas\"}", cookie, ip).statusCode());

        // E-mail e prazos: salvar exige a senha mestra
        assertEquals(403, put("{\"emailDestino\":\"invasor@exemplo.com\"}", cookie, ip).statusCode());
        assertEquals(403, put("{\"senhaMestra\":\"errada-errada-1\",\"emailDestino\":\"invasor@exemplo.com\"}", cookie, ip).statusCode());
        HttpResponse<String> semMestra = get("/api/configuracoes", cookie);
        assertFalse(semMestra.body().contains("invasor@exemplo.com"), semMestra.body());
        HttpResponse<String> ok = put("{\"senhaMestra\":\"" + MESTRA + "\",\"emailDestino\":\"backups@exemplo.com\",\"retencaoDias\":\"10\"}", cookie, ip);
        assertEquals(200, ok.statusCode(), ok.body());
        assertTrue(ok.body().contains("backups@exemplo.com") && ok.body().contains("\"retencaoDias\":10"), ok.body());

        // O formulário geral não troca a senha das planilhas (o campo é ignorado)
        assertEquals(200, put("{\"senhaMestra\":\"" + MESTRA + "\",\"senhaArquivo\":\"tentativa-pelo-formulario\"}", cookie, ip).statusCode());
        assertEquals(403, post("/api/backup", "{\"senhaArquivo\":\"tentativa-pelo-formulario\"}", cookie, ip).statusCode());

        // Backup: senha errada recusada; certa gera o arquivo criptografado
        HttpResponse<byte[]> errada = post("/api/backup", "{\"senhaArquivo\":\"outra-senha\"}", cookie, ip);
        assertEquals(403, errada.statusCode());
        assertTrue(texto(errada).contains("Senha das planilhas incorreta"));
        assertEquals(403, post("/api/backup", "{}", cookie, ip).statusCode());

        HttpResponse<byte[]> certa = post("/api/backup", "{\"senhaArquivo\":\"senha-das-planilhas\"}", cookie, ip);
        assertEquals(200, certa.statusCode(), texto(certa));
        assertEquals((byte) 0xD0, certa.body()[0]); // arquivo criptografado do Office
        assertEquals("true", certa.headers().firstValue("X-Backup-Criptografado").orElse(""));

        // Sem login, nada disso funciona
        assertEquals(401, post("/api/backup", "{\"senhaArquivo\":\"senha-das-planilhas\"}", null, ip).statusCode());
        assertEquals(401, post("/api/configuracoes/senha-planilhas",
                "{\"senhaMestra\":\"" + MESTRA + "\",\"novaSenha\":\"outra-senha-x\"}", null, ip).statusCode());
    }

    @Test
    void errarASenhaDoBackupMuitasVezesBloqueia() throws Exception {
        String cookie = entrar();
        post("/api/configuracoes/senha-planilhas",
                "{\"senhaMestra\":\"" + MESTRA + "\",\"novaSenha\":\"senha-das-planilhas\"}", cookie, "198.51.100.3");
        String ip = "198.51.100.4";
        for (int i = 0; i < 5; i++) {
            assertEquals(403, post("/api/backup", "{\"senhaArquivo\":\"errada-" + i + "\"}", cookie, ip).statusCode());
        }
        assertEquals(429, post("/api/backup", "{\"senhaArquivo\":\"senha-das-planilhas\"}", cookie, ip).statusCode());
    }
}
