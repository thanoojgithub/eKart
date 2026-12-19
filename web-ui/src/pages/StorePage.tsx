import { useEffect, useMemo, useState, type FormEvent } from 'react'
import { useNavigate } from 'react-router-dom'
import {
  ApiError,
  createOrder,
  getCatalog,
  type CatalogProduct,
  type CreateOrderRequest,
} from '../api/client'
import { useSession } from '../auth/session'
import { formatCurrency } from '../utils/format'

type PendingSubmission = {
  idempotencyKey: string
  request: CreateOrderRequest
}

function messageFor(error: unknown): string {
  if (error instanceof ApiError) return error.message
  return 'We could not reach the store. Check your connection and retry.'
}

export function StorePage() {
  const navigate = useNavigate()
  const session = useSession()
  const [products, setProducts] = useState<CatalogProduct[]>([])
  const [selectedSku, setSelectedSku] = useState('')
  const [quantity, setQuantity] = useState('1')
  const [email, setEmail] = useState('')
  const [isLoadingCatalog, setIsLoadingCatalog] = useState(true)
  const [catalogError, setCatalogError] = useState<string | null>(null)
  const [actionError, setActionError] = useState<string | null>(null)
  const [isSubmitting, setIsSubmitting] = useState(false)
  const [pendingSubmission, setPendingSubmission] =
    useState<PendingSubmission | null>(null)
  const [catalogAttempt, setCatalogAttempt] = useState(0)

  useEffect(() => {
    const controller = new AbortController()
    setIsLoadingCatalog(true)
    setCatalogError(null)

    void getCatalog(controller.signal)
      .then((catalog) => {
        setProducts(catalog)
        setSelectedSku((currentSku) =>
          catalog.some((product) => product.sku === currentSku)
            ? currentSku
            : (catalog[0]?.sku ?? ''),
        )
      })
      .catch((error: unknown) => {
        if (!controller.signal.aborted) {
          setCatalogError(messageFor(error))
        }
      })
      .finally(() => {
        if (!controller.signal.aborted) {
          setIsLoadingCatalog(false)
        }
      })

    return () => controller.abort()
  }, [catalogAttempt])

  const selectedProduct = useMemo(
    () => products.find((product) => product.sku === selectedSku),
    [products, selectedSku],
  )
  const parsedQuantity = Number(quantity)
  const isQuantityValid =
    Number.isInteger(parsedQuantity) &&
    parsedQuantity >= 1 &&
    parsedQuantity <= 10000
  const total =
    selectedProduct && isQuantityValid
      ? formatCurrency(
          selectedProduct.unitPrice * parsedQuantity,
          selectedProduct.currency,
        )
      : null
  const isCheckingSession =
    session.mode === 'oidc' && session.isLoading
  const isOidcSignInRequired =
    session.mode === 'oidc' &&
    !session.isLoading &&
    !session.isAuthenticated
  const isVerifiedEmailRequired =
    session.mode === 'oidc' &&
    !session.isLoading &&
    session.isAuthenticated &&
    !session.emailVerified
  const inputsLocked = isSubmitting || pendingSubmission !== null

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    setActionError(null)

    if (!selectedProduct || !isQuantityValid) {
      setActionError('Choose an item and enter a quantity from 1 to 10,000.')
      return
    }

    const request =
      pendingSubmission?.request ??
      ({
        sku: selectedProduct.sku,
        quantity: parsedQuantity,
        ...(session.mode === 'local' ? { customerEmail: email.trim() } : {}),
      } satisfies CreateOrderRequest)
    const submission = pendingSubmission ?? {
      idempotencyKey: window.crypto.randomUUID(),
      request,
    }

    setPendingSubmission(submission)
    setIsSubmitting(true)
    try {
      const order = await createOrder(
        submission.request,
        submission.idempotencyKey,
        session.accessToken,
      )
      setPendingSubmission(null)
      navigate(`/orders/${order.orderId}`)
    } catch (error) {
      setActionError(messageFor(error))
      if (
        error instanceof ApiError &&
        error.status !== undefined &&
        error.status >= 400 &&
        error.status < 500
      ) {
        setPendingSubmission(null)
      }
    } finally {
      setIsSubmitting(false)
    }
  }

  async function handleSignIn() {
    setActionError(null)
    try {
      await session.login()
    } catch {
      setActionError('We could not start sign-in. Please retry.')
    }
  }

  return (
    <>
      <section className="store-hero">
        <div className="store-hero__copy">
          <p className="eyebrow">Thoughtful essentials</p>
          <h1>Make everyday feel a little more considered.</h1>
          <p className="store-hero__intro">
            Explore the eKart collection. Clear prices, simple ordering, and
            updates as your order moves through checkout.
          </p>
          <a className="button button--primary" href="#collection">
            Explore the collection
          </a>
        </div>
        <div className="store-hero__art" aria-hidden="true">
          <span className="hero-art__circle hero-art__circle--large" />
          <span className="hero-art__circle hero-art__circle--small" />
          <span className="hero-art__label">eKart / everyday</span>
        </div>
      </section>

      <section className="collection-section" id="collection">
        <div className="section-heading">
          <div>
            <p className="eyebrow">The collection</p>
            <h2>Find your essential.</h2>
          </div>
          <p>Catalog prices come directly from the eKart order service.</p>
        </div>

        {isLoadingCatalog && (
          <p className="loading-message" role="status">
            Loading the collection...
          </p>
        )}

        {catalogError && (
          <div className="inline-message inline-message--error" role="alert">
            <p>{catalogError}</p>
            <button
              className="text-button"
              type="button"
              onClick={() => setCatalogAttempt((attempt) => attempt + 1)}
            >
              Try loading again
            </button>
          </div>
        )}

        {!isLoadingCatalog && !catalogError && products.length === 0 && (
          <p className="empty-message">
            There are no items in the catalog right now.
          </p>
        )}

        {products.length > 0 && (
          <fieldset className="product-grid" disabled={inputsLocked}>
            <legend className="visually-hidden">Choose an item</legend>
            {products.map((product, index) => (
              <label
                className={`product-card${selectedSku === product.sku ? ' product-card--selected' : ''}`}
                key={product.sku}
              >
                <input
                  type="radio"
                  name="sku"
                  value={product.sku}
                  checked={selectedSku === product.sku}
                  onChange={() => {
                    setSelectedSku(product.sku)
                    setActionError(null)
                  }}
                  aria-label={`${product.sku}, ${formatCurrency(product.unitPrice, product.currency)}`}
                />
                <span
                  className={`product-card__art product-card__art--${index % 3}`}
                  aria-hidden="true"
                >
                  <span>{String(index + 1).padStart(2, '0')}</span>
                </span>
                <span className="product-card__details">
                  <span className="product-card__eyebrow">
                    Everyday collection
                  </span>
                  <span className="product-card__sku">{product.sku}</span>
                  <span className="product-card__price">
                    {formatCurrency(product.unitPrice, product.currency)}
                  </span>
                </span>
                <span className="product-card__selection" aria-hidden="true">
                  {selectedSku === product.sku ? 'Selected' : 'Choose'}
                </span>
              </label>
            ))}
          </fieldset>
        )}
      </section>

      {selectedProduct && (
        <section className="checkout-section" aria-labelledby="checkout-title">
          <div className="checkout-copy">
            <p className="eyebrow">A simple checkout</p>
            <h2 id="checkout-title">Your selection, your way.</h2>
            <p>
              The order service confirms the final price and availability while
              your order is processed.
            </p>
            {session.mode === 'local' && (
              <p className="demo-note">
                Local demo: payment authorization is simulated; no payment
                method is collected.
              </p>
            )}
          </div>

          <div className="checkout-panel">
            {isCheckingSession ? (
              <p className="account-status" role="status">
                Checking your account...
              </p>
            ) : isOidcSignInRequired ? (
              <div className="checkout-auth">
                <h3>Sign in to place your order</h3>
                <p>Your account is used to secure and retrieve your order.</p>
                <button
                  className="button button--primary button--full"
                  type="button"
                  onClick={() => void handleSignIn()}
                >
                  Sign in to continue
                </button>
              </div>
            ) : isVerifiedEmailRequired ? (
              <div className="inline-message inline-message--error" role="alert">
                A verified email address is required to place an order. Update
                your email verification with your identity provider, then sign
                in again.
              </div>
            ) : (
              <form className="checkout-form" onSubmit={(event) => void handleSubmit(event)}>
                <div className="checkout-form__selected">
                  <span>Selected item</span>
                  <strong>{selectedProduct.sku}</strong>
                  <span>
                    {formatCurrency(
                      selectedProduct.unitPrice,
                      selectedProduct.currency,
                    )}{' '}
                    each
                  </span>
                </div>

                {session.mode === 'local' && (
                  <label className="form-field" htmlFor="customer-email">
                    <span>Email address</span>
                    <input
                      autoComplete="email"
                      disabled={inputsLocked}
                      id="customer-email"
                      maxLength={254}
                      name="customerEmail"
                      onChange={(event) => setEmail(event.currentTarget.value)}
                      required
                      type="email"
                      value={email}
                    />
                    <small>Used to associate this order in the local demo.</small>
                  </label>
                )}

                <label className="form-field" htmlFor="order-quantity">
                  <span>Quantity</span>
                  <input
                    disabled={inputsLocked}
                    id="order-quantity"
                    max={10000}
                    min={1}
                    name="quantity"
                    onChange={(event) => {
                      setQuantity(event.currentTarget.value)
                      setActionError(null)
                    }}
                    required
                    type="number"
                    value={quantity}
                  />
                </label>

                <div className="checkout-total">
                  <span>Estimated total</span>
                  <strong>{total ?? 'Enter a valid quantity'}</strong>
                </div>
                <p className="checkout-disclaimer">
                  The final amount is calculated by the server from its product
                  catalog.
                </p>
                {actionError && (
                  <p className="inline-message inline-message--error" role="alert">
                    {actionError}
                    {pendingSubmission && (
                      <span>
                        {' '}
                        Retry without changing the order details so the same
                        idempotency key can prevent a duplicate order.
                      </span>
                    )}
                  </p>
                )}
                <button
                  className="button button--primary button--full"
                  disabled={
                    isSubmitting ||
                    !isQuantityValid ||
                    (session.mode === 'local' && email.trim().length === 0)
                  }
                  type="submit"
                >
                  {isSubmitting
                    ? 'Submitting order...'
                    : pendingSubmission
                      ? 'Retry order'
                      : total
                        ? `Place order - ${total}`
                        : 'Place order'}
                </button>
              </form>
            )}
            {actionError && (isOidcSignInRequired || isVerifiedEmailRequired) && (
              <p className="inline-message inline-message--error" role="alert">
                {actionError}
              </p>
            )}
          </div>
        </section>
      )}
    </>
  )
}