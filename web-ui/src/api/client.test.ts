import { afterEach, describe, expect, it, vi } from 'vitest'
import { ApiError, createOrder, getCatalog, getOrder } from './client'

const order = {
  orderId: '51e5b6df-4d6f-4dc1-9ae3-e6e3a35860aa',
  status: 'PENDING',
  customerEmail: 'shopper@example.com',
  sku: 'SKU-001',
  quantity: 2,
  amount: 25,
  currency: 'USD',
}

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('eKart API client', () => {
  it('loads catalog prices from the server and validates the response', async () => {
    const fetchMock = vi.fn().mockResolvedValue(
      new Response(
        JSON.stringify([
          { sku: 'SKU-001', unitPrice: 12.5, currency: 'USD' },
        ]),
        { headers: { 'Content-Type': 'application/json' } },
      ),
    )
    vi.stubGlobal('fetch', fetchMock)

    await expect(getCatalog()).resolves.toEqual([
      { sku: 'SKU-001', unitPrice: 12.5, currency: 'USD' },
    ])
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/v1/catalog',
      expect.objectContaining({ method: 'GET', cache: 'no-store' }),
    )
  })

  it('sends an idempotency key and authenticated order request without a client price', async () => {
    const fetchMock = vi.fn().mockResolvedValue(
      new Response(JSON.stringify(order), {
        status: 202,
        headers: { 'Content-Type': 'application/json' },
      }),
    )
    vi.stubGlobal('fetch', fetchMock)

    await expect(
      createOrder(
        { sku: 'SKU-001', quantity: 2 },
        '9c73d080-a46d-4c93-bfb5-31a196741c13',
        'test-access-token',
      ),
    ).resolves.toEqual(order)

    const [, options] = fetchMock.mock.calls[0]
    const headers = new Headers(options?.headers)
    expect(headers.get('Idempotency-Key')).toBe(
      '9c73d080-a46d-4c93-bfb5-31a196741c13',
    )
    expect(headers.get('Authorization')).toBe('Bearer test-access-token')
    expect(JSON.parse(String(options?.body))).toEqual({
      sku: 'SKU-001',
      quantity: 2,
    })
  })

  it('reports server validation errors and rejects malformed order payloads', async () => {
    const errorFetch = vi.fn().mockResolvedValue(
      new Response(JSON.stringify({ detail: 'Quantity exceeds stock.' }), {
        status: 409,
        headers: { 'Content-Type': 'application/problem+json' },
      }),
    )
    vi.stubGlobal('fetch', errorFetch)
    await expect(getOrder(order.orderId)).rejects.toMatchObject({
      message: 'Quantity exceeds stock.',
      status: 409,
    })

    const malformedFetch = vi.fn().mockResolvedValue(
      new Response(JSON.stringify({ ...order, status: 'UNKNOWN' }), {
        headers: { 'Content-Type': 'application/json' },
      }),
    )
    vi.stubGlobal('fetch', malformedFetch)
    await expect(getOrder(order.orderId)).rejects.toBeInstanceOf(ApiError)
  })
})