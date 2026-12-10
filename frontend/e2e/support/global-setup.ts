import { buildProbe, canReuse, up } from './stack.ts'

export default async function globalSetup(): Promise<void> {
  // Always rebuilt: the bind mount is live, so a reused stack serves current probe/ edits.
  buildProbe()
  if (process.env.E2E_REUSE === '1' && (await canReuse())) return
  await up()
}
