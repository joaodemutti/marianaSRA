package com.senai.mariana.auth;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;

/** Utilidades sobre a requisição: IP do cliente, HTTPS e cookies. */
public final class ClienteHttp {

    private ClienteHttp() {
    }

    /**
     * IP do cliente. Atrás do proxy do Render, o IP real é o último valor de
     * X-Forwarded-For (os anteriores podem ter sido enviados pelo próprio cliente).
     */
    public static String ip(HttpServletRequest req) {
        String encaminhado = req.getHeader("X-Forwarded-For");
        if (encaminhado != null && !encaminhado.isBlank()) {
            String[] partes = encaminhado.split(",");
            String ultimo = partes[partes.length - 1].trim();
            if (!ultimo.isEmpty()) return ultimo;
        }
        return req.getRemoteAddr();
    }

    public static boolean https(HttpServletRequest req) {
        return req.isSecure() || "https".equalsIgnoreCase(req.getHeader("X-Forwarded-Proto"));
    }

    public static String cookie(HttpServletRequest req, String nome) {
        Cookie[] cookies = req.getCookies();
        if (cookies == null) return null;
        for (Cookie c : cookies) {
            if (nome.equals(c.getName())) return c.getValue();
        }
        return null;
    }
}
