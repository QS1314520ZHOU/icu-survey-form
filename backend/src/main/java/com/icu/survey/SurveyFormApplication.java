package com.icu.survey;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class SurveyFormApplication {
    public static void main(String[] args) {
        SpringApplication.run(SurveyFormApplication.class, args);
    }
}
