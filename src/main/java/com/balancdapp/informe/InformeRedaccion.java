package com.balancdapp.informe;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;

import java.util.List;

/** Lo que escribe el modelo. Los campos públicos definen el esquema JSON de la respuesta. */
public class InformeRedaccion {

    public enum Tono { POSITIVO, NEUTRO, ATENCION }

    public enum Grafico { NINGUNO, CATEGORIAS, EVOLUCION, UNA_CATEGORIA, DIAS, PRESUPUESTOS, OBJETIVOS }

    @JsonPropertyDescription("Asunto del correo: máximo 55 caracteres, concreto, sin emojis ni importes.")
    public String asunto;
    @JsonPropertyDescription("Titular del informe: una frase de máximo 12 palabras con la idea más importante del mes.")
    public String titular;
    @JsonPropertyDescription("Dos o tres frases que resumen el mes.")
    public String resumen;
    @JsonPropertyDescription("Entre 3 y 5 hallazgos, ordenados por importancia.")
    public List<Punto> puntos;
    @JsonPropertyDescription("Entre 2 y 4 consejos accionables.")
    public List<Consejo> consejos;

    public static class Punto {
        @JsonPropertyDescription("Título de máximo 8 palabras.")
        public String titulo;
        @JsonPropertyDescription("De 40 a 90 palabras.")
        public String texto;
        public Tono tono;
        @JsonPropertyDescription("Gráfico que acompaña a este hallazgo, o NINGUNO.")
        public Grafico grafico;
        @JsonPropertyDescription("Solo si el gráfico es UNA_CATEGORIA: nombre exacto de la categoría. En otro caso, cadena vacía.")
        public String categoria;
    }

    public static class Consejo {
        @JsonPropertyDescription("Acción en máximo 8 palabras, empezando por un verbo.")
        public String titulo;
        @JsonPropertyDescription("De 20 a 45 palabras: qué hacer exactamente y por qué.")
        public String texto;
    }
}
