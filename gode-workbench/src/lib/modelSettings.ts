export interface ModelSettingsDraft {
  endpoint: string;
  apiKey: string;
  model: string;
  maxTokens: number;
  contextWindow: number;
  reasoningEffort: string;
  compactionEnabled: boolean;
  maxTokensField: string;
  includeUsage: boolean;
  timeoutSeconds: number;
}
export interface ModelSettingsView extends Omit<ModelSettingsDraft, "apiKey"> {
  hasApiKey: boolean;
  configured: boolean;
  source: "local" | "environment";
}
