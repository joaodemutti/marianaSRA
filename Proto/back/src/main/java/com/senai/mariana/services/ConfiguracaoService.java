package com.senai.mariana.services;

import com.senai.mariana.auth.SenhaMestra;
import com.senai.mariana.models.Configuracao;
import com.senai.mariana.repositories.ConfiguracaoRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Configurações do backup editáveis pela administração (tela Configurações).
 * O que for salvo aqui vale sobre a variável de ambiente correspondente, que
 * fica só como valor inicial. A senha das planilhas é guardada criptografada
 * com a chave derivada da senha mestra.
 *
 * A chave da API de e-mail (BREVO_API_KEY) não entra aqui: é credencial de um
 * serviço externo e fica só no Render.
 */
@Service
public class ConfiguracaoService {

    static final String SENHA_ARQUIVO = "backup.senha-arquivo";
    static final String EMAIL_DESTINO = "backup.email-destino";
    static final String EMAIL_REMETENTE = "backup.email-remetente";
    static final String RETENCAO_DIAS = "backup.retencao-dias";
    static final String INTERVALO_DIAS = "backup.intervalo-dias";

    public static final int TAMANHO_MINIMO_SENHA_ARQUIVO = 8;
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    /** Valor inválido enviado pela tela. */
    public static class ConfiguracaoInvalida extends RuntimeException {
        public ConfiguracaoInvalida(String mensagem) {
            super(mensagem);
        }
    }

    private final ConfiguracaoRepository repositorio;
    private final SenhaMestra senhaMestra;
    private final String senhaArquivoAmbiente;
    private final String destinoAmbiente;
    private final String remetenteAmbiente;
    private final int retencaoAmbiente;
    private final int intervaloAmbiente;

    public ConfiguracaoService(ConfiguracaoRepository repositorio, SenhaMestra senhaMestra,
                               @Value("${backup.senha-arquivo:}") String senhaArquivo,
                               @Value("${backup.email-destino:}") String destino,
                               @Value("${backup.email-remetente:}") String remetente,
                               @Value("${backup.retencao-dias:7}") int retencao,
                               @Value("${backup.intervalo-dias:7}") int intervalo) {
        this.repositorio = repositorio;
        this.senhaMestra = senhaMestra;
        this.senhaArquivoAmbiente = senhaArquivo == null ? "" : senhaArquivo;
        this.destinoAmbiente = destino == null ? "" : destino.trim();
        this.remetenteAmbiente = remetente == null ? "" : remetente.trim();
        this.retencaoAmbiente = Math.max(1, retencao);
        this.intervaloAmbiente = Math.max(1, intervalo);
    }

    // ---------- Leitura ----------

    /** Senha das planilhas: a salva na tela, senão a do ambiente; vazio se não houver. */
    public String senhaArquivo() {
        return salvo(SENHA_ARQUIVO).map(c -> senhaMestra.decifrar(c).orElse("")).orElse(senhaArquivoAmbiente);
    }

    public boolean senhaArquivoConfigurada() {
        return senhaArquivo().length() >= TAMANHO_MINIMO_SENHA_ARQUIVO;
    }

    /** A senha salva na tela não pode mais ser lida (a senha mestra mudou). */
    public boolean senhaArquivoIlegivel() {
        return salvo(SENHA_ARQUIVO).map(c -> senhaMestra.decifrar(c).isEmpty()).orElse(false);
    }

    public String emailDestino() {
        return salvo(EMAIL_DESTINO).orElse(destinoAmbiente);
    }

    public String emailRemetente() {
        return salvo(EMAIL_REMETENTE).orElse(remetenteAmbiente);
    }

    public int retencaoDias() {
        return salvo(RETENCAO_DIAS).map(Integer::parseInt).orElse(retencaoAmbiente);
    }

    public int intervaloDias() {
        return salvo(INTERVALO_DIAS).map(Integer::parseInt).orElse(intervaloAmbiente);
    }

