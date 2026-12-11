import { compose } from './stack.ts'

const TOKEN = /invite=([A-Za-z0-9_-]{43})/

/**
 * Mints an invite with the admin CLI of the e2e stack and returns just the token. The CLI prints a link built from
 * SITE_URL (https://localhost, not the e2e port), so only the token is taken from it and the spec builds its own URL.
 */
export function createInvite(email: string): string {
  const out = compose(['run', '--rm', '-T', 'cli', 'genome-browser', 'invite', 'create', '--email', email], {
    captureStdout: true,
    timeoutMs: 120_000,
  })
  const token = TOKEN.exec(out)?.[1]
  if (!token) throw new Error('invite create printed no token')
  return token
}
