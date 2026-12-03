package com.senai.mariana.repositories;

import com.senai.mariana.models.RegistroAtraso;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

public interface RegistroAtrasoRepository extends JpaRepository<RegistroAtraso, Long> {

    @Query("SELECT r FROM RegistroAtraso r JOIN FETCH r.aluno a JOIN FETCH a.turma ORDER BY r.dataRegistro ASC, r.horarioRegistro ASC, r.id ASC")
    List<RegistroAtraso> findAllWithAlunoAndTurma();

    boolean existsByAlunoIdAndDataRegistroAndHorarioRegistroAndTipo(
            Integer alunoId, LocalDate dataRegistro, LocalTime horarioRegistro, String tipo);

    @Query("SELECT MAX(r.id) FROM RegistroAtraso r")
    Long findMaxId();

    @Query("SELECT MIN(r.dataRegistro) FROM RegistroAtraso r")
    LocalDate findMinData();

    /** Apaga registros que entraram num backup (id ≤ maxId) e são mais antigos que a data. */
    @Modifying
    @Query("DELETE FROM RegistroAtraso r WHERE r.id <= :maxId AND r.dataRegistro < :antesDe")
    int apagarDoBackupAntesDe(@Param("maxId") Long maxId, @Param("antesDe") LocalDate antesDe);

    /** Apaga todos os registros que entraram num backup (id ≤ maxId). */
    @Modifying
    @Query("DELETE FROM RegistroAtraso r WHERE r.id <= :maxId")
    int apagarDoBackup(@Param("maxId") Long maxId);
}
