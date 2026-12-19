import { useEffect, useState } from 'react'
import { Link, useParams } from 'react-router-dom'
import { ApiError, getOrder, type Order } from '../api/client'
import { useSession } from '../auth/session'
import { formatCurrency } from '../utils/format'

function messageFor(error: unknown): string {
  if (error instanceof ApiError) {
    if (error.status === 404) return 'We could not find an order with that reference.'
    return error.message
  }
  return 'We could not load this order. Check your connection and try again.'
}

export function OrderStatusPage() {
  const { orderId } = useParams()
  const session = useSession()
  const [order, setOrder] = useState<Order | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [isLoading, setIsLoading] = useState(true)
  const [retry, setRetry] = useState(0)

  useEffect(() => {
    if (
      !orderId ||
      session.isLoading ||
      (session.mode === 'oidc' && !session.isAuthenticated)
    ) {
      return
    }

    const currentOrderId = orderId
    const controller = new AbortController()
    let timer: number | undefined
    let delay = 2000
    setIsLoading(true)
    setOrder(null)
    setError(null)

    async function loadOrder() {
      try {
        const currentOrder = await getOrder(
          currentOrderId,
          session.accessToken,
          controller.signal,
        )
        setOrder(currentOrder)
        setError(null)
        if (currentOrder.status === 'PENDING' && !controller.signal.aborted) {
          timer = window.setTimeout(() => {
            delay = Math.min(delay * 1.5, 10000)
            void loadOrder()
          }, delay)
        }
      } catch (loadError) {
        if (!controller.signal.aborted) {
          setError(messageFor(loadError))
        }
      } finally {
        if (!controller.signal.aborted) {
          setIsLoading(false)
        }
      }
    }

    void loadOrder()
    return () => {
      controller.abort()
      if (timer !== undefined) window.clearTimeout(timer)
    }
  }, [
    orderId,
    retry,
    session.accessToken,
    session.isAuthenticated,
    session.isLoading,
    session.mode,
  ])

  async function signIn() {
    setError(null)
    try {
      await session.login()
    } catch {
      setError('We could not start sign-in. Please retry.')
    }
  }

  return (
    <section className="order-page">
      <Link className="back-link" to="/">
        <span aria-hidden="true">&larr;</span> Back to the collection
      </Link>

      {session.isLoading ? (
        <div className="order-state" role="status">
          Checking your account...
        </div>
      ) : session.mode === 'oidc' && !session.isAuthenticated ? (
        <div className="order-state order-state--pending">
          <p className="eyebrow">Your order</p>
          <h1>Sign in to view this order.</h1>
          <p>Order details are available to the customer who placed it.</p>
          <button
            className="button button--primary"
            type="button"
            onClick={() => void signIn()}
          >
            Sign in to continue
          </button>
          {error && <p className="inline-message inline-message--error">{error}</p>}
        </div>
      ) : isLoading && !order ? (
        <div className="order-state" role="status">
          Loading your order...
        </div>
      ) : error && !order ? (
        <div className="order-state order-state--failed" role="alert">
          <p className="eyebrow">Order update</p>
          <h1>We could not load your order.</h1>
          <p>{error}</p>
          <button
            className="button button--primary"
            type="button"
            onClick={() => setRetry((attempt) => attempt + 1)}
          >
            Try again
          </button>
        </div>
      ) : order ? (
        <>
          <div
            className={`order-state order-state--${order.status.toLowerCase()}`}
            aria-live="polite"
          >
            <span className="order-state__icon" aria-hidden="true">
              {order.status === 'COMPLETED'
                ? '✓'
                : order.status === 'FAILED'
                  ? '!'
                  : '…'}
            </span>
            <p className="eyebrow">
              {order.status === 'COMPLETED'
                ? 'All set'
                : order.status === 'FAILED'
                  ? 'Order update'
                  : 'In progress'}
            </p>
            <h1>
              {order.status === 'COMPLETED'
                ? 'Your order is confirmed.'
                : order.status === 'FAILED'
                  ? 'We could not complete this order.'
                  : 'We are confirming your order.'}
            </h1>
            <p>
              {order.status === 'COMPLETED'
                ? 'Inventory is reserved and payment authorization is complete. Funds have not been captured by this application.'
                : order.status === 'FAILED'
                  ? 'This order did not reach a completed checkout. Contact support if you need help with this order.'
                  : 'Your order is being processed. This page will update automatically.'}
            </p>
          </div>

          <section className="order-summary" aria-labelledby="order-summary-title">
            <div className="order-summary__heading">
              <div>
                <p className="eyebrow">Order summary</p>
                <h2 id="order-summary-title">{order.sku}</h2>
              </div>
              <span
                className={`status-pill status-pill--${order.status.toLowerCase()}`}
              >
                {order.status}
              </span>
            </div>
            <dl className="order-details">
              <div className="order-details__reference">
                <dt>Order reference</dt>
                <dd>{order.orderId}</dd>
              </div>
              <div>
                <dt>Quantity</dt>
                <dd>{order.quantity}</dd>
              </div>
              <div>
                <dt>Total</dt>
                <dd>{formatCurrency(order.amount, order.currency)}</dd>
              </div>
            </dl>
            {error && (
              <p className="inline-message inline-message--error" role="alert">
                The latest status could not be refreshed. {error}
                <button
                  className="text-button"
                  type="button"
                  onClick={() => setRetry((attempt) => attempt + 1)}
                >
                  Retry status check
                </button>
              </p>
            )}
            <Link className="button button--primary" to="/">
              Continue browsing
            </Link>
          </section>
        </>
      ) : (
        <div className="order-state order-state--failed" role="alert">
          <p className="eyebrow">Order update</p>
          <h1>We could not load your order.</h1>
          <p>Please return to the collection and try again.</p>
        </div>
      )}
    </section>
  )
}