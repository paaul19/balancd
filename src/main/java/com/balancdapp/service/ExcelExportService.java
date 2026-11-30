package com.balancdapp.service;

import com.balancdapp.model.User;
import com.balancdapp.service.EncryptedCuentaService.CuentaDTO;
import com.balancdapp.service.EncryptedMovimientoRecurrenteService.MovimientoRecurrenteDTO;
import com.balancdapp.service.EncryptedMovimientoService.MovimientoDTO;
import com.balancdapp.service.EncryptedObjetivoService.ObjetivoDTO;
import com.balancdapp.service.EncryptedPresupuestoService.PresupuestoDTO;
import com.balancdapp.service.EncryptedTransferenciaService.TransferenciaDTO;
import com.balancdapp.util.MoneyFormatter;
import org.apache.poi.common.usermodel.HyperlinkType;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.AreaReference;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.ss.util.CellRangeAddressList;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.xddf.usermodel.XDDFColor;
import org.apache.poi.xddf.usermodel.XDDFLineProperties;
import org.apache.poi.xddf.usermodel.XDDFShapeProperties;
import org.apache.poi.xddf.usermodel.XDDFSolidFillProperties;
import org.apache.poi.xddf.usermodel.chart.*;
import org.apache.poi.xssf.usermodel.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Exporta todos los datos del usuario a un libro de Excel.
 *
 * La hoja "Movimientos" es la única fuente de datos: el resto de totales son fórmulas (SUMIFS)
 * sobre ella, así que si el usuario corrige un importe o añade filas a la tabla, todo se
 * recalcula. Los valores se dejan además ya calculados para que se vean en visores que no
 * recalculan (vista previa del móvil, etc.).
 */
@Service
public class ExcelExportService {

    private static final ZoneId ZONA = ZoneId.of("Europe/Madrid");
    private static final Locale ES = Locale.forLanguageTag("es-ES");
    private static final String FUENTE = "Calibri";

    // Paleta del tema claro de la web (theme-switcher.html)
    private static final String TINTA = "17161A", GRIS = "6F6D76", GRIS_CLARO = "A4A1AA", BORDE = "E8E5DF",
            PAPEL = "F5F3EF", BLANCO = "FFFFFF", VERDE = "1A9C63", ROJO = "D94C42", VIOLETA = "6D5EF0";

    private static final String H_RESUMEN = "Resumen", H_MOV = "Movimientos", H_MES = "Por mes", H_CAT = "Categorías",
            H_PLAN = "Presupuestos y objetivos", H_CUENTAS = "Cuentas", H_REC = "Recurrentes";
    private static final String SIN_CATEGORIA = "Sin categoría", SIN_SUB = "Sin subcategoría";
    private static final String[] MESES = {"Ene", "Feb", "Mar", "Abr", "May", "Jun", "Jul", "Ago", "Sep", "Oct", "Nov", "Dic"};
    private static final int MAX_CATEGORIAS_GRAFICO = 8;
    /** Fila (base 0) de las cabeceras de tabla en todas las hojas de datos. */
    private static final int FILA_CAB = 3;

    @Autowired private EncryptedMovimientoService movimientoService;
    @Autowired private EncryptedCuentaService cuentaService;
    @Autowired private EncryptedTransferenciaService transferenciaService;
    @Autowired private EncryptedMovimientoRecurrenteService recurrenteService;
    @Autowired private EncryptedPresupuestoService presupuestoService;
    @Autowired private EncryptedObjetivoService objetivoService;

    /** Todo lo que necesita el libro, ya descifrado. */
    public record Datos(String usuario, String moneda, LocalDate hoy, List<MovimientoDTO> movimientos, List<CuentaDTO> cuentas,
                        List<TransferenciaDTO> transferencias, List<MovimientoRecurrenteDTO> recurrentes,
                        List<PresupuestoDTO> presupuestos, List<ObjetivoDTO> objetivos) {}

    public byte[] exportar(User user) throws IOException {
        LocalDate hoy = LocalDate.now(ZONA);
        Datos d = new Datos(user.getUsername(), user.getMoneda(), hoy,
                movimientoService.getMovimientosByUserId(user.getId()),
                cuentaService.getCuentasByUser(user),
                transferenciaService.getTransferenciasByUser(user),
                recurrenteService.getRecurrentesByUser(user),
                presupuestoService.getPresupuestosConProgreso(user, hoy.getMonthValue(), hoy.getYear()),
                objetivoService.getObjetivosConProgreso(user));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        escribir(d, out);
        return out.toByteArray();
    }

