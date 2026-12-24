package com.icu.survey.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icu.survey.config.SurveyCacheConfig;
import com.icu.survey.model.FormDefinition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class FormDefinitionService {

    private static final Logger log = LoggerFactory.getLogger(FormDefinitionService.class);

    private final ObjectMapper objectMapper;
    private final ResourceLoader resourceLoader;
    private final SurveyCacheConfig.SurveyCacheProperties properties;

    private volatile FormDefinition cached;

    public FormDefinitionService(ObjectMapper objectMapper,
                                 ResourceLoader resourceLoader,
                                 SurveyCacheConfig.SurveyCacheProperties properties) {
        this.objectMapper = objectMapper;
        this.resourceLoader = resourceLoader;
        this.properties = properties;
    }

    public FormDefinition load() {
        FormDefinition local = cached;
        if (local != null) {
            return local;
        }
        synchronized (this) {
            if (cached != null) {
                return cached;
            }
            String location = properties.getFormDefinition();
            try {
                Resource resource = resourceLoader.getResource(location);
                try (InputStream in = resource.getInputStream()) {
                    cached = objectMapper.readValue(in, FormDefinition.class);
                    log.info("Loaded survey form definition from {}: formId={}, sections={}, fields={}",
                            location,
                            cached.getMeta() == null ? null : cached.getMeta().getFormId(),
                            cached.getSections() == null ? 0 : cached.getSections().size(),
                            countFields(cached));
                    return cached;
                }
            } catch (Exception e) {
                throw new IllegalStateException("Failed to load survey form definition: " + location, e);
            }
        }
    }

    public Map<String, Object> emptyValues() {
        FormDefinition def = load();
        Map<String, Object> values = new LinkedHashMap<>();
        if (def.getSections() == null) {
            return values;
        }
        for (FormDefinition.Section section : def.getSections()) {
            if (section.getFields() == null) {
                continue;
            }
            for (FormDefinition.Field field : section.getFields()) {
                values.put(field.getCode(), "");
            }
        }
        return values;
    }

    public int countFields(FormDefinition def) {
        if (def == null || def.getSections() == null) {
            return 0;
        }
        int n = 0;
        for (FormDefinition.Section s : def.getSections()) {
            if (s.getFields() != null) {
                n += s.getFields().size();
            }
        }
        return n;
    }

    public Map<String, Boolean> numericCodes() {
        FormDefinition def = load();
        Map<String, Boolean> map = new LinkedHashMap<>();
        if (def.getSections() == null) {
            return Collections.unmodifiableMap(map);
        }
        for (FormDefinition.Section section : def.getSections()) {
            if (section.getFields() == null) {
                continue;
            }
            for (FormDefinition.Field field : section.getFields()) {
                map.put(field.getCode(), "数值".equals(field.getType()));
            }
        }
        return Collections.unmodifiableMap(map);
    }
}
