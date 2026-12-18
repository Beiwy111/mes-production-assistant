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
      if (!pending) {
        const requestId = globalThis.crypto?.randomUUID?.() || `${Date.now()}-${Math.random().toString(36).slice(2)}`
        pending = { signature, requestId, fields: { ...fields } }
        pendingByDispatch.set(fields.dispatchId, pending)
        persist()
      }
      return { ...pending.fields, requestId: pending.requestId }
    },
    // Correction is an explicit action: the server still enforces this request identity.
    correct(fields) {
      const pending = pendingByDispatch.get(fields.dispatchId)
      if (!pending) throw new Error('没有待确认的报工')
      pending.originalFields ||= { ...pending.fields }
      pending.fields = { ...fields }
      persist()
      return { ...pending.fields, requestId: pending.requestId }
    },
    restoreOriginal(dispatchId) {
      const pending = pendingByDispatch.get(dispatchId)
      if (pending?.originalFields) {
        pending.fields = { ...pending.originalFields }
        persist()
      }
      return pending ? { ...pending.fields } : null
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
