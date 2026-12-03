package com.senai.mariana.repositories;

import com.senai.mariana.models.Autenticador;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AutenticadorRepository extends JpaRepository<Autenticador, Integer> {

    List<Autenticador> findAllByOrderByCriadoEmAsc();
}
