// 拓扑视图纯逻辑(issue 33 方案 A):订阅 → Nacos 实例 → Kong targets 三层映射建模、
// 节点三色分类(在线绿/摘流黄/漂移红)、状态轮询节流。不依赖 DOM,node --test 可直接运行。

const DRAIN_PENDING_STATES = new Set(['empty', 'draining', 'drained']);

function targetRow(left, right, status, note) {
  return { status, left, right, note };
}

function classifyRows(desiredList, actualList, state) {
  const desired = new Map(desiredList.map((item) => [item.target, item.weight]));
  const actual = new Map(actualList.map((item) => [item.target, item]));
  const rows = [];
  const counts = { online: 0, draining: 0, drift: 0 };
  const push = (row) => {
    rows.push(row);
    counts[row.status] += 1;
  };
  for (const [target, weight] of desired) {
    const match = actual.get(target);
    if (!match) {
      push(
        targetRow(
          { label: target, weight },
          null,
          'drift',
          'Nacos 实例在 Kong 侧缺失',
        ),
      );
      continue;
    }
    if (match.weight === weight) {
      push(targetRow({ label: target, weight }, { label: target, weight }, 'online', ''));
    } else {
      push(
        targetRow(
          { label: target, weight },
          { label: target, weight: match.weight },
          'drift',
          `权重漂移:期望 ${weight} / Kong 实际 ${match.weight}`,
        ),
      );
    }
  }
  for (const [target, item] of actual) {
    if (desired.has(target)) {
      continue;
    }
    if (item.weight === 0) {
      push(
        targetRow(
          null,
          { label: target, weight: item.weight },
          'draining',
          '摘流中:零权重等待在途请求排空',
        ),
      );
    } else if (DRAIN_PENDING_STATES.has(state)) {
      push(
        targetRow(
          null,
          { label: target, weight: item.weight },
          'draining',
          '实例已下线:等待空宽限回滚删除',
        ),
      );
    } else {
      push(
        targetRow(
          null,
          { label: target, weight: item.weight },
          'drift',
          'Kong 侧多余 target:非 Nacos 实例来源',
        ),
      );
    }
  }
  return { rows, counts };
}

function classifyBand(svc) {
  if (svc.state === 'error' || svc.state === 'unconfigured' || svc.error) {
    return {
      service: svc.service,
      upstream: svc.upstream,
      state: svc.state,
      reason: svc.reason || null,
      rows: [],
      counts: { online: 0, draining: 0, drift: 0 },
      boundary: { kind: 'kong-error', message: svc.error || null, reason: svc.reason || null },
    };
  }
  const { rows, counts } = classifyRows(svc.desired || [], svc.actual || [], svc.state);
  const boundary = rows.length
    ? null
    : { kind: 'no-instances', message: svc.error || null, reason: svc.reason || null };
  return {
    service: svc.service,
    upstream: svc.upstream,
    state: svc.state,
    reason: svc.reason || null,
    rows,
    counts,
    boundary,
  };
}

export function buildSubscriptionTopology(status) {
  const services = (status.services || []).map(classifyBand);
  const summary = { services: services.length, online: 0, draining: 0, drift: 0 };
  for (const band of services) {
    summary.online += band.counts.online;
    summary.draining += band.counts.draining;
    summary.drift += band.counts.drift;
  }
  return { name: status.name, state: status.state, summary, services };
}

export function createTopologyPoller(fetchFn, { intervalMs = 2000, timer, onStatus, onError } = {}) {
  const setTimeoutFn = timer?.setTimeout ?? ((fn, ms) => window.setTimeout(fn, ms));
  const clearTimeoutFn = timer?.clearTimeout ?? ((handle) => window.clearTimeout(handle));
  let handle = null;
  let active = false;

  async function tick() {
    try {
      const status = await fetchFn();
      if (typeof onStatus === 'function') {
        onStatus(status);
      }
    } catch (error) {
      if (typeof onError === 'function') {
        onError(error);
      }
    } finally {
      if (active) {
        handle = setTimeoutFn(tick, intervalMs);
      }
    }
  }

  return {
    start() {
      if (active) {
        return;
      }
      active = true;
      tick();
    },
    stop() {
      active = false;
      if (handle) {
        clearTimeoutFn(handle);
        handle = null;
      }
    },
    running() {
      return active;
    },
  };
}
