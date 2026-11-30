package com.balancdapp.service;

import com.balancdapp.informe.*;
import com.balancdapp.informe.InformeRedaccion.*;
import org.junit.jupiter.api.Test;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import java.nio.file.*;
import java.time.YearMonth;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class InformeCorreoTest {

    static Punto punto(String t, String x, Tono tono, Grafico g, String c) {
        Punto p = new Punto();
        p.titulo = t; p.texto = x; p.tono = tono; p.grafico = g; p.categoria = c;
        return p;
    }

    static Consejo consejo(String t, String x) {
        Consejo c = new Consejo();
        c.titulo = t; c.texto = x;
        return c;
    }

    @Test
    void montaElCorreoConTodosLosGraficos() throws Exception {
        var datos = ExcelExportServiceTest.datos(ExcelExportServiceTest.ejemplo(), true);
        InformeDatos d = new InformeDatos("paul", "EUR", YearMonth.of(2026, 11), ExcelExportServiceTest.HOY.plusDays(1), datos.movimientos(),
                datos.cuentas(), datos.recurrentes(), datos.presupuestos(), datos.objetivos());
        InformeRedaccion r = new InformeRedaccion();
        r.asunto = "Tu noviembre, en claro";
        r.titular = "Ahorras, pero el delivery se come el margen";
        r.resumen = "Texto de ejemplo para ver el diseño: cierras el mes en positivo, con un gasto algo mayor que en octubre y casi todo el aumento en comida a domicilio.";
        r.puntos = List.of(
                punto("La vivienda pesa más que nunca", "Texto de ejemplo. Este párrafo ocupa lo mismo que ocuparía uno real: entre cuarenta y noventa palabras sobre lo que ha pasado en el mes, por qué llama la atención y con qué conviene compararlo para entender si es algo puntual o un hábito.", Tono.NEUTRO, Grafico.CATEGORIAS, ""),
                punto("Dos presupuestos al límite", "Texto de ejemplo <b>escapado</b>. El de delivery se ha superado y el de ocio se queda cerca.", Tono.ATENCION, Grafico.PRESUPUESTOS, ""),
                punto("El ahorro aguanta", "Texto de ejemplo sobre la evolución de los últimos meses.", Tono.POSITIVO, Grafico.EVOLUCION, ""),
                punto("Alimentación, al alza", "Texto de ejemplo.", Tono.ATENCION, Grafico.UNA_CATEGORIA, "Alimentación"),
                punto("Días caros", "Texto de ejemplo.", Tono.NEUTRO, Grafico.DIAS, ""),
                punto("Japón, más cerca", "Texto de ejemplo.", Tono.POSITIVO, Grafico.OBJETIVOS, ""));
        r.consejos = List.of(consejo("Limita el delivery a los domingos", "Texto de ejemplo con una acción concreta, su motivo y una forma sencilla de comprobar el mes que viene si ha funcionado."),
                consejo("Revisa las suscripciones", "Texto de ejemplo con una acción concreta."));

        ClassLoaderTemplateResolver tr = new ClassLoaderTemplateResolver();
        tr.setPrefix("templates/");
        tr.setSuffix(".html");
        tr.setCharacterEncoding("UTF-8");
        SpringTemplateEngine motor = new SpringTemplateEngine();
        motor.setTemplateResolver(tr);
        var c = new InformeCorreo(motor).montar(d, r);
        assertTrue(c.html().contains("&lt;b&gt;"), "el texto del modelo va escapado");
        assertFalse(c.html().contains(" th:"));
        assertEquals(1, c.imagenes().size());

        // Para verlo en el navegador: la imagen cid se sustituye por un archivo
        Files.writeString(Path.of("target/informe.html"), c.html().replace("cid:categorias", "categorias.png").replace("https://balancd.es/images/", ""));
        Files.write(Path.of("target/categorias.png"), c.imagenes().get(0).png());

        String json = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(d.contexto(null));
        Files.writeString(Path.of("target/contexto.html"), json);
        assertFalse(json.contains("NaN") || json.contains("Infinity"));
    }
}
