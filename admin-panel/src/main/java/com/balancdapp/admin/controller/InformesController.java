package com.balancdapp.admin.controller;

import com.balancdapp.admin.model.AdminUserView;
import com.balancdapp.admin.repository.AdminUserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.YearMonth;
import java.time.ZoneId;

/**
 * Informes mensuales con IA: quién los recibe, envíos manuales y gasto. Este panel no genera nada
 * ni ve el contenido (va cifrado): solo deja la petición en la tabla "informes" y el sitio
 * principal la procesa en unos segundos.
 */
@Controller
public class InformesController {

    private static final ZoneId ZONA = ZoneId.of("Europe/Madrid");

    @Autowired private AdminUserRepository usuarios;
    @Autowired private JdbcTemplate jdbc;

    @Value("${informes.limite-usd}") private double limiteUsd;

    @GetMapping("/informes")
    public String informes(Model model) {
        String inicioMes = YearMonth.now(ZONA).atDay(1).toString();
        model.addAttribute("usuarios", usuarios.findAll());
        model.addAttribute("gastoMes", jdbc.queryForObject("SELECT COALESCE(SUM(coste_usd),0) FROM informes WHERE creado >= ?", Double.class, inicioMes));
        model.addAttribute("gastoTotal", jdbc.queryForObject("SELECT COALESCE(SUM(coste_usd),0) FROM informes", Double.class));
        model.addAttribute("enviadosMes", jdbc.queryForObject("SELECT COUNT(*) FROM informes WHERE estado='ENVIADO' AND creado >= ?", Integer.class, inicioMes));
        model.addAttribute("limite", limiteUsd);
        model.addAttribute("enCurso", jdbc.queryForObject("SELECT COUNT(*) FROM informes WHERE estado IN ('PENDIENTE','PROCESANDO')", Integer.class));
        model.addAttribute("historial", jdbc.queryForList("""
                SELECT i.id, u.username AS usuario, i.mes, i.anio, i.origen, i.estado, i.tokens_entrada, i.tokens_salida,
                       i.coste_usd, i.cifras_dudosas, i.error, i.creado, (i.contenido_cifrado IS NOT NULL) AS generado
                FROM informes i JOIN users u ON u.id = i.user_id ORDER BY i.id DESC LIMIT 50"""));
        return "informes";
    }

    @PostMapping("/informes/{id}/activar")
    public String activar(@PathVariable Long id, RedirectAttributes ra) {
        AdminUserView u = usuarios.findById(id).orElse(null);
        if (u == null) return volver(ra, "error", "Usuario no encontrado.");
        usuarios.setInformeIa(id, !u.isInformeIa());
        return volver(ra, "success", u.isInformeIa() ? u.getUsername() + " ya no recibirá el informe." : u.getUsername() + " recibirá el informe el día 1 de cada mes.");
    }

    @PostMapping("/informes/{id}/enviar")
    public String enviar(@PathVariable Long id, @RequestParam String mes, RedirectAttributes ra) {
        AdminUserView u = usuarios.findById(id).orElse(null);
        if (u == null) return volver(ra, "error", "Usuario no encontrado.");
        if (!u.isInformeIa() || u.isBaneado() || !u.isVerified()) return volver(ra, "error", "Activa antes el informe de " + u.getUsername() + " (la cuenta debe estar verificada).");
        Integer enCola = jdbc.queryForObject("SELECT COUNT(*) FROM informes WHERE user_id=? AND estado IN ('PENDIENTE','PROCESANDO')", Integer.class, id);
        if (enCola != null && enCola > 0) return volver(ra, "error", u.getUsername() + " ya tiene un informe en cola.");
        YearMonth ym = "actual".equals(mes) ? YearMonth.now(ZONA) : YearMonth.now(ZONA).minusMonths(1);
        jdbc.update("INSERT INTO informes (user_id, anio, mes, origen) VALUES (?,?,?,'MANUAL')", id, ym.getYear(), ym.getMonthValue());
        return volver(ra, "success", "Informe de " + u.getUsername() + " en cola. Tarda uno o dos minutos.");
    }

    /** Si el texto ya se había generado solo se repite el envío del correo, sin volver a pagar. */
    @PostMapping("/informes/historial/{id}/reintentar")
    public String reintentar(@PathVariable Long id, RedirectAttributes ra) {
        int n = jdbc.update("UPDATE informes SET estado='PENDIENTE', error=NULL WHERE id=? AND estado='ERROR'", id);
        return volver(ra, n > 0 ? "success" : "error", n > 0 ? "Informe en cola de nuevo." : "Ese informe no se puede reintentar.");
    }

    private String volver(RedirectAttributes ra, String tipo, String msg) {
        ra.addFlashAttribute(tipo, msg);
        return "redirect:/informes";
    }
}
