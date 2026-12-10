import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { BrowserRouter } from 'react-router'
import { ApiProvider, httpApi } from './api/ApiContext.tsx'
import App from './App.tsx'

const container = document.getElementById('root')
if (!container) throw new Error('Missing #root element')

const api = httpApi()

createRoot(container).render(
  <StrictMode>
    <ApiProvider api={api}>
      <BrowserRouter>
        <App />
      </BrowserRouter>
    </ApiProvider>
  </StrictMode>,
)
