package com.balancdapp.informe;

import com.balancdapp.model.User;
import com.balancdapp.repository.UserRepository;
import com.balancdapp.service.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cola de informes mensuales. Las filas las crea el programador (día 1) o el panel de
 * administración; aquí se generan y se envían de una en una.
 *
 * Control del gasto: solo usuarios activados por el administrador, tope mensual en USD y ningún
 * reintento automático que vuelva a llamar a la API (si falla el envío del correo, el texto ya
 * pagado queda guardado y se reutiliza).
 */
@Service
public class InformeService {

    private static final Logger log = LoggerFactory.getLogger(InformeService.class);
    private static final ZoneId ZONA = ZoneId.of("Europe/Madrid");

    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository userRepository;
    @Autowired private DataEncryptionService cifrado;
    @Autowired private EmailService emailService;
    @Autowired private InformeRedactor redactor;
    @Autowired private InformeCorreo correo;
    @Autowired private ObjectMapper mapper;
    @Autowired private EncryptedMovimientoService movimientoService;
    @Autowired private EncryptedCuentaService cuentaService;
    @Autowired private EncryptedMovimientoRecurrenteService recurrenteService;
    @Autowired private EncryptedPresupuestoService presupuestoService;
    @Autowired private EncryptedObjetivoService objetivoService;

    @Value("${app.informes.precio-entrada}") private double precioEntrada;
    @Value("${app.informes.precio-salida}") private double precioSalida;
    @Value("${app.informes.limite-usd}") private double limiteUsd;

    /** Lo que quedó a medias por un reinicio no se repite solo: podría cobrarse o enviarse dos veces. */
    @EventListener(ApplicationReadyEvent.class)
    public void alArrancar() {
        jdbc.update("UPDATE informes SET estado='ERROR', error='Interrumpido por un reinicio. Reenvíalo desde el panel.' WHERE estado='PROCESANDO'");
    }

    /** Del 1 al 3, por si el servidor estaba apagado el día 1. Nunca duplica el de un mismo mes. */
    @Scheduled(cron = "0 0 8 1-3 * *", zone = "Europe/Madrid")
    public void programar() {
        YearMonth mes = YearMonth.now(ZONA).minusMonths(1);
        int n = jdbc.update("""
                INSERT INTO informes (user_id, anio, mes, origen)
                SELECT u.id, ?, ?, 'AUTO' FROM users u
                WHERE u.informe_ia = TRUE AND u.baneado = FALSE AND u.is_verified = TRUE
                  AND NOT EXISTS (SELECT 1 FROM informes i WHERE i.user_id = u.id AND i.anio = ? AND i.mes = ?
                                  AND (i.origen = 'AUTO' OR (i.estado <> 'ERROR' AND i.creado >= ?)))""",
                mes.getYear(), mes.getMonthValue(), mes.getYear(), mes.getMonthValue(), mes.plusMonths(1).atDay(1).toString());
        if (n > 0) log.info("Informes de {} en cola: {}", mes, n);
    }

    @Scheduled(fixedDelay = 15000, initialDelay = 15000)
    public void procesar() {
        List<Map<String, Object>> filas = jdbc.queryForList("SELECT id, user_id, anio, mes FROM informes WHERE estado='PENDIENTE' ORDER BY id LIMIT 1");
        if (filas.isEmpty()) return;
        Map<String, Object> f = filas.get(0);
        long id = ((Number) f.get("id")).longValue();
        if (jdbc.update("UPDATE informes SET estado='PROCESANDO' WHERE id=? AND estado='PENDIENTE'", id) == 0) return;
        try {
            generarYEnviar(id, ((Number) f.get("user_id")).longValue(), YearMonth.of(((Number) f.get("anio")).intValue(), ((Number) f.get("mes")).intValue()));
        } catch (InformeRedactor.RespuestaInvalida e) {
            guardarUso(id, null, e.tokensEntrada, e.tokensSalida);
            error(id, e);
        } catch (Exception e) {
            error(id, e);
        }
    }

