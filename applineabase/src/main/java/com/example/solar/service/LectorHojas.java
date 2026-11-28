package com.example.solar.service;

import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;
import java.io.File;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Recorre las filas de todas las hojas de un Excel, sea .xls (Excel 97-2003, el que hoy exporta SolisCloud, con Apache
 * POI) o .xlsx (ZIP + XML, sin librerías, como el resto de los Excel de la app). Así, si SolisCloud pasa a exportar en
 * .xlsx, se sigue leyendo igual. Cada fila llega como lista de textos por columna (0 = A); celda vacía = "".
 * Los números van con punto decimal y sin formato; las fechas de Excel como "dd/MM/yyyy HH:mm:ss".
 */
public final class LectorHojas {

    /** Recibe cada fila de cada hoja, en orden. */
    public interface Fila {
        void fila(String hoja, int numero, List<String> celdas);
    }

    private static final DateTimeFormatter FECHA = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss");

    private LectorHojas() {
    }

    public static void leer(File archivo, Fila destino) throws Exception {
        leer(archivo, h -> true, destino);
    }

    /** Solo las hojas que cumplen el filtro (en un libro grande evita recorrer las demás). */
    public static void leer(File archivo, Predicate<String> hojas, Fila destino) throws Exception {
        String n = archivo.getName().toLowerCase();
        if (n.endsWith(".xlsx")) leerXlsx(archivo, hojas, destino);
        else leerXls(archivo, hojas, destino);
    }

    // ---------------- .xls ----------------

    private static void leerXls(File archivo, Predicate<String> filtro, Fila destino) throws Exception {
        try (POIFSFileSystem fs = new POIFSFileSystem(archivo, true); HSSFWorkbook wb = new HSSFWorkbook(fs)) {
            for (Sheet hoja : wb) {
                if (!filtro.test(hoja.getSheetName())) continue;
                for (Row r : hoja) {
                    List<String> celdas = new ArrayList<>();
                    for (int c = 0; c < r.getLastCellNum(); c++) celdas.add(texto(r.getCell(c)));
                    destino.fila(hoja.getSheetName(), r.getRowNum() + 1, celdas);
                }
            }
        }
    }

    private static String texto(Cell c) {
        if (c == null) return "";
        CellType t = c.getCellType() == CellType.FORMULA ? c.getCachedFormulaResultType() : c.getCellType();
        return switch (t) {
            case STRING -> c.getStringCellValue().trim();
            case NUMERIC -> DateUtil.isCellDateFormatted(c)
                    ? c.getLocalDateTimeCellValue().format(FECHA) : numero(c.getNumericCellValue());
            case BOOLEAN -> String.valueOf(c.getBooleanCellValue());
            default -> "";
        };
    }

    private static String numero(double v) {
        return BigDecimal.valueOf(v).stripTrailingZeros().toPlainString();
    }

    // ---------------- .xlsx ----------------

    private static void leerXlsx(File archivo, Predicate<String> filtro, Fila destino) throws Exception {
        XMLInputFactory xf = XMLInputFactory.newInstance();
        xf.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        try (ZipFile zip = new ZipFile(archivo)) {
            List<String> textos = textosCompartidos(zip, xf);
            for (Map.Entry<String, String> hoja : hojas(zip, xf).entrySet()) {
                if (!filtro.test(hoja.getKey())) continue;
                ZipEntry e = zip.getEntry(hoja.getValue());
                if (e == null) continue;
                try (InputStream in = zip.getInputStream(e)) {
                    XMLStreamReader r = xf.createXMLStreamReader(in);
                    Map<Integer, String> fila = new HashMap<>();
                    int nFila = 0, col = 0;
                    String tipo = null;
                    StringBuilder valor = null;
                    while (r.hasNext()) {
                        int ev = r.next();
                        if (ev == XMLStreamConstants.START_ELEMENT) {
                            switch (r.getLocalName()) {
                                case "row" -> {
                                    fila.clear();
                                    String rr = r.getAttributeValue(null, "r");
                                    nFila = rr == null ? nFila + 1 : Integer.parseInt(rr);
                                    col = 0;
                                }
                                case "c" -> {
                                    String ref = r.getAttributeValue(null, "r");
                                    col = ref == null ? col + 1 : columna(ref);
                                    tipo = r.getAttributeValue(null, "t");
                                }
                                case "v", "t" -> valor = new StringBuilder();
                                default -> { }
                            }
                        } else if (ev == XMLStreamConstants.CHARACTERS && valor != null) {
                            valor.append(r.getText());
                        } else if (ev == XMLStreamConstants.END_ELEMENT) {
                            switch (r.getLocalName()) {
                                case "v", "t" -> {
                                    if (valor != null) {
                                        String v = valor.toString();
                                        if ("s".equals(tipo)) {
                                            int k = Integer.parseInt(v.trim());
                                            v = k < textos.size() ? textos.get(k) : "";
                                        }
                                        fila.merge(col, v.trim(), String::concat);
                                    }
                                    valor = null;
                                }
                                case "row" -> {
                                    int max = fila.keySet().stream().mapToInt(Integer::intValue).max().orElse(-1);
                                    List<String> celdas = new ArrayList<>();
                                    for (int c = 0; c <= max; c++) celdas.add(fila.getOrDefault(c, ""));
                                    destino.fila(hoja.getKey(), nFila, celdas);
                                }
                                default -> { }
                            }
                        }
                    }
                    r.close();
                }
            }
        }
    }

