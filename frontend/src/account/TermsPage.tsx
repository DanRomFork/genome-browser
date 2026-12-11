// Prototype draft, pending legal review before public hosting. Changing what this means requires bumping
// `Terms.CurrentVersion` (domain).
export default function TermsPage() {
  return (
    <>
      <title>Terms · Genome Browser</title>
      <h2>Terms</h2>
      {/* Must match Terms.CurrentVersion, which sign-up records with the acceptance. */}
      <p>Version cc-by-4.0-v1</p>
      <p>
        <strong>Draft.</strong> These terms are a draft for this prototype and will be reviewed before the site is
        opened to the public.
      </p>
      <h3>What this site is</h3>
      <p>
        Genome Browser is an invite-only research prototype. It may change, lose data or be taken offline at any time.
      </p>
      <h3>Your comments</h3>
      <p>
        Comments you post are published under the{' '}
        <a href="https://creativecommons.org/licenses/by/4.0/" target="_blank" rel="noopener noreferrer">
          Creative Commons Attribution 4.0 licence (CC BY 4.0)
        </a>
        . Anyone may reuse them, as long as they credit you by your display name. You keep the copyright in your
        comments.
      </p>
      <p>
        If you delete your account, your comments stay on the site and are shown as written by &quot;deleted user&quot;.
        They remain under CC BY 4.0.
      </p>
      <h3>What not to post</h3>
      <p>Do not post patient data, personal genetic data, or any material you do not have the right to share.</p>
      <h3>What we store</h3>
      <p>
        Your email address, display name, a hash of your password (never the password itself), your comments and your
        sign-in sessions. The prototype database can be rebuilt, so it may be reset.
      </p>
      <h3>No warranty</h3>
      <p>The site is provided as it is, without any warranty.</p>
    </>
  )
}
