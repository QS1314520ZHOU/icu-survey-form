package com.icu.survey.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
public class SurveyFormResponse {

    @JsonProperty("form_id")
    private String formId;

    @JsonProperty("dept_code")
    private String deptCode;

    private String period;

    private Map<String, Object> values;

    @JsonProperty("auto_sources")
    private Map<String, String> autoSources;

    @JsonProperty("updated_at")
    private Instant updatedAt;

    @JsonProperty("updated_by")
    private String updatedBy;

    @JsonProperty("db_ready")
    private boolean dbReady;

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

    public String getPeriod() {
        return period;
    }

    public void setPeriod(String period) {
        this.period = period;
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

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }

    public String getUpdatedBy() {
        return updatedBy;
    }

    public void setUpdatedBy(String updatedBy) {
        this.updatedBy = updatedBy;
    }

    public boolean isDbReady() {
        return dbReady;
    }

    public void setDbReady(boolean dbReady) {
        this.dbReady = dbReady;
    }
}
