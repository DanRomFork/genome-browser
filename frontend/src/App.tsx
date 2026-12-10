import { Link, Route, Routes } from 'react-router'
import './app.css'
import GenomePage from './genome/GenomePage'
import NotFoundPage from './NotFoundPage'

export default function App() {
  return (
    <>
      <header>
        <h1>
          <Link to="/">Genome Browser</Link>
        </h1>
      </header>
      <main>
        <Routes>
          <Route path="/" element={<GenomePage />} />
          <Route path="*" element={<NotFoundPage />} />
        </Routes>
      </main>
    </>
  )
}
