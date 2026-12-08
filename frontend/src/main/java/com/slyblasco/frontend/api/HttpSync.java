package com.slyblasco.frontend.api;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

public class HttpSync {

    private static final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    /**
     * Prueba una direccion y un token SIN guardarlos (boton "Probar" del dialogo de conexion).
     * Devuelve un texto para mostrarle al usuario. Tarda hasta ~5 s: llamar desde un hilo de fondo.
     */
    public static String probarConexion(String servidor, String token) {
        try {
            HttpRequest.Builder constructor = HttpRequest.newBuilder()
                    .uri(URI.create(ConfiguracionServidor.httpBase(servidor) + "/api/barcos/24hours"))
                    .timeout(Duration.ofSeconds(5))
                    .GET();
            if (token != null && !token.isBlank()) constructor.header(ConfiguracionServidor.ENCABEZADO_TOKEN, token.trim());
            HttpClient rapido = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            HttpResponse<String> respuesta = rapido.send(constructor.build(), HttpResponse.BodyHandlers.ofString());
            return switch (respuesta.statusCode()) {
                case 200 -> "Conexion correcta.";
                case 401 -> (token == null || token.isBlank())
                        ? "El backend pide token: esta pantalla esta en otra computadora."
                        : "El token no es correcto.";
                default -> "El backend respondio con codigo " + respuesta.statusCode() + ".";
            };
        } catch (IllegalArgumentException e) {
            return "La direccion no es valida.";
        } catch (java.net.http.HttpTimeoutException e) {   // incluye HttpConnectTimeoutException
            return "No responde: revisa la IP y que el backend este prendido.";
        } catch (java.net.ConnectException e) {
            return "Conexion rechazada: en esa IP no hay backend en ese puerto.";
        } catch (IOException e) {
            return "No se pudo conectar: " + e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "Prueba interrumpida.";
        }
    }

    /** GET a esa direccion, con el token si hay (lo pide el backend cuando la pantalla esta en otra computadora). */
    private static HttpRequest peticion(String url) {
        HttpRequest.Builder constructor = HttpRequest.newBuilder().uri(URI.create(url)).GET();
        String token = ConfiguracionServidor.token();
        if (!token.isEmpty()) constructor.header(ConfiguracionServidor.ENCABEZADO_TOKEN, token);
        return constructor.build();
    }

    public String apiRequest(String url) {

        try {
            HttpRequest request = peticion(url);
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200){
                return response.body();
            } else {
                System.err.println("El servidor respondio con codigo: " + response.statusCode()
                        + (response.statusCode() == 401 ? " (revisa el token con el boton \"Conexion...\")" : ""));
                return "";
            }
        } catch (IOException e) {
            System.err.println("Error de network: ");
            e.printStackTrace();
        } catch (InterruptedException e) {
            System.err.println("La solicitud fue interrumpida: " + e.getMessage());
            Thread.currentThread().interrupt();
        }
        return "";
    }

    /** Guarda directamente en un archivo lo que responda el servidor (para audios, que son binarios). */
    public boolean apiDownload(String url, Path destino) {
        try {
            HttpRequest request = peticion(url);
            HttpResponse<Path> response = client.send(request, HttpResponse.BodyHandlers.ofFile(destino));
            if (response.statusCode() == 200) {
                return true;
            }
            System.err.println("El servidor respondio con codigo: " + response.statusCode());
            Files.deleteIfExists(destino);   // lo descargado seria un mensaje de error, no un audio
        } catch (IOException e) {
            System.err.println("Error de network: " + e.getMessage());
        } catch (InterruptedException e) {
            System.err.println("La descarga fue interrumpida: " + e.getMessage());
            Thread.currentThread().interrupt();
        }
        return false;
    }
}