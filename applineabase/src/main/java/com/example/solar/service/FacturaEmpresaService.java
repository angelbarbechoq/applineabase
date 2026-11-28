package com.example.solar.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.File;
import java.text.Normalizer;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Factura de la empresa eléctrica de la planta 1, mes a mes, desde la hoja $EERCS del libro de medición del año
 * ("10MedicionOctubre26.xlsx", el de mes más alto de cada año; misma carpeta y criterio que la hoja de lotes). Una fila
 * por mes de consumo (columna B = Enero ... Diciembre); las columnas se buscan por su título en la fila de MES:
 * <ul>
 * <li>los cuatro " kWh" = consumo facturado por franja A, B, C y D,</li>
 * <li>"Precio Total Facturado" = consumo por la tarifa de cada franja, "Precio real facturado" = lo cobrado,</li>
 * <li>"Ahorro" = descuento por la energía de la planta solar Llacao (cuadra con la hoja FACT P 1 de la empresa),</li>
 * <li>"kWh inyectado A" ... "kWh inyectado D" = inyección de la planta solar según la empresa (hoja FACT P 1).</li>
 * </ul>
 * Un mes sin "Precio real facturado" no tiene factura: no tiene descuento ni inyección.
 * Se lee en memoria y se vuelve a leer solo si el libro cambió.
 */
@Service
public class FacturaEmpresaService {

    private static final Logger log = LoggerFactory.getLogger(FacturaEmpresaService.class);

    public static final String CARPETA = "C:/LineaBaseX/datos/lineabase";
    private static final Pattern ARCHIVO = Pattern.compile("^(\\d{2})Medicion[A-Za-z]+(\\d{2})\\.xlsx$", Pattern.CASE_INSENSITIVE);
    private static final String HOJA = "$EERCS";
    private static final List<String> MESES = List.of("enero", "febrero", "marzo", "abril", "mayo", "junio", "julio",
            "agosto", "septiembre", "octubre", "noviembre", "diciembre");

    /** Un mes de la factura. inyectado = kWh por franja A..D (null si no está cargado); los USD, null si no hay factura. */
    public record MesFactura(YearMonth mes, double[] consumo, Double teorico, Double real, Double descuento,
                             double[] inyectado) {
        public boolean conFactura() {
            return real != null;
        }
    }

    public record Resultado(Map<YearMonth, MesFactura> meses, List<String> libros, List<String> errores) {
    }

    private final Map<String, Long> leidos = new HashMap<>();
    private Resultado ultimo = new Resultado(Map.of(), List.of(), List.of());

    public synchronized Resultado leer() {
        Map<Integer, File> libros = librosPorAnio();
        Map<String, Long> firma = new HashMap<>();
        libros.values().forEach(f -> firma.put(f.getAbsolutePath(), f.lastModified() * 31 + f.length()));
        if (firma.equals(leidos) && !ultimo.libros().isEmpty()) return ultimo;

        Map<YearMonth, MesFactura> meses = new TreeMap<>();
        List<String> errores = new ArrayList<>();
        for (Map.Entry<Integer, File> e : libros.entrySet()) {
            try {
                meses.putAll(leerLibro(e.getValue(), e.getKey()));
            } catch (Exception ex) {
                log.warn("Factura de la empresa: no se pudo leer {} de {}: {}", HOJA, e.getValue().getName(), ex.toString());
                errores.add(e.getValue().getName() + ": " + ex.getMessage());
            }
        }
        leidos.clear();
        leidos.putAll(firma);
        ultimo = new Resultado(meses, libros.values().stream().map(File::getName).toList(), errores);
        return ultimo;
    }

    /** De cada año, el libro de mes más alto (los borradores " - ..." no entran por el patrón del nombre). */
    private static Map<Integer, File> librosPorAnio() {
        File[] fs = new File(CARPETA).listFiles();
        Map<Integer, File> porAnio = new TreeMap<>();
        Map<Integer, Integer> mesDe = new HashMap<>();
        if (fs == null) return porAnio;
        for (File f : fs) {
            Matcher m = ARCHIVO.matcher(f.getName());
            if (!f.isFile() || !m.matches()) continue;
            int mes = Integer.parseInt(m.group(1)), anio = 2000 + Integer.parseInt(m.group(2));
            if (mes > mesDe.getOrDefault(anio, 0)) {
                mesDe.put(anio, mes);
                porAnio.put(anio, f);
            }
        }
        return porAnio;
    }

    private static Map<YearMonth, MesFactura> leerLibro(File libro, int anio) throws Exception {
        Map<YearMonth, MesFactura> salida = new TreeMap<>();
        Map<String, List<Integer>> titulos = new HashMap<>();
        boolean[] hayHoja = {false};
        LectorHojas.leer(libro, h -> h.equalsIgnoreCase(HOJA), (hoja, numero, celdas) -> {
            hayHoja[0] = true;
            String b = celdas.size() > 1 ? normal(celdas.get(1)) : "";
            if (titulos.isEmpty()) {
                if (!b.equals("mes")) return;
                for (int i = 0; i < celdas.size(); i++) titulos.computeIfAbsent(normal(celdas.get(i)), k -> new ArrayList<>()).add(i);
                return;
            }
            int mes = MESES.indexOf(b) + 1;
            // Solo la primera tabla de meses (debajo, la hoja repite los meses en la tabla de costos por turno).
            if (mes == 0 || salida.containsKey(YearMonth.of(anio, mes))) return;
            List<Integer> kwh = titulos.getOrDefault("kwh", List.of());
            double[] consumo = new double[4];
            for (int k = 0; k < 4 && k < kwh.size(); k++) consumo[k] = valor(celdas, kwh.get(k), 0.0);
            Double real = valor(celdas, primera(titulos, "precio real facturado"), null);
            Double teorico = valor(celdas, primera(titulos, "precio total facturado"), null);
            Double ahorro = real == null ? null : valor(celdas, primera(titulos, "ahorro"), null);
            double[] iny = new double[4];
            boolean hayIny = false;
            for (int k = 0; k < 4; k++) {
                Double v = real == null ? null : valor(celdas, primera(titulos, "kwh inyectado " + "abcd".charAt(k)), null);
                if (v != null) { iny[k] = v; hayIny = true; }
            }
            salida.put(YearMonth.of(anio, mes), new MesFactura(YearMonth.of(anio, mes), consumo, teorico, real, ahorro,
                    hayIny ? iny : null));
        });
        if (!hayHoja[0]) throw new IllegalStateException("no tiene la hoja " + HOJA);
        if (titulos.isEmpty()) throw new IllegalStateException("la hoja " + HOJA + " no tiene la fila de títulos con MES");
        return salida;
    }

    private static Integer primera(Map<String, List<Integer>> titulos, String nombre) {
        List<Integer> l = titulos.get(nombre);
        return l == null || l.isEmpty() ? null : l.get(0);
    }

    private static Double valor(List<String> celdas, Integer i, Double siVacio) {
        if (i == null || i >= celdas.size()) return siVacio;
        String s = celdas.get(i).trim();
        if (s.isEmpty()) return siVacio;
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return siVacio;
        }
    }

    /** Minúsculas, sin tildes y con un solo espacio: " kWh" -> "kwh", "Inyección" -> "inyeccion". */
    static String normal(String s) {
        String n = Normalizer.normalize(s == null ? "" : s, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return n.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }
}
