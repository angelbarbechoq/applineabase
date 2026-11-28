package com.example.dataacquisition.service;

import com.example.dataacquisition.MaquinasVirtuales;
import com.example.dataacquisition.RutaArchivosEnergia;
import com.example.dataacquisition.event.SensorDataUpdateEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Temperatura del aeropuerto Mariscal Lamar de Cuenca (METAR SECU), solo lectura. La baja de internet y la guarda el
 * backend recolector (backendMySQLSGEn, clase TemperaturaAeropuerto) en la tabla
 * {@value MaquinasVirtuales#TEMPERATURA_AEROPUERTO} del archivo mensual de energia, columnas fecha y kwh (aqui °C),
 * una fila por reporte (cada hora). La app no consulta internet.
 *
 * <p>Para el grafico en vivo de Tiempo Real, cada 2 min mira la ultima fila de hoy y, si es nueva, la publica como
 * SensorDataUpdateEvent (mismo stream que los otros sensores de temperatura).
 */
@Service
public class TemperaturaAeropuertoService {

    private static final Logger logger = LoggerFactory.getLogger(TemperaturaAeropuertoService.class);

    public static final String TABLA = MaquinasVirtuales.TEMPERATURA_AEROPUERTO;

    private final ApplicationEventPublisher eventos;
    private volatile String ultimaPublicada;

    public TemperaturaAeropuertoService(ApplicationEventPublisher eventos) {
        this.eventos = eventos;
    }

    @Scheduled(initialDelay = 60_000L, fixedDelay = 120_000L)
    public void revisarNueva() {
        List<Map<String, Object>> hoy = lecturasDeHoy();
        if (hoy.isEmpty()) {
            return;
        }
        Map<String, Object> ultima = hoy.get(hoy.size() - 1);
        String fecha = (String) ultima.get("fecha");
        if (ultimaPublicada == null) {
            // Primera vuelta: lo de hoy ya lo carga el grafico al abrir; solo se recuerda.
            ultimaPublicada = fecha;
            return;
        }
        if (!fecha.equals(ultimaPublicada)) {
            ultimaPublicada = fecha;
            eventos.publishEvent(new SensorDataUpdateEvent(this, TABLA, (Double) ultima.get("kwh"), fecha, null));
        }
    }

    /** Lecturas de hoy (fecha y kwh = °C), desde el archivo mensual; vacio si no hay tabla todavia. */
    public List<Map<String, Object>> lecturasDeHoy() {
        List<Map<String, Object>> resultado = new ArrayList<>();
        LocalDate hoy = LocalDate.now();
        String ruta = RutaArchivosEnergia.construirRutaMensual(hoy.getYear(), hoy.getMonthValue(), false);
        if (!new File(ruta).exists()) {
            return resultado;
        }
        String prefijo = hoy.format(DateTimeFormatter.ofPattern("dd-MM-yyyy")) + " %";
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + ruta)) {
            try (ResultSet t = conn.getMetaData().getTables(null, null, TABLA, null)) {
                if (!t.next()) {
                    return resultado;
                }
            }
            try (PreparedStatement ps = conn.prepareStatement("SELECT fecha, kwh FROM " + TABLA + " WHERE fecha LIKE ? ORDER BY fecha")) {
                ps.setString(1, prefijo);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> fila = new HashMap<>();
                        fila.put("fecha", rs.getString("fecha"));
                        fila.put("kwh", rs.getDouble("kwh"));
                        resultado.add(fila);
                    }
                }
            }
        } catch (Exception e) {
            logger.warn("Temperatura del aeropuerto: no se pudo leer {}: {}", ruta, e.getMessage());
        }
        return resultado;
    }
}
