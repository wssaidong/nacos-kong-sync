// 前端拓扑逻辑测试(issue 33 方案 A):node --test scripts/test-frontend.mjs
// 覆盖 topology.js 的纯逻辑:节点三色分类、三层映射建模、轮询节流。零第三方依赖。
import { strict as assert } from 'node:assert';
import { test } from 'node:test';

const { buildSubscriptionTopology, createTopologyPoller } = await import(
  new URL('../src/main/resources/static/assets/topology.js', import.meta.url).href
);

function svc(overrides = {}) {
  return {
    service: 'topo-pay',
    upstream: 'nacos.dev.topo-pay',
    state: 'synced',
    reason: null,
    error: null,
    desired: [],
    actual: [],
    ...overrides,
  };
}

test('分类:期望与实际权重一致 → online(绿)', () => {
  const result = buildSubscriptionTopology({
    name: 'sub',
    state: 'synced',
    services: [
      svc({
        desired: [
          { target: '10.0.0.1:8081', weight: 100 },
          { target: '10.0.0.2:8081', weight: 50 },
        ],
        actual: [
          { id: 'a', target: '10.0.0.1:8081', weight: 100 },
          { id: 'b', target: '10.0.0.2:8081', weight: 50 },
        ],
      }),
    ],
  });
  const band = result.services[0];
  assert.equal(band.rows.length, 2);
  for (const row of band.rows) {
    assert.equal(row.status, 'online');
    assert.equal(row.left.label, row.right.label);
    assert.equal(row.left.weight, row.right.weight);
  }
  assert.deepEqual(band.counts, { online: 2, draining: 0, drift: 0 });
});

test('分类:权重不一致 → drift(红),两侧各自展示期望/实际权重', () => {
  const result = buildSubscriptionTopology({
    name: 'sub',
    state: 'synced',
    services: [
      svc({
        desired: [{ target: '10.0.0.1:8081', weight: 100 }],
        actual: [{ id: 'a', target: '10.0.0.1:8081', weight: 30 }],
      }),
    ],
  });
  const [row] = result.services[0].rows;
  assert.equal(row.status, 'drift');
  assert.equal(row.left.weight, 100);
  assert.equal(row.right.weight, 30);
  assert.match(row.note, /100/);
  assert.match(row.note, /30/);
  assert.equal(result.services[0].counts.drift, 1);
});

test('分类:Nacos 实例在 Kong 侧缺失 → drift(红),Kong 侧为幽灵节点', () => {
  const result = buildSubscriptionTopology({
    name: 'sub',
    state: 'synced',
    services: [
      svc({ desired: [{ target: '10.0.0.1:8081', weight: 100 }], actual: [] }),
    ],
  });
  const [row] = result.services[0].rows;
  assert.equal(row.status, 'drift');
  assert.equal(row.left.label, '10.0.0.1:8081');
  assert.equal(row.right, null);
  assert.match(row.note, /缺失/);
});

test('分类:Kong target 零权重 → draining(黄)', () => {
  const result = buildSubscriptionTopology({
    name: 'sub',
    state: 'draining',
    services: [
      svc({
        state: 'draining',
        desired: [],
        actual: [{ id: 'a', target: '10.0.0.1:8081', weight: 0 }],
      }),
    ],
  });
  const [row] = result.services[0].rows;
  assert.equal(row.status, 'draining');
  assert.equal(row.left, null);
  assert.equal(row.right.weight, 0);
  assert.match(row.note, /摘流|排空/);
  assert.equal(result.services[0].counts.draining, 1);
});

test('分类:实例下线后 Kong 侧残留非零权重(空宽限回滚)→ draining(黄)', () => {
  const result = buildSubscriptionTopology({
    name: 'sub',
    state: 'empty',
    services: [
      svc({
        state: 'empty',
        reason: 'no_instances',
        desired: [],
        actual: [{ id: 'a', target: '10.0.0.2:8081', weight: 100 }],
      }),
    ],
  });
  const [row] = result.services[0].rows;
  assert.equal(row.status, 'draining');
  assert.match(row.note, /回滚|下线/);
});

