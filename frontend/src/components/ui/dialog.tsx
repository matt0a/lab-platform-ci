import * as React from 'react'
import { X } from 'lucide-react'
import { Dialog as DialogPrimitive } from 'radix-ui'

import { cn } from '@/lib/utils'

import { Button } from './button'

/*
 * shadcn Dialog (Radix) restyled to NPHRL tokens: 4px radius, 1px border, the
 * overlay shadow (dialogs are overlays), a plain dimmed backdrop with no blur and
 * no open/close animation. Radix provides the focus trap, Escape to close and
 * focus restored to the trigger; aria-modal tells assistive technology that the
 * page behind is inert (Radix hides it but does not set the attribute). Every dialog needs a DialogTitle and a
 * DialogDescription. Actions go in DialogFooter, right-aligned, primary last.
 */

const Dialog = DialogPrimitive.Root
const DialogTrigger = DialogPrimitive.Trigger
const DialogClose = DialogPrimitive.Close

type DialogContentProps = React.ComponentProps<typeof DialogPrimitive.Content> & {
  /** Show the "Close" icon button in the corner (default true). */
  showCloseButton?: boolean
  /**
   * Called on a mouse press on the dimmed backdrop, before the browser moves
   * focus: a dialog that must keep focus (a save on its way) prevents the
   * default there.
   */
  onOverlayMouseDown?: React.MouseEventHandler<HTMLDivElement>
}

function DialogContent({
  className,
  children,
  showCloseButton = true,
  onOverlayMouseDown,
  ...props
}: DialogContentProps) {
  return (
    <DialogPrimitive.Portal>
      <DialogPrimitive.Overlay
        data-slot="dialog-overlay"
        className="fixed inset-0 z-50 bg-text/40"
        onMouseDown={onOverlayMouseDown}
      />
      <DialogPrimitive.Content
        data-slot="dialog-content"
        aria-modal="true"
        className={cn(
          'fixed top-1/2 left-1/2 z-50 flex max-h-[calc(100dvh-2rem)] w-[calc(100%-2rem)] max-w-lg -translate-x-1/2 -translate-y-1/2 flex-col gap-4 overflow-y-auto rounded-md border border-border bg-surface p-6 text-sm text-text shadow-overlay',
          className,
        )}
        {...props}
      >
        {children}
        {showCloseButton ? (
          <DialogPrimitive.Close asChild>
            <Button
              variant="quiet"
              size="icon"
              aria-label="Close"
              className="absolute top-3 right-3"
            >
              <X aria-hidden="true" />
            </Button>
          </DialogPrimitive.Close>
        ) : null}
      </DialogPrimitive.Content>
    </DialogPrimitive.Portal>
  )
}

function DialogHeader({ className, ...props }: React.ComponentProps<'div'>) {
  return (
    <div
      data-slot="dialog-header"
      className={cn('flex flex-col gap-1 pr-8', className)}
      {...props}
    />
  )
}

function DialogFooter({ className, ...props }: React.ComponentProps<'div'>) {
  return (
    <div
      data-slot="dialog-footer"
      className={cn('flex flex-wrap justify-end gap-2 pt-2', className)}
      {...props}
    />
  )
}

function DialogTitle({ className, ...props }: React.ComponentProps<typeof DialogPrimitive.Title>) {
  return (
    <DialogPrimitive.Title
      data-slot="dialog-title"
      className={cn('text-lg text-text', className)}
      {...props}
    />
  )
}

function DialogDescription({
  className,
  ...props
}: React.ComponentProps<typeof DialogPrimitive.Description>) {
  return (
    <DialogPrimitive.Description
      data-slot="dialog-description"
      className={cn('text-sm text-muted', className)}
      {...props}
    />
  )
}

export {
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  DialogTrigger,
}
