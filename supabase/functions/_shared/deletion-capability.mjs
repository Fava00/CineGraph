export function deletionCapability(available) {
  return new Response(JSON.stringify({ code: available ? 'deletion_recovery_v1' : 'unavailable' }), {
    status: available ? 200 : 503,
    headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' },
  })
}
