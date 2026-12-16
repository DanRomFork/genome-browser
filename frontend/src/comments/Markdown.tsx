import type { ReactNode } from 'react'
import ReactMarkdown, { type Components } from 'react-markdown'
import remarkBreaks from 'remark-breaks'
import remarkGfm from 'remark-gfm'
import { safeHref } from './links'

const REMARK_PLUGINS = [remarkGfm, remarkBreaks]

const ALLOWED_ELEMENTS = [
  'p',
  'br',
  'strong',
  'em',
  'del',
  'a',
  'code',
  'pre',
  'blockquote',
  'ul',
  'ol',
  'li',
  'input',
  'hr',
  'table',
  'thead',
  'tbody',
  'tr',
  'th',
  'td',
  'h1',
  'h2',
  'h3',
  'h4',
  'h5',
  'h6',
  'img',
]

// Only href survives, and only when it is an absolute http, https or mailto URL (D27); an empty result drops the attribute.
function transformUrl(url: string, key: string): string {
  return key === 'href' ? (safeHref(url) ?? '') : ''
}

function heading({ children }: { children?: ReactNode }) {
  // The thread title is the page's heading; comment text must not add to the outline.
  return <p className="md-heading">{children}</p>
}

const COMPONENTS: Components = {
  a({ href, children }) {
    if (!href) return <span>{children}</span>
    const external = !href.startsWith('mailto:')
    return (
      <a href={href} rel="nofollow noopener noreferrer ugc" target={external ? '_blank' : undefined}>
        {children}
      </a>
    )
  },
  // GFM footnote items carry ids (user-content-fn-1) that would repeat across comments on one page; drop them.
  li({ children, className }) {
    return <li className={className}>{children}</li>
  },
  img({ alt }) {
    return <span className="md-image">{alt}</span>
  },
  table({ children }) {
    return (
      <div className="md-table">
        <table>{children}</table>
      </div>
    )
  },
  h1: heading,
  h2: heading,
  h3: heading,
  h4: heading,
  h5: heading,
  h6: heading,
}

/** Renders a comment body. Raw HTML stays literal text, as in the server's previews. Footnotes degrade to plain text. */
export function Markdown({ text }: { text: string }) {
  return (
    <ReactMarkdown
      remarkPlugins={REMARK_PLUGINS}
      allowedElements={ALLOWED_ELEMENTS}
      unwrapDisallowed
      urlTransform={transformUrl}
      components={COMPONENTS}
    >
      {text}
    </ReactMarkdown>
  )
}
