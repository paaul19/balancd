package com.balancdapp.informe;

import com.balancdapp.informe.InformeRedaccion.Grafico;
import com.balancdapp.informe.InformeRedaccion.Tono;
import com.balancdapp.service.EmailService.ImagenInline;
import com.balancdapp.util.MoneyFormatter;
import org.springframework.stereotype.Service;
import org.thymeleaf.ITemplateEngine;
import org.thymeleaf.context.Context;

import java.io.IOException;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.util.*;

/** Convierte datos + redacción en el HTML del correo y sus imágenes. */
@Service
public class InformeCorreo {

    static final String VERDE = "#1a9c63", ROJO = "#d94c42", VIOLETA = "#6d5ef0", TINTA = "#17161a", GRIS = "#6f6d76", SUAVE = "#d9d5cd";
    private static final String[] PALETA = {VERDE, VIOLETA, "#e8a13b", "#4fa3d8", "#e8798f"};
    private static final int ALTO = 92; // px de las barras

    public record Correo(String asunto, String html, List<ImagenInline> imagenes) {}

    public record Cifra(String etiqueta, String valor, String delta, String color) {}
    public record Barra(String etiqueta, String valor, int alto, int alto2, String color, boolean actual) {}
    public record Linea(String nombre, String valor, String detalle, int pct, String color) {}
    public record Vista(String tipo, String titulo, String cid, List<Barra> barras, List<Linea> lineas, String pie) {}
    public record Bloque(String titulo, String texto, String color, Vista grafico) {}

    private final ITemplateEngine motor;

    public InformeCorreo(ITemplateEngine motor) { this.motor = motor; }

    public Correo montar(InformeDatos d, InformeRedaccion r) throws IOException {
        MoneyFormatter f = new MoneyFormatter(d.moneda);
        List<ImagenInline> imagenes = new ArrayList<>();
        Set<String> usados = new HashSet<>();
        List<Bloque> bloques = new ArrayList<>();
        for (InformeRedaccion.Punto p : r.puntos) {
            Grafico g = p.grafico == null ? Grafico.NINGUNO : p.grafico;
            String clave = g == Grafico.UNA_CATEGORIA ? g + "|" + p.categoria : g.name();
            Vista v = g != Grafico.NINGUNO && usados.add(clave) ? grafico(g, p.categoria, d, f, imagenes) : null;
            bloques.add(new Bloque(p.titulo, p.texto, color(p.tono), v));
        }

        InformeDatos.Mes t = d.totales(d.mes), ant = d.totales(d.mes.minusMonths(1));
        boolean comparar = !ant.vacio() && d.cerrado;
        String prev = mesCorto(d.mes.minusMonths(1));
        List<Cifra> cifras = List.of(
                new Cifra("Ingresos", f.format(t.ingresos()), comparar ? delta(t.ingresos() - ant.ingresos(), prev, f) : "", t.ingresos() >= ant.ingresos() ? VERDE : GRIS),
                new Cifra("Gastos", f.format(t.gastos()), comparar ? delta(t.gastos() - ant.gastos(), prev, f) : "", t.gastos() <= ant.gastos() ? VERDE : ROJO));

        Context c = new Context(InformeDatos.ES);
        c.setVariable("mes", InformeDatos.nombreMes(d.mes));
        c.setVariable("cerrado", d.cerrado);
        c.setVariable("r", r);
        c.setVariable("ahorro", f.format(t.ahorro()));
        c.setVariable("ahorroColor", t.ahorro() >= 0 ? "#32d399" : "#ff8a82");
        c.setVariable("tasa", t.ingresos() > 0 ? Math.round(t.ahorro() / t.ingresos() * 100) + " % de lo que ingresas" : "");
        c.setVariable("cifras", cifras);
        c.setVariable("bloques", bloques);
        return new Correo(r.asunto == null || r.asunto.isBlank() ? "Tu " + InformeDatos.nombreMes(d.mes).toLowerCase(InformeDatos.ES) : r.asunto.replaceAll("[\\r\\n]+", " "),
                motor.process("email/informe", c), imagenes);
    }

