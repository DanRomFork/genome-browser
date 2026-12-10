import { canReuse, up } from './stack.ts'

export default async function globalSetup(): Promise<void> {
  if (process.env.E2E_REUSE === '1' && (await canReuse())) return
  await up()
}