    private void generarYEnviar(long id, long userId, YearMonth mes) throws Exception {
        // Se vuelve a comprobar al procesar: pudo desactivarse con el informe ya en cola
        Integer activo = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE id=? AND informe_ia=TRUE AND baneado=FALSE AND is_verified=TRUE", Integer.class, userId);
        if (activo == null || activo == 0) throw new IllegalStateException("El usuario no tiene el informe activado (o no está verificado).");
        User user = userRepository.findById(userId).orElseThrow();

        LocalDate hoy = LocalDate.now(ZONA);
        InformeDatos d = new InformeDatos(user.getUsername(), user.getMoneda(), mes, hoy,
                movimientoService.getMovimientosByUserId(userId), cuentaService.getCuentasByUser(user), recurrenteService.getRecurrentesByUser(user),
                presupuestoService.getPresupuestosConProgreso(user, mes.getMonthValue(), mes.getYear()), objetivoService.getObjetivosConProgreso(user, mes));
        if (!d.hayDatos()) throw new IllegalStateException("No hay movimientos en " + InformeDatos.nombreMes(mes) + ": no se ha gastado nada.");

        InformeRedaccion r = yaPagado(id);
        if (r == null) {
            if (!redactor.configurado()) throw new IllegalStateException("Falta ANTHROPIC_API_KEY en el .env del servidor.");
            Double gastado = jdbc.queryForObject("SELECT COALESCE(SUM(coste_usd),0) FROM informes WHERE creado >= ?", Double.class, YearMonth.now(ZONA).atDay(1).toString());
            if (gastado != null && gastado >= limiteUsd) throw new IllegalStateException("Alcanzado el tope de gasto del mes (" + limiteUsd + " $).");
            Map<String, Object> ctx = d.contexto(anterior(userId, mes));
            InformeRedactor.Resultado res = redactor.redactar(ctx);
            r = res.redaccion();
            guardarUso(id, res.modelo(), res.tokensEntrada(), res.tokensSalida());
            jdbc.update("UPDATE informes SET contenido_cifrado=?, cifras_dudosas=? WHERE id=?",
                    cifrado.encrypt(mapper.writeValueAsString(r)), cifrasDudosas(r, mapper.valueToTree(ctx)), id);
        }
        InformeCorreo.Correo c = correo.montar(d, r);
        emailService.enviarConImagenes(user.getEmail(), c.asunto(), c.html(), c.imagenes(), "informe-" + id);
        jdbc.update("UPDATE informes SET estado='ENVIADO', enviado=NOW(), error=NULL WHERE id=?", id);
        log.info("Informe {} enviado", id);
    }

    private InformeRedaccion yaPagado(long id) throws Exception {
        String s = jdbc.queryForObject("SELECT contenido_cifrado FROM informes WHERE id=?", String.class, id);
        return s == null ? null : mapper.readValue(cifrado.decrypt(s), InformeRedaccion.class);
    }

    private String anterior(long userId, YearMonth mes) {
        List<String> l = jdbc.queryForList("SELECT contenido_cifrado FROM informes WHERE user_id=? AND estado='ENVIADO' AND contenido_cifrado IS NOT NULL AND (anio*12+mes) < ? ORDER BY anio DESC, mes DESC, id DESC LIMIT 1",
                String.class, userId, mes.getYear() * 12 + mes.getMonthValue());
        return l.isEmpty() ? null : cifrado.decrypt(l.get(0));
    }

    private void guardarUso(long id, String modelo, long e, long s) {
        jdbc.update("UPDATE informes SET modelo=?, tokens_entrada=?, tokens_salida=?, coste_usd=? WHERE id=?",
                modelo, e, s, (e * precioEntrada + s * precioSalida) / 1_000_000.0, id);
    }

    private void error(long id, Exception e) {
        log.warn("Informe {} fallido: {}", id, e.toString());
        String m = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        jdbc.update("UPDATE informes SET estado='ERROR', error=? WHERE id=?", m.length() > 480 ? m.substring(0, 480) : m, id);
    }

    // ------------------------------------------------------------------ comprobación de cifras

    private static final Pattern IMPORTE = Pattern.compile("(\\d{1,3}(?:\\.\\d{3})+|\\d+)(?:,(\\d{1,2}))?\\s?[€$£]|[€$£]\\s?(\\d{1,3}(?:[.]\\d{3})+|\\d+)(?:,(\\d{1,2}))?");

    /** Cuántos importes del texto no salen en los datos. Es un aviso para el panel; no bloquea el envío. */
    static int cifrasDudosas(InformeRedaccion r, JsonNode ctx) {
        Set<Long> exactos = new HashSet<>(), enteros = new HashSet<>();
        numeros(ctx, exactos, enteros);
        StringBuilder t = new StringBuilder(r.titular + "\n" + r.resumen + "\n");
        r.puntos.forEach(p -> t.append(p.titulo).append('\n').append(p.texto).append('\n'));
        r.consejos.forEach(c -> t.append(c.titulo).append('\n').append(c.texto).append('\n'));
        int n = 0;
        Matcher m = IMPORTE.matcher(t);
        while (m.find()) {
            String ent = m.group(1) != null ? m.group(1) : m.group(3), dec = m.group(1) != null ? m.group(2) : m.group(4);
            long e = Long.parseLong(ent.replace(".", ""));
            boolean ok = dec == null ? enteros.contains(e) : exactos.contains(e * 100 + Long.parseLong(dec.length() == 1 ? dec + "0" : dec));
            if (!ok) n++;
        }
        return n;
    }

    private static void numeros(JsonNode n, Set<Long> exactos, Set<Long> enteros) {
        if (n.isNumber()) {
            double v = Math.abs(n.asDouble());
            exactos.add(Math.round(v * 100));
            enteros.add(Math.round(v));
            enteros.add((long) v);
        } else if (n.isTextual()) {
            Matcher m = Pattern.compile("\\d+\\.\\d{2}").matcher(n.asText());
            while (m.find()) {
                double v = Double.parseDouble(m.group());
                exactos.add(Math.round(v * 100));
                enteros.add(Math.round(v));
            }
        } else n.forEach(x -> numeros(x, exactos, enteros));
    }
}
