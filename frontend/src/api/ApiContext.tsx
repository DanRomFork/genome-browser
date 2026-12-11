/* eslint-disable react-refresh/only-export-components -- the provider, its hook and the http factory belong together */
import { createContext, useContext, type ReactNode } from 'react'
import { httpAccountsApi, type AccountsApi } from './accounts'
import { httpCatalogApi, type CatalogApi } from './catalog'
import { createApiClient } from './client'
import { httpCommentsApi, type CommentsApi } from './comments'

export interface Api {
  catalog: CatalogApi
  accounts: AccountsApi
  comments: CommentsApi
}

const ApiContext = createContext<Api | undefined>(undefined)

export function ApiProvider({ api, children }: { api: Api; children: ReactNode }): ReactNode {
  return <ApiContext value={api}>{children}</ApiContext>
}

export function useApi(): Api {
  const api = useContext(ApiContext)
  if (!api) throw new Error('useApi must be used inside an ApiProvider')
  return api
}

export function httpApi(): Api {
  const client = createApiClient()
  return { catalog: httpCatalogApi(client), accounts: httpAccountsApi(client), comments: httpCommentsApi(client) }
}
