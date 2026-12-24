package com.icu.survey.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.Map;

/**
 * 仅作 API DTO 参考；实际 Mongo 读写见 SurveyFormService（原生 Document，
 * 因字段 code 含点号，不能走 Spring 默认 Map 映射）。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class SurveyDocument {

    private String id;

    @JsonProperty("form_id")
    private String formId;

    @JsonProperty("dept_code")
    private String deptCode;

    private Map<String, Object> values;

    @JsonProperty("auto_sources")
    private Map<String, String> autoSources;

    @JsonProperty("updated_by")
    private String updatedBy;

    @JsonProperty("updated_at")
    private Instant updatedAt;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getFormId() {
        return formId;
    }

    public void setFormId(String formId) {
        this.formId = formId;
    }

    public String getDeptCode() {
        return deptCode;
    }

    public void setDeptCode(String deptCode) {
        this.deptCode = deptCode;
    }

    public Map<String, Object> getValues() {
        return values;
    }

    public void setValues(Map<String, Object> values) {
        this.values = values;
    }

    public Map<String, String> getAutoSources() {
        return autoSources;
    }

    public void setAutoSources(Map<String, String> autoSources) {
        this.autoSources = autoSources;
    }

    public String getUpdatedBy() {
        return updatedBy;
    }

    public void setUpdatedBy(String updatedBy) {
        this.updatedBy = updatedBy;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
