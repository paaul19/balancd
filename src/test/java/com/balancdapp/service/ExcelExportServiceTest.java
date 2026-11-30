package com.balancdapp.service;

import com.balancdapp.service.EncryptedCuentaService.CuentaDTO;
import com.balancdapp.service.EncryptedMovimientoRecurrenteService.MovimientoRecurrenteDTO;
import com.balancdapp.service.EncryptedMovimientoService.MovimientoDTO;
import com.balancdapp.service.EncryptedObjetivoService.ObjetivoDTO;
import com.balancdapp.service.EncryptedPresupuestoService.PresupuestoDTO;
import com.balancdapp.service.EncryptedTransferenciaService.TransferenciaDTO;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class ExcelExportServiceTest {

    static final LocalDate HOY = LocalDate.of(2026, 11, 30);

    static MovimientoDTO mov(LocalDate f, double v, boolean ing, String cat, String sub, String asunto) {
        MovimientoDTO m = new MovimientoDTO();
        m.setFecha(f);
        m.setMesAsignado(f.getMonthValue());
        m.setAnioAsignado(f.getYear());
        m.setCantidad(v);
        m.setIngreso(ing);
        m.setCategoriaNombre(cat);
        m.setSubcategoriaNombre(sub);
        m.setAsunto(asunto);
        m.setCuentaNombre("Cuenta principal");
        return m;
    }

    static List<MovimientoDTO> ejemplo() {
        Random rnd = new Random(7);
        String[][] g = {{"Alimentación", "Supermercado", "Mercadona"}, {"Alimentación", "Delivery", "Glovo"}, {"Alimentación", "Delivery", "Uber Eats"},
                {"Transporte", "Gasolina", "Repsol"}, {"Ocio", "Salidas", "Cena"}, {"Ocio", "Suscripciones", "Spotify"},
                {"Compras", "Ropa", "Zara"}, {"Salud", "Farmacia", "Farmacia"}, {null, null, "=1+1"}};
        List<MovimientoDTO> l = new ArrayList<>();
        for (YearMonth ym = YearMonth.of(2025, 6); !ym.isAfter(YearMonth.of(2026, 11)); ym = ym.plusMonths(1)) {
            l.add(mov(ym.atDay(1), 1850, true, "Nómina", null, "Nómina"));
            l.add(mov(ym.atDay(2), 620, false, "Vivienda", "Alquiler", "Alquiler"));
            for (int i = 0; i < 22; i++) {
                String[] x = g[rnd.nextInt(g.length)];
                l.add(mov(ym.atDay(1 + rnd.nextInt(28)), Math.round((4 + rnd.nextDouble() * 70) * 100) / 100.0, false, x[0], x[1], x[2]));
            }
        }
        return l;
    }

    static ExcelExportService.Datos datos(List<MovimientoDTO> movs, boolean resto) {
        List<CuentaDTO> cuentas = new ArrayList<>();
        List<TransferenciaDTO> tr = new ArrayList<>();
        List<MovimientoRecurrenteDTO> rec = new ArrayList<>();
        List<PresupuestoDTO> pre = new ArrayList<>();
        List<ObjetivoDTO> obj = new ArrayList<>();
        if (resto) {
            for (int i = 0; i < 2; i++) {
                CuentaDTO c = new CuentaDTO();
                c.setNombre(i == 0 ? "Cuenta principal" : "Ahorro");
                c.setTipo("BANCO");
                c.setSaldoInicial(500);
                c.setSaldoActual(i == 0 ? 2310.4 : 4100);
                c.setActiva(true);
                cuentas.add(c);
            }
            TransferenciaDTO t = new TransferenciaDTO();
            t.setFecha(HOY.minusDays(9));
            t.setCuentaOrigenNombre("Cuenta principal");
            t.setCuentaDestinoNombre("Ahorro");
            t.setImporte(200);
            tr.add(t);
            MovimientoRecurrenteDTO r = new MovimientoRecurrenteDTO();
            r.setAsunto("Spotify");
            r.setCantidad(10.99);
            r.setFrecuencia("mes");
            r.setFechaInicio(LocalDate.of(2025, 1, 5));
            r.setActivo(true);
            rec.add(r);
            double[][] pv = {{60, 74.5}, {250, 180}, {100, 88}};
            String[] pn = {"Alimentación · Delivery", "Alimentación · Supermercado", "Ocio"};
            for (int i = 0; i < 3; i++) {
                PresupuestoDTO p = new PresupuestoDTO();
                p.setEtiqueta(pn[i]);
                p.setLimite(pv[i][0]);
                p.setGastado(pv[i][1]);
                p.setRestante(pv[i][0] - pv[i][1]);
                p.setExcedido(pv[i][1] > pv[i][0]);
                pre.add(p);
            }
            ObjetivoDTO o = new ObjetivoDTO();
            o.setNombre("Viaje a Japón");
            o.setCuentaNombre("Ahorro");
            o.setObjetivo(5000);
            o.setSaldoActual(4100);
            o.setPorcentaje(82);
            o.setFechaLimite(LocalDate.of(2027, 6, 1));
            obj.add(o);
        }
        return new ExcelExportService.Datos("paul", "EUR", HOY, movs, cuentas, tr, rec, pre, obj);
    }

    private static byte[] libro(ExcelExportService.Datos d) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ExcelExportService.escribir(d, out);
        return out.toByteArray();
    }

    @Test
    void losTotalesDelLibroCuadranConLosMovimientos() throws Exception {
        List<MovimientoDTO> movs = ejemplo();
        byte[] b = libro(datos(movs, true));
        Files.write(Path.of("target/ejemplo.xlsx"), b);
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(b))) {
            for (Sheet s : wb) for (Row r : s) for (Cell c : r)
                if (c.getCellType() == CellType.FORMULA)
                    assertNotEquals(CellType.ERROR, c.getCachedFormulaResultType(), s.getSheetName() + "!" + c.getAddress() + " " + c.getCellFormula());
            double ing = movs.stream().filter(m -> m.isIngreso() && m.getAnioAsignado() == 2026).mapToDouble(MovimientoDTO::getCantidad).sum();
            double gas = movs.stream().filter(m -> !m.isIngreso() && m.getAnioAsignado() == 2026).mapToDouble(MovimientoDTO::getCantidad).sum();
            Sheet res = wb.getSheet("Resumen");
            assertEquals(ing, res.getRow(5).getCell(1).getNumericCellValue(), 0.01);
            assertEquals(gas, res.getRow(5).getCell(4).getNumericCellValue(), 0.01);
            // El ranking de categorías suma todo el gasto del año (hay menos de 8 categorías)
            double ranking = 0;
            for (int i = 31; i < 31 + 7; i++) ranking += res.getRow(i).getCell(10).getNumericCellValue();
            assertEquals(gas, ranking, 0.02);
            // Histórico completo
            Sheet mes = wb.getSheet("Por mes");
            double total = movs.stream().mapToDouble(m -> m.isIngreso() ? m.getCantidad() : -m.getCantidad()).sum();
            assertEquals(total, mes.getRow(4 + 18).getCell(4).getNumericCellValue(), 0.01);
            // Un concepto que empieza por "=" es texto, nunca fórmula
            for (Row r : wb.getSheet("Movimientos")) {
                Cell c = r.getCell(6);
                if (c != null) assertNotEquals(CellType.FORMULA, c.getCellType());
            }
        }
    }

    @Test
    void usuarioSinDatos() throws Exception {
        byte[] b = libro(datos(List.of(), false));
        Files.write(Path.of("target/vacio.xlsx"), b);
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(b))) {
            for (Sheet s : wb) for (Row r : s) for (Cell c : r)
                if (c.getCellType() == CellType.FORMULA) assertNotEquals(CellType.ERROR, c.getCachedFormulaResultType(), c.getCellFormula());
        }
    }
}
