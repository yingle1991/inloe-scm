/**
 * INLOE 业务任务状态机
 * 与《V2.0 技术架构与实施设计》4.4 节一一对应：九态、封闭、终态不可迁出。
 */
export const S = Object.freeze({
  CREATED: 'CREATED',
  AUTHORIZED: 'AUTHORIZED',
  QUEUED: 'QUEUED',
  RUNNING: 'RUNNING',
  WAITING_APPROVAL: 'WAITING_APPROVAL',
  COMPLETED: 'COMPLETED',
  FAILED: 'FAILED',
  CANCELLED: 'CANCELLED',
  TIMEOUT: 'TIMEOUT',
});

const TRANSITIONS = Object.freeze({
  CREATED: ['AUTHORIZED', 'CANCELLED'],
  AUTHORIZED: ['QUEUED', 'FAILED', 'CANCELLED'],
  QUEUED: ['RUNNING', 'CANCELLED', 'TIMEOUT'],
  RUNNING: ['WAITING_APPROVAL', 'COMPLETED', 'FAILED', 'TIMEOUT', 'CANCELLED'],
  WAITING_APPROVAL: ['RUNNING', 'CANCELLED', 'TIMEOUT', 'FAILED'],
  COMPLETED: [],
  FAILED: [],
  CANCELLED: [],
  TIMEOUT: [],
});

export const TERMINAL = Object.freeze([S.COMPLETED, S.FAILED, S.CANCELLED, S.TIMEOUT]);

export function isState(v) {
  return Object.prototype.hasOwnProperty.call(TRANSITIONS, v);
}

export function canTransition(from, to) {
  if (!isState(from) || !isState(to)) return false;
  return TRANSITIONS[from].includes(to);
}

export function assertTransition(from, to) {
  if (!canTransition(from, to)) {
    const err = new Error(`状态冲突：非法迁移 ${from} -> ${to}`);
    err.code = 'GW_STATE_CONFLICT';
    err.status = 409;
    throw err;
  }
}

export function isTerminal(state) {
  return TERMINAL.includes(state);
}

export function allowedNext(from) {
  return [...(TRANSITIONS[from] || [])];
}