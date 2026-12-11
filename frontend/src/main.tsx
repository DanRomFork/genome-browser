import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { BrowserRouter } from 'react-router'
import { ApiProvider, httpApi } from './api/ApiContext.tsx'
import { SessionProvider } from './account/SessionContext.tsx'
import App from './App.tsx'

const container = document.getElementById('root')
if (!container) throw new Error('Missing #root element')

const api = httpApi()

createRoot(container).render(
  <StrictMode>
    <ApiProvider api={api}>
      <SessionProvider>
        <BrowserRouter>
          <App />
        </BrowserRouter>
      </SessionProvider>
    </ApiProvider>
  </StrictMode>,
)
