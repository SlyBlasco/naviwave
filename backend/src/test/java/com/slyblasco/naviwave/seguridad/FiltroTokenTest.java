package com.slyblasco.naviwave.seguridad;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FiltroTokenTest {

    private static final String TOKEN = "token-de-prueba-1234567890";

    /** Devuelve el codigo HTTP: 200 si el filtro dejo pasar la peticion, 401 si la rechazo. */
    private int pedir(String tokenServidor, String ruta, String ipCliente, String tokenEnviado) throws Exception {
        MockHttpServletRequest peticion = new MockHttpServletRequest("GET", ruta);
        peticion.setRemoteAddr(ipCliente);
        peticion.setLocalAddr("192.168.1.82");
        if (tokenEnviado != null) peticion.addHeader(FiltroToken.ENCABEZADO, tokenEnviado);
        MockHttpServletResponse respuesta = new MockHttpServletResponse();
        new FiltroToken(tokenServidor).doFilter(peticion, respuesta, new MockFilterChain());
        return respuesta.getStatus();
    }

    @Test
    void desdeEstaComputadoraPasaSinToken() throws Exception {
        assertEquals(200, pedir("", "/api/barcos", "127.0.0.1", null));
        assertEquals(200, pedir("", "/api/barcos", "0:0:0:0:0:0:0:1", null));
        assertEquals(200, pedir(TOKEN, "/api/barcos", "192.168.1.82", null));   // su propia IP de red
    }

    @Test
    void sinTokenConfiguradoSeRechazaTodoLoDeFuera() throws Exception {
        assertEquals(401, pedir("", "/api/barcos", "192.168.1.50", null));
        assertEquals(401, pedir("", "/api/barcos", "192.168.1.50", ""));
        assertEquals(401, pedir("", "/ws/audio-vivo/oyente", "192.168.1.50", null));
    }

    @Test
    void desdeFueraSoloConElTokenCorrecto() throws Exception {
        assertEquals(401, pedir(TOKEN, "/api/barcos", "192.168.1.50", null));
        assertEquals(401, pedir(TOKEN, "/api/barcos", "192.168.1.50", "otro-token"));
        assertEquals(401, pedir(TOKEN, "/api/audios/1/archivo", "192.168.1.50", TOKEN + "x"));
        assertEquals(200, pedir(TOKEN, "/api/barcos", "192.168.1.50", TOKEN));
        assertEquals(200, pedir(TOKEN, "/ws/audio-vivo/oyente", "192.168.1.50", TOKEN));
    }

    @Test
    void rutasQueNoSonDatosNoPidenToken() throws Exception {
        // El emisor tiene su propia regla (solo local) en SoloConexionesLocales
        assertEquals(200, pedir("", "/ws/audio-vivo/emisor", "192.168.1.50", null));
        assertEquals(200, pedir("", "/apiotra", "192.168.1.50", null));
    }
}
