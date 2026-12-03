package com.senai.mariana.repositories;

import com.senai.mariana.models.FalhaLogin;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

public interface FalhaLoginRepository extends JpaRepository<FalhaLogin, Long> {

    long countByOcorreuEmAfter(Instant desde);

    long countByIpAndOcorreuEmAfter(String ip, Instant desde);

    Optional<FalhaLogin> findFirstByOcorreuEmAfterOrderByOcorreuEmAsc(Instant desde);

    Optional<FalhaLogin> findFirstByIpAndOcorreuEmAfterOrderByOcorreuEmAsc(String ip, Instant desde);

    @Modifying
    @Transactional
    @Query("DELETE FROM FalhaLogin f WHERE f.ocorreuEm < :antes")
    int apagarAntesDe(@Param("antes") Instant antes);

    @Modifying
    @Transactional
    @Query("DELETE FROM FalhaLogin f WHERE f.ip = :ip")
    int apagarDoIp(@Param("ip") String ip);
}
