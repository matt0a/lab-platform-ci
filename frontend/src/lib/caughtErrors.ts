import type { RootOptions } from 'react-dom/client'

import { isApiError } from '@/api/problem'

type CaughtErrorHandler = NonNullable<RootOptions['onCaughtError']>

/**
 * The app root's `onCaughtError` (M1.7, C9). By default React logs every error an error boundary
 * catches with `console.error` (production: the error and its stack). When `/api/v1/me` fails, the
 * router's boundary already shows the error page in plain words ("This page could not be loaded"),
 * so the logged `ApiError` only adds a stack to the console. An `ApiError` caught by a boundary is
 * therefore not logged: a boundary that caught it shows it (the router's error pages and the chart
 * boundary both render a message). Every other error is still logged, with its component stack,
 * so a fault in the code is never hidden.
 *
 * One exception (M1-U3 privacy review, N5): an `ApiError` with a status under 400 is an answer the
 * app could not use (a 2xx without a body), a contract fault between frontend and backend. It is
 * logged as one fixed line with the status only: never the error, its body or its address.
 * Statuses of 400 and above stay unlogged (a user can cause them with an address).
 */
export const onCaughtError: CaughtErrorHandler = (error, errorInfo) => {
  if (isApiError(error)) {
    if (error.status < 400) console.error('API answer unusable', error.status)
    return
  }
  if (errorInfo.componentStack) {
    console.error(error, `\n\nThe error above was caught in:${errorInfo.componentStack}`)
  } else {
    console.error(error)
  }
}
