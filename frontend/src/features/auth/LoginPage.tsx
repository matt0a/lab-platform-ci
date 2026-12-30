import { useState, type FormEvent } from 'react'
import { zodResolver } from '@hookform/resolvers/zod'
import { useForm } from 'react-hook-form'
import { z } from 'zod'

import { useLogin } from '@/api/auth'
import { describeApiError, MESSAGES, withFieldLabels } from '@/api/problem'
import { ErrorSummary } from '@/components/form/ErrorSummary'
import { Field } from '@/components/form/Field'
import { fieldIdFor, type FieldError } from '@/components/form/fieldErrors'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { StandalonePage } from '@/features/shell/StandalonePage'

// Same limits as the backend's LoginRequest schema.
const loginSchema = z.object({
  username: z
    .string()
    .trim()
    .min(1, 'Enter your username.')
    .max(100, 'Username must be 100 characters or fewer.'),
  password: z
    .string()
    .min(1, 'Enter your password.')
    .max(1024, 'Password must be 1,024 characters or fewer.'),
})

type LoginValues = z.infer<typeof loginSchema>

const FIELD_LABELS = { username: 'Username', password: 'Password' } as const
const FIELD_ORDER = ['username', 'password'] as const

interface LoginPageProps {
  /** Show "Your session has ended. Sign in again." */
  sessionEnded?: boolean
  /** Called after a successful sign-in, once the session has started. */
  onSignedIn: () => void | Promise<void>
}

/**
 * Sign-in page (plan S1.12): the shell style without navigation, the
 * environment banner, labelled fields and one primary button. A failed
 * sign-in shows one generic message that never says which part was wrong.
 */
export function LoginPage({ sessionEnded = false, onSignedIn }: LoginPageProps) {
  const login = useLogin()
  const [serverErrors, setServerErrors] = useState<FieldError[]>([])
  const [failures, setFailures] = useState(0)
  const {
    register,
    handleSubmit,
    resetField,
    formState: { errors },
  } = useForm<LoginValues>({
    resolver: zodResolver(loginSchema),
    defaultValues: { username: '', password: '' },
    shouldFocusError: false,
  })

  const clientErrors: FieldError[] = FIELD_ORDER.flatMap((field) => {
    const message = errors[field]?.message
    return message ? [{ field, message }] : []
  })
  const summaryErrors = clientErrors.length > 0 ? clientErrors : serverErrors
  const fieldError = (field: keyof LoginValues) =>
    summaryErrors.find((error) => error.field === field)?.message

  const onValid = (values: LoginValues) => {
    setServerErrors([])
    login.mutate(values, {
      onSuccess: () => {
        // Drop the password and token from the hook's result.
        login.reset()
        void onSignedIn()
      },
      onError: (error) => {
        login.reset()
        const described = describeApiError(error, { login: true })
        setServerErrors(withFieldLabels(described.errors, FIELD_LABELS))
        setFailures((count) => count + 1)
      },
    })
    // The password is not kept in the form once it has been sent.
    resetField('password')
  }

  const onSubmit = (event: FormEvent<HTMLFormElement>) => {
    // Enter in a field while a sign-in is running must not submit again.
    if (login.isPending) {
      event.preventDefault()
      return
    }
    void handleSubmit(onValid, onInvalid)(event)
  }

  const onInvalid = () => {
    setServerErrors([])
    setFailures((count) => count + 1)
  }

  return (
    <StandalonePage>
      <title>Sign in – NPHRL Lab Data Platform</title>
      {/* Centred column, text left-aligned, a little lower than other pages; no card. */}
      <div className="mx-auto flex w-full max-w-sm flex-col gap-6 pt-6">
        <div>
          <h1 className="text-xl text-text">Sign in</h1>
          <p className="mt-1 text-sm text-muted">Use the role login and password you were given.</p>
        </div>
        {sessionEnded && summaryErrors.length === 0 && !login.isPending ? (
          <Alert variant="info" role="status" title={MESSAGES.sessionEnded} />
        ) : null}
        <ErrorSummary errors={summaryErrors} focusKey={failures} />
        <form noValidate onSubmit={onSubmit} className="flex flex-col gap-4">
          <Field id={fieldIdFor('username')} label="Username" error={fieldError('username')}>
            {(control) => (
              <Input
                {...control}
                {...register('username')}
                autoComplete="username"
                autoCapitalize="none"
                autoCorrect="off"
                spellCheck={false}
              />
            )}
          </Field>
          <Field id={fieldIdFor('password')} label="Password" error={fieldError('password')}>
            {(control) => (
              <Input
                {...control}
                {...register('password')}
                type="password"
                autoComplete="current-password"
              />
            )}
          </Field>
          <div>
            <Button type="submit" disabled={login.isPending}>
              Sign in
            </Button>
          </div>
          <p className="sr-only" role="status" aria-live="polite">
            {login.isPending ? 'Signing in.' : ''}
          </p>
        </form>
      </div>
    </StandalonePage>
  )
}
