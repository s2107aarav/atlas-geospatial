import { API_BASE, apiClient as axios } from './http';

export { API_BASE };

export async function fetchPack(invId) {
  const r = await axios.get(
    `${API_BASE}/investigations/${encodeURIComponent(invId)}/pack`,
  );
  return r.data;
}

export async function fetchAchMatrix(invId) {
  const r = await axios.get(
    `${API_BASE}/investigations/${encodeURIComponent(invId)}/ach/matrix`,
  );
  return r.data;
}

export async function rateAch(hypothesisId, { evidenceId, rating, rationale, analyst }) {
  const r = await axios.post(
    `${API_BASE}/hypotheses/${encodeURIComponent(hypothesisId)}/ach`,
    { evidenceId, rating, rationale, analyst },
  );
  return r.data;
}

export async function promoteEvidence(evidenceId, { reviewer, justification }) {
  const r = await axios.post(
    `${API_BASE}/evidence/${encodeURIComponent(evidenceId)}/promote`,
    { reviewer, justification },
  );
  return r.data;
}

export async function createRedTeam(invId, { statement, analyst }) {
  const r = await axios.post(
    `${API_BASE}/investigations/${encodeURIComponent(invId)}/hypotheses`,
    { statement, origin: 'AUTO_RED_TEAM', analyst },
  );
  return r.data;
}

export async function fetchNbo(invId) {
  const r = await axios.get(
    `${API_BASE}/investigations/${encodeURIComponent(invId)}/next-best-observation`,
  );
  return r.data;
}

export async function searchStac({ bbox, datetimeFrom, datetimeTo, cloudMax, limit }) {
  const r = await axios.post(
    `${API_BASE}/stac/search`,
    { bbox, datetimeFrom, datetimeTo, cloudMax, limit },
  );
  return r.data;
}

export async function acquireStac({ investigationId, feature, collection, itemId }) {
  const r = await axios.post(
    `${API_BASE}/stac/acquire`,
    { investigationId, feature, collection, itemId },
  );
  return r.data;
}

export async function listScenes(invId) {
  const r = await axios.get(
    `${API_BASE}/stac/scenes`,
    { params: invId ? { investigationId: invId } : {} },
  );
  return r.data;
}
