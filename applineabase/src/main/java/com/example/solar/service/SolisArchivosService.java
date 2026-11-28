package com.example.solar.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.File;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Datos de la planta solar Llacao Nave 1 leídos directo de los informes de inversores que el usuario exporta a mano de
 * SolisCloud a {@link #CARPETA} (el acuerdo de usuario de SolisCloud prohíbe leerlo de forma automática). No se copian a
 * ninguna base: se guardan en memoria y cada archivo se vuelve a leer solo si cambió (fecha o tamaño). El nombre del
 * archivo no importa: el tipo de informe se reconoce por sus títulos de columna. Tipos:
 * <ul>
 * <li>mensual (kWh por día de cada inversor: "Time | Today Yield(kWh)", fecha dd/MM/yyyy),</li>
 * <li>anual (kWh por mes: "Monthly Yield(kWh)", fecha MM/yyyy; solo se usa para los meses sin informe mensual),</li>
 * <li>de 5 minutos, de un día o de un rango ("Total Inverter Power(W)": potencia de cada inversor y de cada entrada).</li>
 * </ul>
 * Cada hoja es un inversor (su número de serie).
 */
@Service
public class SolisArchivosService {

    private static final Logger log = LoggerFactory.getLogger(SolisArchivosService.class);

    public static final String CARPETA = "C:/LineaBaseX/datos/Solar";
    private static final Pattern DIA = Pattern.compile("^(\\d{2})/(\\d{2})/(\\d{4})(?:\\s+(\\d{2}):(\\d{2}):(\\d{2}))?.*");
    private static final Pattern MES = Pattern.compile("^(\\d{2})/(\\d{4})$");
    private static final Pattern SERIE = Pattern.compile("^\\d{8,}$");
    /** Ventana para la potencia media de cada entrada de paneles (pleno sol). */
    private static final int MPPT_DESDE = 10 * 60, MPPT_HASTA = 14 * 60;

    /** Lo leído de un archivo. */
    static final class Contenido {
        /** kWh por día de cada inversor, del informe mensual. */
        final Map<LocalDate, Map<String, Double>> diaMensual = new HashMap<>();
        /** kWh por día de cada inversor según el informe de 5 minutos (Today Yield al cerrar el día). */
        final Map<LocalDate, Map<String, Double>> diaCinco = new HashMap<>();
        /** kWh por mes de cada inversor, del informe anual. */
        final Map<YearMonth, Map<String, Double>> mesAnual = new HashMap<>();
        /** Potencia cada 5 minutos: día -> inversor -> minuto del día -> kW. */
        final Map<LocalDate, Map<String, TreeMap<Integer, Double>>> curvas = new HashMap<>();
        /** Suma y cantidad de lecturas de 10:00 a 14:00 de cada entrada: día -> inversor -> [12 sumas kW, cantidad]. */
        final Map<LocalDate, Map<String, double[]>> mppt = new HashMap<>();
        final TreeSet<String> inversores = new TreeSet<>();
    }

    private record EnMemoria(long modificado, long tamano, Contenido contenido) {
    }

    /** Todo junto, listo para consultar. */
    public record Datos(List<String> inversores,
                        Map<LocalDate, Map<String, Double>> kwhDia,
                        Map<YearMonth, Map<String, Double>> kwhMesAnual,
                        Map<LocalDate, Map<String, TreeMap<Integer, Double>>> curvas,
                        Map<LocalDate, Map<String, double[]>> mppt,
                        List<String> archivos, List<String> errores) {
    }

    private final Map<String, EnMemoria> memoria = new HashMap<>();
    private Datos ultimo;
    private String firma = "";

    /** Lee lo que haga falta de la carpeta y devuelve todo junto. */
    public synchronized Datos datos() {
        File[] fs = new File(CARPETA).listFiles(f -> f.isFile() && !f.getName().startsWith("~$")
                && (f.getName().toLowerCase().endsWith(".xls") || f.getName().toLowerCase().endsWith(".xlsx")));
        List<File> archivos = fs == null ? List.of() : new ArrayList<>(List.of(fs));
        // Los más nuevos al final: si dos archivos traen el mismo día, manda el último descargado.
        archivos.sort(Comparator.comparingLong(File::lastModified).thenComparing(File::getName));
        StringBuilder f = new StringBuilder();
        archivos.forEach(a -> f.append(a.getAbsolutePath()).append(a.lastModified()).append(a.length()).append('|'));
        if (ultimo != null && f.toString().equals(firma)) return ultimo;

        List<String> errores = new ArrayList<>();
        Map<String, EnMemoria> vigentes = new HashMap<>();
        for (File a : archivos) {
            String clave = a.getAbsolutePath();
            EnMemoria m = memoria.get(clave);
            if (m == null || m.modificado() != a.lastModified() || m.tamano() != a.length()) {
                try {
                    long t0 = System.currentTimeMillis();
                    m = new EnMemoria(a.lastModified(), a.length(), leer(a));
                    log.info("Planta solar: leído {} en {} ms", a.getName(), System.currentTimeMillis() - t0);
                } catch (Exception ex) {
                    log.warn("Planta solar: no se pudo leer {}: {}", a.getName(), ex.toString());
                    errores.add(a.getName() + ": " + ex.getMessage());
                    continue;
                }
            }
            vigentes.put(clave, m);
        }
        memoria.clear();
        memoria.putAll(vigentes);

        TreeSet<String> inversores = new TreeSet<>();
        Map<LocalDate, Map<String, Double>> diaCinco = new TreeMap<>(), diaMensual = new TreeMap<>();
        Map<YearMonth, Map<String, Double>> mesAnual = new TreeMap<>();
        Map<LocalDate, Map<String, TreeMap<Integer, Double>>> curvas = new TreeMap<>();
        Map<LocalDate, Map<String, double[]>> mppt = new TreeMap<>();
        for (File a : archivos) {
            EnMemoria m = vigentes.get(a.getAbsolutePath());
            if (m == null) continue;
            Contenido c = m.contenido();
            inversores.addAll(c.inversores);
            c.diaMensual.forEach((d, v) -> v.forEach((sn, kwh) -> diaMensual.computeIfAbsent(d, x -> new HashMap<>()).merge(sn, kwh, Math::max)));
            c.diaCinco.forEach((d, v) -> v.forEach((sn, kwh) -> diaCinco.computeIfAbsent(d, x -> new HashMap<>()).merge(sn, kwh, Math::max)));
            c.mesAnual.forEach((d, v) -> mesAnual.computeIfAbsent(d, x -> new HashMap<>()).putAll(v));
            c.curvas.forEach((d, v) -> curvas.computeIfAbsent(d, x -> new HashMap<>()).putAll(v));
            c.mppt.forEach((d, v) -> mppt.computeIfAbsent(d, x -> new HashMap<>()).putAll(v));
        }
        // kWh por día de cada inversor: el mayor entre el informe mensual y el de 5 minutos. Los dos son el contador del
        // día del inversor, que solo sube; un informe bajado a mitad del día trae menos (ej. el mensual de noviembre bajado
        // a media mañana del 27 traía 440,6 kWh y el de 5 minutos, bajado a la tarde, 2.677,7).
        Map<LocalDate, Map<String, Double>> kwhDia = new TreeMap<>();
        diaCinco.forEach((d, v) -> kwhDia.computeIfAbsent(d, x -> new HashMap<>()).putAll(v));
        diaMensual.forEach((d, v) -> v.forEach((sn, kwh) -> kwhDia.computeIfAbsent(d, x -> new HashMap<>()).merge(sn, kwh, Math::max)));

        ultimo = new Datos(new ArrayList<>(inversores), kwhDia, mesAnual, curvas, mppt,
                archivos.stream().map(File::getName).toList(), errores);
        firma = f.toString();
        return ultimo;
    }

    // ---------------- Lectura de un archivo ----------------

    private enum Tipo { MENSUAL, ANUAL, CINCO }

    static Contenido leer(File archivo) throws Exception {
        Contenido c = new Contenido();
        // Por hoja: tipo de informe y columnas, según la fila de títulos.
        Map<String, Tipo> tipos = new HashMap<>();
        Map<String, Map<String, Integer>> columnas = new HashMap<>();
        LectorHojas.leer(archivo, (hoja, numero, celdas) -> {
            String sn = hoja.trim();
            Tipo tipo = tipos.get(sn);
            if (tipo == null) {
                // ¿Es la fila de títulos?
                Map<String, Integer> col = new LinkedHashMap<>();
                for (int i = 0; i < celdas.size(); i++) col.putIfAbsent(celdas.get(i).trim(), i);
                if (!col.containsKey("Time")) return;
                Tipo t = col.containsKey("Total Inverter Power(W)") ? Tipo.CINCO
                        : col.containsKey("Monthly Yield(kWh)") ? Tipo.ANUAL
                        : col.containsKey("Today Yield(kWh)") ? Tipo.MENSUAL : null;
                if (t == null) return;
                tipos.put(sn, t);
                columnas.put(sn, col);
                return;
            }
            Map<String, Integer> col = columnas.get(sn);
            String tiempo = celda(celdas, col.get("Time"));
            if (tiempo.isEmpty()) return;
            // El número de serie: la columna "Inverter SN" si la hay, si no el nombre de la hoja.
            String serie = col.containsKey("Inverter SN") ? celda(celdas, col.get("Inverter SN")) : sn;
            if (!SERIE.matcher(serie).matches()) serie = sn;
            switch (tipo) {
                case MENSUAL -> {
                    LocalDate d = dia(tiempo);
                    Double v = num(celda(celdas, col.get("Today Yield(kWh)")));
                    if (d != null && v != null) {
                        c.diaMensual.computeIfAbsent(d, x -> new HashMap<>()).put(serie, v);
                        c.inversores.add(serie);
                    }
                }
                case ANUAL -> {
                    Matcher m = MES.matcher(tiempo);
                    Double v = num(celda(celdas, col.get("Monthly Yield(kWh)")));
                    if (m.matches() && v != null) {
                        c.mesAnual.computeIfAbsent(YearMonth.of(Integer.parseInt(m.group(2)), Integer.parseInt(m.group(1))),
                                x -> new HashMap<>()).put(serie, v);
                        c.inversores.add(serie);
                    }
                }
                case CINCO -> cinco(c, serie, tiempo, celdas, col);
            }
        });
        return c;
    }

    private static void cinco(Contenido c, String serie, String tiempo, List<String> celdas, Map<String, Integer> col) {
        Double w = num(celda(celdas, col.get("Total Inverter Power(W)")));
        LocalDateTime t = fechaHora(tiempo);
        if (t == null || w == null) return;
        LocalDate d = t.toLocalDate();
        double minutos = t.getHour() * 60 + t.getMinute() + t.getSecond() / 60.0;
        int tramo = (int) Math.round(minutos / 5.0) * 5;           // lectura redondeada a su tramo de 5 minutos
        c.inversores.add(serie);
        c.curvas.computeIfAbsent(d, x -> new HashMap<>()).computeIfAbsent(serie, x -> new TreeMap<>()).put(tramo, w / 1000.0);
        Double hoy = num(celda(celdas, col.get("Today Yield(kWh)")));
        if (hoy != null) c.diaCinco.computeIfAbsent(d, x -> new HashMap<>()).merge(serie, hoy, Math::max);
        if (tramo >= MPPT_DESDE && tramo < MPPT_HASTA) {
            double[] s = c.mppt.computeIfAbsent(d, x -> new HashMap<>()).computeIfAbsent(serie, x -> new double[13]);
            for (int k = 1; k <= 12; k++) {
                Double p = num(celda(celdas, col.get("DC Power PvMPPT" + k + "(W)")));
                if (p != null) s[k - 1] += p / 1000.0;
            }
            s[12]++;
        }
    }

    private static String celda(List<String> celdas, Integer i) {
        return i == null || i >= celdas.size() ? "" : celdas.get(i).trim();
    }

    /** "26/11/2026 05:56:12 (UTC-05:00)" (hora local de la planta) o número de Excel en un .xlsx. */
    private static LocalDateTime fechaHora(String s) {
        Matcher m = DIA.matcher(s);
        if (m.matches()) {
            if (m.group(4) == null) return null;
            return LocalDateTime.of(Integer.parseInt(m.group(3)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(1)),
                    Integer.parseInt(m.group(4)), Integer.parseInt(m.group(5)), Integer.parseInt(m.group(6)));
        }
        Double serie = num(s);
        return serie == null ? null : LectorHojas.fechaExcel(serie);
    }

    private static LocalDate dia(String s) {
        Matcher m = DIA.matcher(s);
        if (m.matches()) return LocalDate.of(Integer.parseInt(m.group(3)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(1)));
        Double serie = num(s);                                       // .xlsx con la fecha como número de Excel
        return serie == null ? null : LectorHojas.fechaExcel(serie).toLocalDate();
    }

    private static Double num(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            return Double.parseDouble(s.replace(",", "."));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
