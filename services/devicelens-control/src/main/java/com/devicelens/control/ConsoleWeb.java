package com.devicelens.control;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.PathResourceResolver;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Serves the built console (console/dist) and falls back to index.html for client-side routes,
 * so deep links like /investigate/999911000001 work after a reload.
 */
@Configuration
public class ConsoleWeb implements WebMvcConfigurer {

    private final String dir;

    public ConsoleWeb(@Value("${devicelens.console.dir:../../console/dist}") String dir) {
        this.dir = Path.of(dir).toAbsolutePath().normalize().toString();
    }

    /** "/" has an empty resource path, which the resource handler rejects before any resolver runs. */
    @Override
    public void addViewControllers(org.springframework.web.servlet.config.annotation.ViewControllerRegistry registry) {
        registry.addViewController("/").setViewName("forward:/index.html");
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/**").addResourceLocations("file:" + dir + "/").resourceChain(true).addResolver(new PathResourceResolver() {
            @Override
            protected Resource getResource(String path, Resource location) throws IOException {
                Resource r = location.createRelative(path);
                if (r.exists() && r.isReadable()) {
                    return r;
                }
                if (path.startsWith("api/") || path.startsWith("actuator/")) {
                    return null;
                }
                return new FileSystemResource(Path.of(dir, "index.html"));
            }
        });
    }
}
