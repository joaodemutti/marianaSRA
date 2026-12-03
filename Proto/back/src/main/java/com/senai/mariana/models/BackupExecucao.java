package com.senai.mariana.models;

import jakarta.persistence.*;

import java.time.Instant;

/**
 * Histórico de backups. Guarda o "retrato" do que foi exportado (maiores ids)
 * para que a limpeza da nuvem apague só o que entrou no backup.
 */
@Entity
@Table(name = "backup_execucoes")
public class BackupExecucao {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** "Manual" ou "Automático". */
    @Column(name = "tipo", nullable = false, length = 20)
    private String tipo;

    @Column(name = "gerado_em", nullable = false)
    private Instant geradoEm;

    @Column(name = "alunos", nullable = false)
    private int alunos;

    @Column(name = "registros", nullable = false)
    private int registros;

    /** Maior id de registro incluído no backup (null se não havia registros). */
    @Column(name = "max_registro_id")
    private Long maxRegistroId;

    /** Maior id de aluno incluído no backup (null se não havia alunos). */
    @Column(name = "max_aluno_id")
    private Integer maxAlunoId;

    /** "enviado", "falhou" ou "nao_configurado". */
    @Column(name = "email", nullable = false, length = 20)
    private String email;

    @Column(name = "email_erro", length = 300)
    private String emailErro;

    /** O que foi apagado da nuvem depois do backup: "nada", "registros" ou "tudo". */
    @Column(name = "apagado", nullable = false, length = 20)
    private String apagado = "nada";

    @Column(name = "registros_apagados", nullable = false)
    private int registrosApagados;

    public Long getId() { return id; }
    public String getTipo() { return tipo; }
    public void setTipo(String tipo) { this.tipo = tipo; }
    public Instant getGeradoEm() { return geradoEm; }
    public void setGeradoEm(Instant geradoEm) { this.geradoEm = geradoEm; }
    public int getAlunos() { return alunos; }
    public void setAlunos(int alunos) { this.alunos = alunos; }
    public int getRegistros() { return registros; }
    public void setRegistros(int registros) { this.registros = registros; }
    public Long getMaxRegistroId() { return maxRegistroId; }
    public void setMaxRegistroId(Long maxRegistroId) { this.maxRegistroId = maxRegistroId; }
    public Integer getMaxAlunoId() { return maxAlunoId; }
    public void setMaxAlunoId(Integer maxAlunoId) { this.maxAlunoId = maxAlunoId; }
    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }
    public String getEmailErro() { return emailErro; }
    public void setEmailErro(String emailErro) { this.emailErro = emailErro; }
    public String getApagado() { return apagado; }
    public void setApagado(String apagado) { this.apagado = apagado; }
    public int getRegistrosApagados() { return registrosApagados; }
    public void setRegistrosApagados(int registrosApagados) { this.registrosApagados = registrosApagados; }
}
