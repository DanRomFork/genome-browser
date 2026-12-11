import { Link, Route, Routes } from 'react-router'
import './app.css'
import AccountMenu from './account/AccountMenu'
import GenomePage from './genome/GenomePage'
import ResetPasswordPage from './account/ResetPasswordPage'
import SignInPage from './account/SignInPage'
import SignUpPage from './account/SignUpPage'
import TermsPage from './account/TermsPage'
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
          <Route path="/signup" element={<SignUpPage />} />
          <Route path="/terms" element={<TermsPage />} />
          <Route path="/reset-password" element={<ResetPasswordPage />} />
          <Route path="*" element={<NotFoundPage />} />
        </Routes>
      </main>
    </>
  )
}
