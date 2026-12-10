import { down } from './stack.ts'

export default function globalTeardown(): void {
  if (process.env.E2E_REUSE === '1') return
  down()
}
