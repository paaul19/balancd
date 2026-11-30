package com.balancdapp.informe;

import com.balancdapp.service.EncryptedCuentaService.CuentaDTO;
import com.balancdapp.service.EncryptedMovimientoRecurrenteService.MovimientoRecurrenteDTO;
import com.balancdapp.service.EncryptedMovimientoService.MovimientoDTO;
import com.balancdapp.service.EncryptedObjetivoService.ObjetivoDTO;
import com.balancdapp.service.EncryptedPresupuestoService.PresupuestoDTO;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Todos los números del informe, calculados aquí y nunca por la IA: esta clase alimenta tanto el
 * texto que se le pasa al modelo ({@link #contexto}) como los gráficos del correo.
 */
public class InformeDatos {

    static final Locale ES = Locale.forLanguageTag("es-ES");
    private static final int MAX_MOVIMIENTOS = 400;
    public static final String SIN_CATEGORIA = "Sin categoría";

    public record Mes(YearMonth ym, double ingresos, double gastos) {
        public double ahorro() { return ingresos - gastos; }
        public boolean vacio() { return ingresos == 0 && gastos == 0; }
    }

    public final String usuario, moneda;
    public final YearMonth mes;
    public final LocalDate hoy;
    public final boolean cerrado;
    public final List<MovimientoDTO> movimientos;
    public final List<PresupuestoDTO> presupuestos;
    public final List<ObjetivoDTO> objetivos;
    private final List<CuentaDTO> cuentas;
    private final List<MovimientoRecurrenteDTO> recurrentes;
    private final YearMonth primerMes;

    public InformeDatos(String usuario, String moneda, YearMonth mes, LocalDate hoy, List<MovimientoDTO> movimientos, List<CuentaDTO> cuentas,
                        List<MovimientoRecurrenteDTO> recurrentes, List<PresupuestoDTO> presupuestos, List<ObjetivoDTO> objetivos) {
        this.usuario = usuario;
        this.moneda = moneda == null ? "EUR" : moneda;
        this.mes = mes;
        this.hoy = hoy;
        this.cerrado = mes.isBefore(YearMonth.from(hoy));
        this.movimientos = movimientos;
        this.cuentas = cuentas;
        this.recurrentes = recurrentes;
        this.presupuestos = presupuestos;
        this.objetivos = objetivos;
        this.primerMes = movimientos.stream().map(InformeDatos::ym).min(Comparator.naturalOrder()).orElse(mes);
    }

    static YearMonth ym(MovimientoDTO m) { return YearMonth.of(m.getAnioAsignado(), m.getMesAsignado()); }

    static String cat(MovimientoDTO m) {
        return m.getCategoriaNombre() == null || m.getCategoriaNombre().isBlank() ? SIN_CATEGORIA : m.getCategoriaNombre();
    }

    public static String nombreMes(YearMonth ym) {
        String s = ym.getMonth().getDisplayName(TextStyle.FULL_STANDALONE, ES);
        return Character.toUpperCase(s.charAt(0)) + s.substring(1) + " " + ym.getYear();
    }

    public List<MovimientoDTO> del(YearMonth ym) { return movimientos.stream().filter(m -> ym(m).equals(ym)).toList(); }

    public Mes totales(YearMonth ym) {
        double i = 0, g = 0;
        for (MovimientoDTO m : del(ym)) if (m.isIngreso()) i += m.getCantidad(); else g += m.getCantidad();
        return new Mes(ym, i, g);
    }

    /** Los n meses que terminan en el del informe, sin los anteriores al primer movimiento. */
    public List<Mes> ultimos(int n) {
        List<Mes> l = new ArrayList<>();
        for (int i = n - 1; i >= 0; i--) if (!mes.minusMonths(i).isBefore(primerMes)) l.add(totales(mes.minusMonths(i)));
        return l;
    }

    /** Gasto por categoría, de mayor a menor. */
    public LinkedHashMap<String, Double> gastoPorCategoria(YearMonth ym) {
        Map<String, Double> m = new HashMap<>();
        for (MovimientoDTO x : del(ym)) if (!x.isIngreso()) m.merge(cat(x), x.getCantidad(), Double::sum);
        return ordenar(m);
    }

    public double[] gastoPorDia() {
        double[] d = new double[mes.lengthOfMonth()];
        for (MovimientoDTO m : del(mes)) {
            if (!m.isIngreso()) d[Math.max(1, Math.min(m.getFecha().getDayOfMonth(), d.length)) - 1] += m.getCantidad();
        }
        return d;
    }

    public boolean hayDatos() { return !del(mes).isEmpty(); }

    // ------------------------------------------------------------------ contexto para el modelo

    public Map<String, Object> contexto(String informeAnterior) {
        Map<String, Object> c = new LinkedHashMap<>();
        Mes t = totales(mes);
        c.put("usuario", usuario);
        c.put("moneda", moneda);
        c.put("mes", nombreMes(mes));
        c.put("mes_cerrado", cerrado);
        if (!cerrado) c.put("dia_de_hoy", hoy.toString());
        c.put("meses_de_historial", (int) primerMes.until(mes, java.time.temporal.ChronoUnit.MONTHS) + 1);

        Map<String, Object> tot = totalesMapa(t);
        double[] dias = gastoPorDia();
        int transcurridos = cerrado ? dias.length : hoy.getDayOfMonth();
        tot.put("num_movimientos", del(mes).size());
        tot.put("gasto_medio_diario", r(t.gastos() / transcurridos));
        c.put("totales_del_mes", tot);

        Map<String, Object> comp = new LinkedHashMap<>();
        Mes ant = totales(mes.minusMonths(1));
        if (!ant.vacio()) comp.put("mes_anterior", comparado(t, ant));
        if (!cerrado) {
            double g = del(mes.minusMonths(1)).stream().filter(m -> !m.isIngreso() && m.getFecha().getDayOfMonth() <= hoy.getDayOfMonth()).mapToDouble(MovimientoDTO::getCantidad).sum();
            comp.put("gasto_mes_anterior_a_este_mismo_dia", r(g));
        }
        for (int n : new int[]{3, 6, 12}) {
            List<Mes> prev = previos(n);
            if (prev.size() < Math.min(n, 2)) continue;
            comp.put("media_" + n + "_meses_anteriores", comparado(t, new Mes(mes, media(prev, true), media(prev, false))));
            if (prev.size() < n) break; // no hay más historial: las medias más largas serían iguales
        }
        Mes hace1 = totales(mes.minusYears(1));
        if (!hace1.vacio()) comp.put("mismo_mes_anio_anterior", comparado(t, hace1));
        Mes anio = acumulado(mes.getYear());
        comp.put("acumulado_anio", totalesMapa(anio));
        Mes anioAnt = acumulado(mes.getYear() - 1);
        if (!anioAnt.vacio()) comp.put("acumulado_anio_anterior_hasta_el_mismo_mes", comparado(anio, anioAnt));
        c.put("comparativas", comp);

        c.put("gasto_por_categoria", categorias(t));
        Map<String, Double> ing = new HashMap<>();
        for (MovimientoDTO m : del(mes)) if (m.isIngreso()) ing.merge(cat(m), m.getCantidad(), Double::sum);
        c.put("ingresos_por_categoria", redondear(ordenar(ing)));

        List<Map<String, Object>> evo = new ArrayList<>();
        for (Mes m : ultimos(12)) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("mes", m.ym().toString());
            x.putAll(totalesMapa(m));
            x.put("por_categoria", redondear(gastoPorCategoria(m.ym())));
            evo.add(x);
        }
        c.put("evolucion_12_meses", evo);

        c.put("presupuestos", presupuestos.stream().map(p -> mapa("nombre", p.getEtiqueta(), "limite", r(p.getLimite()), "gastado", r(p.getGastado()),
                "restante", r(p.getRestante()), "porcentaje_usado", p.getLimite() > 0 ? pct(p.getGastado() / p.getLimite()) : 0)).toList());
        c.put("objetivos_de_ahorro", objetivos.stream().map(o -> mapa("nombre", o.getNombre(), "tipo", o.isMensual() ? "mensual" : "total", "meta", r(o.getObjetivo()),
                "llevas", r(o.getSaldoActual()), "falta", r(Math.max(0, o.getObjetivo() - o.getSaldoActual())), "porcentaje", (int) Math.round(o.getPorcentaje()),
                "fecha_limite", o.getFechaLimite() == null ? "" : o.getFechaLimite().toString())).toList());
        c.put("recurrentes_activos", recurrentes.stream().filter(MovimientoRecurrenteDTO::isActivo).map(x -> mapa("concepto", x.getAsunto(),
                "tipo", x.isIngreso() ? "ingreso" : "gasto", "importe", r(x.getCantidad()), "cada", x.getFrecuencia())).toList());
        c.put("saldo_cuentas_hoy", cuentas.stream().filter(CuentaDTO::isActiva).map(x -> mapa("cuenta", x.getNombre(), "saldo", r(x.getSaldoActual()))).toList());

        List<MovimientoDTO> movs = del(mes);
        if (movs.size() > MAX_MOVIMIENTOS) {
            c.put("nota_movimientos", "Solo se listan los " + MAX_MOVIMIENTOS + " de mayor importe; los totales sí incluyen todos.");
            movs = movs.stream().sorted(Comparator.comparingDouble(MovimientoDTO::getCantidad).reversed()).limit(MAX_MOVIMIENTOS).toList();
        }
        c.put("movimientos", movs.stream().sorted(Comparator.comparing(MovimientoDTO::getFecha)).map(m -> String.join(" | ",
                m.getFecha().toString(), m.getFecha().getDayOfWeek().getDisplayName(TextStyle.SHORT, ES), m.isIngreso() ? "ingreso" : "gasto",
                cat(m) + (m.getSubcategoriaNombre() == null ? "" : " > " + m.getSubcategoriaNombre()),
                m.getAsunto() == null ? "" : m.getAsunto().replaceAll("\\s+", " "), String.format(Locale.ROOT, "%.2f", m.getCantidad()))).toList());
        if (informeAnterior != null) c.put("tu_informe_anterior", informeAnterior);
        return c;
    }

    private List<Map<String, Object>> categorias(Mes t) {
        Map<String, Double> actual = gastoPorCategoria(mes), anterior = gastoPorCategoria(mes.minusMonths(1));
        List<YearMonth> prev = previos(6).stream().map(Mes::ym).toList();
        List<Map<String, Object>> l = new ArrayList<>();
        Set<String> nombres = new LinkedHashSet<>(actual.keySet());
        nombres.addAll(anterior.keySet());
        for (String n : nombres) {
            double v = actual.getOrDefault(n, 0.0);
            Map<String, Object> x = mapa("categoria", n, "gasto", r(v), "porcentaje_del_gasto", t.gastos() > 0 ? pct(v / t.gastos()) : 0,
                    "num_movimientos", del(mes).stream().filter(m -> !m.isIngreso() && cat(m).equals(n)).count(),
                    "mes_anterior", r(anterior.getOrDefault(n, 0.0)), "diferencia_mes_anterior", r(v - anterior.getOrDefault(n, 0.0)));
            if (prev.size() >= 2) {
                double media = prev.stream().mapToDouble(y -> gastoPorCategoria(y).getOrDefault(n, 0.0)).average().orElse(0);
                x.put("media_" + prev.size() + "_meses_anteriores", r(media));
                x.put("diferencia_con_la_media", r(v - media));
                if (media > 0) x.put("variacion_sobre_la_media_pct", pct(v / media - 1));
            }
            Map<String, Double> subs = new HashMap<>();
            for (MovimientoDTO m : del(mes)) {
                if (!m.isIngreso() && cat(m).equals(n) && m.getSubcategoriaNombre() != null) subs.merge(m.getSubcategoriaNombre(), m.getCantidad(), Double::sum);
            }
            if (!subs.isEmpty()) x.put("subcategorias", redondear(ordenar(subs)));
            l.add(x);
        }
        return l;
    }

    private List<Mes> previos(int n) {
        List<Mes> l = new ArrayList<>();
        for (int i = n; i >= 1; i--) if (!mes.minusMonths(i).isBefore(primerMes)) l.add(totales(mes.minusMonths(i)));
        return l;
    }

    private Mes acumulado(int anio) {
        double i = 0, g = 0;
        for (int m = 1; m <= mes.getMonthValue(); m++) {
            Mes x = totales(YearMonth.of(anio, m));
            i += x.ingresos();
            g += x.gastos();
        }
        return new Mes(mes, i, g);
    }

    private static double media(List<Mes> l, boolean ingresos) {
        return l.stream().mapToDouble(m -> ingresos ? m.ingresos() : m.gastos()).average().orElse(0);
    }

    private static Map<String, Object> totalesMapa(Mes m) {
        Map<String, Object> x = mapa("ingresos", r(m.ingresos()), "gastos", r(m.gastos()), "ahorro", r(m.ahorro()));
        if (m.ingresos() > 0) x.put("tasa_ahorro_pct", pct(m.ahorro() / m.ingresos()));
        return x;
    }

    private static Map<String, Object> comparado(Mes t, Mes ref) {
        Map<String, Object> x = totalesMapa(ref);
        x.put("diferencia_ingresos", r(t.ingresos() - ref.ingresos()));
        x.put("diferencia_gastos", r(t.gastos() - ref.gastos()));
        x.put("diferencia_ahorro", r(t.ahorro() - ref.ahorro()));
        if (ref.gastos() > 0) x.put("variacion_gastos_pct", pct(t.gastos() / ref.gastos() - 1));
        return x;
    }

    private static LinkedHashMap<String, Double> ordenar(Map<String, Double> m) {
        return m.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (a, b) -> a, LinkedHashMap::new));
    }

    private static Map<String, Double> redondear(Map<String, Double> m) {
        Map<String, Double> x = new LinkedHashMap<>();
        m.forEach((k, v) -> x.put(k, r(v)));
        return x;
    }

    private static Map<String, Object> mapa(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    private static double r(double v) { return Math.round(v * 100) / 100.0; }
    private static long pct(double v) { return Math.round(v * 100); }
}
