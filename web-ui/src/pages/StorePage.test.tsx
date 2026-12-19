import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter, Route, Routes } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createOrder, getCatalog } from '../api/client'
import { SessionContext, type Session } from '../auth/session'
import { StorePage } from './StorePage'

vi.mock('../api/client', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/client')>()
  return {
    ...actual,
    createOrder: vi.fn(),
    getCatalog: vi.fn(),
  }
})

const localSession: Session = {
  mode: 'local',
  isLoading: false,
  isAuthenticated: false,
  emailVerified: false,
  login: vi.fn(),
  logout: vi.fn(),
}

const catalog = [
  { sku: 'SKU-001', unitPrice: 12.5, currency: 'USD' },
  { sku: 'SKU-002', unitPrice: 9.99, currency: 'USD' },
]

const createdOrder = {
  orderId: '51e5b6df-4d6f-4dc1-9ae3-e6e3a35860aa',
  status: 'PENDING' as const,
  customerEmail: 'shopper@example.com',
  sku: 'SKU-001',
  quantity: 2,
  amount: 25,
  currency: 'USD',
}

function renderStore(session: Session = localSession) {
  return render(
    <SessionContext.Provider value={session}>
      <MemoryRouter initialEntries={['/']}>
        <Routes>
          <Route path="/" element={<StorePage />} />
          <Route
            path="/orders/:orderId"
            element={<p>Order status page</p>}
          />
        </Routes>
      </MemoryRouter>
    </SessionContext.Provider>,
  )
}

describe('StorePage', () => {
  beforeEach(() => {
    vi.mocked(getCatalog).mockResolvedValue(catalog)
    vi.mocked(createOrder).mockResolvedValue(createdOrder)
  })

  it('uses the server catalog, submits only SKU and quantity, and navigates to the order', async () => {
    const user = userEvent.setup()
    renderStore()

    await screen.findByRole('radio', { name: /SKU-001/ })

    await user.type(
      screen.getByRole('textbox', { name: /Email address/ }),
      'shopper@example.com',
    )
    await user.clear(screen.getByRole('spinbutton', { name: 'Quantity' }))
    await user.type(
      screen.getByRole('spinbutton', { name: 'Quantity' }),
      '2',
    )
    await user.click(screen.getByRole('button', { name: /Place order/ }))

    await screen.findByText('Order status page')
    await waitFor(() => {
      expect(createOrder).toHaveBeenCalledWith(
        {
          sku: 'SKU-001',
          quantity: 2,
          customerEmail: 'shopper@example.com',
        },
        expect.stringMatching(
          /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i,
        ),
        undefined,
      )
    })
  })

  it('requires sign-in for OIDC orders and prevents checkout with an unverified email', async () => {
    const oidcSession: Session = {
      ...localSession,
      mode: 'oidc',
      login: vi.fn(),
      logout: vi.fn(),
    }
    renderStore({ ...oidcSession, isLoading: true })
    expect(
      await screen.findByText('Checking your account...'),
    ).toBeInTheDocument()
    expect(
      screen.queryByRole('button', { name: 'Sign in to continue' }),
    ).not.toBeInTheDocument()

    renderStore(oidcSession)
    await screen.findByText('SKU-001')
    expect(
      screen.getByRole('button', { name: 'Sign in to continue' }),
    ).toBeInTheDocument()

    const verifiedSession: Session = {
      ...oidcSession,
      isAuthenticated: true,
      emailVerified: false,
    }
    renderStore(verifiedSession)
    expect(
      await screen.findByText(/A verified email address is required/),
    ).toBeInTheDocument()
    expect(createOrder).not.toHaveBeenCalled()
  })

  it('reuses the same idempotency key when retrying an ambiguous request', async () => {
    const user = userEvent.setup()
    vi.mocked(createOrder)
      .mockRejectedValueOnce(new TypeError('network failure'))
      .mockResolvedValueOnce(createdOrder)
    renderStore()

    await screen.findByRole('radio', { name: /SKU-001/ })
    await user.type(
      screen.getByRole('textbox', { name: /Email address/ }),
      'shopper@example.com',
    )
    await user.click(screen.getByRole('button', { name: /Place order/ }))
    expect(
      await screen.findByText(/same idempotency key can prevent a duplicate order/),
    ).toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: 'Retry order' }))
    await screen.findByText('Order status page')
    expect(createOrder).toHaveBeenCalledTimes(2)
    expect(vi.mocked(createOrder).mock.calls[0][1]).toBe(
      vi.mocked(createOrder).mock.calls[1][1],
    )
  })
})