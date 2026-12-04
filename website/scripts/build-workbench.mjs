import { execFileSync } from 'node:child_process'
import { fileURLToPath } from 'node:url'
const cwd = fileURLToPath(new URL('../../compileflow-workbench/', import.meta.url))
const env = { ...process.env }
delete env.VITE_COMPILEFLOW_OPERATE_MODE
env.VITE_COMPILEFLOW_WORKBENCH_MODE = 'standalone'
env.VITE_COMPILEFLOW_BASE_PATH = '/workbench/'
env.VITE_COMPILEFLOW_USE_BUILT_IN_EXAMPLES = 'true'
env.VITE_COMPILEFLOW_DEBUG = 'false'
execFileSync('pnpm', ['build:web'], { cwd, env, stdio: 'inherit' })
