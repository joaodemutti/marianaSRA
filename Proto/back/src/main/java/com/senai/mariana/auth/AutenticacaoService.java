package com.senai.mariana.auth;

import com.senai.mariana.models.Autenticador;
import com.senai.mariana.models.FalhaLogin;
import com.senai.mariana.repositories.AutenticadorRepository;
import com.senai.mariana.repositories.FalhaLoginRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Login da administração: só o código de um app autenticador cadastrado.
 * A senha mestra serve apenas para cadastrar apps.
 *
 * Contra quem tenta adivinhar o código, os erros ficam gravados no banco
 * (valem mesmo depois de o Render reiniciar) e bloqueiam o login por um
 * tempo: 5 por IP em 15 min, 10 no total por hora, 30 no total por dia.
 *
 * Cadastro de autenticador (sem insert manual): quem tem a senha mestra abre a
 * tela de cadastro, lê o QR Code no app e confirma com um código. Cada pessoa
 * tem o seu; removê-lo na tela de Configurações corta o acesso (inclusive as
 * sessões abertas com ele).
 *
 * A sessão é um cookie assinado com chave derivada da senha mestra e carrega o
 * autenticador usado: sobrevive aos reinícios do Render gratuito.
 */
@Service
public class AutenticacaoService {

    public static final String COOKIE_SESSAO = "mariana_sessao";
    static final Duration VALIDADE_CADASTRO = Duration.ofMinutes(10);
    static final String EMISSOR = "Registro de Atrasos";
    static final int MAX_FALHAS_IP = 5;
    static final Duration JANELA_IP = Duration.ofMinutes(15);
    static final int MAX_FALHAS_HORA = 10;
    static final int MAX_FALHAS_DIA = 30;

    private static final Logger log = LoggerFactory.getLogger(AutenticacaoService.class);
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64_DEC = Base64.getUrlDecoder();

    public enum Situacao { OK, INVALIDO, BLOQUEADO, NAO_CONFIGURADO, SEM_AUTENTICADOR, CADASTRO_EXPIRADO }

    /** Resultado do login ou da confirmação do cadastro; {@code cookie} só quando OK. */
    public record Resultado(Situacao situacao, long esperarSegundos, String cookie) {
    }

    /** Cadastro iniciado: o QR/chave a mostrar e o id para confirmar. */
    public record CadastroIniciado(Situacao situacao, long esperarSegundos, String id, String chave, String otpauth) {
    }

    private record Pendente(String nome, byte[] segredo, Instant expira) {
    }

    private final SenhaMestra senhaMestra;
    private final AutenticadorRepository autenticadores;
    private final FalhaLoginRepository falhas;
    private final Duration duracaoSessao;
    private final Clock clock;
    private final String chaveLegada;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Pendente> pendentes = new HashMap<>();

    @Autowired
    public AutenticacaoService(SenhaMestra senhaMestra, AutenticadorRepository autenticadores,
                               FalhaLoginRepository falhas,
                               @Value("${auth.sessao-dias:7}") int diasSessao,
                               @Value("${auth.totp-secret:}") String chaveLegada) {
        this(senhaMestra, autenticadores, falhas, Duration.ofDays(diasSessao), Clock.systemUTC(), chaveLegada);
    }

    public AutenticacaoService(SenhaMestra senhaMestra, AutenticadorRepository autenticadores,
                               FalhaLoginRepository falhas, Duration duracaoSessao, Clock clock, String chaveLegada) {
        this.senhaMestra = senhaMestra;
        this.autenticadores = autenticadores;
        this.falhas = falhas;
        this.duracaoSessao = duracaoSessao;
        this.clock = clock;
        this.chaveLegada = chaveLegada == null ? "" : chaveLegada.trim();
    }

