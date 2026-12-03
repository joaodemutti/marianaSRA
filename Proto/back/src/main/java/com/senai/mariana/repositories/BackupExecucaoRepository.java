package com.senai.mariana.repositories;

import com.senai.mariana.models.BackupExecucao;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface BackupExecucaoRepository extends JpaRepository<BackupExecucao, Long> {

    Optional<BackupExecucao> findFirstByOrderByGeradoEmDesc();

    Optional<BackupExecucao> findFirstByTipoAndEmailOrderByGeradoEmDesc(String tipo, String email);

    Optional<BackupExecucao> findFirstByTipoOrderByGeradoEmDesc(String tipo);

    java.util.List<BackupExecucao> findTop10ByOrderByGeradoEmDesc();
}
