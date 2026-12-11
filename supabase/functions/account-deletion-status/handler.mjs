import { validDeletionSecret } from '../_shared/deletion-secret.mjs'
import { deletionCapability } from '../_shared/deletion-capability.mjs'

export function classifyAdminAccountStatus(ownerId, { data, error }) {
  if (!error && data?.user?.id === ownerId) return 'exists'
  if (error?.status === 404 && error.code === 'user_not_found') return 'deleted'
  return 'unknown'
}

export function createDeletionRecoveryHandler({
  lookupReceipt, getAccountStatus, hashSecret, canReadReceipts,
  authenticateDevice, registerDevice, lookupDevice, revokeDevice,
}) {
  const reply = (status, code) => new Response(JSON.stringify({ code }), {
    status,
    headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' },
  })

  return async request => {
    if (request.method === 'GET') {
      try { return deletionCapability(await canReadReceipts()) } catch { return deletionCapability(false) }
    }
    if (request.method !== 'POST') return reply(405, 'method_not_allowed')
    let body
    try { body = await request.json() } catch { return reply(400, 'invalid_request') }
    if (!validDeletionSecret(body?.secret) ||
        typeof body.owner_id !== 'string' ||
        !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(body.owner_id)) return reply(400, 'invalid_request')
    const operation = body.operation ?? 'receipt_status'
    if (!['receipt_status', 'device_status', 'device_register', 'device_revoke'].includes(operation)) {
      return reply(400, 'invalid_request')
    }
    try {
      if (operation === 'device_register') {
        const authorization = request.headers.get('Authorization')
        if (!authorization?.startsWith('Bearer ')) return reply(401, 'sign_in_required')
        const user = await authenticateDevice(authorization.slice(7))
        if (user?.id !== body.owner_id) return reply(401, 'sign_in_required')
        const registered = await registerDevice(await hashSecret(body.secret), user.id)
        return registered ? reply(200, 'device_registered') : reply(503, 'unavailable')
      }

      const hash = await hashSecret(body.secret)
      if (operation === 'device_revoke') {
        const revoked = await revokeDevice(hash, body.owner_id)
        return revoked ? reply(200, 'device_revoked') : reply(503, 'unavailable')
      }
      const receipt = operation === 'device_status' ? await lookupDevice(hash) : await lookupReceipt(hash)
      if (!receipt || receipt.expired || receipt.ownerId !== body.owner_id) return reply(200, 'unknown')
      const status = await getAccountStatus(receipt.ownerId)
      if (status === 'deleted') return reply(200, 'deleted')
      if (status === 'exists') return reply(200, 'not_deleted')
      return reply(200, 'unknown')
    } catch {
      return reply(200, 'unknown')
    }
  }
}
