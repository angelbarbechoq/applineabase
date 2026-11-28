package com.example.dataacquisition.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Pedidos de la app al backend recolector (app.backend.url, misma PC) cuando la lectura de la app está apagada
 * (app.adquisicion.habilitada=false): la sirena y la captura al segundo las maneja el backend, y las pestañas de la app le
 * piden el estado y le mandan Silenciar, Probar, Guardar ahora y el aviso de que cambió la configuración.
 */
@Component
public class BackendCliente {

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final ObjectMapper json = new ObjectMapper();
    private final String url;
    private final boolean remoto;

    public BackendCliente(@Value("${app.backend.url:http://localhost:8081}") String url,
                          @Value("${app.adquisicion.habilitada:true}") boolean adquisicionHabilitada) {
        this.url = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        this.remoto = !adquisicionHabilitada;
    }

    /** true = la lectura la hace el backend: la sirena y la captura al segundo están allá. */
    public boolean remoto() {
        return remoto;
    }

    public ObjectMapper json() {
        return json;
    }

    public JsonNode get(String ruta) {
        return pedir(HttpRequest.newBuilder(URI.create(url + ruta)).GET());
    }

    public JsonNode post(String ruta) {
        return pedir(HttpRequest.newBuilder(URI.create(url + ruta)).POST(HttpRequest.BodyPublishers.noBody()));
    }

    /** Respuesta del backend; si no contesta o contesta con error, IllegalStateException con un texto para mostrar. */
    private JsonNode pedir(HttpRequest.Builder pedido) {
        HttpResponse<String> r;
        try {
            r = http.send(pedido.timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IllegalStateException("sin comunicación con el backend (" + url + ")");
        }
        JsonNode cuerpo;
        try {
            cuerpo = r.body() == null || r.body().isBlank() ? json.nullNode() : json.readTree(r.body());
        } catch (Exception e) {
            cuerpo = json.nullNode();
        }
        if (r.statusCode() / 100 != 2) {
            String error = cuerpo.hasNonNull("error") ? cuerpo.get("error").asText() : "el backend contestó " + r.statusCode();
            throw new IllegalStateException(error);
        }
        return cuerpo;
    }
}