    /**
     * Compatibilidade: se AUTH_TOTP_SECRET (modelo antigo, chave fixa) estiver
     * definida, vira um autenticador cadastrado. Depois a variável pode sair.
     */
    @EventListener(ApplicationReadyEvent.class)
    public synchronized void importarChaveLegada() {
        if (chaveLegada.isEmpty() || !senhaMestra.configurada()) return;
        byte[] segredo;
        try {
            segredo = Totp.decodificarBase32(chaveLegada);
        } catch (IllegalArgumentException e) {
            log.warn("AUTH_TOTP_SECRET inválida; ignorada.");
            return;
        }
        if (segredo.length < 10) return;
        String base32 = Totp.codificarBase32(segredo);
        boolean jaExiste = autenticadores.findAll().stream()
                .anyMatch(a -> senhaMestra.decifrar(a.getSegredoCifrado()).map(base32::equals).orElse(false));
        if (!jaExiste) {
            salvar("Chave do Render (AUTH_TOTP_SECRET)", base32, Long.MIN_VALUE);
            log.info("AUTH_TOTP_SECRET importada como autenticador; a variável já pode ser removida.");
        }
    }

    public boolean configurado() {
        return senhaMestra.configurada();
    }

    public boolean existeAutenticador() {
        return autenticadores.count() > 0;
    }

    public Duration duracaoSessao() {
        return duracaoSessao;
    }

    // ---------- Login ----------

    /** Login só com o código do app autenticador. */
    public synchronized Resultado entrar(String codigo, String ip) {
        Conferencia c = conferirCodigo(codigo, ip);
        if (c.autenticadorId() == null) return c.resultado();
        return new Resultado(Situacao.OK, 0, criarSessao(c.autenticadorId()));
    }

    /**
     * Autoriza uma ação pontual com um código do app autenticador, sem abrir
     * sessão (ex.: vincular carteirinha na tela de ponto). Mesmas regras do
     * login: código de uso único, falhas contadas e bloqueio por IP.
     */
    public synchronized Resultado autorizar(String codigo, String ip) {
        return conferirCodigo(codigo, ip).resultado();
    }

    private record Conferencia(Resultado resultado, Integer autenticadorId) {
    }

    private Conferencia conferirCodigo(String codigo, String ip) {
        if (!configurado()) return new Conferencia(new Resultado(Situacao.NAO_CONFIGURADO, 0, null), null);
        String chaveIp = ip == null ? "?" : ip;
        long espera = bloqueio(chaveIp);
        if (espera > 0) return new Conferencia(new Resultado(Situacao.BLOQUEADO, espera, null), null);

        List<Autenticador> todos = autenticadores.findAll();
        if (todos.isEmpty()) return new Conferencia(new Resultado(Situacao.SEM_AUTENTICADOR, 0, null), null);

        String limpo = codigo == null ? "" : codigo.replaceAll("\\s", "");
        if (limpo.matches("\\d{6}")) {
            long atual = Totp.passo(clock.millis() / 1000);
            for (Autenticador a : todos) {
                Optional<byte[]> segredo = senhaMestra.decifrar(a.getSegredoCifrado()).map(Totp::decodificarBase32);
                if (segredo.isEmpty()) continue;
                Long passo = passoQueConfere(segredo.get(), limpo, atual, a.getUltimoPasso());
                if (passo != null) {
                    a.setUltimoPasso(passo);
                    a.setUltimoUso(clock.instant());
                    autenticadores.save(a);
                    falhas.apagarDoIp(chaveIp);
                    return new Conferencia(new Resultado(Situacao.OK, 0, null), a.getId());
                }
            }
        }
        registrarFalha(chaveIp);
        return new Conferencia(new Resultado(Situacao.INVALIDO, 0, null), null);
    }

    // ---------- Cadastro de autenticador ----------

