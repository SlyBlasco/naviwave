package com.slyblasco.frontend.api;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Direccion del backend y token de acceso. Se leen del archivo naviwave.properties (en la carpeta
 * desde donde se ejecuta la pantalla) y se pueden cambiar desde la pantalla (boton "Conexion"),
 * que los guarda en ese mismo archivo. Si el archivo no existe, se usa localhost:8080 sin token.
 *
 * Ejemplo del contenido de naviwave.properties:
 *     servidor=192.168.1.50:8080
 *     token=el-mismo-valor-que-NAVIWAVE_TOKEN-en-el-backend
 *
 * El token solo hace falta si la pantalla corre en OTRA computadora que el backend.
 */
public final class ConfiguracionServidor {

    /** Encabezado HTTP donde viaja el token (el backend lo revisa en FiltroToken). */
    public static final String ENCABEZADO_TOKEN = "X-NaviWave-Token";

    public static final String POR_DEFECTO = "localhost:8080";

    private static final Path ARCHIVO = Path.of("naviwave.properties");

    // volatile: se leen desde los hilos de fondo (llamadas HTTP) y se cambian desde la interfaz
    private static volatile String servidor;
    private static volatile String token;

    static {
        Properties propiedades = leerArchivo();
        servidor = limpiar(propiedades.getProperty("servidor", POR_DEFECTO));
        token = propiedades.getProperty("token", "").trim();
        System.out.println("Servidor del backend: " + servidor);
    }

    private ConfiguracionServidor() {
    }

    /** host:puerto, por ejemplo 192.168.1.50:8080 */
    public static String servidor() {
        return servidor;
    }

    /** Por ejemplo: http://192.168.1.50:8080 */
    public static String httpBase() {
        return httpBase(servidor);
    }

    public static String httpBase(String servidor) {
        return "http://" + servidor;
    }

    /** Por ejemplo: ws://192.168.1.50:8080 */
    public static String wsBase() {
        return "ws://" + servidor;
    }

    /** Token de acceso, o "" si no hay. */
    public static String token() {
        return token;
    }

    /**
     * Cambia la direccion y el token y los guarda en naviwave.properties.
     * Los cambios aplican desde la siguiente llamada al backend.
     */
    public static synchronized void guardar(String nuevoServidor, String nuevoToken) throws IOException {
        String limpio = limpiar(nuevoServidor);
        String error = validarServidor(limpio);
        if (error != null) throw new IllegalArgumentException(error);
        String tokenLimpio = nuevoToken == null ? "" : nuevoToken.trim();

        try (Writer escritor = Files.newBufferedWriter(ARCHIVO, StandardCharsets.UTF_8)) {
            escritor.write("""
                    # Configuracion de la pantalla de NaviWave. Se puede cambiar desde el boton "Conexion".
                    # servidor: direccion del backend, como IP:puerto (localhost:8080 si esta en esta computadora)
                    # token: solo si el backend esta en OTRA computadora; el mismo valor que su NAVIWAVE_TOKEN
                    """);
            Properties propiedades = new Properties();
            propiedades.setProperty("servidor", limpio);
            propiedades.setProperty("token", tokenLimpio);
            // store() escapa los caracteres especiales; la fecha que agrega como comentario no estorba
            propiedades.store(escritor, null);
        }
        servidor = limpio;
        token = tokenLimpio;
        System.out.println("Configuracion guardada en " + ARCHIVO.toAbsolutePath() + ". Servidor: " + limpio);
    }

    /** Devuelve un mensaje si la direccion no tiene la forma host:puerto, o null si esta bien. */
    public static String validarServidor(String texto) {
        String limpio = limpiar(texto == null ? "" : texto);
        int dosPuntos = limpio.lastIndexOf(':');
        if (dosPuntos <= 0 || dosPuntos == limpio.length() - 1) {
            return "Escribe la direccion como IP:puerto, por ejemplo 192.168.1.50:8080";
        }
        String host = limpio.substring(0, dosPuntos);
        if (host.contains(" ") || host.contains("/")) {
            return "La IP o nombre del servidor no puede tener espacios ni '/'";
        }
        try {
            int puerto = Integer.parseInt(limpio.substring(dosPuntos + 1));
            if (puerto < 1 || puerto > 65535) return "El puerto debe estar entre 1 y 65535";
        } catch (NumberFormatException e) {
            return "El puerto debe ser un numero, por ejemplo 8080";
        }
        return null;
    }

    private static Properties leerArchivo() {
        Properties propiedades = new Properties();
        if (Files.isRegularFile(ARCHIVO)) {
            try (Reader lector = Files.newBufferedReader(ARCHIVO, StandardCharsets.UTF_8)) {
                propiedades.load(lector);
            } catch (IOException e) {
                System.err.println("No se pudo leer " + ARCHIVO.toAbsolutePath() + ": " + e.getMessage());
            }
        } else {
            System.out.println("No hay " + ARCHIVO.toAbsolutePath() + ": se usa " + POR_DEFECTO);
        }
        return propiedades;
    }

    /** Deja solo "host:puerto": quita espacios, un "http://" por error y la barra final. */
    public static String limpiar(String texto) {
        String limpio = texto.trim();
        if (limpio.toLowerCase().startsWith("https://") || limpio.toLowerCase().startsWith("wss://")) {
            System.err.println("Aviso: todavia no hay soporte para HTTPS; se usara HTTP normal.");
        }
        limpio = limpio.replaceFirst("(?i)^(https?|wss?)://", "");
        while (limpio.endsWith("/")) {
            limpio = limpio.substring(0, limpio.length() - 1);
        }
        return limpio.isEmpty() ? POR_DEFECTO : limpio;
    }
}
