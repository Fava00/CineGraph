import { createClient } from "npm:@supabase/supabase-js@2"
import { hashDeletionSecret } from "../_shared/deletion-secret.mjs"
import { classifyAdminAccountStatus, createDeletionRecoveryHandler } from "./handler.mjs"

const url = Deno.env.get("SUPABASE_URL")!
const options = { auth: { persistSession: false, autoRefreshToken: false, detectSessionInUrl: false } }
const admin = createClient(url, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!, options)
const authClient = createClient(url, Deno.env.get("SUPABASE_ANON_KEY")!, options)

async function lookupCredential(table: string, hash: string) {
  const { data, error } = await admin.from(table).select("owner_id,expires_at")
    .eq("secret_hash", hash).maybeSingle()
  if (error || !data) return null
  return { ownerId: data.owner_id, expired: !(Date.parse(data.expires_at) > Date.now()) }
}

Deno.serve(createDeletionRecoveryHandler({
  hashSecret: hashDeletionSecret,
  canReadReceipts: async () => {
    const { error } = await admin.from("account_deletion_receipts").select("secret_hash").limit(0)
    return !error
  },
  lookupReceipt: (hash: string) => lookupCredential("account_deletion_receipts", hash),
  lookupDevice: (hash: string) => lookupCredential("account_deletion_devices", hash),
  authenticateDevice: async (token: string) => {
    const { data, error } = await authClient.auth.getUser(token)
    return error ? null : data.user
  },
  registerDevice: async (hash: string, ownerId: string) => {
    const { data, error } = await admin.rpc("register_account_deletion_device", { p_hash: hash, p_owner: ownerId })
    return !error && data === true
  },
  revokeDevice: async (hash: string, ownerId: string) => {
    const { error } = await admin.from("account_deletion_devices").delete()
      .eq("secret_hash", hash).eq("owner_id", ownerId)
    return !error
  },
  getAccountStatus: async (ownerId: string) =>
    classifyAdminAccountStatus(ownerId, await admin.auth.admin.getUserById(ownerId)),
}))
