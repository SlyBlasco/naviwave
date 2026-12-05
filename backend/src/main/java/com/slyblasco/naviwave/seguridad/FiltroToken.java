package com.slyblasco.naviwave.seguridad;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Protege los datos (/api/...) y el audio en vivo para oyentes (/ws/audio-vivo/oyente).
 *
 * - Conexiones desde esta misma computadora: pasan siempre.
 * - Conexiones desde otra computadora: solo si mandan el token en el encabezado X-NaviWave-Token.
 *   Si no hay token configurado (naviwave.seguridad.token / variable NAVIWAVE_TOKEN), se rechazan todas:
 *   asi, sin configurar nada, el backend no queda abierto a la red.
 *
 * El emisor de audio (/ws/audio-vivo/emisor) tiene su propia regla: solo esta computadora (SoloConexionesLocales).
 *
 * OJO: el token viaja sin cifrar (HTTP). Sirve para una red de casa; para internet hace falta HTTPS.
 */
@Component
public class FiltroToken implements Filter {

    public static final String ENCABEZADO = "X-NaviWave-Token";

    private static final Logger log = LoggerFactory.getLogger(FiltroToken.class);

    private final byte[] token;

    public FiltroToken(@Value("${naviwave.seguridad.token:}") String token) {
        String limpio = token == null ? "" : token.trim();
        this.token = limpio.getBytes(StandardCharsets.UTF_8);
        if (limpio.isEmpty()) {
            log.warn("Sin token configurado (NAVIWAVE_TOKEN): solo se aceptan conexiones de esta misma computadora.");
        } else if (limpio.length() < 16) {
            log.warn("El token tiene menos de 16 caracteres: es facil de adivinar, usa uno mas largo.");
        }
    }

    @Override
    public void doFilter(ServletRequest req, ServletResponse res, FilterChain cadena)
            throws IOException, ServletException {
        HttpServletRequest peticion = (HttpServletRequest) req;
        HttpServletResponse respuesta = (HttpServletResponse) res;

        if (!requiereToken(peticion.getRequestURI()) || esLocal(peticion) || tokenValido(peticion)) {
            cadena.doFilter(req, res);
            return;
        }
        log.warn("Acceso rechazado a {} desde {}", peticion.getRequestURI(), peticion.getRemoteAddr());
        respuesta.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        respuesta.setContentType("text/plain;charset=UTF-8");
        respuesta.getWriter().write(token.length == 0
                ? "Este backend solo acepta conexiones locales (no hay token configurado)."
                : "Falta el token o es incorrecto (encabezado " + ENCABEZADO + ").");
    }

    private boolean requiereToken(String ruta) {
        return ruta.startsWith("/api/") || ruta.equals("/api") || ruta.startsWith("/ws/audio-vivo/oyente");
    }

    private boolean esLocal(HttpServletRequest peticion) {
        try {
            InetAddress remota = InetAddress.getByName(peticion.getRemoteAddr());
            if (remota.isLoopbackAddress()) return true;
            // Se conecta a su propia IP de red (por ejemplo 192.168.1.82 desde la misma maquina)
            return remota.equals(InetAddress.getByName(peticion.getLocalAddr()));
        } catch (UnknownHostException e) {
            return false;
        }
    }

    private boolean tokenValido(HttpServletRequest peticion) {
        if (token.length == 0) return false;
        String enviado = peticion.getHeader(ENCABEZADO);
        if (enviado == null) return false;
        // Comparacion de tiempo constante: no revela cuantos caracteres coinciden
        return MessageDigest.isEqual(token, enviado.trim().getBytes(StandardCharsets.UTF_8));
    }
}
