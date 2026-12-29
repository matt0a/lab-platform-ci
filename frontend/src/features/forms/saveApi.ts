import {
  abandonOperation,
  acknowledgeOperation,
  getOperation,
  getResult,
  getSample,
  heartbeatOperation,
  issueOperation,
  listLaterSaves,
  listOperations,
  listRecentlyAbandoned,
  postResult,
  postSample,
  type EnterResultRequest,
  type OperationResource,
  type RegisterSampleRequest,
  type Result,
  type Sample,
} from '@/api/entry'
import {
  getQcCorrectiveAction,
  getQcRun,
  postCorrectiveAction,
  postQcRun,
  type CorrectiveActionBody,
  type CreateQcRunRequest,
  type QcCorrectiveAction,
  type QcRun,
} from '@/api/qc'

import type { CheckedSaveFlowApi } from './saveFlow'

/**
 * The record behind a resource link, if it is of `kind`; null otherwise. Used
 * for "Saved earlier" (`fetchResource`) and for the check's list (`fetchRecord`,
 * Amendment 8), through the record GETs and their own access checks.
 */
function recordOf<T>(kind: OperationResource['kind'], read: (id: string) => Promise<T>) {
  return async (resource: OperationResource): Promise<T | null> =>
    resource.kind === kind ? read(resource.id) : null
}

/**
 * The API calls a SaveFlow needs, for each kind of record in one department,
 * with the check's calls (Amendment 8): the later saves of an anchor, the
 * recently cancelled saves of this kind, and a listed save's record.
 */
export const saveApi = {
  sample(department: string): CheckedSaveFlowApi<RegisterSampleRequest, Sample> {
    return {
      issue: () => issueOperation('sample', department),
      create: postSample,
      list: () => listOperations(department),
      get: getOperation,
      abandon: abandonOperation,
      ack: acknowledgeOperation,
      heartbeat: heartbeatOperation,
      fetchResource: async (operation) =>
        operation.resource ? recordOf('sample', getSample)(operation.resource) : null,
      laterSaves: listLaterSaves,
      recentlyAbandoned: () => listRecentlyAbandoned(department, 'sample'),
      fetchRecord: recordOf('sample', getSample),
    }
  },
  result(department: string): CheckedSaveFlowApi<EnterResultRequest, Result> {
    return {
      issue: () => issueOperation('result', department),
      create: postResult,
      list: () => listOperations(department),
      get: getOperation,
      abandon: abandonOperation,
      ack: acknowledgeOperation,
      heartbeat: heartbeatOperation,
      fetchResource: async (operation) =>
        operation.resource ? recordOf('result', getResult)(operation.resource) : null,
      laterSaves: listLaterSaves,
      recentlyAbandoned: () => listRecentlyAbandoned(department, 'result'),
      fetchRecord: recordOf('result', getResult),
    }
  },
  /** A QC run with all its control readings (S2.6a, S2.9b); a recovered run is read as it is now. */
  qcRun(department: string): CheckedSaveFlowApi<CreateQcRunRequest, QcRun> {
    return {
      issue: () => issueOperation('qc_run', department),
      create: postQcRun,
      list: () => listOperations(department),
      get: getOperation,
      abandon: abandonOperation,
      ack: acknowledgeOperation,
      heartbeat: heartbeatOperation,
      fetchResource: async (operation) =>
        operation.resource ? recordOf('qc_run', getQcRun)(operation.resource) : null,
      laterSaves: listLaterSaves,
      recentlyAbandoned: () => listRecentlyAbandoned(department, 'qc_run'),
      fetchRecord: recordOf('qc_run', getQcRun),
    }
  },
  /** A corrective action on a rejected run with an open review (S2.6b, S2.9b). */
  qcCorrectiveAction(
    department: string,
  ): CheckedSaveFlowApi<CorrectiveActionBody, QcCorrectiveAction> {
    return {
      issue: () => issueOperation('qc_corrective_action', department),
      create: postCorrectiveAction,
      list: () => listOperations(department),
      get: getOperation,
      abandon: abandonOperation,
      ack: acknowledgeOperation,
      heartbeat: heartbeatOperation,
      fetchResource: async (operation) =>
        operation.resource
          ? recordOf('qc_corrective_action', getQcCorrectiveAction)(operation.resource)
          : null,
      laterSaves: listLaterSaves,
      recentlyAbandoned: () => listRecentlyAbandoned(department, 'qc_corrective_action'),
      fetchRecord: recordOf('qc_corrective_action', getQcCorrectiveAction),
    }
  },
}
