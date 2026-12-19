export type CatalogProduct = {
  sku: string
  unitPrice: number
  currency: string
}

export type OrderStatus = 'PENDING' | 'COMPLETED' | 'FAILED'

export type Order = {
  orderId: string
  status: OrderStatus
  customerEmail: string
  sku: string
  quantity: number
  amount: number
  currency: string
}

export type CreateOrderRequest = {
  sku: string
  quantity: number
  customerEmail?: string
}

type RequestOptions = {
  method?: 'GET' | 'POST'
  body?: unknown
  headers?: HeadersInit
  accessToken?: string
  signal?: AbortSignal
}

const API_ROOT = '/api/v1'
const UUID_PATTERN =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i

function isOrderStatus(value: unknown): value is OrderStatus {
  return value === 'PENDING' || value === 'COMPLETED' || value === 'FAILED'
}

export class ApiError extends Error {
  readonly status?: number

  constructor(
    message: string,
    status?: number,
  ) {
    super(message)
    this.name = 'ApiError'
    this.status = status
  }
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

function parseAmount(value: unknown, fieldName: string): number {
  if (
    typeof value !== 'number' &&
    (typeof value !== 'string' || value.trim().length === 0)
  ) {
    throw new ApiError(`The server returned an invalid ${fieldName}.`)
  }
  const amount = Number(value)
  if (!Number.isFinite(amount) || amount < 0) {
    throw new ApiError(`The server returned an invalid ${fieldName}.`)
  }
  return amount
}

function parseCatalogProduct(value: unknown): CatalogProduct {
  if (!isRecord(value)) {
    throw new ApiError('The server returned an invalid catalog item.')
  }

  const { sku, unitPrice, currency } = value
  if (
    typeof sku !== 'string' ||
    sku.length === 0 ||
    typeof currency !== 'string' ||
    !/^[A-Z]{3}$/.test(currency)
  ) {
    throw new ApiError('The server returned an invalid catalog item.')
  }

  const parsedUnitPrice = parseAmount(unitPrice, 'catalog price')
  if (parsedUnitPrice === 0) {
    throw new ApiError('The server returned an invalid catalog price.')
  }

  return { sku, unitPrice: parsedUnitPrice, currency }
}

function parseOrder(value: unknown): Order {
  if (!isRecord(value)) {
    throw new ApiError('The server returned an invalid order.')
  }

  const { orderId, status, customerEmail, sku, quantity, amount, currency } =
    value
  if (
    typeof orderId !== 'string' ||
    !UUID_PATTERN.test(orderId) ||
    !isOrderStatus(status) ||
    typeof customerEmail !== 'string' ||
    typeof sku !== 'string' ||
    typeof quantity !== 'number' ||
    !Number.isInteger(quantity) ||
    quantity < 1 ||
    typeof currency !== 'string' ||
    !/^[A-Z]{3}$/.test(currency)
  ) {
    throw new ApiError('The server returned an invalid order.')
  }

  return {
    orderId,
    status,
    customerEmail,
    sku,
    quantity,
    amount: parseAmount(amount, 'order total'),
    currency,
  }
}

async function responseMessage(response: Response): Promise<string> {
  const contentType = response.headers.get('content-type') ?? ''
  if (contentType.includes('json')) {
    try {
      const body: unknown = await response.json()
      if (isRecord(body)) {
        if (typeof body.detail === 'string') return body.detail
        if (typeof body.message === 'string') return body.message
      }
    } catch (error) {
      if (!(error instanceof SyntaxError)) {
        throw error
      }
    }
  }

  return `The request failed (HTTP ${response.status}).`
}

async function requestJson(
  path: string,
  options: RequestOptions = {},
): Promise<unknown> {
  const headers = new Headers(options.headers)
  headers.set('Accept', 'application/json')
  if (options.body !== undefined) {
    headers.set('Content-Type', 'application/json')
  }
  if (options.accessToken) {
    headers.set('Authorization', `Bearer ${options.accessToken}`)
  }

  const response = await fetch(`${API_ROOT}${path}`, {
    method: options.method ?? 'GET',
    headers,
    body:
      options.body === undefined ? undefined : JSON.stringify(options.body),
    signal: options.signal,
    cache: 'no-store',
  })

  if (!response.ok) {
    throw new ApiError(await responseMessage(response), response.status)
  }

  if (!response.headers.get('content-type')?.includes('json')) {
    throw new ApiError('The server returned an unexpected response.')
  }

  return response.json()
}

export async function getCatalog(
  signal?: AbortSignal,
): Promise<CatalogProduct[]> {
  const result = await requestJson('/catalog', { signal })
  if (!Array.isArray(result)) {
    throw new ApiError('The server returned an invalid catalog.')
  }
  return result.map(parseCatalogProduct)
}

export async function createOrder(
  request: CreateOrderRequest,
  idempotencyKey: string,
  accessToken?: string,
): Promise<Order> {
  if (
    idempotencyKey.length < 8 ||
    idempotencyKey.length > 128 ||
    idempotencyKey.trim() !== idempotencyKey
  ) {
    throw new ApiError('The order request has an invalid idempotency key.')
  }

  const result = await requestJson('/orders', {
    method: 'POST',
    body: request,
    headers: { 'Idempotency-Key': idempotencyKey },
    accessToken,
  })
  return parseOrder(result)
}

export async function getOrder(
  orderId: string,
  accessToken?: string,
  signal?: AbortSignal,
): Promise<Order> {
  if (!UUID_PATTERN.test(orderId)) {
    throw new ApiError('This order reference is not valid.')
  }
  const result = await requestJson(
    `/orders/${encodeURIComponent(orderId)}`,
    { accessToken, signal },
  )
  return parseOrder(result)
}