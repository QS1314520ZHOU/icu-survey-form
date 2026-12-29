export interface SurveyField {
  code: string;
  name: string;
  type: string;
  required: boolean;
  status?: string;
  skip: boolean;
  options?: string[];
}

export interface SurveySection {
  id: string;
  title: string;
  desc: string;
  fields: SurveyField[];
}

export interface SurveyMeta {
  formId: string;
  formName: string;
  version: string;
  source: string;
}

export interface SurveyDefinition {
  meta: SurveyMeta;
  sections: SurveySection[];
  field_indicators?: Record<string, { indicator: string; part: string }>;
}

export interface SurveyFormResponse {
  form_id: string;
  dept_code: string;
  period?: string;
  values: Record<string, unknown>;
  auto_sources?: Record<string, string>;
  updated_at?: string | null;
  updated_by?: string;
  db_ready: boolean;
}

export interface SaveSurveyPayload {
  form_id: string;
  dept_code: string;
  period: string;
  values: Record<string, unknown>;
  auto_sources?: Record<string, string>;
  updated_by?: string;
}

export interface SaveSurveyResponse {
  status?: string;
  success?: boolean;
  form_id?: string;
  dept_code?: string;
  period?: string;
  count?: number;
  filled?: number;
  updated_at?: string;
  error?: string;
}

export interface AutofillResponse {
  period: string;
  icu_unit: string;
  has_data?: boolean;
  values: Record<string, unknown>;
  sources?: Record<string, string>;
  notes?: Record<string, string>;
  cached?: boolean;
}

export interface ProgressInfo {
  total: number;
  filled: number;
  skipped: number;
  percent: number;
}

export interface IndicatorParam {
  key: string;
  label: string;
  unit: string;
  default: number;
}

export interface IndicatorPatient {
  id: string;
  name?: string;
  bed?: string;
  visit_no?: string;
  hit_reason?: string;
}

export interface IndicatorDetail {
  indicator: string;
  name: string;
  condition: string;
  period: string;
  dept_code: string;
  params: IndicatorParam[];
  algorithm: { params: Record<string, number>; version: number };
  summary: { numerator: number | null; denominator: number | null; value: number | null };
  patients: IndicatorPatient[];
  patient_source_configured: boolean;
  patient_list_needed: boolean;
  note?: string;
  patient_list_implemented?: boolean;
  snapshot: {
    algorithm_version: number;
    part?: string;
    included: string[];
    excluded: { id: string; reason: string }[];
    count: number;
  } | null;
}