test('分类:synced 时 Kong 侧多出非 Nacos 来源的 target → drift(红)', () => {
  const result = buildSubscriptionTopology({
    name: 'sub',
    state: 'synced',
    services: [
      svc({
        desired: [{ target: '10.0.0.1:8081', weight: 100 }],
        actual: [
          { id: 'a', target: '10.0.0.1:8081', weight: 100 },
          { id: 'b', target: '192.168.9.9:9999', weight: 5 },
        ],
      }),
    ],
  });
  assert.equal(result.services[0].rows.length, 2);
  const extra = result.services[0].rows[1];
  assert.equal(extra.status, 'drift');
  assert.equal(extra.left, null);
  assert.equal(extra.right.label, '192.168.9.9:9999');
  assert.equal(result.services[0].counts.drift, 1);
  assert.equal(result.services[0].counts.online, 1);
});

test('排序:期望目标在前,仅 Kong 侧存在的目标按原顺序附后', () => {
  const result = buildSubscriptionTopology({
    name: 'sub',
    state: 'synced',
    services: [
      svc({
        desired: [{ target: '10.0.0.2:8081', weight: 50 }],
        actual: [
          { id: 'b', target: '10.0.0.9:8081', weight: 0 },
          { id: 'a', target: '10.0.0.2:8081', weight: 50 },
        ],
      }),
    ],
  });
  assert.deepEqual(
    result.services[0].rows.map((row) => row.left?.label ?? row.right.label),
    ['10.0.0.2:8081', '10.0.0.9:8081'],
  );
});

test('边界:服务状态 error → kong-error 边界,无节点行', () => {
  const result = buildSubscriptionTopology({
    name: 'sub',
    state: 'error',
    services: [svc({ state: 'error', error: 'Kong 连接被拒绝' })],
  });
  const band = result.services[0];
  assert.equal(band.boundary.kind, 'kong-error');
  assert.equal(band.boundary.message, 'Kong 连接被拒绝');
  assert.equal(band.rows.length, 0);
});

test('边界:服务无实例(empty + reason)→ no-instances 边界', () => {
  const result = buildSubscriptionTopology({
    name: 'sub',
    state: 'empty',
    services: [svc({ state: 'empty', reason: 'all_unhealthy' })],
  });
  const band = result.services[0];
  assert.equal(band.boundary.kind, 'no-instances');
  assert.equal(band.boundary.reason, 'all_unhealthy');
  assert.equal(band.rows.length, 0);
});

test('边界:空订阅(无服务)→ 订阅级空态,summary 归零', () => {
  const result = buildSubscriptionTopology({ name: 'sub', state: 'pending', services: [] });
  assert.equal(result.services.length, 0);
  assert.deepEqual(result.summary, { services: 0, online: 0, draining: 0, drift: 0 });
});

test('summary:多服务聚合在线/摘流/漂移计数', () => {
  const result = buildSubscriptionTopology({
    name: 'sub',
    state: 'synced',
    services: [
      svc({ desired: [{ target: '10.0.0.1:8081', weight: 100 }], actual: [{ id: 'a', target: '10.0.0.1:8081', weight: 100 }] }),
      svc({
        service: 'topo-user',
        upstream: 'nacos.dev.topo-user',
        desired: [],
        actual: [{ id: 'b', target: '10.0.0.2:8081', weight: 0 }],
      }),
      svc({
        service: 'topo-broken',
        upstream: 'nacos.dev.topo-broken',
        desired: [{ target: '10.0.0.3:8081', weight: 10 }],
        actual: [],
      }),
    ],
  });
  assert.deepEqual(result.summary, { services: 3, online: 1, draining: 1, drift: 1 });
});

/* ---------- 轮询节流 ---------- */

