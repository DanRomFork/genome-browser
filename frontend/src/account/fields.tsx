import { useId, useState, type ReactNode, type Ref } from 'react'

export interface FieldProps {
  label: string
  type?: string
  name?: string
  value: string
  onChange: (value: string) => void
  autoComplete: string
  hint?: string
  error?: string | undefined
  maxLength?: number
  disabled?: boolean
  required?: boolean
  ref?: Ref<HTMLInputElement>
}

export function Field({
  label,
  type = 'text',
  name,
  value,
  onChange,
  autoComplete,
  hint,
  error,
  maxLength,
  disabled,
  required = true,
  ref,
}: FieldProps) {
  const id = useId()
  const hintId = `${id}-hint`
  const errorId = `${id}-error`
  const describedBy = [hint !== undefined && hintId, error !== undefined && errorId].filter(Boolean).join(' ')
  return (
    <div className="field">
      <label htmlFor={id}>{label}</label>
      <input
        id={id}
        ref={ref}
        type={type}
        name={name}
        value={value}
        autoComplete={autoComplete}
        maxLength={maxLength}
        disabled={disabled}
        required={required}
        aria-invalid={error !== undefined ? true : undefined}
        aria-describedby={describedBy === '' ? undefined : describedBy}
        onChange={(e) => {
          onChange(e.target.value)
        }}
      />
      {hint !== undefined && (
        <div id={hintId} className="field-hint">
          {hint}
        </div>
      )}
      {error !== undefined && (
        <div id={errorId} className="field-error">
          {error}
        </div>
      )}
    </div>
  )
}

export function PasswordField(props: Omit<FieldProps, 'type'>) {
  const [shown, setShown] = useState(false)
  const id = useId()
  return (
    <>
      <Field {...props} type={shown ? 'text' : 'password'} />
      <div className="field">
        <input
          id={id}
          type="checkbox"
          checked={shown}
          disabled={props.disabled}
          onChange={(e) => {
            setShown(e.target.checked)
          }}
        />{' '}
        <label htmlFor={id}>Show password</label>
      </div>
    </>
  )
}

/** For forms with a password but no email field (change password, reset), so password managers know the account. */
export function UsernameField({ value }: { value: string }) {
  return (
    <input
      type="text"
      name="username"
      value={value}
      autoComplete="username"
      readOnly
      hidden
      aria-hidden="true"
      tabIndex={-1}
    />
  )
}

export function FormAlert({ children, ref }: { children: ReactNode; ref?: Ref<HTMLDivElement> }) {
  return (
    <div role="alert" tabIndex={-1} ref={ref} className="form-alert">
      {children}
    </div>
  )
}
