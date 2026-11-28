package com.example.solar.service;

import com.example.franjahoraria.model.Franja;
import com.example.franjahoraria.service.FeriadoService;
import com.example.solar.service.FacturaEmpresaService.MesFactura;
import com.example.solar.service.SolisArchivosService.Datos;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Planta solar Llacao Nave 1 (Bodegas Llacao): arma lo que dibuja la ventana de la planta solar en Transformadores con
 * los informes de SolisCloud ({@link SolisArchivosService}) y la factura de la empresa ({@link FacturaEmpresaService}).
 * La planta inyecta a la red de media tensión de la empresa en otro punto: no pasa por el medidor principal de la
 * planta 1, pero la empresa descuenta esa inyección de la factura de la planta 1. Sin datos en vivo: el último día es el
 * último descargado.
 */
@Service
public class PlantaSolarService {

    /** Potencia pico instalada, según la ficha de la planta en SolisCloud (leída el 24-11-2026). */
    public static final int KWP = 841;
    /** Potencia nominal de cada inversor, según la cabecera de los informes ("Power:250000Wp"). */
    public static final int KW_INVERSOR = 250;
    private static final DateTimeFormatter DDMM = DateTimeFormatter.ofPattern("dd-MM");
    private static final DateTimeFormatter DDMMAAAA = DateTimeFormatter.ofPattern("dd-MM-yyyy");

    private final SolisArchivosService solis;
    private final FacturaEmpresaService factura;
    private final FeriadoService feriados;

    public PlantaSolarService(SolisArchivosService solis, FacturaEmpresaService factura, FeriadoService feriados) {
        this.solis = solis;
        this.factura = factura;
        this.feriados = feriados;
    }

    /** Para el diagrama: kWh del último día descargado. Vacío si no hay ningún archivo. */
    public Map<String, Object> resumen() {
        Datos d = solis.datos();
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("kwp", KWP);
        LocalDate ultimo = ultimoDia(d);
        if (ultimo != null) {
            r.put("dia", ultimo.format(DDMM));
            r.put("kwh", suma(d.kwhDia().get(ultimo)));
        }
        return r;
    }

    /** Todo lo de la ventana menos las curvas, que se piden de a un día. */
    public Map<String, Object> ventana() {
        Datos d = solis.datos();
        FacturaEmpresaService.Resultado f = factura.leer();
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("kwp", KWP);
        v.put("kwInversor", KW_INVERSOR);
        List<Map<String, Object>> inv = new ArrayList<>();
        for (String sn : d.inversores()) inv.add(Map.of("sn", sn, "corto", "…" + sn.substring(Math.max(0, sn.length() - 3))));
        v.put("inversores", inv);

        List<Map<String, Object>> dias = new ArrayList<>();
        d.kwhDia().forEach((dia, kwh) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("f", dia.toString());
            m.put("kwh", porInversor(d.inversores(), kwh));
            m.put("curva", d.curvas().containsKey(dia));
            dias.add(m);
        });
        v.put("dias", dias);
        // Meses sin ningún día en los informes mensuales: su total del informe anual.
        Set<YearMonth> conDias = new java.util.HashSet<>();
        d.kwhDia().keySet().forEach(x -> conDias.add(YearMonth.from(x)));
        Map<String, Object> anual = new TreeMap<>();
        d.kwhMesAnual().forEach((ym, kwh) -> { if (!conDias.contains(ym)) anual.put(ym.toString(), porInversor(d.inversores(), kwh)); });
        v.put("mesesAnual", anual);

        // Potencia media de cada entrada de 10:00 a 14:00 del último día con informe de 5 minutos.
        LocalDate diaMppt = d.mppt().keySet().stream().max(LocalDate::compareTo).orElse(null);
        if (diaMppt != null) {
            List<List<Double>> kw = new ArrayList<>();
            for (String sn : d.inversores()) {
                double[] s = d.mppt().get(diaMppt).get(sn);
                List<Double> l = new ArrayList<>();
                for (int k = 0; k < 12; k++) l.add(s == null || s[12] == 0 ? null : redondear(s[k] / s[12], 2));
                kw.add(l);
            }
            v.put("mppt", Map.of("f", diaMppt.format(DDMMAAAA), "kw", kw));
        }

