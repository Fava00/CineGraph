import { timingSafeEqual } from "node:crypto"

const parallelRequests = 4
const waveIntervalMs = 1000
const maxCooldownSeconds = 604800
const validSecret = (value) => typeof value === "string" && /^[0-9a-f]{64}$/.test(value)
const validDispatch = (value) => typeof value === "string" && /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/.test(value)

function cooldownSeconds(value, now) {
  const parsed = value?.trim()
  const seconds = /^\d+$/.test(parsed ?? "")
    ? Number(parsed)
    : Math.ceil((Date.parse(parsed ?? "") - now) / 1000)
  return seconds > 0 ? Math.min(seconds, maxCooldownSeconds) : 60
}

function movieDate(value) {
  if (typeof value !== "string" || !/^\d{4}-\d{2}-\d{2}$/.test(value) || value.startsWith("0000")) return null
  const date = new Date(value)
  return Number.isNaN(date.getTime()) || date.toISOString().slice(0, 10) !== value ? null : value
}

async function fetchMovie(tmdbId, tmdbToken, tmdbApiKey, fetcher, now) {
  try {
    const url = new URL(`https://api.themoviedb.org/3/movie/${tmdbId}`)
    const headers = { Accept: "application/json" }
    if (tmdbToken) headers.Authorization = `Bearer ${tmdbToken}`
    else url.searchParams.set("api_key", tmdbApiKey)
    const response = await fetcher(url.href, {
      headers,
      signal: AbortSignal.timeout(6000),
    })
    if (response.status === 429) return { cooldown: cooldownSeconds(response.headers.get("Retry-After"), now()) }
    if (response.status === 401 || response.status === 403) return { cooldown: 3600, configurationError: true }
    if (response.status === 404) return { tmdb_id: tmdbId, status: "not_found" }
    if (!response.ok) return { tmdb_id: tmdbId, status: "retry" }
    const movie = await response.json()
    const title = typeof movie.title === "string" ? movie.title.trim() : ""
    if (movie.id !== tmdbId || !title || title.length > 1000) return { tmdb_id: tmdbId, status: "retry" }
    return {
      tmdb_id: tmdbId,
      status: "success",
      title,
      release_date: movieDate(movie.release_date),
      poster_path: typeof movie.poster_path === "string" && /^\/[a-zA-Z0-9._-]{1,250}$/.test(movie.poster_path)
        ? movie.poster_path : null,
      runtime_minutes: Number.isInteger(movie.runtime) && movie.runtime > 0 && movie.runtime <= 2147483647
        ? movie.runtime : null,
    }
  } catch {
    return { tmdb_id: tmdbId, status: "retry" }
  }
}

export function createMovieCatalogHandler({
  workerSecret, tmdbToken, tmdbApiKey, claimBatch, claimScheduledBatch, finishBatch, fetcher = fetch, now = Date.now,
  sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms)),
}) {
  const encoder = new TextEncoder()
  return async (request) => {
    if (request.method !== "POST") return new Response(null, { status: 405 })
    const secret = request.headers.get("x-cinegraph-catalog-secret")
    const manual = validSecret(workerSecret) && validSecret(secret)
      && timingSafeEqual(encoder.encode(secret), encoder.encode(workerSecret))
    const dispatch = request.headers.get("x-cinegraph-catalog-dispatch")
    if (!manual && !validDispatch(dispatch)) return new Response(null, { status: 401 })
    if (!tmdbToken && !tmdbApiKey) return Response.json({ error: "TMDB credential is unavailable" }, { status: 503 })
    try {
      const batch = manual ? await claimBatch() : await claimScheduledBatch(dispatch)
      if (!batch) return manual ? Response.json({ processed: 0 }) : new Response(null, { status: 204 })
      const results = []
      let cooldown = 0
      let configurationError = false
      for (let index = 0; index < batch.tmdb_ids.length; index += parallelRequests) {
        const startedAt = now()
        const wave = await Promise.all(batch.tmdb_ids.slice(index, index + parallelRequests)
          .map((id) => fetchMovie(id, tmdbToken, tmdbApiKey, fetcher, now)))
        for (const result of wave) {
          if (result.cooldown) {
            cooldown = Math.max(cooldown, result.cooldown)
            configurationError ||= result.configurationError === true
          } else {
            results.push(result)
          }
        }
        if (cooldown > 0) break
        const remaining = waveIntervalMs - (now() - startedAt)
        if (index + parallelRequests < batch.tmdb_ids.length && remaining > 0) await sleep(remaining)
      }
      if (!await finishBatch(batch.lease_id, results, cooldown)) {
        return Response.json({ error: "Catalog batch lease expired" }, { status: 409 })
      }
      if (!manual) return new Response(null, { status: configurationError ? 503 : 204 })
      return Response.json({
        processed: results.length,
        refreshed: results.filter((result) => result.status === "success").length,
        retrying: results.filter((result) => result.status === "retry").length,
        notFound: results.filter((result) => result.status === "not_found").length,
        cooldownSeconds: cooldown,
        configurationError,
      }, { status: configurationError ? 503 : 200 })
    } catch {
      return Response.json({ error: "Catalog refresh unavailable" }, { status: 503 })
    }
  }
}
