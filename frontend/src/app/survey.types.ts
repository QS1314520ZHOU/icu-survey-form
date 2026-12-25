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
  report_has_data?: boolean;
  cached?: boolean;
}

export interface ProgressInfo {
  total: number;
  filled: number;
  skipped: number;
  percent: number;
}
