package com.senai.mariana.auth;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.util.Locale;

/**
 * Códigos TOTP (RFC 6238), os mesmos do Google/Microsoft Authenticator:
 * HMAC-SHA1, 6 dígitos, janela de 30 segundos.
 */
public final class Totp {

    public static final int PASSO_SEGUNDOS = 30;
    private static final int DIGITOS = 6;

    private Totp() {
    }

    /** Passo de tempo (contador) para um instante em segundos desde a época Unix. */
    public static long passo(long epochSegundos) {
        return Math.floorDiv(epochSegundos, PASSO_SEGUNDOS);
    }

    /** Código de 6 dígitos para a chave e o passo informados. */
    public static String codigo(byte[] chave, long passo) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(chave, "HmacSHA1"));
            byte[] hash = mac.doFinal(ByteBuffer.allocate(8).putLong(passo).array());
            int offset = hash[hash.length - 1] & 0x0f;
            int binario = ((hash[offset] & 0x7f) << 24)
                    | ((hash[offset + 1] & 0xff) << 16)
                    | ((hash[offset + 2] & 0xff) << 8)
                    | (hash[offset + 3] & 0xff);
            return String.format("%0" + DIGITOS + "d", binario % 1_000_000);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA1 indisponível", e);
        }
    }

    /**
     * Decodifica a chave em Base32 (formato usado pelos apps autenticadores).
     * Aceita minúsculas, espaços e '=' de preenchimento.
     *
     * @throws IllegalArgumentException se houver caracteres inválidos
     */
    public static byte[] decodificarBase32(String texto) {
        String limpo = texto.replaceAll("[\\s=-]", "").toUpperCase(Locale.ROOT);
        ByteArrayOutputStream saida = new ByteArrayOutputStream();
        int buffer = 0;
        int bits = 0;
        for (char c : limpo.toCharArray()) {
            int valor;
            if (c >= 'A' && c <= 'Z') valor = c - 'A';
            else if (c >= '2' && c <= '7') valor = c - '2' + 26;
            else throw new IllegalArgumentException("Caractere inválido na chave Base32.");
            buffer = (buffer << 5) | valor;
            bits += 5;
            if (bits >= 8) {
                saida.write((buffer >> (bits - 8)) & 0xff);
                bits -= 8;
            }
        }
        return saida.toByteArray();
    }
}
