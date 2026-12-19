package com.fabricassistant.config;

import com.fabricassistant.ingest.SwatchImageStore;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Serves stored swatch images under {@code fabric.storage.public-prefix}. */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final SwatchImageStore images;
    private final FabricProperties props;

    public WebConfig(SwatchImageStore images, FabricProperties props) {
        this.images = images;
        this.props = props;
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler(props.storage().publicPrefix() + "/**")
                .addResourceLocations(images.root().toUri().toString() + "/");
    }
}
