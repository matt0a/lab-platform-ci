/** Shown while a page waits for the server (after the router's pending delay). */
export function PageLoading() {
  return (
    <p role="status" className="text-sm text-muted">
      Loading…
    </p>
  )
}
