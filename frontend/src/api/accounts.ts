import type { ApiClient } from './client'
import { send, sendNoContent } from './send'
import type { components } from './schema'

export type Me = components['schemas']['Me']

export interface SignUpInput {
  inviteToken: string
  email: string
  displayName: string
  password: string
  acceptTerms: boolean
}

export interface AccountsApi {
  /** `undefined` when nobody is signed in. */
  getSession(signal: AbortSignal): Promise<Me | undefined>
  signUp(input: SignUpInput): Promise<Me>
  logIn(email: string, password: string): Promise<Me>
  logOut(): Promise<void>
  changePassword(currentPassword: string, newPassword: string): Promise<void>
  resetPassword(resetToken: string, newPassword: string): Promise<void>
  deleteMe(password: string): Promise<void>
}

export function httpAccountsApi(client: ApiClient): AccountsApi {
  return {
    async getSession(signal) {
      const data = await send(signal, () => client.GET('/session', { signal }))
      return data.user
    },
    signUp(input) {
      return send(undefined, () =>
        client.POST('/signup', {
          body: {
            invite_token: input.inviteToken,
            email: input.email,
            display_name: input.displayName,
            password: input.password,
            accept_terms: input.acceptTerms,
          },
        }),
      )
    },
    logIn(email, password) {
      return send(undefined, () => client.POST('/login', { body: { email, password } }))
    },
    logOut() {
      return sendNoContent(() => client.POST('/logout'))
    },
    changePassword(currentPassword, newPassword) {
      return sendNoContent(() =>
        client.POST('/me/password', { body: { current_password: currentPassword, new_password: newPassword } }),
      )
    },
    resetPassword(resetToken, newPassword) {
      return sendNoContent(() =>
        client.POST('/password-reset', { body: { reset_token: resetToken, new_password: newPassword } }),
      )
    },
    deleteMe(password) {
      return sendNoContent(() => client.DELETE('/me', { body: { password } }))
    },
  }
}
