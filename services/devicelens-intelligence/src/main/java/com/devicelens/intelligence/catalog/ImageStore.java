package com.devicelens.intelligence.catalog;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * Device images by model id from a folder (cut-out PNG preferred over JPEG). File names are the model
 * id with ':' replaced by '_' (tools/catalog-builder output). Lab renders stay local (CATALOG.md §6).
 */
@RestController
public class ImageStore {

    private final Map<String, Path> files = new ConcurrentHashMap<>();

    public ImageStore(@Value("${devicelens.catalog.images-dir:}") String dir) throws IOException {
        if (dir == null || dir.isBlank() || !Files.isDirectory(Path.of(dir))) {
            return;
        }
        try (Stream<Path> s = Files.list(Path.of(dir))) {
            s.forEach(p -> {
                String f = p.getFileName().toString();
                int dot = f.lastIndexOf('.');
                if (dot > 0) {
                    String ext = f.substring(dot + 1).toLowerCase();
                    String key = f.substring(0, dot);
                    if (ext.equals("png") || (ext.matches("jpe?g|webp") && !files.containsKey(key))) {
                        files.put(key, p);
                    }
                }
            });
        }
    }

    public String url(String modelId) {
        if (modelId == null) {
            return null;
        }
        String key = modelId.replace(':', '_');
        return files.containsKey(key) ? "/api/v1/catalog-images/" + key : null;
    }

    public int count() {
        return files.size();
    }

    @GetMapping("/api/v1/catalog-images/{key}")
    public ResponseEntity<Resource> image(@PathVariable String key) {
        Path p = files.get(key);
        if (p == null) {
            return ResponseEntity.notFound().build();
        }
        MediaType type = p.toString().endsWith(".png") ? MediaType.IMAGE_PNG : MediaType.IMAGE_JPEG;
        return ResponseEntity.ok().contentType(type).cacheControl(CacheControl.maxAge(Duration.ofDays(7))).body(new FileSystemResource(p));
    }
}
