import { createClient } from "npm:@supabase/supabase-js@2"
import { createDeleteAccountHandler } from "./handler.mjs"
import { hashDeletionSecret } from "../_shared/deletion-secret.mjs"

const url = Deno.env.get("SUPABASE_URL")!
const anonKey = Deno.env.get("SUPABASE_ANON_KEY")!
const serviceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!
const options = { auth: { persistSession: false, autoRefreshToken: false, detectSessionInUrl: false } }
const admin = createClient(url, serviceKey, options)

const handler = createDeleteAccountHandler({
  authenticate: async (token: string) => {
    const client = createClient(url, anonKey, options)
    const { data, error } = await client.auth.getUser(token)
    return error ? null : data.user
  },
  verifyPassword: async (email: string, password: string) => {
    const client = createClient(url, anonKey, options)
    const { data, error } = await client.auth.signInWithPassword({ email, password })
    if (error?.status === 429) return { status: "rate_limited" }
    if (error?.code === "invalid_credentials") return { status: "invalid" }
    if (error || !data.user) return { status: "unavailable" }
    return { status: "ok", userId: data.user.id }
  },
  registerReceipt: async (secret: string, userId: string) => {
    const { data, error } = await admin.rpc("register_account_deletion_receipt", {
      p_hash: await hashDeletionSecret(secret),
      p_owner: userId,
    })
    return !error && data === true
  },
  deleteUser: async (userId: string) => {
    const { error } = await admin.auth.admin.deleteUser(userId, false)
    return !error
  },
})

Deno.serve(handler)