    /** Para a tela: nunca devolve a senha, só se está configurada. */
    public Map<String, Object> paraTela() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("senhaArquivoConfigurada", senhaArquivoConfigurada());
        m.put("senhaArquivoIlegivel", senhaArquivoIlegivel());
        m.put("emailDestino", emailDestino());
        m.put("emailRemetente", emailRemetente());
        m.put("retencaoDias", retencaoDias());
        m.put("intervaloDias", intervaloDias());
        return m;
    }

    /** Confere (em tempo constante) a senha das planilhas digitada para fazer backup. */
    public boolean senhaArquivoConfere(String tentativa) {
        String atual = senhaArquivo();
        if (tentativa == null || atual.length() < TAMANHO_MINIMO_SENHA_ARQUIVO) return false;
        return MessageDigest.isEqual(atual.getBytes(StandardCharsets.UTF_8), tentativa.getBytes(StandardCharsets.UTF_8));
    }

    // ---------- Gravação ----------

    /**
     * Define a senha das planilhas. Quem chama precisa ter conferido a senha
     * mestra antes (ver ConfiguracaoController).
     */
    public void trocarSenhaArquivo(String nova) {
        if (nova == null || nova.length() < TAMANHO_MINIMO_SENHA_ARQUIVO) {
            throw new ConfiguracaoInvalida("A senha das planilhas precisa de pelo menos "
                    + TAMANHO_MINIMO_SENHA_ARQUIVO + " caracteres.");
        }
        if (!senhaMestra.configurada()) throw new ConfiguracaoInvalida("Senha mestra não configurada.");
        gravar(SENHA_ARQUIVO, senhaMestra.cifrar(nova));
    }

    /**
     * Atualiza e-mails e prazos com o que veio preenchido. A senha das
     * planilhas não muda por aqui (exige a senha mestra: trocarSenhaArquivo).
     * E-mails vazios apagam o valor salvo (volta ao do ambiente, se houver).
     */
    public void atualizar(Map<String, Object> dados) {
        if (dados == null) return;
        if (dados.containsKey("emailDestino")) gravarEmail(EMAIL_DESTINO, dados.get("emailDestino"), "destino");
        if (dados.containsKey("emailRemetente")) gravarEmail(EMAIL_REMETENTE, dados.get("emailRemetente"), "remetente");
        if (dados.containsKey("retencaoDias")) gravar(RETENCAO_DIAS, String.valueOf(dias(dados.get("retencaoDias"), "retenção")));
        if (dados.containsKey("intervaloDias")) gravar(INTERVALO_DIAS, String.valueOf(dias(dados.get("intervaloDias"), "intervalo")));
    }

    private void gravarEmail(String chave, Object valor, String rotulo) {
        String email = valor == null ? "" : valor.toString().trim();
        if (email.isEmpty()) {
            repositorio.deleteById(chave);
            return;
        }
        if (email.length() > 200 || !EMAIL.matcher(email).matches()) {
            throw new ConfiguracaoInvalida("E-mail de " + rotulo + " inválido.");
        }
        gravar(chave, email);
    }

    private static int dias(Object valor, String rotulo) {
        try {
            int d = Integer.parseInt(String.valueOf(valor).trim());
            if (d < 1 || d > 365) throw new NumberFormatException();
            return d;
        } catch (NumberFormatException e) {
            throw new ConfiguracaoInvalida("Dias de " + rotulo + " devem ser um número de 1 a 365.");
        }
    }

    private void gravar(String chave, String valor) {
        Configuracao c = repositorio.findById(chave).orElseGet(() -> new Configuracao(chave, valor, Instant.now()));
        c.setValor(valor);
        c.setAtualizadoEm(Instant.now());
        repositorio.save(c);
    }

    private Optional<String> salvo(String chave) {
        return repositorio.findById(chave).map(Configuracao::getValor).filter(v -> !v.isEmpty());
    }
}
