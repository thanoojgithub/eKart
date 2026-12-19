import { act, render, screen } from '@testing-library/react'
import { MemoryRouter, Route, Routes } from 'react-router-dom'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { getOrder } from '../api/client'
import { SessionContext, type Session } from '../auth/session'
import { OrderStatusPage } from './OrderStatusPage'

vi.mock('../api/client', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/client')>()
  return {
    ...actual,
    getOrder: vi.fn(),
  }
})

const session: Session = {
  mode: 'local',
  isLoading: false,
  isAuthenticated: false,
  emailVerified: false,
  login: vi.fn(),
  logout: vi.fn(),
}

const pendingOrder = {
  orderId: '51e5b6df-4d6f-4dc1-9ae3-e6e3a35860aa',
  status: 'PENDING' as const,
  customerEmail: 'shopper@example.com',
  sku: 'SKU-001',
  quantity: 1,
  amount: 12.5,
  currency: 'USD',
}

function renderOrderPage() {
  return render(
    <SessionContext.Provider value={session}>
      <MemoryRouter initialEntries={[`/orders/${pendingOrder.orderId}`]}>
        <Routes>
          <Route path="/orders/:orderId" element={<OrderStatusPage />} />
        </Routes>
      </MemoryRouter>
    </SessionContext.Provider>,
  )
}

afterEach(() => {
  vi.useRealTimers()
})

describe('OrderStatusPage', () => {
  it('explains that authorization is not capture for a completed order', async () => {
    vi.mocked(getOrder).mockResolvedValue({
      ...pendingOrder,
      status: 'COMPLETED',
    })
    renderOrderPage()

    expect(
      await screen.findByRole('heading', {
        name: 'Your order is confirmed.',
      }),
    ).toBeInTheDocument()
    expect(
      screen.getByText(
        /payment authorization is complete\. Funds have not been captured/,
      ),
    ).toBeInTheDocument()
    expect(screen.getByText('COMPLETED')).toBeInTheDocument()
  })

  it('shows a clear terminal failure state without presenting it as completed', async () => {
    vi.mocked(getOrder).mockResolvedValue({
      ...pendingOrder,
      status: 'FAILED',
    })
    renderOrderPage()

    expect(
      await screen.findByRole('heading', {
        name: 'We could not complete this order.',
      }),
    ).toBeInTheDocument()
    expect(screen.getByText('FAILED')).toBeInTheDocument()
    expect(
      screen.getByText(/did not reach a completed checkout/),
    ).toBeInTheDocument()
  })

  it('polls a pending order and updates when it completes', async () => {
    vi.useFakeTimers()
    vi.mocked(getOrder)
      .mockResolvedValueOnce(pendingOrder)
      .mockResolvedValueOnce({ ...pendingOrder, status: 'COMPLETED' })
    renderOrderPage()

    await act(async () => {
      await Promise.resolve()
      await Promise.resolve()
    })
    expect(
      screen.getByRole('heading', { name: 'We are confirming your order.' }),
    ).toBeInTheDocument()

    await act(async () => {
      await vi.advanceTimersByTimeAsync(2000)
    })
    expect(
      screen.getByRole('heading', { name: 'Your order is confirmed.' }),
    ).toBeInTheDocument()
    expect(getOrder).toHaveBeenCalledTimes(2)
  })
})
