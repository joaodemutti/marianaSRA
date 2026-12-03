package com.senai.mariana.auth;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/**
 * Conta falhas por chave (ex.: IP) numa janela deslizante. Ao atingir o
 * máximo, a chave fica bloqueada até a falha mais antiga sair da janela.
 * Em memória: um reinício do servidor zera os contadores.
 */
public final class LimiteTentativas {

    private static final int MAXIMO_CHAVES = 10_000;

    private final int maximo;
    private final long janelaMs;
    private final Clock clock;
    private final Map<String, Deque<Long>> falhas = new HashMap<>();

    public LimiteTentativas(int maximo, Duration janela, Clock clock) {
        this.maximo = maximo;
        this.janelaMs = janela.toMillis();
        this.clock = clock;
    }

    /** Segundos até liberar a chave; 0 se não estiver bloqueada. */
    public synchronized long segundosBloqueado(String chave) {
        Deque<Long> lista = limpar(chave);
        if (lista == null || lista.size() < maximo) return 0;
        long liberaEm = lista.peekFirst() + janelaMs;
        return Math.max(1, (liberaEm - clock.millis() + 999) / 1000);
    }

    public synchronized void registrarFalha(String chave) {
        if (falhas.size() >= MAXIMO_CHAVES) {
            for (String k : new ArrayList<>(falhas.keySet())) limpar(k);
            if (falhas.size() >= MAXIMO_CHAVES) falhas.clear();
        }
        falhas.computeIfAbsent(chave, k -> new ArrayDeque<>()).addLast(clock.millis());
    }

    public synchronized void zerar(String chave) {
        falhas.remove(chave);
    }

    private Deque<Long> limpar(String chave) {
        Deque<Long> lista = falhas.get(chave);
        if (lista == null) return null;
        long limite = clock.millis() - janelaMs;
        while (!lista.isEmpty() && lista.peekFirst() <= limite) lista.pollFirst();
        if (lista.isEmpty()) {
            falhas.remove(chave);
            return null;
        }
        return lista;
    }
}
