package com.fabricassistant;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableAsync;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableAsync
public class FabricAssistantApplication {

    public static void main(String[] args) {
        SpringApplication.run(FabricAssistantApplication.class, args);
    }
}
