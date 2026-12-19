export function formatCurrency(amount: number, currency: string): string {
  if (!Number.isFinite(amount) || !/^[A-Z]{3}$/.test(currency)) {
    throw new RangeError('A valid amount and ISO currency code are required.')
  }

  try {
    return new Intl.NumberFormat(undefined, {
      style: 'currency',
      currency,
    }).format(amount)
  } catch (error) {
    if (!(error instanceof RangeError)) {
      throw error
    }
    return `${currency} ${amount.toFixed(2)}`
  }
}