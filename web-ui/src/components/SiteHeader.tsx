import { useState } from 'react'
import { Link } from 'react-router-dom'
import { useSession } from '../auth/session'

export function SiteHeader() {
  const session = useSession()
  const [actionError, setActionError] = useState<string | null>(null)
  const [isWorking, setIsWorking] = useState(false)

  async function handleSessionAction() {
    setActionError(null)
    setIsWorking(true)
    try {
      if (session.isAuthenticated) {
        await session.logout()
      } else {
        await session.login()
      }
    } catch {
      setActionError('We could not complete the account action. Please retry.')
    } finally {
      setIsWorking(false)
    }
  }

  return (
    <header className="site-header">
      <div className="site-header__inner">
        <Link className="brand" to="/" aria-label="eKart home">
          eKart<span>.</span>
        </Link>
        <nav className="site-nav" aria-label="Main navigation">
          <a href="/#collection">The collection</a>
        </nav>
        <div className="site-header__account">
          {session.mode === 'local' ? (
            <span className="environment-badge">Local demo</span>
          ) : session.isLoading ? (
            <span className="account-status">Checking account</span>
          ) : (
            <button
              className="text-button"
              type="button"
              onClick={() => void handleSessionAction()}
              disabled={isWorking}
            >
              {isWorking
                ? 'Please wait'
                : session.isAuthenticated
                  ? 'Sign out'
                  : 'Sign in'}
            </button>
          )}
        </div>
      </div>
      {(actionError || (session.mode === 'oidc' && session.error)) && (
        <p className="site-header__error" role="alert">
          {actionError ??
            'We could not verify your account. Try signing in again.'}
        </p>
      )}
    </header>
  )
}