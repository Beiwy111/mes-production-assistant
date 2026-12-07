/** Keep a retry identity until the same business submission receives a success. */
export function createWorkReportRetry(account = '', storage) {
  const key = account ? 'mes:operator:pending-reports:' + encodeURIComponent(account) : ''
  let pendingByDispatch = new Map()
  if (key) {
    try {
      storage ??= globalThis.sessionStorage
      const entries = JSON.parse(storage?.getItem(key) || '[]')
      pendingByDispatch = new Map(entries.filter(([id,item]) => item?.fields?.dispatchId===id && item.requestId && item.signature))
    } catch { /* Browser storage is optional. */ }
  }
  function persist() {
    if (!key) return
    try {
      if (pendingByDispatch.size) storage?.setItem(key, JSON.stringify([...pendingByDispatch]))
      else storage?.removeItem(key)
    } catch { /* In-memory retry still works when browser storage is full. */ }
  }
  return {
    prepare(fields) {
      const signature = JSON.stringify([fields.dispatchId, fields.reportQty, fields.startTime, fields.endTime, fields.remark || ''])
      let pending = pendingByDispatch.get(fields.dispatchId)
      if (!pending || pending.signature !== signature) {
        const requestId = globalThis.crypto?.randomUUID?.() || `${Date.now()}-${Math.random().toString(36).slice(2)}`
        pending = { signature, requestId, fields: { ...fields } }
        pendingByDispatch.set(fields.dispatchId, pending)
        persist()
      }
      return { ...fields, requestId: pending.requestId }
    },
    hasPendingFor(dispatchId) {
      return pendingByDispatch.has(dispatchId)
    },
    restore(dispatchId) {
      const pending = pendingByDispatch.get(dispatchId)
      return pending ? { ...pending.fields } : null
    },
    complete(requestId) {
      for (const [dispatchId, pending] of pendingByDispatch) {
        if (pending.requestId === requestId) {
          pendingByDispatch.delete(dispatchId)
          persist()
        }
      }
    }
  }
}
