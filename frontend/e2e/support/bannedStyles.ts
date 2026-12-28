import type { Page } from '@playwright/test'

/**
 * Rendered-style check for the ui-standards bans (.claude/skills/ui-standards):
 * no gradients or background images, no glass/backdrop effects, no filters
 * (blur, drop shadow), no box shadows (the overlay shadow is for menus, popovers
 * and dialogs, which a page at rest does not show) and no radius above 6px
 * (except the browser-drawn circle of a native radio button, see below).
 * Checks every element in the document and its ::before/::after.
 * Returns one line per violation; an empty array means the page is clean.
 */
export async function findBannedRenderedStyles(page: Page): Promise<string[]> {
  return page.evaluate((maxRadiusPx) => {
    const describe = (el: Element, pseudo: string) => {
      const id = el.id ? `#${el.id}` : ''
      const cls =
        typeof el.className === 'string' && el.className
          ? `.${el.className.trim().split(/\s+/).join('.')}`
          : ''
      return `${el.tagName.toLowerCase()}${id}${cls}${pseudo}`
    }

    const radiusTooLarge = (value: string) =>
      value
        .split(/\s+/)
        .filter(Boolean)
        .some((part) => {
          const number = parseFloat(part)
          if (Number.isNaN(number)) return false
          if (part.endsWith('%')) return number > 0
          return number > maxRadiusPx
        })

    /*
     * Exception: a native radio button drawn by the browser (appearance not
     * `none`). Chromium's own stylesheet gives it `border-radius: 50%`; the circle
     * is the standard radio affordance, not a custom rounded shape. A radio
     * restyled with `appearance: none` gets no exception.
     */
    const isNativeRadio = (el: Element, pseudo: string, style: CSSStyleDeclaration) =>
      pseudo === '' &&
      el instanceof HTMLInputElement &&
      el.type === 'radio' &&
      style.appearance !== 'none'

    const problems: string[] = []
    for (const el of Array.from(document.querySelectorAll('*'))) {
      for (const pseudo of ['', '::before', '::after']) {
        const style = getComputedStyle(el, pseudo || null)
        if (pseudo && (style.content === 'none' || style.content === 'normal')) continue
        const where = describe(el, pseudo)
        const radiusExempt = isNativeRadio(el, pseudo, style)
        if (style.backgroundImage !== 'none') {
          problems.push(`${where}: background-image ${style.backgroundImage}`)
        }
        if (style.backdropFilter && style.backdropFilter !== 'none') {
          problems.push(`${where}: backdrop-filter ${style.backdropFilter}`)
        }
        if (style.filter !== 'none') problems.push(`${where}: filter ${style.filter}`)
        if (style.boxShadow !== 'none') problems.push(`${where}: box-shadow ${style.boxShadow}`)
        for (const corner of [
          'borderTopLeftRadius',
          'borderTopRightRadius',
          'borderBottomRightRadius',
          'borderBottomLeftRadius',
        ] as const) {
          if (!radiusExempt && radiusTooLarge(style[corner])) {
            problems.push(`${where}: ${corner} ${style[corner]}`)
          }
        }
      }
    }
    return problems
  }, 6)
}
