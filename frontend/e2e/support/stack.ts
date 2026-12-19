import { execFileSync } from 'node:child_process'
import { existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { request } from '@playwright/test'
import { baseURL } from './base-url.ts'
import { retryOnce } from './retry.ts'

const here = dirname(fileURLToPath(import.meta.url))
const repoRoot = resolve(here, '../../..')
const deployDir = resolve(repoRoot, 'deploy')
const frontendDir = resolve(repoRoot, 'frontend')

export const usersFile = resolve(here, '../.state/users.json')

const composeArgs = [
  'compose',
  '-p',
  'gb-e2e',
  '--env-file',
  resolve(deployDir, 'e2e.env'),
  '-f',
  resolve(deployDir, 'compose.yaml'),
  '-f',
  resolve(deployDir, 'compose.e2e.yaml'),
]

const minutes = (n: number): number => n * 60_000

function preflight(): void {
  try {
    execFileSync('docker', ['info'], { stdio: 'ignore', timeout: 30_000 })
  } catch {
    throw new Error('Docker is not running (or not responding): start Docker and retry')
  }
}

export function compose(args: string[], options: { captureStdout?: boolean; timeoutMs?: number } = {}): string {
  const out = execFileSync('docker', [...composeArgs, ...args], {
    cwd: repoRoot,
    stdio: ['ignore', options.captureStdout ? 'pipe' : 'inherit', 'inherit'],
    encoding: 'utf8',
    timeout: options.timeoutMs ?? minutes(5),
  })
  // Without a piped stdout execFileSync returns null at runtime.
  return typeof out === 'string' ? out : ''
}

export async function isHealthy(): Promise<boolean> {
  const context = await request.newContext({ baseURL, ignoreHTTPSErrors: true })
  try {
    const response = await context.get('/api/v1/health', { timeout: 3_000 })
    return response.ok()
  } catch {
    return false
  } finally {
    await context.dispose()
  }
}

async function waitForHealth(timeoutMs: number): Promise<void> {
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    if (await isHealthy()) return
    await new Promise((r) => setTimeout(r, 1_000))
  }
  throw new Error(`${baseURL}/api/v1/health not healthy after ${String(timeoutMs / 1000)} s`)
}

interface Seeded {
  users: { email: string; session: string }[]
}

function parseSeed(text: string): string {
  const seeded = JSON.parse(text) as Seeded
  for (const name of ['alice', 'bob']) {
    if (!seeded.users.some((u) => u.email.startsWith(`${name}@`) && u.session)) {
      throw new Error(`seed-e2e output has no ${name}`)
    }
  }
  return text
}

export async function canReuse(): Promise<boolean> {
  if (!existsSync(usersFile) || !(await isHealthy())) return false
  try {
    const alice = (JSON.parse(readFileSync(usersFile, 'utf8')) as Seeded).users.find((u) =>
      u.email.startsWith('alice@'),
    )
    if (!alice) return false
    const context = await request.newContext({
      baseURL,
      ignoreHTTPSErrors: true,
      extraHTTPHeaders: { Cookie: `gb_session=${alice.session}` },
    })
    try {
      if ((await context.get('/api/v1/me', { timeout: 3_000 })).status() !== 200) return false
      // A stack from before the second fixture assembly must be rebuilt, not reused.
      const listed = await context.get('/api/v1/assemblies', { timeout: 3_000 })
      if (listed.status() !== 200) return false
      const text = await listed.text()
      return ['GCF_000000001.1', 'GCF_000000002.1'].every((accession) => text.includes(`"${accession}"`))
    } finally {
      await context.dispose()
    }
  } catch {
    return false
  }
}

// The web service bind-mounts frontend/dist-probe; build it before compose creates the mount.
export function buildProbe(): void {
  const vite = resolve(frontendDir, 'node_modules/vite/bin/vite.js')
  execFileSync(process.execPath, [vite, 'build', '--config', 'vite.probe.config.ts'], {
    cwd: frontendDir,
    stdio: 'inherit',
    timeout: minutes(5),
  })
}

async function boot(): Promise<void> {
  compose(['down', '-v', '--remove-orphans'], { timeoutMs: minutes(3) })
  // The image builds download dependencies (Maven Central, npm); a registry that throttles the runner (HTTP 429) or a
  // dropped connection fails the whole run, so the build gets one more try after a pause.
  await retryOnce(
    'Building the images',
    () => compose(['build', 'api', 'cli', 'web'], { timeoutMs: minutes(20) }),
    minutes(1),
  )
  compose(['up', '-d', '--wait', 'postgres'])
  // The cli must be the first container to mount e2e-data: Docker copies the image's uid-1000 /data into the empty volume.
  compose([
    'run',
    '--rm',
    '-T',
    'cli',
    'import.sh',
    '--mirror',
    'file:///fixtures',
    '--annotation-release',
    'E2E',
    'GCF_000000001.1_spike',
  ])
  compose([
    'run',
    '--rm',
    '-T',
    'cli',
    'import.sh',
    '--mirror',
    'file:///fixtures',
    '--annotation-release',
    'E2E',
    'GCF_000000002.1_tiny2',
  ])
  compose(['up', '-d', '--wait', 'api', 'web'])
  const users = parseSeed(
    compose(['run', '--rm', '-T', '-e', 'E2E_SEED=1', 'cli', 'genome-browser', 'seed-e2e'], { captureStdout: true }),
  )
  await waitForHealth(60_000)
  mkdirSync(dirname(usersFile), { recursive: true })
  writeFileSync(usersFile, users)
}

export async function up(): Promise<void> {
  preflight()
  // A stale file must never make canReuse true for a half-built stack.
  rmSync(usersFile, { force: true })
  try {
    await boot()
  } catch (error) {
    // E2E_REUSE keeps the stack for inspection and the next run.
    if (process.env.E2E_REUSE !== '1') down()
    throw error
  }
}

export function down(): void {
  preflight()
  compose(['down', '-v', '--remove-orphans'], { timeoutMs: minutes(3) })
}
