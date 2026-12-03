package com.senai.mariana.models;

import jakarta.persistence.*;

import java.time.Instant;

/**
 * Tentativa errada de login ou de cadastro de autenticador. Fica no banco
 * (e não na memória) para o limite de tentativas valer mesmo depois de o
 * Render gratuito reiniciar a aplicação.
 */
@Entity
@Table(name = "falhas_login", indexes = {
        @Index(name = "idx_falhas_login_quando", columnList = "ocorreu_em"),
        @Index(name = "idx_falhas_login_ip", columnList = "ip, ocorreu_em")
})
public class FalhaLogin {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "ip", nullable = false, length = 64)
    private String ip;

    @Column(name = "ocorreu_em", nullable = false)
    private Instant ocorreuEm;

    public FalhaLogin() {
    }

    public FalhaLogin(String ip, Instant ocorreuEm) {
        this.ip = ip;
        this.ocorreuEm = ocorreuEm;
    }

    public Long getId() { return id; }
    public String getIp() { return ip; }
    public Instant getOcorreuEm() { return ocorreuEm; }
}
