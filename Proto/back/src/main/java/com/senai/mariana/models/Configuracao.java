package com.senai.mariana.models;

import jakarta.persistence.*;

import java.time.Instant;

/** Configuração editável pela administração (chave/valor). */
@Entity
@Table(name = "configuracoes")
public class Configuracao {

    @Id
    @Column(name = "chave", length = 60)
    private String chave;

    @Column(name = "valor", length = 1000)
    private String valor;

    @Column(name = "atualizado_em")
    private Instant atualizadoEm;

    public Configuracao() {
    }

    public Configuracao(String chave, String valor, Instant atualizadoEm) {
        this.chave = chave;
        this.valor = valor;
        this.atualizadoEm = atualizadoEm;
    }

    public String getChave() { return chave; }
    public String getValor() { return valor; }
    public void setValor(String valor) { this.valor = valor; }
    public Instant getAtualizadoEm() { return atualizadoEm; }
    public void setAtualizadoEm(Instant atualizadoEm) { this.atualizadoEm = atualizadoEm; }
}
