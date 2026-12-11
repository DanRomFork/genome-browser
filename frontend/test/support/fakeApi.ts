import type { AccountsApi } from '../../src/api/accounts'

/** Accounts stub for tests that do not exercise sign-in: anonymous, every write rejects. */
export function fakeAccounts(overrides: Partial<AccountsApi> = {}): AccountsApi {
  const unused = () => Promise.reject(new Error('unused'))
  return {
    getSession: () => Promise.resolve(undefined),
    signUp: unused,
    logIn: unused,
    logOut: unused,
    changePassword: unused,
    resetPassword: unused,
    deleteMe: unused,
    ...overrides,
  }
}
