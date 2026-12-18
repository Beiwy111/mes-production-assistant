import request from '@/utils/request'

const base = '/mes/manager/dispatch-exceptions'
const path = (no, action) => base + '/' + encodeURIComponent(no) + '/' + action

export const getDispatchExceptions = () => request.post(base + '/list', {}, { silent: true })
export const getDispatchException = no => request.post(path(no, 'detail'), {}, { silent: true })
export const remindDispatchException = (no, body) => request.post(path(no, 'remind'), body, { silent: true })
export const adjustDispatchException = (no, body) => request.post(path(no, 'adjust'), body, { silent: true })
