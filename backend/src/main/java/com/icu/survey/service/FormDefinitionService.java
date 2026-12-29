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
                    cached.setFieldIndicators(fieldIndicators());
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

    /** 字段 code → 字段定义（保存校验用） */
    public Map<String, FormDefinition.Field> fieldMap() {
        Map<String, FormDefinition.Field> map = new LinkedHashMap<>();
        FormDefinition def = load();
        if (def.getSections() != null) {
            for (FormDefinition.Section section : def.getSections()) {
                if (section.getFields() != null) {
                    for (FormDefinition.Field field : section.getFields()) {
                        map.put(field.getCode(), field);
                    }
                }
            }
        }
        return map;
    }

    /** 字段 code → {indicator, part}，与自动填充 FIELD_MAP 同一来源，前端据此显示「明细」入口 */
    static Map<String, Map<String, String>> fieldIndicators() {
        Map<String, Map<String, String>> map = new LinkedHashMap<>();
        SurveyAutofillService.FIELD_MAP.forEach((code, ref) -> {
            Map<String, String> entry = new LinkedHashMap<>();
            entry.put("indicator", ref.indicatorCode);
            entry.put("part", ref.part);
            map.put(code, entry);
        });
        return map;
    }
}
