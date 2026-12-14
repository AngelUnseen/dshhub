import Schema from '@deepseek-ai/schemastery';
import type { SkillHubConfig } from './types.js';

export const Config: Schema<{ registryUrl?: string | null; savedRegistries?: SkillHubConfig['savedRegistries'] | null; detailTabs?: Partial<SkillHubConfig['detailTabs']> | null }, SkillHubConfig, 'volatile-defined'> = Schema.object({
  registryUrl: Schema.string().default('http://localhost:8080').description('SkillHub Registry base URL; defaults to http://localhost:8080 (local instance, same as the CLI default); an explicit empty value disconnects the source.'),
  // ConfigForms rehydrates this JSON schema in the browser: callbacks cannot cross that boundary.
  savedRegistries: Schema.array(Schema.object({
    name: Schema.string().pattern(/\S/u).required(),
    url: Schema.string().required(),
  })).default([]),
  detailTabs: Schema.object({
    versions: Schema.union(['auto', 'show', 'hide']).default('auto'),
    securityAudit: Schema.union(['auto', 'show', 'hide']).default('auto'),
    reviews: Schema.union(['auto', 'show', 'hide']).default('auto'),
  }).default({}),
}).default({}).volatile();
