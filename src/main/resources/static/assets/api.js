const SESSION_KEY = 'nks.console.apiKey';
const LOCAL_KEY = 'nks.console.apiKey.remembered';

let currentKey = '';
let unauthorizedHandler = null;

export class ApiError extends Error {
  constructor(status, message, code) {
    super(message || '请求失败');
    this.name = 'ApiError';
    this.status = status;
    this.code = code;
  }
}

export function initApiKeyFromStorage() {
  currentKey = sessionStorage.getItem(SESSION_KEY) || localStorage.getItem(LOCAL_KEY) || '';
  return currentKey;
}

export function hasApiKey() {
  return Boolean(currentKey);
}

export function saveApiKey(key, remember) {
  currentKey = key;
  clearStoredKey();
  if (remember) {
    localStorage.setItem(LOCAL_KEY, key);
  } else {
    sessionStorage.setItem(SESSION_KEY, key);
  }
}

export function clearApiKey() {
  currentKey = '';
  clearStoredKey();
}

function clearStoredKey() {
  sessionStorage.removeItem(SESSION_KEY);
  localStorage.removeItem(LOCAL_KEY);
}

export function onUnauthorized(handler) {
  unauthorizedHandler = handler;
}

async function request(path, { method = 'GET', body, notifyUnauthorized = true } = {}) {
  const headers = { Accept: 'application/json' };
  if (currentKey) {
    headers['X-API-Key'] = currentKey;
  }
  let payload;
  if (body !== undefined) {
    headers['Content-Type'] = 'application/json';
    payload = JSON.stringify(body);
  }
  let response;
  try {
    response = await fetch(path, { method, headers, body: payload });
  } catch {
    throw new ApiError(0, '无法连接 nacos-kong-sync 服务，请检查网络或服务状态');
  }
  const text = await response.text();
  let json = null;
  if (text) {
    try {
      json = JSON.parse(text);
    } catch {
      json = null;
    }
  }
  if (response.status === 401) {
    const error = new ApiError(401, 'API Key 无效，或服务端未配置 NKS_API_KEY', 401);
    if (notifyUnauthorized && unauthorizedHandler) {
      unauthorizedHandler(error);
    }
    throw error;
  }
  if (!response.ok) {
    const message = (json && typeof json.message === 'string' && json.message) || `请求失败（HTTP ${response.status}）`;
    throw new ApiError(response.status, message, json && json.code);
  }
  if (json && json.success === false) {
    throw new ApiError(response.status, json.message || '请求失败', json.code);
  }
  return json ? json.data : undefined;
}

async function requestText(path) {
  const headers = {};
  if (currentKey) {
    headers['X-API-Key'] = currentKey;
  }
  let response;
  try {
    response = await fetch(path, { headers });
  } catch {
    throw new ApiError(0, '无法连接 nacos-kong-sync 服务，请检查网络或服务状态');
  }
  if (response.status === 401) {
    const error = new ApiError(401, 'API Key 无效，或服务端未配置 NKS_API_KEY', 401);
    if (unauthorizedHandler) {
      unauthorizedHandler(error);
    }
    throw error;
  }
  if (!response.ok) {
    throw new ApiError(response.status, `请求失败（HTTP ${response.status}）`);
  }
  return response.text();
}

function resourcePath(resource, name, suffix = '') {
  return `/api/v1/${resource}/${encodeURIComponent(name)}${suffix}`;
}

export const api = {
  listKongClusters: () => request('/api/v1/kong-clusters'),
  createKongCluster: (data) => request('/api/v1/kong-clusters', { method: 'POST', body: data }),
  updateKongCluster: (name, data) => request(resourcePath('kong-clusters', name), { method: 'PUT', body: data }),
  deleteKongCluster: (name) => request(resourcePath('kong-clusters', name), { method: 'DELETE' }),
  getKongClusterStatus: (name) => request(resourcePath('kong-clusters', name, '/status')),

  listRegistries: () => request('/api/v1/registries'),
  createRegistry: (data) => request('/api/v1/registries', { method: 'POST', body: data }),
  updateRegistry: (name, data) => request(resourcePath('registries', name), { method: 'PUT', body: data }),
  deleteRegistry: (name) => request(resourcePath('registries', name), { method: 'DELETE' }),
  getRegistryStatus: (name) => request(resourcePath('registries', name, '/status')),

  listSubscriptions: () => request('/api/v1/subscriptions'),
  createSubscription: (data) => request('/api/v1/subscriptions', { method: 'POST', body: data }),
  updateSubscription: (name, data) => request(resourcePath('subscriptions', name), { method: 'PUT', body: data }),
  deleteSubscription: (name) => request(resourcePath('subscriptions', name), { method: 'DELETE' }),
  getSubscriptionStatus: (name) => request(resourcePath('subscriptions', name, '/status')),
  triggerSync: (name, services) => {
    const body = services && services.length ? { services } : undefined;
    return request(resourcePath('subscriptions', name, '/sync'), { method: 'POST', body });
  },
  getPrometheusText: () => requestText('/actuator/prometheus'),
};

export async function verifyApiKey(key) {
  const previous = currentKey;
  currentKey = key;
  try {
    return await request('/api/v1/kong-clusters', { notifyUnauthorized: false });
  } catch (error) {
    currentKey = previous;
    throw error;
  }
}

export async function checkHealth() {
  try {
    const response = await fetch('/actuator/health', { headers: { Accept: 'application/json' } });
    if (!response.ok) {
      return false;
    }
    const data = await response.json();
    return Boolean(data && data.status === 'UP');
  } catch {
    return false;
  }
}