    public synchronized CadastroIniciado iniciarCadastro(String senha, String nome, String ip) {
        if (!configurado()) return new CadastroIniciado(Situacao.NAO_CONFIGURADO, 0, null, null, null);
        String chaveIp = ip == null ? "?" : ip;
        long espera = bloqueio(chaveIp);
        if (espera > 0) return new CadastroIniciado(Situacao.BLOQUEADO, espera, null, null, null);
        if (!senhaMestra.confere(senha)) {
            registrarFalha(chaveIp);
            return new CadastroIniciado(Situacao.INVALIDO, 0, null, null, null);
        }

        String nomeLimpo = nome == null ? "" : nome.replaceAll("[\\p{Cntrl}]", "").trim();
        if (nomeLimpo.isEmpty()) nomeLimpo = "Autenticador";
        if (nomeLimpo.length() > 60) nomeLimpo = nomeLimpo.substring(0, 60);

        byte[] segredo = new byte[20];
        random.nextBytes(segredo);
        byte[] idBytes = new byte[16];
        random.nextBytes(idBytes);
        String id = B64.encodeToString(idBytes);
        limparPendentes();
        pendentes.put(id, new Pendente(nomeLimpo, segredo, clock.instant().plus(VALIDADE_CADASTRO)));

        String chave = Totp.codificarBase32(segredo);
        String rotulo = URLEncoder.encode(EMISSOR, StandardCharsets.UTF_8).replace("+", "%20") + ":"
                + URLEncoder.encode(nomeLimpo, StandardCharsets.UTF_8).replace("+", "%20");
        String otpauth = "otpauth://totp/" + rotulo + "?secret=" + chave
                + "&issuer=" + URLEncoder.encode(EMISSOR, StandardCharsets.UTF_8).replace("+", "%20")
                + "&algorithm=SHA1&digits=6&period=30";
        return new CadastroIniciado(Situacao.OK, 0, id, chave, otpauth);
    }

    public synchronized Resultado confirmarCadastro(String id, String codigo, String ip) {
        if (!configurado()) return new Resultado(Situacao.NAO_CONFIGURADO, 0, null);
        String chaveIp = ip == null ? "?" : ip;
        long espera = bloqueio(chaveIp);
        if (espera > 0) return new Resultado(Situacao.BLOQUEADO, espera, null);

        limparPendentes();
        Pendente p = id == null ? null : pendentes.get(id);
        if (p == null) return new Resultado(Situacao.CADASTRO_EXPIRADO, 0, null);

        String limpo = codigo == null ? "" : codigo.replaceAll("\\s", "");
        Long passo = limpo.matches("\\d{6}")
                ? passoQueConfere(p.segredo(), limpo, Totp.passo(clock.millis() / 1000), Long.MIN_VALUE) : null;
        if (passo == null) {
            registrarFalha(chaveIp);
            return new Resultado(Situacao.INVALIDO, 0, null);
        }
        pendentes.remove(id);
        Autenticador a = salvar(p.nome(), Totp.codificarBase32(p.segredo()), passo);
        a.setUltimoUso(clock.instant());
        autenticadores.save(a);
        return new Resultado(Situacao.OK, 0, criarSessao(a.getId()));
    }

    /**
     * Confere a senha mestra para ações sensíveis (ex.: trocar a senha das
     * planilhas). Erros contam para o mesmo bloqueio do login.
     */
    public synchronized Situacao conferirSenhaMestra(String senha, String ip) {
        if (!configurado()) return Situacao.NAO_CONFIGURADO;
        String chaveIp = ip == null ? "?" : ip;
        if (bloqueio(chaveIp) > 0) return Situacao.BLOQUEADO;
        if (!senhaMestra.confere(senha)) {
            registrarFalha(chaveIp);
            return Situacao.INVALIDO;
        }
        return Situacao.OK;
    }

    // ---------- Gestão ----------

