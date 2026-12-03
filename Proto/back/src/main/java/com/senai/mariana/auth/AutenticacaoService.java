package com.senai.mariana.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;

/**
 * Login da administração: senha + código do app autenticador (TOTP).
 *
 * Não há usuários no banco: a senha e a chave do autenticador vêm das
 * variáveis de ambiente {@code AUTH_SENHA} e {@code AUTH_TOTP_SECRET}. Sem
 * elas (ou com valores fracos) o login fica desligado e a administração,
 * fechada.
 *
 * A sessão é um cookie assinado com uma chave derivada das duas variáveis:
 * sobrevive a reinícios do servidor (o Render dorme no plano gratuito) e
 * trocar a senha ou a chave do autenticador desloga todo mundo.
 */
@Service
public class AutenticacaoService {

    public static final String COOKIE_SESSAO = "mariana_sessao";
    static final int TAMANHO_MINIMO_SENHA = 12;
    static final int BYTES_MINIMOS_CHAVE_TOTP = 10; // 80 bits, mínimo usado pelos apps

    private static final Logger log = LoggerFactory.getLogger(AutenticacaoService.class);
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64_DEC = Base64.getUrlDecoder();

    public enum Situacao { OK, INVALIDO, BLOQUEADO, NAO_CONFIGURADO }

    /** Resultado do login; {@code cookie} só vem preenchido quando OK. */
    public record Resultado(Situacao situacao, long esperarSegundos, String cookie) {
    }

    private final byte[] resumoSenha;
    private final byte[] chaveTotp;
    private final byte[] chaveSessao;
    private final Duration duracaoSessao;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    private final LimiteTentativas falhasPorIp;
    private final LimiteTentativas falhasGerais;
    /** Último passo TOTP aceito: um código não pode ser usado duas vezes. */
    private long ultimoPassoUsado = Long.MIN_VALUE;

    @Autowired
    public AutenticacaoService(
            @Value("${auth.senha:}") String senha,
            @Value("${auth.totp-secret:}") String chaveTotpBase32,
            @Value("${auth.sessao-dias:7}") int diasSessao
    ) {
        this(senha, chaveTotpBase32, Duration.ofDays(diasSessao), Clock.systemUTC());
    }

    public AutenticacaoService(String senha, String chaveTotpBase32, Duration duracaoSessao, Clock clock) {
        this.clock = clock;
        this.duracaoSessao = duracaoSessao;
        this.falhasPorIp = new LimiteTentativas(5, Duration.ofMinutes(15), clock);
        this.falhasGerais = new LimiteTentativas(20, Duration.ofHours(1), clock);

        byte[] chave = decodificarChave(chaveTotpBase32);
        boolean senhaOk = senha != null && senha.length() >= TAMANHO_MINIMO_SENHA;
        if (!senhaOk) {
            log.warn("Login desligado: AUTH_SENHA ausente ou com menos de {} caracteres.", TAMANHO_MINIMO_SENHA);
        }
        if (chave == null) {
            log.warn("Login desligado: AUTH_TOTP_SECRET ausente, inválida ou curta (mínimo {} bytes em Base32).",
                    BYTES_MINIMOS_CHAVE_TOTP);
        }
        if (senhaOk && chave != null) {
            this.resumoSenha = sha256(senha.getBytes(StandardCharsets.UTF_8));
            this.chaveTotp = chave;
            this.chaveSessao = hmac(concat(chave, senha.getBytes(StandardCharsets.UTF_8)),
                    "mariana-sessao-v1".getBytes(StandardCharsets.UTF_8));
        } else {
            this.resumoSenha = null;
            this.chaveTotp = null;
            this.chaveSessao = null;
        }
    }

    public boolean configurado() {
        return chaveSessao != null;
    }

    public Duration duracaoSessao() {
        return duracaoSessao;
    }

    /** Confere senha e código; em caso de sucesso devolve o valor do cookie de sessão. */
    public synchronized Resultado entrar(String senha, String codigo, String ip) {
        if (!configurado()) return new Resultado(Situacao.NAO_CONFIGURADO, 0, null);

        String chaveIp = ip == null ? "?" : ip;
        long espera = Math.max(falhasPorIp.segundosBloqueado(chaveIp), falhasGerais.segundosBloqueado("*"));
        if (espera > 0) return new Resultado(Situacao.BLOQUEADO, espera, null);

        // Confere os dois sempre, para não revelar qual deles está errado.
        boolean senhaConfere = senha != null
                && MessageDigest.isEqual(resumoSenha, sha256(senha.getBytes(StandardCharsets.UTF_8)));
        Long passoAceito = conferirCodigo(codigo);

        if (!senhaConfere || passoAceito == null) {
            falhasPorIp.registrarFalha(chaveIp);
            falhasGerais.registrarFalha("*");
            return new Resultado(Situacao.INVALIDO, 0, null);
        }

        ultimoPassoUsado = passoAceito;
        falhasPorIp.zerar(chaveIp);
        return new Resultado(Situacao.OK, 0, criarSessao());
    }

    /** Aceita o código do passo atual e dos vizinhos (relógio do celular adiantado/atrasado). */
    private Long conferirCodigo(String codigo) {
        if (codigo == null) return null;
        String limpo = codigo.replaceAll("\\s", "");
        if (!limpo.matches("\\d{6}")) return null;
        long atual = Totp.passo(clock.millis() / 1000);
        Long aceito = null;
        for (long passo = atual - 1; passo <= atual + 1; passo++) {
            boolean confere = MessageDigest.isEqual(
                    limpo.getBytes(StandardCharsets.US_ASCII),
                    Totp.codigo(chaveTotp, passo).getBytes(StandardCharsets.US_ASCII));
            if (confere && passo > ultimoPassoUsado) aceito = passo;
        }
        return aceito;
    }

    private String criarSessao() {
        byte[] nonce = new byte[12];
        random.nextBytes(nonce);
        long expiraEm = clock.millis() + duracaoSessao.toMillis();
        String carga = "v1." + expiraEm + "." + B64.encodeToString(nonce);
        return B64.encodeToString(carga.getBytes(StandardCharsets.UTF_8)) + "." + B64.encodeToString(hmac(chaveSessao, carga.getBytes(StandardCharsets.UTF_8)));
    }

    public boolean sessaoValida(String valorCookie) {
        if (!configurado() || valorCookie == null || valorCookie.length() > 300) return false;
        String[] partes = valorCookie.split("\\.", -1);
        if (partes.length != 2) return false;
        try {
            byte[] carga = B64_DEC.decode(partes[0]);
            if (!MessageDigest.isEqual(hmac(chaveSessao, carga), B64_DEC.decode(partes[1]))) return false;
            String[] campos = new String(carga, StandardCharsets.UTF_8).split("\\.", -1);
            return campos.length == 3 && "v1".equals(campos[0]) && clock.millis() < Long.parseLong(campos[1]);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static byte[] decodificarChave(String base32) {
        if (base32 == null || base32.isBlank()) return null;
        try {
            byte[] chave = Totp.decodificarBase32(base32);
            return chave.length >= BYTES_MINIMOS_CHAVE_TOTP ? chave : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static byte[] sha256(byte[] dados) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(dados);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] hmac(byte[] chave, byte[] dados) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(chave, "HmacSHA256"));
            return mac.doFinal(dados);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] r = new byte[a.length + b.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }
}
