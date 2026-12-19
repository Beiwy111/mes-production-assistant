import { ref, computed, watch } from 'vue'

// Apply filters and sorting before slicing. Totals and exports still use all matches.
export function usePagedRows(rows, filters = [], size = 20) {
  const { pageNum, pageSize, pageData, handleSearch } = useRuoyiTable(rows, { pageSize: size })
  watch([...filters, pageSize], handleSearch)
  watch(() => rows.value.length, count => {
    pageNum.value = Math.min(pageNum.value, Math.max(1, Math.ceil(count / pageSize.value)))
  })
  return { pageNum, pageSize, pageData }
}

export function useRuoyiTable(sourceList, options = {}) {
  const { pageSize: defaultPageSize = 10, filterFn } = options
  const query = ref({})
  const pageNum = ref(1)
  const pageSize = ref(defaultPageSize)
  const selectedRows = ref([])
  const selectedRow = ref(null)

  const filtered = computed(() => {
    let list = sourceList.value || []
    if (filterFn) list = filterFn(list, query.value)
    return list
  })

  const pageData = computed(() => {
    const start = (pageNum.value - 1) * pageSize.value
    return filtered.value.slice(start, start + pageSize.value)
  })

  function handleSearch() {
    pageNum.value = 1
  }

  function handleReset(resetQuery) {
    Object.assign(query.value, resetQuery)
    pageNum.value = 1
  }

  function handleSelectionChange(rows) {
    selectedRows.value = rows
    selectedRow.value = rows.length === 1 ? rows[0] : rows[0] || null
  }

  return {
    query,
    pageNum,
    pageSize,
    selectedRows,
    selectedRow,
    filtered,
    pageData,
    handleSearch,
    handleReset,
    handleSelectionChange
  }
}
