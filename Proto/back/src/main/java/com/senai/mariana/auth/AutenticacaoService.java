package com.senai.mariana.auth;

import com.senai.mariana.models.Autenticador;
import com.senai.mariana.repositories.AutenticadorRepository;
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
 * Login da administração: senha mestra + código de um app autenticador
 * cadastrado.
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
    private final Duration duracaoSessao;
    private final Clock clock;
    private final String chaveLegada;
    private final SecureRandom random = new SecureRandom();
    private final LimiteTentativas falhasPorIp;
    private final LimiteTentativas falhasGerais;
    private final Map<String, Pendente> pendentes = new HashMap<>();

    @Autowired
    public AutenticacaoService(SenhaMestra senhaMestra, AutenticadorRepository autenticadores,
                               @Value("${auth.sessao-dias:7}") int diasSessao,
                               @Value("${auth.totp-secret:}") String chaveLegada) {
        this(senhaMestra, autenticadores, Duration.ofDays(diasSessao), Clock.systemUTC(), chaveLegada);
    }

    public AutenticacaoService(SenhaMestra senhaMestra, AutenticadorRepository autenticadores,
                               Duration duracaoSessao, Clock clock, String chaveLegada) {
        this.senhaMestra = senhaMestra;
        this.autenticadores = autenticadores;
        this.duracaoSessao = duracaoSessao;
        this.clock = clock;
        this.chaveLegada = chaveLegada == null ? "" : chaveLegada.trim();
        this.falhasPorIp = new LimiteTentativas(5, Duration.ofMinutes(15), clock);
        this.falhasGerais = new LimiteTentativas(20, Duration.ofHours(1), clock);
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

    public synchronized Resultado entrar(String senha, String codigo, String ip) {
        if (!configurado()) return new Resultado(Situacao.NAO_CONFIGURADO, 0, null);
        String chaveIp = ip == null ? "?" : ip;
        long espera = bloqueio(chaveIp);
        if (espera > 0) return new Resultado(Situacao.BLOQUEADO, espera, null);

        if (!senhaMestra.confere(senha)) {
            registrarFalha(chaveIp);
            return new Resultado(Situacao.INVALIDO, 0, null);
        }
        List<Autenticador> todos = autenticadores.findAll();
        if (todos.isEmpty()) return new Resultado(Situacao.SEM_AUTENTICADOR, 0, null);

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
                    falhasPorIp.zerar(chaveIp);
                    return new Resultado(Situacao.OK, 0, criarSessao(a.getId()));
                }
            }
        }
        registrarFalha(chaveIp);
        return new Resultado(Situacao.INVALIDO, 0, null);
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

    private long bloqueio(String chaveIp) {
        return Math.max(falhasPorIp.segundosBloqueado(chaveIp), falhasGerais.segundosBloqueado("*"));
    }

    private void registrarFalha(String chaveIp) {
        falhasPorIp.registrarFalha(chaveIp);
        falhasGerais.registrarFalha("*");
    }

    private void limparPendentes() {
        Instant agora = clock.instant();
        pendentes.values().removeIf(p -> p.expira().isBefore(agora));
    }
}
