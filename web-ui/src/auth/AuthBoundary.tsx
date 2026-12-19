import { useMemo, type PropsWithChildren } from 'react'
import { AuthProvider, useAuth } from 'react-oidc-context'
import { SessionContext, type Session } from './session'

const RETURN_PATH_KEY = 'ekart.oidc.return-path'

const localSession: Session = {
  mode: 'local',
  isLoading: false,
  isAuthenticated: false,
  emailVerified: false,
  login: async () => {},
  logout: async () => {},
}

function ConfigurationMessage({ children }: PropsWithChildren) {
  return (
    <main className="auth-configuration" role="alert">
      <p className="eyebrow">eKart account setup</p>
      <h1>Sign-in is not configured.</h1>
      <p>{children}</p>
    </main>
  )
}

function restoreReturnPath() {
  const savedPath = window.sessionStorage.getItem(RETURN_PATH_KEY)
  window.sessionStorage.removeItem(RETURN_PATH_KEY)

  let destination = '/'
  if (savedPath?.startsWith('/') && !savedPath.startsWith('//')) {
    const candidate = new URL(savedPath, window.location.origin)
    if (candidate.origin === window.location.origin) {
      destination = `${candidate.pathname}${candidate.search}${candidate.hash}`
    }
  }

  window.history.replaceState({}, document.title, destination)
  window.dispatchEvent(new PopStateEvent('popstate'))
}

function OidcSession({ children }: PropsWithChildren) {
  const auth = useAuth()
  const session = useMemo<Session>(
    () => ({
      mode: 'oidc',
      isLoading: auth.isLoading,
      isAuthenticated: auth.isAuthenticated,
      subject:
        typeof auth.user?.profile.sub === 'string'
          ? auth.user.profile.sub
          : undefined,
      email:
        typeof auth.user?.profile.email === 'string'
          ? auth.user.profile.email
          : undefined,
      emailVerified: auth.user?.profile.email_verified === true,
      accessToken: auth.user?.access_token,
      error: auth.error?.message,
      login: async () => {
        const returnPath =
          window.location.pathname +
          window.location.search +
          window.location.hash
        window.sessionStorage.setItem(RETURN_PATH_KEY, returnPath)
        await auth.signinRedirect()
      },
      logout: async () => {
        await auth.signoutRedirect()
      },
    }),
    [auth],
  )

  return (
    <SessionContext.Provider value={session}>
      {children}
    </SessionContext.Provider>
  )
}

export function AuthBoundary({ children }: PropsWithChildren) {
  const mode =
    import.meta.env.VITE_AUTH_MODE ??
    (import.meta.env.DEV ? 'local' : undefined)

  if (mode === 'local') {
    return (
      <SessionContext.Provider value={localSession}>
        {children}
      </SessionContext.Provider>
    )
  }

  if (mode !== 'oidc') {
    return (
      <ConfigurationMessage>
        Set <code>VITE_AUTH_MODE=oidc</code> and configure the public OIDC
        authority and client ID for a production build. Local authentication is
        available only when explicitly selected for development.
      </ConfigurationMessage>
    )
  }

  const authority = import.meta.env.VITE_OIDC_AUTHORITY
  const clientId = import.meta.env.VITE_OIDC_CLIENT_ID
  if (!authority || !clientId) {
    return (
      <ConfigurationMessage>
        Set <code>VITE_OIDC_AUTHORITY</code> and{' '}
        <code>VITE_OIDC_CLIENT_ID</code> before building with OIDC mode.
      </ConfigurationMessage>
    )
  }

  return (
    <AuthProvider
      authority={authority}
      client_id={clientId}
      redirect_uri={window.location.origin}
      post_logout_redirect_uri={window.location.origin}
      scope="openid profile email orders:read orders:write"
      onSigninCallback={restoreReturnPath}
    >
      <OidcSession>{children}</OidcSession>
    </AuthProvider>
  )
}