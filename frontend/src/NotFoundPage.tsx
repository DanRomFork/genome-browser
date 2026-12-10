import { Link } from 'react-router'

export default function NotFoundPage() {
  return (
    <>
      <title>Not found · Genome Browser</title>
      <h2>Page not found</h2>
      <p>
        <Link to="/">Back to the genome view</Link>
      </p>
    </>
  )
}
