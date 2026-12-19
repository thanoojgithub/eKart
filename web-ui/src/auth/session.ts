import { createContext, useContext } from 'react'

export type Session = {
  mode: 'local' | 'oidc'
  isLoading: boolean
  isAuthenticated: boolean
  subject?: string
  email?: string
  emailVerified: boolean
  accessToken?: string
  error?: string
  login: () => Promise<void>
  logout: () => Promise<void>
}

export const SessionContext = createContext<Session | null>(null)

export function useSession(): Session {
  const session = useContext(SessionContext)
  if (!session) {
    throw new Error('useSession must be used inside AuthBoundary')
  }
  return session
}
