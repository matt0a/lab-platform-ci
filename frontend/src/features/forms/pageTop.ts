/**
 * Brings the page heading back into view after a save, so the page title and
 * the saved notice are seen at 1366×768 (M1.6, as QC run entry did first).
 * The signed-in shell scrolls `#main-content`, not the window.
 */
export function scrollPageToTop(): void {
  const main = document.getElementById('main-content')
  if (main) main.scrollTop = 0
}
