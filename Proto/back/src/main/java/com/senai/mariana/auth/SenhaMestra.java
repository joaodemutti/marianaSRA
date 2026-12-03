package com.senai.mariana.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;

/**
 * A única senha fixa do sistema (variável AUTH_SENHA). Serve para:
 * - entrar na administração (junto com o código do app autenticador);
 * - cadastrar apps autenticadores;
 * - derivar as chaves que criptografam segredos guardados no banco (segredos
 *   dos autenticadores, senha das planilhas de backup) e que assinam a sessão.
 *
 * Trocar a senha mestra invalida as sessões, os autenticadores cadastrados e
 * a senha de backup salva no banco (precisam ser cadastrados de novo).
 */
@Component
public class SenhaMestra {

    static final int TAMANHO_MINIMO = 12;
    private static final Logger log = LoggerFactory.getLogger(SenhaMestra.class);

    private final byte[] resumo;
    private final byte[] chaveCifra;
    private final byte[] chaveSessao;
    private final SecureRandom random = new SecureRandom();

    public SenhaMestra(@Value("${auth.senha:}") String senha) {
        if (senha == null || senha.length() < TAMANHO_MINIMO) {
            log.warn("Administração fechada: AUTH_SENHA ausente ou com menos de {} caracteres.", TAMANHO_MINIMO);
            resumo = null;
            chaveCifra = null;
            chaveSessao = null;
            return;
        }
        byte[] bytes = senha.getBytes(StandardCharsets.UTF_8);
        resumo = sha256(bytes);
        chaveCifra = hmac(bytes, "mariana-cifra-v1".getBytes(StandardCharsets.UTF_8));
        chaveSessao = hmac(bytes, "mariana-sessao-v2".getBytes(StandardCharsets.UTF_8));
    }

    public boolean configurada() {
        return resumo != null;
    }

    /** Compara em tempo constante. */
    public boolean confere(String senha) {
        return configurada() && senha != null
                && MessageDigest.isEqual(resumo, sha256(senha.getBytes(StandardCharsets.UTF_8)));
    }

    public byte[] assinar(byte[] dados) {
        exigirConfigurada();
        return hmac(chaveSessao, dados);
    }

    /** AES-256-GCM; devolve base64(iv || cifrado). */
    public String cifrar(String texto) {
        exigirConfigurada();
        try {
            byte[] iv = new byte[12];
            random.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(chaveCifra, "AES"), new GCMParameterSpec(128, iv));
            byte[] cifrado = c.doFinal(texto.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length + cifrado.length).put(iv).put(cifrado).array());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Falha ao criptografar.", e);
        }
    }

    /** Vazio se não der para decifrar (ex.: a senha mestra mudou). */
    public Optional<String> decifrar(String base64) {
        if (!configurada() || base64 == null) return Optional.empty();
        try {
            byte[] tudo = Base64.getDecoder().decode(base64);
            if (tudo.length < 13) return Optional.empty();
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(chaveCifra, "AES"), new GCMParameterSpec(128, tudo, 0, 12));
            return Optional.of(new String(c.doFinal(tudo, 12, tudo.length - 12), StandardCharsets.UTF_8));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private void exigirConfigurada() {
        if (!configurada()) throw new IllegalStateException("Senha mestra não configurada.");
    }

    static byte[] sha256(byte[] dados) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(dados);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] hmac(byte[] chave, byte[] dados) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(chave, "HmacSHA256"));
            return mac.doFinal(dados);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
