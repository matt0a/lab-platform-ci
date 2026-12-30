/**
 * Reload the whole page: the way to retry code that failed to load. A module
 * of its own so tests can replace it (jsdom cannot reload).
 */
export function reloadPage(): void {
  window.location.reload()
}
