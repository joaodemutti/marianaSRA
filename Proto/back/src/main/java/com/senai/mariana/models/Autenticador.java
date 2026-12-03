package com.senai.mariana.models;

import jakarta.persistence.*;

import java.time.Instant;

/**
 * App autenticador cadastrado (uma pessoa / um celular). O segredo TOTP fica
 * criptografado com a chave derivada da senha mestra.
 */
@Entity
@Table(name = "autenticadores")
public class Autenticador {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;

    @Column(name = "nome", nullable = false, length = 60)
    private String nome;

    @Column(name = "segredo_cifrado", nullable = false, length = 300)
    private String segredoCifrado;

    @Column(name = "criado_em", nullable = false)
    private Instant criadoEm;

    @Column(name = "ultimo_uso")
    private Instant ultimoUso;

    /** Último passo TOTP aceito: o mesmo código não entra duas vezes. */
    @Column(name = "ultimo_passo", nullable = false)
    private long ultimoPasso = Long.MIN_VALUE;

    public Integer getId() { return id; }
    public String getNome() { return nome; }
    public void setNome(String nome) { this.nome = nome; }
    public String getSegredoCifrado() { return segredoCifrado; }
    public void setSegredoCifrado(String segredoCifrado) { this.segredoCifrado = segredoCifrado; }
    public Instant getCriadoEm() { return criadoEm; }
    public void setCriadoEm(Instant criadoEm) { this.criadoEm = criadoEm; }
    public Instant getUltimoUso() { return ultimoUso; }
    public void setUltimoUso(Instant ultimoUso) { this.ultimoUso = ultimoUso; }
    public long getUltimoPasso() { return ultimoPasso; }
    public void setUltimoPasso(long ultimoPasso) { this.ultimoPasso = ultimoPasso; }
}
