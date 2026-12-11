import { createClient } from "npm:@supabase/supabase-js@2"
import { createMovieCatalogHandler } from "./handler.mjs"

const admin = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!, {
  auth: { persistSession: false, autoRefreshToken: false, detectSessionInUrl: false },
})

Deno.serve(createMovieCatalogHandler({
  workerSecret: Deno.env.get("CINEGRAPH_CATALOG_WORKER_SECRET"),
  tmdbToken: Deno.env.get("CINEGRAPH_TMDB_READ_TOKEN"),
  tmdbApiKey: Deno.env.get("CINEGRAPH_TMDB_API_KEY"),
  claimBatch: async () => {
    const { data, error } = await admin.rpc("claim_movie_catalog_batch")
    if (error) throw error
    return data
  },
  claimScheduledBatch: async (dispatchToken: string) => {
    const { data, error } = await admin.rpc("claim_scheduled_movie_catalog_batch", { p_dispatch_token: dispatchToken })
    if (error) throw error
    return data
  },
  finishBatch: async (leaseId: string, results: object[], cooldown: number) => {
    const { data, error } = await admin.rpc("finish_movie_catalog_batch", {
      p_lease_id: leaseId, p_results: results, p_cooldown_seconds: cooldown,
    })
    if (error) throw error
    return data === true
  },
}))
