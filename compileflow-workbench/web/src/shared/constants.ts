export const TIMEOUTS = {
  DESIGNER_LOAD: 10000,
  CODE_SYNC_DEBOUNCE: 500,
  API_REQUEST: 30000,
  // Polling interval for the monitoring dashboard (ms)
  MONITORING_POLL_INTERVAL: 30000,
} as const

export const LIMITS = {
  MAX_UNDO_HISTORY: 20,
} as const

interface DeploymentAliasPreset {
  value: string
  labelKey: string
}

export const DEPLOYMENT_ALIAS_PRESETS: readonly DeploymentAliasPreset[] = [
  {
    value: 'dev',
    labelKey: 'deployment.alias.dev',
  },
  {
    value: 'staging',
    labelKey: 'deployment.alias.staging',
  },
  {
    value: 'production',
    labelKey: 'deployment.alias.production',
  },
] as const

export function getDeploymentAliasPreset(alias: string): DeploymentAliasPreset | undefined {
  return DEPLOYMENT_ALIAS_PRESETS.find(({ value }) => alias === value)
}

export const LEARN_CATEGORIES = {
  BEGINNER: 'basics',
  BUSINESS: 'business',
  ADVANCED: 'advanced',
} as const
