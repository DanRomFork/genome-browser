import { runInAction } from 'mobx'
import { spikeStore } from './spikeStore.ts'

export function installCspLog() {
  document.addEventListener('securitypolicyviolation', (e) => {
    const line = `${e.violatedDirective} blocked ${e.blockedURI || '(inline)'} (${e.effectiveDirective})`
    console.warn('[spike] CSP violation:', line)
    runInAction(() => {
      spikeStore.cspViolations.push(line)
    })
  })
}