    /** Separado de la carga de datos para poder probarlo sin base de datos. */
    static void escribir(Datos d, OutputStream out) throws IOException {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            new Libro(wb, d).construir();
            wb.write(out);
        }
    }

    // ================================================================== construcción

    private static class Libro {
        final XSSFWorkbook wb;
        final Datos d;
        final List<MovimientoDTO> movs;
        final String fmtMoneda;
        final Map<String, XSSFCellStyle> estilos = new HashMap<>();
        final Map<String, XSSFFont> fuentes = new HashMap<>();
        int ultimaFilaMov; // base 1, última fila de datos de Movimientos

        Libro(XSSFWorkbook wb, Datos d) {
            this.wb = wb;
            this.d = d;
            this.movs = d.movimientos().stream()
                    .sorted(Comparator.comparing(MovimientoDTO::getFecha).thenComparing(MovimientoDTO::getId, Comparator.nullsFirst(Comparator.naturalOrder())).reversed())
                    .toList();
            String s = new MoneyFormatter(d.moneda()).getSimbolo();
            String base = "€".equals(s) ? "#,##0.00\\ \"€\"" : "\"" + s + "\"#,##0.00";
            this.fmtMoneda = base + ";\\-" + base + ";" + base;
        }

        void construir() throws IOException {
            // Se crean en el orden de las pestañas; el contenido se rellena según dependencias.
            XSSFSheet resumen = hoja(H_RESUMEN, VERDE);
            XSSFSheet mov = hoja(H_MOV, TINTA);
            XSSFSheet mes = hoja(H_MES, TINTA);
            XSSFSheet cat = hoja(H_CAT, TINTA);
            XSSFSheet plan = hoja(H_PLAN, VIOLETA);
            XSSFSheet cuentas = hoja(H_CUENTAS, GRIS_CLARO);
            XSSFSheet rec = hoja(H_REC, GRIS_CLARO);

            hojaMovimientos(mov);
            int numCategorias = hojaCategorias(cat);
            hojaMensual(mes);
            hojaPlanes(plan);
            hojaCuentas(cuentas);
            hojaRecurrentes(rec);
            hojaResumen(resumen, numCategorias);

            wb.getCreationHelper().createFormulaEvaluator().evaluateAll();
            wb.setForceFormulaRecalculation(true);
            wb.setActiveSheet(0);
            wb.getProperties().getCoreProperties().setCreator("balanc*d");
            wb.getProperties().getCoreProperties().setTitle("Finanzas de " + d.usuario());
        }

        // -------------------------------------------------------------- hojas

        void hojaMovimientos(XSSFSheet sh) {
            String[] cab = {"Fecha", "Mes", "Tipo", "Categoría", "Subcategoría", "Concepto", "Cuenta", "Importe"};
            titulo(sh, "Movimientos", "Los gastos van en negativo. Puedes filtrar, ordenar y editar: el resto de hojas se recalcula.", cab.length);
            cabecera(sh, cab, 7);
            int r = FILA_CAB + 1;
            for (MovimientoDTO m : movs) {
                Row row = fila(sh, r++);
                fecha(row, 1, m.getFecha());
                row.createCell(2).setCellValue(YearMonth.of(m.getAnioAsignado(), m.getMesAsignado()).atDay(1));
                row.getCell(2).setCellStyle(e("mes"));
                txt(row, 3, m.isIngreso() ? "Ingreso" : "Gasto", "texto");
                txt(row, 4, nombreCat(m), "texto");
                txt(row, 5, nombreSub(m), "suave");
                txt(row, 6, m.getAsunto(), "texto");
                txt(row, 7, m.getCuentaNombre(), "suave");
                num(row, 8, m.isIngreso() ? m.getCantidad() : -m.getCantidad(), "importe");
            }
            if (movs.isEmpty()) { // una tabla de Excel necesita al menos una fila
                Row row = fila(sh, r++);
                for (int c = 1; c <= cab.length; c++) row.createCell(c).setCellStyle(e("texto"));
            }
            ultimaFilaMov = r; // r es base 0 de la siguiente fila = base 1 de la última escrita

            XSSFTable t = sh.createTable(new AreaReference(new CellReference(FILA_CAB, 1), new CellReference(r - 1, cab.length),
                    org.apache.poi.ss.SpreadsheetVersion.EXCEL2007));
            t.setName("Movimientos");
            t.setDisplayName("Movimientos");
            t.getCTTable().addNewAutoFilter().setRef(t.getArea().formatAsString());
            // setCTColumn ids los asigna createTable; los nombres salen de las celdas de cabecera
            t.updateHeaders();

            // Total visible (respeta los filtros) en la esquina superior derecha
            Row tot = sh.getRow(1);
            txt(tot, 7, "Total filtrado", "etiquetaDer");
            formula(tot, 8, "SUBTOTAL(109,I" + (FILA_CAB + 2) + ":I" + ultimaFilaMov + ")", "importeNegrita");

            colorPorSigno(sh, new CellRangeAddress(FILA_CAB + 1, r - 1, 8, 8), "I" + (FILA_CAB + 2));
            anchos(sh, 2, 12, 11, 11, 22, 22, 38, 20, 16);
            sh.createFreezePane(0, FILA_CAB + 1);
            imprimir(sh, FILA_CAB);
        }

        /** Matriz categoría × últimos 12 meses. Devuelve el número de categorías de gasto. */
        int hojaCategorias(XSSFSheet sh) {
            YearMonth fin = ultimoMes();
            List<YearMonth> meses = new ArrayList<>();
            for (int i = 11; i >= 0; i--) meses.add(fin.minusMonths(i));

            // categoría -> subcategorías, ordenadas por gasto total
            Map<String, Map<String, Double>> arbol = new HashMap<>();
            for (MovimientoDTO m : movs) {
                if (m.isIngreso()) continue;
                arbol.computeIfAbsent(nombreCat(m), k -> new HashMap<>()).merge(nombreSub(m), m.getCantidad(), Double::sum);
            }
            List<String> cats = arbol.keySet().stream()
                    .sorted(Comparator.comparingDouble((String k) -> suma(arbol.get(k))).reversed().thenComparing(k -> k)).toList();

            int colTotal = 3 + meses.size(), colMedia = colTotal + 1, colAnio = colTotal + 2;
            titulo(sh, "Gasto por categoría", "Últimos 12 meses. Cuanto más intenso el verde, mayor el gasto. Usa los botones + del margen para ver las subcategorías.", colMedia);
            Row cab = fila(sh, FILA_CAB);
            cab.setHeightInPoints(24);
            txt(cab, 1, "Categoría", "cab");
            txt(cab, 2, "Subcategoría", "cab");
            for (int i = 0; i < meses.size(); i++) {
                Cell c = cab.createCell(3 + i);
                c.setCellValue(meses.get(i).atDay(1));
                c.setCellStyle(e("cabMes"));
            }
            txt(cab, colTotal, "Total 12 m", "cabDer");
            txt(cab, colMedia, "Media/mes", "cabDer");
            txt(cab, colAnio, "Año elegido", "cabDer"); // auxiliar (oculta) para el Resumen

            int r = FILA_CAB + 1, primera = r;
            List<Integer> filasCat = new ArrayList<>();
            for (String c : cats) {
                int f = r++;
                filasCat.add(f);
                Row row = fila(sh, f);
                txt(row, 1, c, "textoNegrita");
                txt(row, 2, "", "texto");
                for (int i = 0; i < meses.size(); i++) {
                    String col = CellReference.convertNumToColString(3 + i);
                    formula(row, 3 + i, "-" + sumaMov("$C$@:$C$#," + col + "$" + (FILA_CAB + 1), "$D$@:$D$#,\"Gasto\"", "$E$@:$E$#,$B" + (f + 1)), "dineroNegrita");
                }
                filaTotales(row, f, colTotal, colMedia, "dineroNegrita");
                formula(row, colAnio, "-" + sumaMov("$C$@:$C$#,\">=\"&DATE(" + H_RESUMEN + "!$M$3,1,1)", "$C$@:$C$#,\"<=\"&DATE(" + H_RESUMEN + "!$M$3,12,31)",
                        "$D$@:$D$#,\"Gasto\"", "$E$@:$E$#,$B" + (f + 1)) + "+ROW()/1000000000", "dinero");

                List<String> subs = arbol.get(c).entrySet().stream()
                        .sorted(Map.Entry.<String, Double>comparingByValue().reversed()).map(Map.Entry::getKey).toList();
                if (subs.size() == 1 && subs.get(0).equals(SIN_SUB)) continue;
                int ini = r;
                for (String s : subs) {
                    int fs = r++;
                    Row rs = fila(sh, fs);
                    txt(rs, 1, c, "oculto");
                    txt(rs, 2, s, "suave");
                    for (int i = 0; i < meses.size(); i++) {
                        String col = CellReference.convertNumToColString(3 + i);
                        formula(rs, 3 + i, "-" + sumaMov("$C$@:$C$#," + col + "$" + (FILA_CAB + 1), "$D$@:$D$#,\"Gasto\"",
                                "$E$@:$E$#,$B" + (fs + 1), "$F$@:$F$#,$C" + (fs + 1)), "dineroSuave");
                    }
                    filaTotales(rs, fs, colTotal, colMedia, "dineroSuave");
                }
                sh.groupRow(ini, r - 1);
                sh.setRowGroupCollapsed(ini, true);
            }
            sh.setRowSumsBelow(false);
            if (cats.isEmpty()) txt(fila(sh, r++), 1, "Aún no hay gastos registrados.", "suave");
            else {
                Row tot = fila(sh, r);
                txt(tot, 1, "Total", "total");
                txt(tot, 2, "", "total");
                for (int c = 3; c <= colMedia; c++) {
                    String col = CellReference.convertNumToColString(c);
                    String celdas = filasCat.stream().map(f -> col + (f + 1)).collect(Collectors.joining("+"));
                    formula(tot, c, celdas, "totalDinero");
                }
                // Mapa de calor solo en las filas de categoría (las subcategorías tienen otra escala)
                CellRangeAddress[] rangos = filasCat.stream().map(f -> new CellRangeAddress(f, f, 3, 3 + meses.size() - 1)).toArray(CellRangeAddress[]::new);
                XSSFSheetConditionalFormatting cf = sh.getSheetConditionalFormatting();
                XSSFConditionalFormattingRule regla = cf.createConditionalFormattingColorScaleRule();
                XSSFColorScaleFormatting esc = regla.getColorScaleFormatting();
                esc.setNumControlPoints(2);
                esc.getThresholds()[0].setRangeType(ConditionalFormattingThreshold.RangeType.MIN);
                esc.getThresholds()[1].setRangeType(ConditionalFormattingThreshold.RangeType.MAX);
                esc.setColors(new Color[]{color(BLANCO), color("9BD6B9")});
                cf.addConditionalFormatting(rangos, new XSSFConditionalFormattingRule[]{regla});
            }
            sh.setColumnHidden(colAnio, true);
            int[] w = new int[colAnio + 1];
            Arrays.fill(w, 11);
            w[0] = 2; w[1] = 24; w[2] = 24; w[colTotal] = 14; w[colMedia] = 13;
            anchos(sh, w);
            sh.createFreezePane(3, FILA_CAB + 1);
            imprimir(sh, FILA_CAB);
            this.filaCatIni = primera + 1;
            this.filaCatFin = Math.max(r, primera + 1);
            this.colAnioLetra = CellReference.convertNumToColString(colAnio);
            return cats.size();
        }

        int filaCatIni, filaCatFin;
        String colAnioLetra;

        void filaTotales(Row row, int f, int colTotal, int colMedia, String estilo) {
            String a = "D" + (f + 1), b = CellReference.convertNumToColString(colTotal - 1) + (f + 1);
            formula(row, colTotal, "SUM(" + a + ":" + b + ")", estilo);
            formula(row, colMedia, CellReference.convertNumToColString(colTotal) + (f + 1) + "/12", estilo);
        }

        void hojaMensual(XSSFSheet sh) {
            titulo(sh, "Evolución mensual", "Todo tu historial, mes a mes. Las transferencias entre cuentas no cuentan como ingreso ni gasto.", 6);
            cabecera(sh, new String[]{"Mes", "Ingresos", "Gastos", "Ahorro", "Tasa de ahorro", "Ahorro acumulado"}, 1);
            int r = FILA_CAB + 1;
            for (YearMonth ym = primerMes(); !ym.isAfter(ultimoMes()); ym = ym.plusMonths(1)) {
                int n = r + 1;
                Row row = fila(sh, r++);
                row.createCell(1).setCellValue(ym.atDay(1));
                row.getCell(1).setCellStyle(e("mesLargo"));
                formula(row, 2, sumaMov("$C$@:$C$#,$B" + n, "$D$@:$D$#,\"Ingreso\""), "dinero");
                formula(row, 3, "-" + sumaMov("$C$@:$C$#,$B" + n, "$D$@:$D$#,\"Gasto\""), "dinero");
                formula(row, 4, "C" + n + "-D" + n, "dineroNegrita");
                formula(row, 5, "IF(C" + n + ">0,E" + n + "/C" + n + ",\"—\")", "pct");
                formula(row, 6, (n == FILA_CAB + 2 ? "E" + n : "G" + (n - 1) + "+E" + n), "dinero");
            }
            int ult = r; // base 1
            Row tot = fila(sh, r);
            txt(tot, 1, "Total", "total");
            for (int c = 2; c <= 4; c++) {
                String col = CellReference.convertNumToColString(c);
                formula(tot, c, "SUM(" + col + (FILA_CAB + 2) + ":" + col + ult + ")", "totalDinero");
            }
            formula(tot, 5, "IF(C" + (r + 1) + ">0,E" + (r + 1) + "/C" + (r + 1) + ",\"—\")", "totalPct");
            txt(tot, 6, "", "total");
            colorPorSigno(sh, new CellRangeAddress(FILA_CAB + 1, ult - 1, 4, 4), "E" + (FILA_CAB + 2));
            anchos(sh, 2, 20, 16, 16, 16, 16, 19, 3);
            sh.createFreezePane(0, FILA_CAB + 1);
            imprimir(sh, FILA_CAB);

            // Línea de ahorro acumulado a la derecha
            XSSFChart ch = grafico(sh, 8, FILA_CAB, 17, FILA_CAB + 17, "Ahorro acumulado");
            XDDFCategoryAxis x = ch.createCategoryAxis(AxisPosition.BOTTOM);
            XDDFValueAxis y = ejeValores(ch, x);
            XDDFLineChartData data = (XDDFLineChartData) ch.createData(ChartTypes.LINE, x, y);
            XDDFLineChartData.Series s = (XDDFLineChartData.Series) data.addSeries(
                    XDDFDataSourcesFactory.fromNumericCellRange(sh, new CellRangeAddress(FILA_CAB + 1, ult - 1, 1, 1)),
                    XDDFDataSourcesFactory.fromNumericCellRange(sh, new CellRangeAddress(FILA_CAB + 1, ult - 1, 6, 6)));
            s.setTitle("Ahorro acumulado", null);
            s.setSmooth(false);
            s.setMarkerStyle(MarkerStyle.NONE);
            data.setVaryColors(false);
            ch.plot(data);
            XDDFLineProperties linea = new XDDFLineProperties(relleno(VERDE));
            linea.setWidth(2.25);
            s.setLineProperties(linea);
            x.setNumberFormat("mmm yy");
            ejeSuave(x);
        }

        void hojaPlanes(XSSFSheet sh) {
            titulo(sh, "Presupuestos y objetivos", "Situación a " + fechaLarga(d.hoy()) + ".", 6);
            int r = FILA_CAB;
            cabecera(sh, r, new String[]{"Presupuesto mensual", "Límite", "Gastado este mes", "Disponible", "Usado", "Estado"}, 1);
            int ini = ++r;
            for (PresupuestoDTO p : d.presupuestos()) {
                int n = r + 1;
                Row row = fila(sh, r++);
                txt(row, 1, p.getEtiqueta(), "texto");
                num(row, 2, p.getLimite(), "dinero");
                num(row, 3, p.getGastado(), "dinero");
                formula(row, 4, "C" + n + "-D" + n, "dineroNegrita");
                formula(row, 5, "IF(C" + n + ">0,D" + n + "/C" + n + ",0)", "pct");
                formula(row, 6, "IF(D" + n + ">C" + n + ",\"Superado\",IF(F" + n + ">=0.8,\"Casi agotado\",\"En orden\"))", "texto");
            }
            if (d.presupuestos().isEmpty()) txt(fila(sh, r++), 1, "No tienes presupuestos activos.", "suave");
            else {
                barras(sh, new CellRangeAddress(ini, r - 1, 5, 5), "9BD6B9");
                colorTexto(sh, new CellRangeAddress(ini, r - 1, 6, 6), "$G" + (ini + 1) + "=\"Superado\"", ROJO);
                colorTexto(sh, new CellRangeAddress(ini, r - 1, 6, 6), "$G" + (ini + 1) + "=\"En orden\"", VERDE);
                colorPorSigno(sh, new CellRangeAddress(ini, r - 1, 4, 4), "E" + (ini + 1));
            }
            r += 2;
            cabecera(sh, r, new String[]{"Objetivo de ahorro", "Meta", "Llevas", "Falta", "Progreso", "Tipo"}, 1);
            ini = ++r;
            for (ObjetivoDTO o : d.objetivos()) {
                int n = r + 1;
                Row row = fila(sh, r++);
                txt(row, 1, o.getNombre() + " · " + o.getCuentaNombre(), "texto");
                num(row, 2, o.getObjetivo(), "dinero");
                num(row, 3, o.getSaldoActual(), "dinero");
                formula(row, 4, "MAX(0,C" + n + "-D" + n + ")", "dineroNegrita");
                formula(row, 5, "IF(C" + n + ">0,MAX(0,MIN(1,D" + n + "/C" + n + ")),0)", "pct");
                txt(row, 6, o.isMensual() ? "Mensual" : (o.getFechaLimite() != null ? "Hasta " + fechaCorta(o.getFechaLimite()) : "Sin fecha"), "suave");
            }
            if (d.objetivos().isEmpty()) txt(fila(sh, r), 1, "No tienes objetivos de ahorro.", "suave");
            else barras(sh, new CellRangeAddress(ini, r - 1, 5, 5), "C9C2FA");
            anchos(sh, 2, 42, 15, 18, 15, 15, 18);
            imprimir(sh, -1);
        }

        void hojaCuentas(XSSFSheet sh) {
            titulo(sh, "Cuentas", "Saldos a " + fechaLarga(d.hoy()) + " y transferencias entre tus cuentas.", 6);
            int r = FILA_CAB;
            cabecera(sh, r, new String[]{"Cuenta", "Tipo", "Saldo inicial", "Saldo actual", "Variación", "Estado"}, 2);
            int ini = ++r;
            List<CuentaDTO> cuentas = d.cuentas().stream()
                    .sorted(Comparator.comparing(CuentaDTO::isActiva).reversed().thenComparing(Comparator.comparingDouble(CuentaDTO::getSaldoActual).reversed())).toList();
            for (CuentaDTO c : cuentas) {
                int n = r + 1;
                Row row = fila(sh, r++);
                txt(row, 1, c.getNombre(), "textoNegrita");
                txt(row, 2, legible(c.getTipo()), "suave");
                num(row, 3, c.getSaldoInicial(), "dinero");
                num(row, 4, c.getSaldoActual(), "dineroNegrita");
                formula(row, 5, "E" + n + "-D" + n, "dinero");
                txt(row, 6, c.isActiva() ? "Activa" : "Desactivada", "suave");
            }
            if (!cuentas.isEmpty()) {
                Row tot = fila(sh, r);
                txt(tot, 1, "Total cuentas activas", "total");
                txt(tot, 2, "", "total");
                for (int c = 3; c <= 5; c++) {
                    String col = CellReference.convertNumToColString(c);
                    formula(tot, c, "SUMIFS(" + col + (ini + 1) + ":" + col + r + ",G" + (ini + 1) + ":G" + r + ",\"Activa\")", "totalDinero");
                }
                txt(tot, 6, "", "total");
                colorPorSigno(sh, new CellRangeAddress(ini, r - 1, 5, 5), "F" + (ini + 1));
                r++;
            }
            r += 2;
            cabecera(sh, r, new String[]{"Transferencia", "Fecha", "Origen", "Destino", "Importe"}, 4);
            r++;
            for (TransferenciaDTO t : d.transferencias().stream().sorted(Comparator.comparing(TransferenciaDTO::getFecha).reversed()).toList()) {
                Row row = fila(sh, r++);
                txt(row, 1, t.getDescripcion() == null || t.getDescripcion().isBlank() ? "Transferencia" : t.getDescripcion(), "texto");
                fecha(row, 2, t.getFecha());
                txt(row, 3, t.getCuentaOrigenNombre(), "suave");
                txt(row, 4, t.getCuentaDestinoNombre(), "suave");
                num(row, 5, t.getImporte(), "dinero");
            }
            if (d.transferencias().isEmpty()) txt(fila(sh, r), 1, "Sin transferencias.", "suave");
            anchos(sh, 2, 34, 18, 20, 20, 16, 14);
            imprimir(sh, -1);
        }

        void hojaRecurrentes(XSSFSheet sh) {
            titulo(sh, "Movimientos recurrentes", "El equivalente mensual convierte cada frecuencia a un mes medio.", 8);
            cabecera(sh, new String[]{"Concepto", "Tipo", "Categoría", "Frecuencia", "Desde", "Hasta", "Estado", "Importe", "Equiv. mensual"}, 7);
            int r = FILA_CAB + 1;
            List<MovimientoRecurrenteDTO> lista = d.recurrentes().stream()
                    .sorted(Comparator.comparing(MovimientoRecurrenteDTO::isActivo).reversed().thenComparing(Comparator.comparingDouble(MovimientoRecurrenteDTO::getCantidad).reversed())).toList();
            for (MovimientoRecurrenteDTO x : lista) {
                int n = r + 1;
                Row row = fila(sh, r++);
                double imp = x.isIngreso() ? x.getCantidad() : -x.getCantidad();
                txt(row, 1, x.getAsunto(), "textoNegrita");
                txt(row, 2, x.isIngreso() ? "Ingreso" : "Gasto", "texto");
                txt(row, 3, x.getCategoriaNombre() == null ? SIN_CATEGORIA : x.getCategoriaNombre(), "suave");
                txt(row, 4, frecuenciaLegible(x.getFrecuencia()), "suave");
                fecha(row, 5, x.getFechaInicio());
                fecha(row, 6, x.getFechaFin());
                txt(row, 7, x.isActivo() ? "Activo" : "Pausado", "suave");
                num(row, 8, imp, "importe");
                formula(row, 9, "IF(H" + n + "=\"Activo\",I" + n + "*" + factorMensual(x.getFrecuencia()) + ",0)", "importe");
            }
            if (lista.isEmpty()) txt(fila(sh, r), 1, "No tienes movimientos recurrentes.", "suave");
            else {
                Row tot = fila(sh, r);
                txt(tot, 1, "Balance fijo mensual", "total");
                for (int c = 2; c <= 8; c++) txt(tot, c, "", "total");
                formula(tot, 9, "SUM(J" + (FILA_CAB + 2) + ":J" + r + ")", "totalDinero");
                colorPorSigno(sh, new CellRangeAddress(FILA_CAB + 1, r - 1, 8, 9), "I" + (FILA_CAB + 2));
            }
            anchos(sh, 2, 32, 11, 22, 15, 13, 13, 12, 15, 17);
            sh.createFreezePane(0, FILA_CAB + 1);
            imprimir(sh, FILA_CAB);
        }

        void hojaResumen(XSSFSheet sh, int numCategorias) throws IOException {
            int[] w = new int[14];
            Arrays.fill(w, 12);
            w[0] = 2;
            w[13] = 2;
            anchos(sh, w);

            // Logo
            try (InputStream in = new ClassPathResource("static/images/logo-negro.png").getInputStream()) {
                int idx = wb.addPicture(in.readAllBytes(), Workbook.PICTURE_TYPE_PNG);
                XSSFClientAnchor a = new XSSFClientAnchor(0, 0, 0, 0, 1, 1, 3, 2);
                a.setAnchorType(ClientAnchor.AnchorType.DONT_MOVE_AND_RESIZE);
                a.setCol2(2);
                a.setDx2(Emu.px(30));
                a.setRow2(1);
                a.setDy2(Emu.px(36));
                dibujo(sh).createPicture(a, idx);
            }
            fila(sh, 1).setHeightInPoints(30);
            Row r3 = fila(sh, 2);
            txt(r3, 1, "Finanzas de " + d.usuario() + " · generado el " + fechaLarga(d.hoy()), "suave");
            txt(r3, 11, "Año", "etiquetaDer");
            List<Integer> anios = new ArrayList<>();
            for (int y = ultimoMes().getYear(); y >= primerMes().getYear(); y--) anios.add(y);
            num(r3, 12, anios.get(0), "selector");
            DataValidationHelper dv = sh.getDataValidationHelper();
            DataValidation val = dv.createValidation(
                    dv.createExplicitListConstraint(anios.stream().limit(40).map(String::valueOf).toArray(String[]::new)),
                    new CellRangeAddressList(2, 2, 12, 12));
            val.setShowErrorBox(true);
            val.createPromptBox("Año", "Elige el año que quieres ver.");
            val.setShowPromptBox(true);
            sh.addValidationData(val);

            // Tabla mensual del año (fuente del gráfico), en la parte baja
            int filaTabla = 30; // base 0: cabecera
            cabecera(sh, filaTabla, new String[]{"Mes", "Ingresos", "Gastos", "Ahorro", "Tasa"}, 1);
            for (int i = 0; i < 12; i++) {
                int f = filaTabla + 1 + i, n = f + 1;
                Row row = fila(sh, f);
                txt(row, 1, MESES[i], "texto");
                String mes = "$C$@:$C$#,DATE($M$3," + (i + 1) + ",1)";
                formula(row, 2, sumaMov(mes, "$D$@:$D$#,\"Ingreso\""), "dinero");
                formula(row, 3, "-" + sumaMov(mes, "$D$@:$D$#,\"Gasto\""), "dinero");
                formula(row, 4, "C" + n + "-D" + n, "dineroNegrita");
                formula(row, 5, "IF(C" + n + ">0,E" + n + "/C" + n + ",\"—\")", "pct");
                formula(row, 6, "IF(C" + n + "+D" + n + ">0,1,0)", "aux"); // mes con actividad
            }
            int p = filaTabla + 2, u = filaTabla + 13;
            Row tot = fila(sh, filaTabla + 13);
            txt(tot, 1, "Total", "total");
            for (int c = 2; c <= 4; c++) {
                String col = CellReference.convertNumToColString(c);
                formula(tot, c, "SUM(" + col + p + ":" + col + u + ")", "totalDinero");
            }
            formula(tot, 5, "IF(C" + (u + 1) + ">0,E" + (u + 1) + "/C" + (u + 1) + ",\"—\")", "totalPct");
            colorPorSigno(sh, new CellRangeAddress(filaTabla + 1, filaTabla + 12, 4, 4), "E" + p);

            // Ranking de categorías del año, a la derecha de la tabla
            int nCat = Math.max(1, Math.min(MAX_CATEGORIAS_GRAFICO, numCategorias));
            Row cab = sh.getRow(filaTabla);
            txt(cab, 7, "En qué se va el dinero", "cab");
            for (int c = 8; c <= 9; c++) txt(cab, c, "", "cab");
            sh.addMergedRegion(new CellRangeAddress(filaTabla, filaTabla, 7, 9));
            txt(cab, 10, "Gasto", "cabDer");
            txt(cab, 11, "Peso", "cabDer");
            txt(cab, 12, "Media/mes", "cabDer");
            String rangoAnio = ref(H_CAT) + "!$" + colAnioLetra + "$" + filaCatIni + ":$" + colAnioLetra + "$" + filaCatFin;
            String rangoNom = ref(H_CAT) + "!$B$" + filaCatIni + ":$B$" + filaCatFin;
            // Meses con actividad del año elegido: base de las medias
            String mesesAct = "MAX(1,SUM($G$" + p + ":$G$" + u + "))";
            for (int i = 0; i < nCat; i++) {
                int f = filaTabla + 1 + i, n = f + 1;
                Row row = sh.getRow(f);
                for (int c = 7; c <= 9; c++) txt(row, c, "", "texto");
                if (numCategorias > 0) {
                    // El +ROW()/1e9 de la columna auxiliar desempata importes iguales; se redondea al mostrar
                    formula(row, 10, "ROUND(LARGE(" + rangoAnio + "," + (i + 1) + "),2)", "dinero");
                    formula(row, 7, "IF(K" + n + ">0,INDEX(" + rangoNom + ",MATCH(LARGE(" + rangoAnio + "," + (i + 1) + ")," + rangoAnio + ",0)),\"\")", "texto");
                } else {
                    num(row, 10, 0, "dinero");
                }
                formula(row, 11, "IF($D$" + (u + 1) + ">0,K" + n + "/$D$" + (u + 1) + ",0)", "pct");
                formula(row, 12, "K" + n + "/" + mesesAct, "dinero");
            }

            // KPIs
            fila(sh, 3).setHeightInPoints(10);
            String t = String.valueOf(u + 1), simbolo = new MoneyFormatter(d.moneda()).getSimbolo();
            kpi(sh, 1, "INGRESOS", "C" + t, "dinero", "\"Media \"&ROUND(C" + t + "/" + mesesAct + ",0)&\" " + simbolo + " al mes\"", TINTA);
            kpi(sh, 4, "GASTOS", "D" + t, "dinero", "\"Media \"&ROUND(D" + t + "/" + mesesAct + ",0)&\" " + simbolo + " al mes\"", TINTA);
            kpi(sh, 7, "AHORRO", "E" + t, "dinero", "IF(E" + t + ">=0,\"Has gastado menos de lo que ingresas\",\"Has gastado más de lo que ingresas\")", VERDE);
            kpi(sh, 10, "TASA DE AHORRO", "IF(C" + t + ">0,E" + t + "/C" + t + ",0)", "pct", "\"De cada 100 ingresados\"", VIOLETA);
            colorTexto(sh, new CellRangeAddress(5, 5, 7, 9), "$H$6<0", ROJO);

            // Gráficos
            XSSFChart g1 = grafico(sh, 1, 9, 7, 28, "Ingresos y gastos");
            XDDFCategoryAxis x = g1.createCategoryAxis(AxisPosition.BOTTOM);
            XDDFValueAxis y = ejeValores(g1, x);
            XDDFBarChartData b = (XDDFBarChartData) g1.createData(ChartTypes.BAR, x, y);
            b.setBarDirection(BarDirection.COL);
            b.setGapWidth(60);
            b.setVaryColors(false);
            XDDFDataSource<String> mesesDs = XDDFDataSourcesFactory.fromStringCellRange(sh, new CellRangeAddress(filaTabla + 1, filaTabla + 12, 1, 1));
            serieBarras(b, sh, mesesDs, filaTabla, 2, 12, "Ingresos", VERDE);
            serieBarras(b, sh, mesesDs, filaTabla, 3, 12, "Gastos", TINTA);
            g1.plot(b);
            leyenda(g1);
            ejeSuave(x);

            XSSFChart g2 = grafico(sh, 7, 9, 13, 28, "Gasto por categoría");
            XDDFCategoryAxis x2 = g2.createCategoryAxis(AxisPosition.LEFT);
            x2.setOrientation(AxisOrientation.MAX_MIN); // la mayor, arriba
            XDDFValueAxis y2 = ejeValores(g2, x2);
            y2.setVisible(false);
            XDDFBarChartData b2 = (XDDFBarChartData) g2.createData(ChartTypes.BAR, x2, y2);
            b2.setBarDirection(BarDirection.BAR);
            b2.setGapWidth(45);
            b2.setVaryColors(false);
            serieBarras(b2, sh, XDDFDataSourcesFactory.fromStringCellRange(sh, new CellRangeAddress(filaTabla + 1, filaTabla + nCat, 7, 7)),
                    filaTabla, 10, nCat, "Gasto", VERDE);
            g2.plot(b2);
            ejeSuave(x2);
            var ser = g2.getCTChart().getPlotArea().getBarChartArray(0).getSerArray(0);
            var lbl = ser.isSetDLbls() ? ser.getDLbls() : ser.addNewDLbls();
            lbl.addNewNumFmt().setFormatCode("#,##0");
            lbl.getNumFmt().setSourceLinked(false);
            lbl.addNewShowLegendKey().setVal(false);
            lbl.addNewShowVal().setVal(true);
            lbl.addNewShowCatName().setVal(false);
            lbl.addNewShowSerName().setVal(false);
            lbl.addNewShowPercent().setVal(false);
            lbl.addNewShowBubbleSize().setVal(false);

            // Índice
            Row nav = fila(sh, filaTabla + 16);
            txt(nav, 1, "Ir a", "suave");
            int c = 2;
            for (String h : new String[]{H_MOV, H_MES, H_CAT, H_PLAN, H_CUENTAS, H_REC}) {
                txt(nav, c, h, "enlace");
                XSSFHyperlink l = wb.getCreationHelper().createHyperlink(HyperlinkType.DOCUMENT);
                l.setAddress("'" + h + "'!A1");
                nav.getCell(c).setHyperlink(l);
                sh.addMergedRegion(new CellRangeAddress(filaTabla + 16, filaTabla + 16, c, c + 1));
                c += 2;
            }
            imprimir(sh, -1);
        }

        // -------------------------------------------------------------- piezas

        void kpi(XSSFSheet sh, int col, String etiqueta, String f, String formato, String nota, String color) {
            Row a = fila(sh, 4), b = fila(sh, 5), c = fila(sh, 6);
            a.setHeightInPoints(22);
            b.setHeightInPoints(30);
            c.setHeightInPoints(20);
            int fin = col + 2;
            for (int i = col; i <= fin; i++) {
                a.createCell(i).setCellStyle(e("kpiEtiqueta"));
                b.createCell(i).setCellStyle(e("kpiValor" + formato + color));
                c.createCell(i).setCellStyle(e("kpiNota"));
            }
            for (int r = 4; r <= 6; r++) sh.addMergedRegion(new CellRangeAddress(r, r, col, fin));
            a.getCell(col).setCellValue(etiqueta);
            b.getCell(col).setCellFormula(f);
            c.getCell(col).setCellFormula(nota);
        }

        void titulo(XSSFSheet sh, String t, String sub, int cols) {
            Row a = fila(sh, 1);
            a.setHeightInPoints(28);
            txt(a, 1, t, "titulo");
            txt(fila(sh, 2), 1, sub, "suave");
        }

        void cabecera(XSSFSheet sh, String[] cab, int primeraNumerica) { cabecera(sh, FILA_CAB, cab, primeraNumerica); }

        /** @param primeraNumerica índice (base 0) desde el que las cabeceras van alineadas a la derecha */
        void cabecera(XSSFSheet sh, int r, String[] cab, int primeraNumerica) {
            Row row = fila(sh, r);
            row.setHeightInPoints(24);
            for (int i = 0; i < cab.length; i++) {
                boolean texto = Set.of("Estado", "Tipo").contains(cab[i]);
                txt(row, i + 1, cab[i], i >= primeraNumerica && !texto ? "cabDer" : "cab");
            }
        }

        Row fila(XSSFSheet sh, int r) {
            Row row = sh.getRow(r);
            if (row == null) {
                row = sh.createRow(r);
                row.setHeightInPoints(20);
            }
            return row;
        }

        void txt(Row r, int c, String v, String estilo) {
            Cell cell = r.createCell(c);
            String s = v == null ? "" : v;
            // Vacía de verdad (sin cadena "") para que el texto de la celda anterior pueda desbordar
            if (!s.isEmpty()) cell.setCellValue(s.length() > 32000 ? s.substring(0, 32000) : s);
            cell.setCellStyle(e(estilo));
        }

        void num(Row r, int c, double v, String estilo) {
            Cell cell = r.createCell(c);
            cell.setCellValue(v);
            cell.setCellStyle(e(estilo));
        }

        void fecha(Row r, int c, LocalDate f) {
            Cell cell = r.createCell(c);
            if (f != null) cell.setCellValue(f);
            cell.setCellStyle(e("fecha"));
        }

        void formula(Row r, int c, String f, String estilo) {
            Cell cell = r.createCell(c);
            cell.setCellFormula(f);
            cell.setCellStyle(e(estilo));
        }

        /** SUMIFS sobre la hoja Movimientos. En cada criterio, @ y # son la primera y última fila de datos. */
        String sumaMov(String... criterios) {
            String h = ref(H_MOV) + "!", a = String.valueOf(FILA_CAB + 2), z = String.valueOf(ultimaFilaMov);
            StringBuilder sb = new StringBuilder("SUMIFS(" + h + "$I$" + a + ":$I$" + z);
            for (String c : criterios) sb.append(',').append(h).append(c.replace("@", a).replace("#", z));
            return sb.append(')').toString();
        }

        XSSFSheet hoja(String nombre, String color) {
            XSSFSheet sh = wb.createSheet(nombre);
            sh.setDisplayGridlines(false);
            sh.setTabColor(color(color));
            sh.setDefaultRowHeightInPoints(20);
            return sh;
        }

        void anchos(XSSFSheet sh, int... w) {
            for (int i = 0; i < w.length; i++) sh.setColumnWidth(i, w[i] * 256);
        }

        void imprimir(XSSFSheet sh, int filaRepetida) {
            sh.getPrintSetup().setLandscape(true);
            sh.getPrintSetup().setPaperSize(PrintSetup.A4_PAPERSIZE);
            sh.setFitToPage(true);
            sh.getPrintSetup().setFitWidth((short) 1);
            sh.getPrintSetup().setFitHeight((short) 0);
            sh.setHorizontallyCenter(true);
            if (filaRepetida >= 0) sh.setRepeatingRows(new CellRangeAddress(filaRepetida, filaRepetida, -1, -1));
            sh.getFooter().setRight("&P / &N");
        }

        void colorPorSigno(XSSFSheet sh, CellRangeAddress rango, String primera) {
            colorTexto(sh, rango, primera + ">0", VERDE);
            colorTexto(sh, rango, primera + "<0", ROJO);
        }

        void colorTexto(XSSFSheet sh, CellRangeAddress rango, String condicion, String color) {
            XSSFSheetConditionalFormatting cf = sh.getSheetConditionalFormatting();
            XSSFConditionalFormattingRule regla = cf.createConditionalFormattingRule(condicion);
            regla.createFontFormatting().setFontColor(color(color));
            cf.addConditionalFormatting(new CellRangeAddress[]{rango}, regla);
        }

        void barras(XSSFSheet sh, CellRangeAddress rango, String color) {
            XSSFSheetConditionalFormatting cf = sh.getSheetConditionalFormatting();
            XSSFConditionalFormattingRule regla = cf.createConditionalFormattingRule(color(color));
            XSSFDataBarFormatting db = regla.getDataBarFormatting();
            db.getMinThreshold().setRangeType(ConditionalFormattingThreshold.RangeType.NUMBER);
            db.getMinThreshold().setValue(0d);
            db.getMaxThreshold().setRangeType(ConditionalFormattingThreshold.RangeType.NUMBER);
            db.getMaxThreshold().setValue(1d);
            cf.addConditionalFormatting(new CellRangeAddress[]{rango}, regla);
        }

        // -------------------------------------------------------------- gráficos

        XSSFDrawing dibujo(XSSFSheet sh) {
            return sh.getDrawingPatriarch() != null ? sh.getDrawingPatriarch() : sh.createDrawingPatriarch();
        }

        XSSFChart grafico(XSSFSheet sh, int c1, int r1, int c2, int r2, String titulo) {
            XSSFChart ch = dibujo(sh).createChart(new XSSFClientAnchor(0, 0, 0, 0, c1, r1, c2, r2));
            ch.setTitleText(titulo);
            ch.setTitleOverlay(false);
            var rp = ch.getCTChart().getTitle().getTx().getRich().getPArray(0).getRArray(0);
            var pr = rp.isSetRPr() ? rp.getRPr() : rp.addNewRPr();
            pr.setSz(1200);
            pr.setB(true);
            pr.addNewSolidFill().addNewSrgbClr().setVal(bytes(TINTA));
            // Sin borde y con esquinas rectas
            XDDFShapeProperties sp = ch.getOrAddShapeProperties();
            sp.setFillProperties(relleno(BLANCO));
            XDDFLineProperties borde = new XDDFLineProperties(relleno(BORDE));
            sp.setLineProperties(borde);
            var cs = ch.getCTChartSpace();
            (cs.isSetRoundedCorners() ? cs.getRoundedCorners() : cs.addNewRoundedCorners()).setVal(false);
            return ch;
        }

        XDDFValueAxis ejeValores(XSSFChart ch, XDDFCategoryAxis x) {
            XDDFValueAxis y = ch.createValueAxis(AxisPosition.LEFT);
            y.setCrosses(AxisCrosses.AUTO_ZERO);
            y.setCrossBetween(AxisCrossBetween.BETWEEN);
            y.setNumberFormat("#,##0");
            y.getOrAddMajorGridProperties().setLineProperties(new XDDFLineProperties(relleno("F0EEE9")));
            y.setMajorTickMark(AxisTickMark.NONE);
            y.setMinorTickMark(AxisTickMark.NONE);
            XDDFShapeProperties sp = y.getOrAddShapeProperties();
            sp.setLineProperties(new XDDFLineProperties(relleno(BLANCO)));
            return y;
        }

        void ejeSuave(XDDFCategoryAxis x) {
            x.setMajorTickMark(AxisTickMark.NONE);
            x.setMinorTickMark(AxisTickMark.NONE);
            x.setTickLabelPosition(AxisTickLabelPosition.LOW);
            x.getOrAddShapeProperties().setLineProperties(new XDDFLineProperties(relleno(BORDE)));
        }

        void serieBarras(XDDFBarChartData b, XSSFSheet sh, XDDFDataSource<?> cats, int filaTabla, int col, int n, String nombre, String color) {
            XDDFChartData.Series s = b.addSeries(cats, XDDFDataSourcesFactory.fromNumericCellRange(sh, new CellRangeAddress(filaTabla + 1, filaTabla + n, col, col)));
            s.setTitle(nombre, null);
            s.setFillProperties(relleno(color));
        }

        void leyenda(XSSFChart ch) {
            XDDFChartLegend l = ch.getOrAddLegend();
            l.setPosition(LegendPosition.TOP);
            l.setOverlay(false);
        }

        XDDFSolidFillProperties relleno(String hex) {
            return new XDDFSolidFillProperties(XDDFColor.from(bytes(hex)));
        }

        // -------------------------------------------------------------- estilos

        XSSFCellStyle e(String k) { return estilos.computeIfAbsent(k, this::crear); }

        XSSFCellStyle crear(String k) {
            XSSFCellStyle s = wb.createCellStyle();
            s.setVerticalAlignment(VerticalAlignment.CENTER);
            boolean filaDatos = true;
            switch (k) {
                case "titulo" -> { s.setFont(f(18, true, TINTA)); filaDatos = false; }
                case "suave" -> s.setFont(f(10, false, GRIS));
                case "texto" -> s.setFont(f(11, false, TINTA));
                case "textoNegrita" -> s.setFont(f(11, true, TINTA));
                case "aux" -> { s.setFont(f(8, false, BLANCO)); filaDatos = false; }
                case "oculto" -> s.setFont(f(11, false, BLANCO));
                case "etiquetaDer" -> { s.setFont(f(10, false, GRIS)); s.setAlignment(HorizontalAlignment.RIGHT); filaDatos = false; }
                case "cab", "cabDer", "cabMes" -> {
                    s.setFont(f(10, true, BLANCO));
                    fondo(s, TINTA);
                    if (!k.equals("cab")) s.setAlignment(HorizontalAlignment.RIGHT);
                    if (k.equals("cabMes")) formato(s, "mmm\\ yy");
                    filaDatos = false;
                }
                case "fecha" -> { s.setFont(f(11, false, GRIS)); formato(s, "dd/mm/yyyy"); s.setAlignment(HorizontalAlignment.LEFT); }
                case "mes" -> { s.setFont(f(11, false, GRIS)); formato(s, "mmm\\ yyyy"); s.setAlignment(HorizontalAlignment.LEFT); }
                case "mesLargo" -> { s.setFont(f(11, true, TINTA)); formato(s, "mmmm\\ yyyy"); s.setAlignment(HorizontalAlignment.LEFT); }
                case "dinero", "importe" -> { s.setFont(f(11, false, TINTA)); formato(s, fmtMoneda); s.setAlignment(HorizontalAlignment.RIGHT); }
                case "dineroNegrita", "importeNegrita" -> { s.setFont(f(11, true, TINTA)); formato(s, fmtMoneda); s.setAlignment(HorizontalAlignment.RIGHT); filaDatos = k.startsWith("d"); }
                case "dineroSuave" -> { s.setFont(f(10, false, GRIS)); formato(s, fmtMoneda); s.setAlignment(HorizontalAlignment.RIGHT); }
                case "pct" -> { s.setFont(f(11, false, TINTA)); formato(s, "0.0%"); s.setAlignment(HorizontalAlignment.RIGHT); }
                case "total", "totalDinero", "totalPct" -> {
                    s.setFont(f(11, true, TINTA));
                    fondo(s, PAPEL);
                    if (k.equals("totalDinero")) formato(s, fmtMoneda);
                    if (k.equals("totalPct")) formato(s, "0.0%");
                    if (!k.equals("total")) s.setAlignment(HorizontalAlignment.RIGHT);
                }
                case "selector" -> {
                    s.setFont(f(12, true, VERDE));
                    s.setAlignment(HorizontalAlignment.CENTER);
                    fondo(s, "E6F4ED");
                    filaDatos = false;
                }
                case "enlace" -> { s.setFont(f(10, true, VERDE)); filaDatos = false; }
                case "kpiEtiqueta" -> { s.setFont(f(9, true, GRIS)); fondo(s, PAPEL); s.setIndention((short) 1); s.setVerticalAlignment(VerticalAlignment.BOTTOM); filaDatos = false; }
                case "kpiNota" -> { s.setFont(f(9, false, GRIS)); fondo(s, PAPEL); s.setIndention((short) 1); s.setVerticalAlignment(VerticalAlignment.TOP); filaDatos = false; }
                default -> { // kpiValor<formato><color>
                    boolean pct = k.startsWith("kpiValorpct");
                    s.setFont(f(20, true, k.substring(k.length() - 6)));
                    fondo(s, PAPEL);
                    formato(s, pct ? "0.0%" : fmtMoneda);
                    s.setAlignment(HorizontalAlignment.LEFT);
                    s.setIndention((short) 1);
                    filaDatos = false;
                }
            }
            if (filaDatos && !k.equals("suave")) {
                s.setBorderBottom(BorderStyle.THIN);
                s.setBottomBorderColor(color(BORDE));
            }
            return s;
        }

        XSSFFont f(int pt, boolean negrita, String color) {
            return fuentes.computeIfAbsent(pt + "|" + negrita + "|" + color, x -> {
                XSSFFont fo = wb.createFont();
                fo.setFontName(FUENTE);
                fo.setFontHeightInPoints((short) pt);
                fo.setBold(negrita);
                fo.setColor(color(color));
                return fo;
            });
        }

        void fondo(XSSFCellStyle s, String c) {
            s.setFillForegroundColor(color(c));
            s.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        }

        void formato(XSSFCellStyle s, String f) { s.setDataFormat(wb.createDataFormat().getFormat(f)); }

        // -------------------------------------------------------------- datos

        YearMonth ym(MovimientoDTO m) { return YearMonth.of(m.getAnioAsignado(), m.getMesAsignado()); }

        YearMonth primerMes() { return movs.stream().map(this::ym).min(Comparator.naturalOrder()).orElse(YearMonth.from(d.hoy())); }

        YearMonth ultimoMes() {
            YearMonth hoy = YearMonth.from(d.hoy());
            return movs.stream().map(this::ym).max(Comparator.naturalOrder()).filter(m -> m.isAfter(hoy)).orElse(hoy);
        }
    }

    /** Píxeles a EMU sin depender de métricas de fuente (el contenedor puede no tener fuentes). */
    private static final class Emu {
        static int px(int px) { return px * 9525; }
    }

    private static double suma(Map<String, Double> m) { return m.values().stream().mapToDouble(Double::doubleValue).sum(); }

    private static String nombreCat(MovimientoDTO m) {
        return m.getCategoriaNombre() == null || m.getCategoriaNombre().isBlank() ? SIN_CATEGORIA : m.getCategoriaNombre();
    }

    private static String nombreSub(MovimientoDTO m) {
        return m.getSubcategoriaNombre() == null || m.getSubcategoriaNombre().isBlank() ? SIN_SUB : m.getSubcategoriaNombre();
    }

    /** Importe × factor = equivalente en un mes medio. */
    private static String factorMensual(String frecuencia) {
        return switch (frecuencia == null ? "" : frecuencia) {
            case "semana" -> "52/12";
            case "dos_semanas" -> "26/12";
            case "dos_meses" -> "1/2";
            case "anio" -> "1/12";
            default -> "1";
        };
    }

    static String frecuenciaLegible(String frecuencia) {
        return switch (frecuencia == null ? "" : frecuencia) {
            case "semana" -> "Cada semana";
            case "dos_semanas" -> "Cada 2 semanas";
            case "mes" -> "Cada mes";
            case "dos_meses" -> "Cada 2 meses";
            case "anio" -> "Cada año";
            default -> legible(frecuencia);
        };
    }

    private static String legible(String s) {
        if (s == null || s.isBlank()) return "";
        String t = s.replace('_', ' ').toLowerCase(ES);
        return Character.toUpperCase(t.charAt(0)) + t.substring(1);
    }

    private static String fechaLarga(LocalDate f) { return f.format(DateTimeFormatter.ofPattern("d 'de' MMMM 'de' yyyy", ES)); }
    private static String fechaCorta(LocalDate f) { return f.format(DateTimeFormatter.ofPattern("dd/MM/yyyy")); }
    private static String ref(String hoja) { return "'" + hoja + "'"; }

    private static byte[] bytes(String hex) {
        int v = Integer.parseInt(hex, 16);
        return new byte[]{(byte) (v >> 16), (byte) (v >> 8), (byte) v};
    }

    private static XSSFColor color(String hex) { return new XSSFColor(bytes(hex), null); }
}
