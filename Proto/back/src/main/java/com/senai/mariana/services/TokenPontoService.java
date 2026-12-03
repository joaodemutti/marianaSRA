package com.senai.mariana.services;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseCookie;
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
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Token de ponto: emitido quando o aluno é identificado pela carteirinha e
 * exigido para registrar o ponto. Assim a API pública não aceita registros de
 * um aluno qualquer, só do aluno que acabou de ser identificado.
 *
 * Formato: {@code base64url(alunoId.expiraEm.nonce).base64url(hmac)}.
 * A chave é gerada ao iniciar a aplicação (não precisa de configuração); um
 * reinício invalida os tokens em aberto, que de qualquer forma duram minutos.
 * Cada token só pode ser usado uma vez.
 */
@Service
public class TokenPontoService {

    public static final Duration VALIDADE = Duration.ofMinutes(5);
    /** O token viaja só neste cookie HttpOnly: o JavaScript da página nunca o vê. */
    public static final String COOKIE = "mariana_ponto";
    static final String CAMINHO_COOKIE = "/api/frequencia/ponto";

    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64_DEC = Base64.getUrlDecoder();

    private final Clock clock;
    private final byte[] chave = new byte[32];
    private final SecureRandom random = new SecureRandom();
    /** nonce -> instante de expiração (ms), para impedir reuso. */
    private final Map<String, Long> usados = new ConcurrentHashMap<>();

    @Autowired
    public TokenPontoService() {
        this(Clock.systemUTC());
    }

    public TokenPontoService(Clock clock) {
        this.clock = clock;
        random.nextBytes(chave);
    }

    /** Cookie HttpOnly com o token (ou vazio, para apagar), restrito ao endereço de registro. */
    public static ResponseCookie cookie(String token, boolean https) {
        return ResponseCookie.from(COOKIE, token == null ? "" : token)
                .httpOnly(true)
                .secure(https)
                .sameSite("Strict")
                .path(CAMINHO_COOKIE)
                .maxAge(token == null ? Duration.ZERO : VALIDADE)
                .build();
    }

    public String emitir(int alunoId) {
        byte[] nonceBytes = new byte[12];
        random.nextBytes(nonceBytes);
        long expiraEm = clock.millis() + VALIDADE.toMillis();
        String carga = alunoId + "." + expiraEm + "." + B64.encodeToString(nonceBytes);
        return B64.encodeToString(carga.getBytes(StandardCharsets.UTF_8)) + "." + B64.encodeToString(assinar(carga));
    }

    /** Valida o token e o marca como usado. Devolve o id do aluno se for válido. */
    public Optional<Integer> consumir(String token) {
        if (token == null || token.length() > 200) return Optional.empty();
        String[] partes = token.split("\\.", -1);
        if (partes.length != 2) return Optional.empty();
        try {
            String carga = new String(B64_DEC.decode(partes[0]), StandardCharsets.UTF_8);
            if (!MessageDigest.isEqual(assinar(carga), B64_DEC.decode(partes[1]))) return Optional.empty();

            String[] campos = carga.split("\\.", -1);
            if (campos.length != 3) return Optional.empty();
            int alunoId = Integer.parseInt(campos[0]);
            long expiraEm = Long.parseLong(campos[1]);
            long agora = clock.millis();
            if (agora > expiraEm) return Optional.empty();

            limparExpirados(agora);
            if (usados.putIfAbsent(campos[2], expiraEm) != null) return Optional.empty();
            return Optional.of(alunoId);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private void limparExpirados(long agora) {
        usados.values().removeIf(expira -> expira < agora);
    }

    private byte[] assinar(String carga) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(chave, "HmacSHA256"));
            return mac.doFinal(carga.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 indisponível", e);
        }
    }
}
