package com.icu.survey.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class SurveyCacheConfig {

    @Bean
    @ConfigurationProperties(prefix = "survey")
    public SurveyCacheProperties surveyCacheProperties() {
        return new SurveyCacheProperties();
    }

    public static class SurveyCacheProperties {
        private String formDefinition = "classpath:survey-form-definition.json";
        private String collection = "icu_survey_form";
        private long autofillCacheTtlSeconds = 300;

        public String getFormDefinition() {
            return formDefinition;
        }

        public void setFormDefinition(String formDefinition) {
            this.formDefinition = formDefinition;
        }

        public String getCollection() {
            return collection;
        }

        public void setCollection(String collection) {
            this.collection = collection;
        }

        public long getAutofillCacheTtlSeconds() {
            return autofillCacheTtlSeconds;
        }

        public void setAutofillCacheTtlSeconds(long autofillCacheTtlSeconds) {
            this.autofillCacheTtlSeconds = autofillCacheTtlSeconds;
        }
    }
}
