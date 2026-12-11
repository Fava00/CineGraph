import { validDeletionSecret } from '../_shared/deletion-secret.mjs'
import { deletionCapability } from '../_shared/deletion-capability.mjs'

export function createDeleteAccountHandler({ authenticate, verifyPassword, registerReceipt, deleteUser }) {
  const reply = (status, code) => new Response(JSON.stringify({ code }), {
    status,
    headers: { "Content-Type": "application/json", "Cache-Control": "no-store" },
  })

  return async (request) => {
    if (request.method === "GET") return deletionCapability(true)
    if (request.method !== "POST") return reply(405, "method_not_allowed")
    const authorization = request.headers.get("Authorization")
    if (!authorization?.startsWith("Bearer ")) return reply(401, "sign_in_required")

    let body
    try {
      body = await request.json()
    } catch {
      return reply(400, "invalid_request")
    }
    if (!body || typeof body.password !== "string" || body.password.length === 0 || body.password.length > 1024 ||
        !validDeletionSecret(body.secret)) {
      return reply(400, "invalid_request")
    }

    try {
      const user = await authenticate(authorization.slice(7))
      if (!user?.id || !user.email) return reply(401, "sign_in_required")
      const result = await verifyPassword(user.email, body.password)
      if (result.status === "invalid") return reply(403, "invalid_password")
      if (result.status === "rate_limited") return reply(429, "rate_limited")
      if (result.status !== "ok" || result.userId !== user.id) return reply(503, "verification_unavailable")
      if (!(await registerReceipt(body.secret, user.id))) return reply(503, "receipt_unavailable")
      if (!(await deleteUser(user.id))) return reply(503, "deletion_unavailable")
      return reply(200, "deleted")
    } catch {
      return reply(503, "service_unavailable")
    }
  }
}
