import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { QueryClientProvider } from '@tanstack/react-query'
import { RouterProvider } from '@tanstack/react-router'

import './index.css'
import { onCaughtError } from '@/lib/caughtErrors'
import { createQueryClient } from '@/lib/queryClient'
import { createAppRouter } from '@/router'

const queryClient = createQueryClient()
const router = createAppRouter({ queryClient })

const rootElement = document.getElementById('root')
if (!rootElement) {
  throw new Error('Root element #root not found in index.html')
}

// An ApiError an error boundary already shows is not logged again by React (M1.7, C9).
createRoot(rootElement, { onCaughtError }).render(
  <StrictMode>
    <QueryClientProvider client={queryClient}>
      <RouterProvider router={router} />
    </QueryClientProvider>
  </StrictMode>,
)
