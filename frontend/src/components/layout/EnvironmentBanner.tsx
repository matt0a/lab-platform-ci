/**
 * Full-width notice shown on every page: the platform holds synthetic data only.
 * Neutral warning style (warning text on warning background), not an alert.
 */
export function EnvironmentBanner() {
  return (
    <div
      role="note"
      aria-label="Environment"
      className="flex h-(--banner-height) items-center bg-warning-bg px-(--content-padding) text-sm text-warning"
    >
      <p>Synthetic data, not for clinical use.</p>
    </div>
  )
}
