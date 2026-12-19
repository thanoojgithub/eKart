import { BrowserRouter, Link, Route, Routes } from 'react-router-dom'
import { AuthBoundary } from './auth/AuthBoundary'
import { SiteHeader } from './components/SiteHeader'
import { OrderStatusPage } from './pages/OrderStatusPage'
import { StorePage } from './pages/StorePage'
import './App.css'

function NotFoundPage() {
  return (
    <section className="message-page">
      <p className="eyebrow">Page not found</p>
      <h1>We could not find that page.</h1>
      <Link className="button button--primary" to="/">
        Back to the collection
      </Link>
    </section>
  )
}

function App() {
  return (
    <AuthBoundary>
      <BrowserRouter>
        <div className="site-shell">
          <a className="skip-link" href="#main-content">
            Skip to content
          </a>
          <SiteHeader />
          <main id="main-content">
            <Routes>
              <Route path="/" element={<StorePage />} />
              <Route path="/orders/:orderId" element={<OrderStatusPage />} />
              <Route path="*" element={<NotFoundPage />} />
            </Routes>
          </main>
          <footer className="site-footer">
            <Link className="brand brand--footer" to="/">
              eKart<span>.</span>
            </Link>
            <p>Order updates, made clear.</p>
          </footer>
        </div>
      </BrowserRouter>
    </AuthBoundary>
  )
}

export default App
