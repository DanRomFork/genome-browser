import { Link, Route, Routes } from 'react-router'
import './app.css'
import AccountMenu from './account/AccountMenu'
import GenomePage from './genome/GenomePage'
import SignInPage from './account/SignInPage'
import NotFoundPage from './NotFoundPage'

export default function App() {
  return (
    <>
      <header>
        <h1>
          <Link to="/">Genome Browser</Link>
        </h1>
        <AccountMenu />
      </header>
      <main>
        <Routes>
          <Route path="/" element={<GenomePage />} />
          <Route path="/signin" element={<SignInPage />} />
          <Route path="*" element={<NotFoundPage />} />
        </Routes>
      </main>
    </>
  )
}