function fakeTimer() {
  let pending = null;
  return {
    setTimeout(fn, ms) {
      pending = { fn, ms };
      return pending;
    },
    clearTimeout() {
      pending = null;
    },
    get pendingMs() {
      return pending ? pending.ms : null;
    },
    fire() {
      const task = pending;
      pending = null;
      if (task) {
        task.fn();
      }
    },
  };
}

function deferred() {
  let resolve;
  const promise = new Promise((done) => {
    resolve = done;
  });
  return { promise, resolve };
}

// setImmediate 在全部 microtask 排空后执行,保证 poller 的 onStatus/调度断言成立
const flush = () => new Promise((resolve) => setImmediate(resolve));

test('轮询:start 立即拉取一次,完成后按 intervalMs(默认 2000)调度下一次', async () => {
  const timer = fakeTimer();
  const seen = [];
  const poller = createTopologyPoller(async () => ({ name: 'sub', state: 'synced', services: [] }), {
    timer,
    onStatus: (status) => seen.push(status),
  });
  poller.start();
  await flush();
  assert.equal(seen.length, 1);
  assert.equal(timer.pendingMs, 2000);
  timer.fire();
  await flush();
  assert.equal(seen.length, 2);
  poller.stop();
});

test('轮询:自定义间隔生效', async () => {
  const timer = fakeTimer();
  const poller = createTopologyPoller(async () => ({}), { intervalMs: 500, timer, onStatus: () => {} });
  poller.start();
  await flush();
  assert.equal(timer.pendingMs, 500);
  poller.stop();
});

test('轮询:进行中的请求未完成前不叠加新请求', async () => {
  const timer = fakeTimer();
  let calls = 0;
  const gate = deferred();
  const poller = createTopologyPoller(
    () => {
      calls += 1;
      return calls === 1 ? gate.promise : Promise.resolve({});
    },
    { timer, onStatus: () => {} },
  );
  poller.start();
  await flush();
  assert.equal(calls, 1);
  assert.equal(timer.pendingMs, null); // 未完成,未调度
  gate.resolve({ name: 'sub', state: 'synced', services: [] });
  await flush();
  assert.equal(timer.pendingMs, 2000);
  poller.stop();
});

test('轮询:失败回调 onError 并继续下一轮', async () => {
  const timer = fakeTimer();
  const errors = [];
  let calls = 0;
  const poller = createTopologyPoller(
    () => {
      calls += 1;
      return calls === 1 ? Promise.reject(new Error('网络抖动')) : Promise.resolve({});
    },
    { timer, onError: (error) => errors.push(error) },
  );
  poller.start();
  await flush();
  assert.equal(errors.length, 1);
  assert.equal(timer.pendingMs, 2000);
  timer.fire();
  await flush();
  assert.equal(calls, 2);
  poller.stop();
});

test('轮询:stop 后不再调度;再次 start 重新开始', async () => {
  const timer = fakeTimer();
  let calls = 0;
  const gate = deferred();
  const poller = createTopologyPoller(
    () => {
      calls += 1;
      return calls === 1 ? gate.promise : Promise.resolve({});
    },
    { timer, onStatus: () => {} },
  );
  poller.start();
  await flush();
  poller.stop();
  gate.resolve({ name: 'sub', state: 'synced', services: [] });
  await flush();
  assert.equal(timer.pendingMs, null); // 在途请求完成后不再续期
  assert.equal(poller.running(), false);
  timer.fire();
  assert.equal(calls, 1);
  poller.start();
  await flush();
  assert.equal(calls, 2);
  assert.equal(poller.running(), true);
  poller.stop();
});

test('轮询:运行中重复 start 是 no-op', async () => {
  const timer = fakeTimer();
  let calls = 0;
  const poller = createTopologyPoller(
    () => {
      calls += 1;
      return Promise.resolve({});
    },
    { timer, onStatus: () => {} },
  );
  poller.start();
  poller.start();
  await flush();
  assert.equal(calls, 1);
  poller.stop();
});
