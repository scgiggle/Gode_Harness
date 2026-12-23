export interface SkillSummary {
  name: string;
  description: string;
  provider: string;
  modelInvocable: boolean;
  userInvocable: boolean;
  enabled: boolean;
  deletable: boolean;
}
export interface SkillCatalog { skills: SkillSummary[]; complete: boolean }
export interface SkillDefinition { summary: SkillSummary; content: string }
export interface SkillDraftRequest { id: number; name: string }