        List<Map<String, Object>> emp = new ArrayList<>();
        for (MesFactura m : f.meses().values()) {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("mes", m.mes().toString());
            e.put("factura", m.conFactura());
            e.put("inyectado", m.inyectado());
            e.put("descuento", m.descuento());
            e.put("real", m.real());
            e.put("teorico", m.teorico());
            e.put("consumo", m.consumo());
            emp.add(e);
        }
        v.put("empresa", emp);
        v.put("franjas", franjas(d));
        LocalDate ultimo = ultimoDia(d);
        v.put("hasta", ultimo == null ? null : ultimo.format(DDMMAAAA));
        List<String> errores = new ArrayList<>(d.errores());
        errores.addAll(f.errores());
        if (f.libros().isEmpty()) errores.add("No se encontró el libro de medición en " + FacturaEmpresaService.CARPETA);
        v.put("errores", errores);
        return v;
    }

    /** Potencia de cada inversor cada 5 minutos de un día: m = minuto del día, kw = una lista por inversor. */
    public Map<String, Object> curva(LocalDate dia) {
        Datos d = solis.datos();
        Map<String, TreeMap<Integer, Double>> c = d.curvas().get(dia);
        Map<String, Object> r = new LinkedHashMap<>();
        if (c == null) return r;
        TreeMap<Integer, Boolean> tramos = new TreeMap<>();
        c.values().forEach(t -> t.keySet().forEach(k -> tramos.put(k, true)));
        List<Integer> minutos = new ArrayList<>(tramos.keySet());
        List<List<Double>> kw = new ArrayList<>();
        for (String sn : d.inversores()) {
            TreeMap<Integer, Double> t = c.get(sn);
            List<Double> l = new ArrayList<>();
            for (int m : minutos) l.add(t == null || t.get(m) == null ? null : redondear(t.get(m), 1));
            kw.add(l);
        }
        r.put("m", minutos);
        r.put("kw", kw);
        return r;
    }

    /**
     * Generado por franja horaria de cada mes, con la curva de 5 minutos: cada lectura (kW medio del tramo) por 5/60 h cae
     * en la franja de la mitad de su tramo, según el día (sábado, domingo o feriado cargado en la app = día especial). La
     * parte de cada franja se aplica al kWh del día (el contador del inversor), para que el mes sume lo mismo que los
     * informes. Si el mes no tiene la curva de todos sus días, lo dice (diasCurva de diasMes).
     */
    private Map<String, Object> franjas(Datos d) {
        Map<String, Object> salida = new TreeMap<>();
        if (d.curvas().isEmpty()) return salida;
        LocalDate desde = d.curvas().keySet().stream().min(LocalDate::compareTo).get();
        LocalDate hasta = d.curvas().keySet().stream().max(LocalDate::compareTo).get();
        Set<LocalDate> feriadosRango = feriados.fechasEntre(desde, hasta);
        Map<YearMonth, double[]> porMes = new TreeMap<>();
        Map<YearMonth, int[]> cuenta = new TreeMap<>();
        d.kwhDia().forEach((dia, kwh) -> cuenta.computeIfAbsent(YearMonth.from(dia), x -> new int[2])[1]++);
        d.curvas().forEach((dia, porInv) -> {
            boolean especial = Franja.finDeSemana(dia) || feriadosRango.contains(dia);
            double[] parte = new double[4];
            porInv.values().forEach(t -> t.forEach((m, kw) -> {
                LocalDateTime mitad = dia.atStartOfDay().plusSeconds(Math.max(0, (long) ((m - 2.5) * 60)));
                parte[Franja.de(mitad, especial).ordinal()] += kw * 5 / 60.0;
            }));
            double integrado = parte[0] + parte[1] + parte[2] + parte[3];
            Double contador = suma(d.kwhDia().get(dia));
            double escala = contador != null && integrado > 0 ? contador / integrado : 1;
            double[] mes = porMes.computeIfAbsent(YearMonth.from(dia), x -> new double[4]);
            for (int k = 0; k < 4; k++) mes[k] += parte[k] * escala;
            cuenta.computeIfAbsent(YearMonth.from(dia), x -> new int[2])[0]++;
        });
        porMes.forEach((ym, kwh) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            List<Double> l = new ArrayList<>();
            for (double x : kwh) l.add(redondear(x, 1));
            m.put("kwh", l);
            m.put("diasCurva", cuenta.get(ym)[0]);
            m.put("diasMes", Math.max(cuenta.get(ym)[1], cuenta.get(ym)[0]));
            salida.put(ym.toString(), m);
        });
        return salida;
    }

    private static LocalDate ultimoDia(Datos d) {
        return d.kwhDia().keySet().stream().max(LocalDate::compareTo).orElse(null);
    }

    private static List<Double> porInversor(List<String> inversores, Map<String, Double> kwh) {
        List<Double> l = new ArrayList<>();
        for (String sn : inversores) l.add(kwh == null || kwh.get(sn) == null ? null : redondear(kwh.get(sn), 1));
        return l;
    }

    private static Double suma(Map<String, Double> kwh) {
        if (kwh == null || kwh.isEmpty()) return null;
        return redondear(kwh.values().stream().mapToDouble(Double::doubleValue).sum(), 1);
    }

    private static double redondear(double v, int decimales) {
        double f = Math.pow(10, decimales);
        return Math.round(v * f) / f;
    }
}
