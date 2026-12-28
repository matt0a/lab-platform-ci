/*
 * The one class source for every KPI tile (plan S3b.15, request 2, Option A):
 * `Kpi` (Haem/Chem and Serology dashboards, hub panels), `QcKpi`, `AmrKpi`
 * (`/d/micro` and the hub's AMR panel) and `HubResistanceTile`, so the same
 * figure never looks two ways on two pages.
 *
 * - The frame: a card (ui-standards "Cards": 1 px border, 4 px radius, no
 *   shadow) with `--border-strong` (3.04:1 on white) instead of `--border`
 *   (1.58:1), so a row of tiles stands apart from the charts below it.
 * - The value: `text-2xl` (32 px, 40 px line height, weight 600), inside the
 *   ui-standards KPI range (24–32 px); numerals are tabular everywhere
 *   (`index.css`). A tile's own sub-figures (the hub's per-phenotype shares)
 *   stay smaller.
 */

/** The tile's card: border, radius, background and padding (layout classes are the tile's own). */
export const KPI_TILE_FRAME = 'rounded-md border border-border-strong bg-surface p-4'

/** The tile's headline figure. */
export const KPI_VALUE = 'text-2xl text-text'
