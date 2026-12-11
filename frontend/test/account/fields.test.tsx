// @vitest-environment jsdom
import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it, vi } from 'vitest'
import { Field, FormAlert, PasswordField, UsernameField } from '../../src/account/fields'

const noop = () => undefined

describe('Field', () => {
  it('labels the input and passes name, maxLength, autocomplete, type and required', () => {
    render(
      <Field
        label="Email"
        name="email"
        type="email"
        value=""
        onChange={noop}
        autoComplete="username"
        maxLength={254}
      />,
    )
    const input = screen.getByLabelText('Email')
    expect(input.getAttribute('name')).toBe('email')
    expect(input.getAttribute('type')).toBe('email')
    expect(input.getAttribute('maxlength')).toBe('254')
    expect(input.getAttribute('autocomplete')).toBe('username')
    expect((input as HTMLInputElement).required).toBe(true)
    expect((input as HTMLInputElement).disabled).toBe(false)
    expect(input.getAttribute('aria-invalid')).toBeNull()
    expect(input.getAttribute('aria-describedby')).toBeNull()
  })

  it('required can be turned off and disabled passed', () => {
    render(<Field label="X" value="" onChange={noop} autoComplete="off" required={false} disabled />)
    const input = screen.getByLabelText<HTMLInputElement>('X')
    expect(input.required).toBe(false)
    expect(input.disabled).toBe(true)
  })

  it('reports typed text through onChange', async () => {
    const user = userEvent.setup()
    const onChange = vi.fn()
    render(<Field label="X" value="" onChange={onChange} autoComplete="off" />)
    await user.type(screen.getByLabelText('X'), 'ab')
    expect(onChange.mock.calls.map((c) => c[0] as string)).toEqual(['a', 'b'])
  })

  it('a hint is shown and linked with aria-describedby, without aria-invalid', () => {
    render(<Field label="X" value="" onChange={noop} autoComplete="off" hint="At least 12 characters" />)
    const input = screen.getByLabelText('X')
    const id = input.getAttribute('aria-describedby') ?? ''
    expect(document.getElementById(id)?.textContent).toBe('At least 12 characters')
    expect(input.getAttribute('aria-invalid')).toBeNull()
  })

  it('an error is shown, linked, and sets aria-invalid', () => {
    render(<Field label="X" value="" onChange={noop} autoComplete="off" error="Enter x." />)
    const input = screen.getByLabelText('X')
    const id = input.getAttribute('aria-describedby') ?? ''
    expect(document.getElementById(id)?.textContent).toBe('Enter x.')
    expect(input.getAttribute('aria-invalid')).toBe('true')
  })

  it('hint and error are both linked, two distinct ids', () => {
    render(<Field label="X" value="" onChange={noop} autoComplete="off" hint="The hint" error="The error" />)
    const ids = (screen.getByLabelText('X').getAttribute('aria-describedby') ?? '').split(' ')
    expect(ids).toHaveLength(2)
    expect(new Set(ids).size).toBe(2)
    expect(ids.map((id) => document.getElementById(id)?.textContent).sort()).toEqual(['The error', 'The hint'])
  })

  it('two fields have different ids', () => {
    render(
      <>
        <Field label="A" value="" onChange={noop} autoComplete="off" error="e" />
        <Field label="B" value="" onChange={noop} autoComplete="off" error="e" />
      </>,
    )
    expect(screen.getByLabelText('A').id).not.toBe(screen.getByLabelText('B').id)
    expect(screen.getByLabelText('A').getAttribute('aria-describedby')).not.toBe(
      screen.getByLabelText('B').getAttribute('aria-describedby'),
    )
  })

  it('an empty-string error still counts as an error', () => {
    render(<Field label="X" value="" onChange={noop} autoComplete="off" error="" />)
    expect(screen.getByLabelText('X').getAttribute('aria-invalid')).toBe('true')
  })
})

describe('PasswordField', () => {
  it('forwards name, maxLength, error and autocomplete, and toggles the type', async () => {
    const user = userEvent.setup()
    render(
      <PasswordField
        label="Password"
        name="password"
        value="s3cret"
        onChange={noop}
        autoComplete="current-password"
        maxLength={128}
        error="Enter your password."
      />,
    )
    const input = screen.getByLabelText('Password')
    expect(input.getAttribute('name')).toBe('password')
    expect(input.getAttribute('maxlength')).toBe('128')
    expect(input.getAttribute('autocomplete')).toBe('current-password')
    expect(input.getAttribute('aria-invalid')).toBe('true')
    expect(input.getAttribute('type')).toBe('password')
    await user.click(screen.getByRole('checkbox', { name: 'Show password' }))
    expect(input.getAttribute('type')).toBe('text')
  })

  it('disabled disables the input and the Show password checkbox', () => {
    render(<PasswordField label="Password" value="" onChange={noop} autoComplete="new-password" disabled />)
    expect(screen.getByLabelText<HTMLInputElement>('Password').disabled).toBe(true)
    expect(screen.getByRole<HTMLInputElement>('checkbox', { name: 'Show password' }).disabled).toBe(true)
  })

  it('enabled leaves the checkbox usable', () => {
    render(<PasswordField label="Password" value="" onChange={noop} autoComplete="new-password" />)
    expect(screen.getByRole<HTMLInputElement>('checkbox', { name: 'Show password' }).disabled).toBe(false)
  })
})

describe('UsernameField', () => {
  it('is a hidden, read-only, aria-hidden input named username with the value', () => {
    const { container } = render(<UsernameField value="ann@example.org" />)
    const input = container.querySelector('input')
    expect(input).not.toBeNull()
    expect(input?.name).toBe('username')
    expect(input?.value).toBe('ann@example.org')
    expect(input?.getAttribute('autocomplete')).toBe('username')
    expect(input?.readOnly).toBe(true)
    expect(input?.hidden).toBe(true)
    expect(input?.getAttribute('aria-hidden')).toBe('true')
    expect(input?.tabIndex).toBe(-1)
    expect(screen.queryByRole('textbox')).toBeNull()
  })
})

describe('FormAlert', () => {
  it('is an alert that can take focus', () => {
    render(<FormAlert>Oops</FormAlert>)
    const alert = screen.getByRole('alert')
    expect(alert.tabIndex).toBe(-1)
    alert.focus()
    expect(document.activeElement).toBe(alert)
  })
})