    /** "AB12" -> 27 (A = 0). */
    static int columna(String ref) {
        int n = 0;
        for (char ch : ref.toCharArray()) {
            if (!Character.isLetter(ch)) break;
            n = n * 26 + (Character.toUpperCase(ch) - 'A' + 1);
        }
        return n - 1;
    }

    /** Nombre de cada hoja -> su archivo dentro del ZIP, en el orden del libro. */
    static Map<String, String> hojas(ZipFile zip, XMLInputFactory xf) throws Exception {
        Map<String, String> rels = new HashMap<>();
        ZipEntry er = zip.getEntry("xl/_rels/workbook.xml.rels");
        if (er != null) {
            try (InputStream in = zip.getInputStream(er)) {
                XMLStreamReader r = xf.createXMLStreamReader(in);
                while (r.hasNext()) {
                    if (r.next() == XMLStreamConstants.START_ELEMENT && r.getLocalName().equals("Relationship")) {
                        String destino = r.getAttributeValue(null, "Target");
                        destino = destino.startsWith("/") ? destino.substring(1) : "xl/" + destino;
                        rels.put(r.getAttributeValue(null, "Id"), destino);
                    }
                }
                r.close();
            }
        }
        Map<String, String> hojas = new LinkedHashMap<>();
        try (InputStream in = zip.getInputStream(zip.getEntry("xl/workbook.xml"))) {
            XMLStreamReader r = xf.createXMLStreamReader(in);
            while (r.hasNext()) {
                if (r.next() == XMLStreamConstants.START_ELEMENT && r.getLocalName().equals("sheet")) {
                    String nombre = r.getAttributeValue(null, "name"), id = null;
                    for (int i = 0; i < r.getAttributeCount(); i++) {
                        if (r.getAttributeLocalName(i).equals("id")) id = r.getAttributeValue(i);
                    }
                    if (id != null && rels.containsKey(id)) hojas.put(nombre, rels.get(id));
                }
            }
            r.close();
        }
        return hojas;
    }

    static List<String> textosCompartidos(ZipFile zip, XMLInputFactory xf) throws Exception {
        List<String> lista = new ArrayList<>();
        ZipEntry e = zip.getEntry("xl/sharedStrings.xml");
        if (e == null) return lista;
        try (InputStream in = zip.getInputStream(e)) {
            XMLStreamReader r = xf.createXMLStreamReader(in);
            StringBuilder b = null;
            boolean enT = false;
            while (r.hasNext()) {
                int ev = r.next();
                if (ev == XMLStreamConstants.START_ELEMENT) {
                    if (r.getLocalName().equals("si")) b = new StringBuilder();
                    else if (r.getLocalName().equals("t")) enT = true;
                } else if (ev == XMLStreamConstants.CHARACTERS && enT && b != null) {
                    b.append(r.getText());
                } else if (ev == XMLStreamConstants.END_ELEMENT) {
                    if (r.getLocalName().equals("t")) enT = false;
                    else if (r.getLocalName().equals("si") && b != null) lista.add(b.toString());
                }
            }
            r.close();
        }
        return lista;
    }

    /** Número de serie de Excel (días desde 1899-12-30) -> fecha y hora. */
    static LocalDateTime fechaExcel(double serie) {
        long segundos = Math.round(serie * 86400);
        return LocalDateTime.of(1899, 12, 30, 0, 0).plusSeconds(segundos);
    }
}
