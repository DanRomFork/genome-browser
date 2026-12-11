import { compose } from './stack.ts'

const INVITE_LINK = /(https?:\/\/\S+\/signup#invite=([A-Za-z0-9_-]{43}))/
const RESET_LINK = /(https?:\/\/\S+\/reset-password#token=([A-Za-z0-9_-]{43}))/

function cli(args: string[]): string {
  return compose(['run', '--rm', '-T', 'cli', 'genome-browser', ...args], { captureStdout: true, timeoutMs: 120_000 })
}

/** The full invite link the admin CLI prints (SITE_URL points at the e2e stack). */
export function inviteLink(email: string): string {
  const link = INVITE_LINK.exec(cli(['invite', 'create', '--email', email]))?.[1]
  if (!link) throw new Error('invite create printed no invite link')
  return link
}

/** The full reset link the admin CLI prints for an existing account. */
export function resetLink(email: string): string {
  const link = RESET_LINK.exec(cli(['reset-link', 'create', '--email', email]))?.[1]
  if (!link) throw new Error('reset-link create printed no reset link')
  return link
}

/** Just the invite token, for specs that build their own URL. */
export function createInvite(email: string): string {
  const token = INVITE_LINK.exec(inviteLink(email))?.[2]
  if (!token) throw new Error('no invite token')
  return token
}

/** Just the reset token, for specs that build their own URL. */
export function createResetLink(email: string): string {
  const token = RESET_LINK.exec(resetLink(email))?.[2]
  if (!token) throw new Error('no reset token')
  return token
}
