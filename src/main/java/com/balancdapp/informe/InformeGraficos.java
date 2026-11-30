package com.balancdapp.informe;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.geom.Arc2D;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;

/**
 * Imágenes del correo. No dibujan texto a propósito: las etiquetas van en HTML (accesibles y
 * nítidas) y así no hace falta ninguna fuente instalada en el contenedor.
 */
final class InformeGraficos {

    private InformeGraficos() {}

    static byte[] donut(List<Double> valores, List<String> colores) throws IOException {
        int n = 400;
        BufferedImage img = new BufferedImage(n, n, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        double total = valores.stream().mapToDouble(Double::doubleValue).sum();
        double hueco = valores.size() > 1 ? 2.2 : 0, ini = 90, m = 8;
        Area agujero = new Area(new Ellipse2D.Double(n * .22, n * .22, n * .56, n * .56));
        for (int i = 0; i < valores.size() && total > 0; i++) {
            double ang = valores.get(i) / total * 360;
            Area a = new Area(new Arc2D.Double(m, m, n - 2 * m, n - 2 * m, ini - hueco / 2, -Math.max(0.8, ang - hueco), Arc2D.PIE));
            a.subtract(agujero);
            g.setColor(Color.decode(colores.get(i)));
            g.fill(a);
            ini -= ang;
        }
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }
}
