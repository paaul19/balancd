package com.balancdapp.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Actualizaciones de la app de Android distribuida fuera de Google Play. La app pregunta por la versión
 * disponible y, si es más nueva que la suya, descarga la APK y comprueba su SHA-256 antes de instalarla.
 *
 * Los ficheros se leen de {@code app.updates.dir} (por defecto /app/updates, montado en docker-compose):
 * {@code version.json} ({"versionCode", "versionName", "sha256", "notas"}) y {@code balancd.apk}. Publicar
 * una versión es copiar esos dos ficheros, sin redesplegar (ver android/publicar-version.sh).
 */
@RestController
@RequestMapping("/api/app/android")
public class AppUpdateController {
    private static final MediaType APK = MediaType.parseMediaType("application/vnd.android.package-archive");

    private final Path dir;
    private final ObjectMapper objectMapper;

    public AppUpdateController(@Value("${app.updates.dir:/app/updates}") String dir, ObjectMapper objectMapper) {
        this.dir = Path.of(dir);
        this.objectMapper = objectMapper;
    }

    @GetMapping("/version")
    public ResponseEntity<?> version() {
        Path f = dir.resolve("version.json");
        if (!Files.isRegularFile(f) || !Files.isRegularFile(dir.resolve("balancd.apk"))) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "No hay ninguna versión publicada."));
        }
        try {
            // Se vuelve a serializar en vez de devolver el fichero tal cual: así un version.json roto da 500 y no basura.
            Map<?, ?> info = objectMapper.readValue(f.toFile(), Map.class);
            return ResponseEntity.ok().header("Cache-Control", "no-store").body(info);
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", "version.json no válido."));
        }
    }

    @GetMapping("/apk")
    public ResponseEntity<?> apk() {
        Path f = dir.resolve("balancd.apk");
        if (!Files.isRegularFile(f)) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "No hay ninguna versión publicada."));
        }
        return ResponseEntity.ok()
                .contentType(APK)
                .header("Content-Disposition", "attachment; filename=\"balancd.apk\"")
                .header("Cache-Control", "no-store")
                .body(new FileSystemResource(f));
    }
}
