package com.example.generador.service;

import com.example.dataacquisition.RutaArchivosEnergia;
import com.example.generador.model.SenalesRed;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Con la lectura de la app apagada (app.adquisicion.habilitada=false): el estado de cada generador que deja el backend en
 * {@code C:\LineaBaseX\estado\generadores} en cada lectura (interruptores según el controlador, isla, selector y lista de
 * alarmas). Lo usan RedControladorService.estadoActual y HistorialEventosService.alarmasActivas en lugar de la memoria de
 * la lectura de la app, para la franja amarilla de isla o sin red de Generadores, la hora de la isla en Transformadores y
 * la cantidad de alarmas en la pestaña de cada generador. Una fila de más de {@link #SEGUNDOS_VIGENCIA} s no se usa.
 */
@Component
public class EstadoGeneradoresBackend {

    private static final Logger logger = LoggerFactory.getLogger(EstadoGeneradoresBackend.class);
    private static final DateTimeFormatter FECHA_ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    /** El backend lee los generadores cada minuto: con 3 min sin fila nueva (sin comunicación, backend caído) no se muestra. */
    static final long SEGUNDOS_VIGENCIA = 180;
    private static final long CACHE_MS = 5_000;

    private record Fila(LocalDateTime fecha, RedControladorService.EstadoActual red, List<String> alarmas) {
    }

    private final boolean activo;
    private volatile Map<String, Fila> filas = Map.of();
    private volatile long leidoMs;
    private boolean avisado;

    public EstadoGeneradoresBackend(@Value("${app.adquisicion.habilitada:true}") boolean adquisicionHabilitada) {
        this.activo = !adquisicionHabilitada;
    }

    /** true = la lectura de la app está apagada y el estado sale del archivo del backend. */
    public boolean activo() {
        return activo;
    }

    public RedControladorService.EstadoActual red(String generador) {
        Fila f = fila(generador);
        return f == null ? null : f.red();
    }

    public List<String> alarmas(String generador) {
        Fila f = fila(generador);
        return f == null ? List.of() : f.alarmas();
    }

    private Fila fila(String generador) {
        long ms = System.currentTimeMillis();
        if (ms - leidoMs > CACHE_MS) {
            filas = leer();
            leidoMs = ms;
        }
        Fila f = filas.get(generador);
        if (f == null || Duration.between(f.fecha(), LocalDateTime.now()).getSeconds() > SEGUNDOS_VIGENCIA) return null;
        return f;
    }

    private Map<String, Fila> leer() {
        Path archivo = Path.of(RutaArchivosEnergia.BASE_PATH, "estado", "generadores");
        if (!Files.exists(archivo)) return Map.of();
        Map<String, Fila> r = new HashMap<>();
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:file:" + archivo.toString().replace('\\', '/') + "?mode=ro");
             ResultSet rs = c.createStatement().executeQuery("SELECT generador, fecha, red_estado, red_nombre, red_desde, isla, mcb, "
                     + "selector_isla, alarmas FROM generadores")) {
            while (rs.next()) {
                LocalDateTime fecha = LocalDateTime.parse(rs.getString(2), FECHA_ISO);
                String estado = rs.getString(3);
                RedControladorService.EstadoActual red = null;
                if (estado != null) {
                    String desde = rs.getString(5);
                    int mcb = rs.getInt(7);
                    Boolean mcbCerrado = rs.wasNull() ? null : mcb == 1;
                    red = new RedControladorService.EstadoActual(SenalesRed.Estado.valueOf(estado), rs.getString(4),
                            desde == null ? null : LocalDateTime.parse(desde, FECHA_ISO), rs.getInt(6) == 1, mcbCerrado, rs.getInt(8) == 1);
                }
                String alarmas = rs.getString(9);
                r.put(rs.getString(1), new Fila(fecha, red, alarmas == null || alarmas.isEmpty() ? List.of()
                        : Arrays.asList(alarmas.split("\n"))));
            }
            avisado = false;
        } catch (Exception e) {
            if (!avisado) logger.warn("No se pudo leer el estado de los generadores del backend ({}): {}", archivo, e.getMessage());
            avisado = true;
            return filas;
        }
        return r;
    }
}