    /** null si no hay datos suficientes para dibujarlo (aunque el modelo lo haya pedido). */
    private Vista grafico(Grafico g, String categoria, InformeDatos d, MoneyFormatter f, List<ImagenInline> imagenes) throws IOException {
        switch (g) {
            case CATEGORIAS: {
                LinkedHashMap<String, Double> m = d.gastoPorCategoria(d.mes);
                double total = m.values().stream().mapToDouble(Double::doubleValue).sum();
                if (total <= 0) return null;
                List<Linea> l = new ArrayList<>();
                List<Double> valores = new ArrayList<>();
                List<String> colores = new ArrayList<>();
                double otros = 0;
                int i = 0;
                for (var e : m.entrySet()) {
                    // con 6 categorías justas, la sexta sería "Otras" de una sola: se agrupa igual
                    if (i < PALETA.length) {
                        l.add(new Linea(e.getKey(), f.format(e.getValue()), Math.round(e.getValue() / total * 100) + " %", 0, PALETA[i]));
                        valores.add(e.getValue());
                        colores.add(PALETA[i]);
                    } else otros += e.getValue();
                    i++;
                }
                if (otros > 0) {
                    l.add(new Linea("Otras", f.format(otros), Math.round(otros / total * 100) + " %", 0, SUAVE));
                    valores.add(otros);
                    colores.add(SUAVE);
                }
                imagenes.add(new ImagenInline("categorias", InformeGraficos.donut(valores, colores)));
                return new Vista("donut", "Reparto del gasto", "categorias", List.of(), l, "");
            }
            case EVOLUCION: {
                List<InformeDatos.Mes> meses = d.ultimos(6);
                double max = meses.stream().mapToDouble(x -> Math.max(x.ingresos(), x.gastos())).max().orElse(0);
                if (meses.size() < 2 || max <= 0) return null;
                List<Barra> b = meses.stream().map(x -> new Barra(mesCorto(x.ym()), "", alto(x.ingresos(), max), alto(x.gastos(), max), VERDE, x.ym().equals(d.mes))).toList();
                return new Vista("doble", "Ingresos y gastos", null, b, List.of(), "");
            }
            case UNA_CATEGORIA: {
                if (categoria == null || categoria.isBlank()) return null;
                List<InformeDatos.Mes> meses = d.ultimos(6);
                double[] v = meses.stream().mapToDouble(x -> d.gastoPorCategoria(x.ym()).getOrDefault(categoria, 0.0)).toArray();
                double max = Arrays.stream(v).max().orElse(0);
                if (v.length < 2 || max <= 0) return null;
                List<Barra> b = new ArrayList<>();
                for (int i = 0; i < v.length; i++) {
                    boolean act = meses.get(i).ym().equals(d.mes);
                    b.add(new Barra(mesCorto(meses.get(i).ym()), entero(v[i], f), alto(v[i], max), 0, act ? VERDE : SUAVE, act));
                }
                return new Vista("simple", categoria, null, b, List.of(), "");
            }
            case DIAS: {
                double[] v = d.gastoPorDia();
                double max = Arrays.stream(v).max().orElse(0);
                if (max <= 0) return null;
                List<Barra> b = new ArrayList<>();
                int mejor = 0;
                for (int i = 0; i < v.length; i++) if (v[i] > v[mejor]) mejor = i;
                for (int i = 0; i < v.length; i++) b.add(new Barra("", "", alto(v[i], max), 0, i == mejor ? VERDE : SUAVE, i == mejor));
                return new Vista("dias", "Gasto de cada día", null, b, List.of(),
                        "El día de más gasto fue el " + (mejor + 1) + ": " + f.format(v[mejor]));
            }
            case PRESUPUESTOS: {
                List<Linea> l = d.presupuestos.stream().filter(p -> p.getLimite() > 0)
                        .sorted(Comparator.comparingDouble((com.balancdapp.service.EncryptedPresupuestoService.PresupuestoDTO p) -> p.getGastado() / p.getLimite()).reversed()).limit(6)
                        .map(p -> new Linea(p.getEtiqueta(), f.format(p.getGastado()) + " de " + f.format(p.getLimite()), "",
                                pct(p.getGastado() / p.getLimite()), p.getGastado() > p.getLimite() ? ROJO : p.getGastado() >= 0.8 * p.getLimite() ? "#e8a13b" : VERDE)).toList();
                return l.isEmpty() ? null : new Vista("progreso", "Presupuestos", null, List.of(), l, "");
            }
            case OBJETIVOS: {
                List<Linea> l = d.objetivos.stream().filter(o -> o.getObjetivo() > 0).limit(6)
                        .map(o -> new Linea(o.getNombre(), f.format(o.getSaldoActual()) + " de " + f.format(o.getObjetivo()), "",
                                pct(o.getSaldoActual() / o.getObjetivo()), VIOLETA)).toList();
                return l.isEmpty() ? null : new Vista("progreso", "Objetivos de ahorro", null, List.of(), l, "");
            }
            default: return null;
        }
    }

    private static int pct(double v) { return (int) Math.max(0, Math.min(100, Math.round(v * 100))); }
    private static int alto(double v, double max) { return v <= 0 ? 2 : (int) Math.max(3, Math.round(v / max * ALTO)); }
    private static String color(Tono t) { return t == Tono.POSITIVO ? VERDE : t == Tono.ATENCION ? ROJO : VIOLETA; }
    private static String delta(double v, String prev, MoneyFormatter f) {
        return Math.abs(v) < 0.005 ? "igual que en " + prev : (v > 0 ? "+" : "−") + f.format(Math.abs(v)) + " vs. " + prev;
    }

    private static String entero(double v, MoneyFormatter f) {
        String n = String.format(InformeDatos.ES, "%,d", Math.round(v));
        return f.isSimboloAlFinal() ? n + " " + f.getSimbolo() : f.getSimbolo() + n;
    }

    private static String mesCorto(YearMonth ym) { return ym.getMonth().getDisplayName(TextStyle.SHORT_STANDALONE, InformeDatos.ES).replace(".", "").toLowerCase(InformeDatos.ES); }
}
