export function validDeletionSecret(secret) {
  return typeof secret === 'string' && /^[0-9a-f]{64}$/.test(secret)
}

export async function hashDeletionSecret(secret) {
  const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(secret))
  return Array.from(new Uint8Array(digest), byte => byte.toString(16).padStart(2, '0')).join('')
}
