package com.senai.mariana;

import com.senai.mariana.auth.Totp;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/** Vetores de teste da RFC 6238 (SHA-1), truncados para 6 dígitos. */
class TotpTests {

    private static final byte[] CHAVE_RFC = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

    @Test
    void geraOsCodigosDaRfc6238() {
        assertEquals("287082", Totp.codigo(CHAVE_RFC, Totp.passo(59)));
        assertEquals("081804", Totp.codigo(CHAVE_RFC, Totp.passo(1111111109)));
        assertEquals("050471", Totp.codigo(CHAVE_RFC, Totp.passo(1111111111)));
        assertEquals("005924", Totp.codigo(CHAVE_RFC, Totp.passo(1234567890)));
        assertEquals("279037", Totp.codigo(CHAVE_RFC, Totp.passo(2000000000)));
    }

    @Test
    void decodificaBase32ComoOsAppsAutenticadores() {
        assertArrayEquals(CHAVE_RFC, Totp.decodificarBase32("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"));
        assertArrayEquals(CHAVE_RFC, Totp.decodificarBase32("gezd gnbv gy3t qojq gezd gnbv gy3t qojq"));
        assertThrows(IllegalArgumentException.class, () -> Totp.decodificarBase32("ABC1"));
    }
}