    public List<Map<String, Object>> listar() {
        return autenticadores.findAllByOrderByCriadoEmAsc().stream().map(a -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", a.getId());
            m.put("nome", a.getNome());
            m.put("criadoEm", a.getCriadoEm().toString());
            m.put("ultimoUso", a.getUltimoUso() == null ? null : a.getUltimoUso().toString());
            m.put("legivel", senhaMestra.decifrar(a.getSegredoCifrado()).isPresent());
            return m;
        }).toList();
    }

    public boolean remover(int id) {
        if (!autenticadores.existsById(id)) return false;
        autenticadores.deleteById(id);
        return true;
    }

    // ---------- Sessão ----------

    private String criarSessao(int autenticadorId) {
        byte[] nonce = new byte[12];
        random.nextBytes(nonce);
        long expiraEm = clock.millis() + duracaoSessao.toMillis();
        String carga = "v2." + autenticadorId + "." + expiraEm + "." + B64.encodeToString(nonce);
        byte[] bytes = carga.getBytes(StandardCharsets.UTF_8);
        return B64.encodeToString(bytes) + "." + B64.encodeToString(senhaMestra.assinar(bytes));
    }

    /** Id do autenticador da sessão, se o cookie for válido e o autenticador ainda existir. */
    public Optional<Integer> sessao(String valorCookie) {
        if (!configurado() || valorCookie == null || valorCookie.length() > 300) return Optional.empty();
        String[] partes = valorCookie.split("\\.", -1);
        if (partes.length != 2) return Optional.empty();
        try {
            byte[] carga = B64_DEC.decode(partes[0]);
            if (!MessageDigest.isEqual(senhaMestra.assinar(carga), B64_DEC.decode(partes[1]))) return Optional.empty();
            String[] campos = new String(carga, StandardCharsets.UTF_8).split("\\.", -1);
            if (campos.length != 4 || !"v2".equals(campos[0])) return Optional.empty();
            if (clock.millis() >= Long.parseLong(campos[2])) return Optional.empty();
            int id = Integer.parseInt(campos[1]);
            return autenticadores.existsById(id) ? Optional.of(id) : Optional.empty();
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    public boolean sessaoValida(String valorCookie) {
        return sessao(valorCookie).isPresent();
    }

    // ---------- Auxiliares ----------

    private Autenticador salvar(String nome, String base32, long ultimoPasso) {
        Autenticador a = new Autenticador();
        a.setNome(nome);
        a.setSegredoCifrado(senhaMestra.cifrar(base32));
        a.setCriadoEm(clock.instant());
        a.setUltimoPasso(ultimoPasso);
        return autenticadores.save(a);
    }

    /** Aceita o passo atual e os vizinhos (relógio do celular adiantado/atrasado), sem reuso. */
    private static Long passoQueConfere(byte[] segredo, String codigo, long atual, long ultimoUsado) {
        Long aceito = null;
        for (long passo = atual - 1; passo <= atual + 1; passo++) {
            boolean confere = MessageDigest.isEqual(codigo.getBytes(StandardCharsets.US_ASCII),
                    Totp.codigo(segredo, passo).getBytes(StandardCharsets.US_ASCII));
            if (confere && passo > ultimoUsado) aceito = passo;
        }
        return aceito;
    }

    /** Segundos até liberar o login para este IP; 0 se liberado. */
    private long bloqueio(String chaveIp) {
        Instant agora = clock.instant();
        long espera = 0;
        Instant desdeIp = agora.minus(JANELA_IP);
        if (falhas.countByIpAndOcorreuEmAfter(chaveIp, desdeIp) >= MAX_FALHAS_IP) {
            espera = Math.max(espera, ate(falhas.findFirstByIpAndOcorreuEmAfterOrderByOcorreuEmAsc(chaveIp, desdeIp), JANELA_IP, agora));
        }
        for (Object[] regra : new Object[][]{{MAX_FALHAS_HORA, Duration.ofHours(1)}, {MAX_FALHAS_DIA, Duration.ofDays(1)}}) {
            Duration janela = (Duration) regra[1];
            Instant desde = agora.minus(janela);
            if (falhas.countByOcorreuEmAfter(desde) >= (int) regra[0]) {
                espera = Math.max(espera, ate(falhas.findFirstByOcorreuEmAfterOrderByOcorreuEmAsc(desde), janela, agora));
            }
        }
        return espera;
    }

    /** Segundos até a falha mais antiga da janela sair dela. */
    private static long ate(Optional<FalhaLogin> maisAntiga, Duration janela, Instant agora) {
        return maisAntiga.map(f -> Math.max(1, (Duration.between(agora, f.getOcorreuEm().plus(janela)).toMillis() + 999) / 1000))
                .orElse(1L);
    }

    private void registrarFalha(String chaveIp) {
        Instant agora = clock.instant();
        falhas.save(new FalhaLogin(chaveIp.length() > 64 ? chaveIp.substring(0, 64) : chaveIp, agora));
        falhas.apagarAntesDe(agora.minus(Duration.ofDays(2))); // mantém a tabela pequena
    }

    private void limparPendentes() {
        Instant agora = clock.instant();
        pendentes.values().removeIf(p -> p.expira().isBefore(agora));
    }
}
