import {
  api,
  checkHealth,
  clearApiKey,
  hasApiKey,
  initApiKeyFromStorage,
  onUnauthorized,
  saveApiKey,
  verifyApiKey,
} from './api.js';
import {
  badge,
  checkbox,
  confirmDialog,
  dataTable,
  emptyState,
  errorBlock,
  field,
  formatFullTime,
  formatTime,
  h,
  icon,
  loadingBlock,
  openFormDialog,
  openPanel,
  pageLoading,
  reasonLabel,
  stateLabel,
  tag,
  toast,
  uniqueId,
} from './ui.js';

const ROUTES = {
  overview: {
    title: '总览',
    subtitle: '查看 Kong 集群、Nacos 注册中心与订阅同步状态',
    render: renderOverview,
  },
  kong: {
    title: 'Kong 集群',
    subtitle: '登记并管理目标 Kong 3.x Admin API 集群',
    render: renderKongClusters,
  },
  registries: {
    title: 'Nacos 注册中心',
    subtitle: '管理 Nacos 1.x/2.x/3.x 注册中心、传输通道与 VPort',
    render: renderRegistries,
  },
  subscriptions: {
    title: '订阅',
    subtitle: '把 Nacos 服务实例同步到指定 Kong 集群的 Upstream 与 Targets',
    render: renderSubscriptions,
  },
};

const state = {
  route: 'overview',
  clusters: [],
  registries: [],
  subscriptions: [],
  statuses: new Map(),
  loaded: false,
};

let navSeq = 0;
let healthTimer = null;

document.addEventListener('DOMContentLoaded', () => {
  initApiKeyFromStorage();
  bindAuth();
  bindShell();
  onUnauthorized(handleUnauthorized);
  window.addEventListener('hashchange', () => {
    if (document.getElementById('app').hidden || !hasApiKey()) {
      return;
    }
    state.route = parseRoute();
    applyRouteChrome();
    refreshRoute({ spinner: true });
  });
  if (hasApiKey()) {
    enterApp();
  } else {
    showAuth();
  }
});

/* ---------- 鉴权与外壳 ---------- */

function bindAuth() {
  const form = document.getElementById('auth-form');
  const keyInput = document.getElementById('api-key-input');
  const toggle = document.getElementById('toggle-key-btn');
  const remember = document.getElementById('remember-key');
  const submit = document.getElementById('auth-submit');
  toggle.addEventListener('click', () => {
    const show = keyInput.type === 'password';
    keyInput.type = show ? 'text' : 'password';
    toggle.textContent = show ? '隐藏' : '显示';
    toggle.setAttribute('aria-label', show ? '隐藏 API Key' : '显示 API Key');
  });
  form.addEventListener('submit', async (event) => {
    event.preventDefault();
    const key = keyInput.value.trim();
    if (!key) {
      showAuthError('请输入 API Key');
      keyInput.focus();
      return;
    }
    hideAuthError();
    submit.disabled = true;
    keyInput.disabled = true;
    toggle.disabled = true;
    const original = submit.textContent;
    submit.textContent = '验证中…';
    try {
      await verifyApiKey(key);
      saveApiKey(key, remember.checked);
      keyInput.value = '';
      enterApp();
      toast('API Key 验证通过，控制台已解锁', 'success');
    } catch (error) {
      showAuthError(error.message || '验证失败');
    } finally {
      submit.disabled = false;
      keyInput.disabled = false;
      toggle.disabled = false;
      submit.textContent = original;
    }
  });
}

function bindShell() {
  document.getElementById('refresh-btn').addEventListener('click', () => refreshRoute({ spinner: true, notify: true }));
  document.getElementById('logout-btn').addEventListener('click', () => {
    clearApiKey();
    document.querySelectorAll('dialog[open]').forEach((dialog) => dialog.close());
    resetState();
    showAuth();
    toast('已锁定控制台，本机保存的 API Key 已清除', 'info');
  });
}

function enterApp() {
  if (!location.hash) {
    history.replaceState(null, '', '#/overview');
  }
  state.route = parseRoute();
  showApp();
  applyRouteChrome();
  refreshRoute({ spinner: true });
}

function showApp() {
  document.getElementById('auth-screen').hidden = true;
  document.getElementById('app').hidden = false;
  startHealthPolling();
}

function showAuth(message = '') {
  stopHealthPolling();
  document.getElementById('app').hidden = true;
  document.getElementById('auth-screen').hidden = false;
  const input = document.getElementById('api-key-input');
  input.value = '';
  input.type = 'password';
  document.getElementById('toggle-key-btn').textContent = '显示';
  if (message) {
    showAuthError(message);
  } else {
    hideAuthError();
  }
  window.setTimeout(() => input.focus(), 0);
}

function showAuthError(message) {
  const box = document.getElementById('auth-error');
  box.textContent = message;
  box.hidden = !message;
}

function hideAuthError() {
  showAuthError('');
}

function handleUnauthorized() {
  clearApiKey();
  document.querySelectorAll('dialog[open]').forEach((dialog) => dialog.close());
  resetState();
  showAuth('API Key 无效或已失效，请重新输入。');
}

function resetState() {
  state.clusters = [];
  state.registries = [];
  state.subscriptions = [];
  state.statuses = new Map();
  state.loaded = false;
}

function parseRoute() {
  const raw = (location.hash || '').replace(/^#\/?/, '').split(/[/?]/)[0];
  return ROUTES[raw] ? raw : 'overview';
}

function applyRouteChrome() {
  const meta = ROUTES[state.route];
  document.getElementById('page-title').textContent = meta.title;
  document.getElementById('page-subtitle').textContent = meta.subtitle;
  document.querySelectorAll('.nav-link').forEach((link) => {
    if (link.dataset.route === state.route) {
      link.setAttribute('aria-current', 'page');
    } else {
      link.removeAttribute('aria-current');
    }
  });
  const actions = document.getElementById('page-actions');
  actions.replaceChildren();
  if (state.route === 'overview') {
    actions.appendChild(
      h('button', { type: 'button', class: 'btn btn-primary', onClick: handleNewSubscription }, icon('plus'), '新建订阅'),
    );
  } else if (state.route === 'kong') {
    actions.appendChild(
      h('button', { type: 'button', class: 'btn btn-primary', onClick: () => openKongForm(null) }, icon('plus'), '新建 Kong 集群'),
    );
  } else if (state.route === 'registries') {
    actions.appendChild(
      h('button', { type: 'button', class: 'btn btn-primary', onClick: () => openRegistryForm(null) }, icon('plus'), '新建注册中心'),
    );
  } else if (state.route === 'subscriptions') {
    actions.appendChild(
      h('button', { type: 'button', class: 'btn btn-primary', onClick: handleNewSubscription }, icon('plus'), '新建订阅'),
    );
  }
}

function handleNewSubscription() {
  if (!state.clusters.length) {
    toast('请先登记一个 Kong 集群', 'error');
    location.hash = '#/kong';
    return;
  }
  if (!state.registries.length) {
    toast('请先登记一个 Nacos 注册中心', 'error');
    location.hash = '#/registries';
    return;
  }
  openSubscriptionForm(null);
}

function startHealthPolling() {
  stopHealthPolling();
  updateHealth();
  healthTimer = window.setInterval(updateHealth, 30000);
}

function stopHealthPolling() {
  if (healthTimer) {
    window.clearInterval(healthTimer);
    healthTimer = null;
  }
}

async function updateHealth() {
  const online = await checkHealth();
  const pill = document.getElementById('health-pill');
  const text = document.getElementById('health-text');
  if (!pill || !text) {
    return;
  }
  pill.classList.remove('health-up', 'health-down', 'health-unknown');
  pill.classList.add(online ? 'health-up' : 'health-down');
  text.textContent = online ? '服务在线' : '服务离线';
}

/* ---------- 路由与数据刷新 ---------- */

async function refreshRoute({ spinner = false, notify = false } = {}) {
  if (document.getElementById('app').hidden) {
    return;
  }
  const seq = ++navSeq;
  const route = state.route;
  const view = document.getElementById('view');
  const refreshBtn = document.getElementById('refresh-btn');
  if (spinner) {
    view.setAttribute('aria-busy', 'true');
    view.replaceChildren(pageLoading());
  }
  refreshBtn.disabled = true;
  refreshBtn.querySelector('.icon').classList.add('spin');
  try {
    const [clusters, registries, subscriptions] = await Promise.all([
      api.listKongClusters(),
      api.listRegistries(),
      api.listSubscriptions(),
    ]);
    if (seq !== navSeq) {
      return;
    }
    state.clusters = clusters?.items || [];
    state.registries = registries?.items || [];
    state.subscriptions = subscriptions?.items || [];
    if (route === 'overview' || route === 'subscriptions') {
      await loadStatuses(seq);
    }
    if (seq !== navSeq) {
      return;
    }
    state.loaded = true;
    renderCurrentView();
    if (notify) {
      toast('已刷新当前页面', 'success');
    }
  } catch (error) {
    if (seq !== navSeq || error.status === 401) {
      return;
    }
    view.replaceChildren(errorBlock(error.message, () => refreshRoute({ spinner: true })));
  } finally {
    if (seq === navSeq) {
      view.setAttribute('aria-busy', 'false');
      refreshBtn.disabled = false;
      refreshBtn.querySelector('.icon').classList.remove('spin');
    }
  }
}

async function loadStatuses(seq) {
  const subscriptions = state.subscriptions.slice();
  const entries = await Promise.all(
    subscriptions.map(async (sub) => {
      try {
        return [sub.name, await api.getSubscriptionStatus(sub.name)];
      } catch (error) {
        if (error.status === 401) {
          throw error;
        }
        return [sub.name, { name: sub.name, state: 'error', error: error.message, services: [] }];
      }
    }),
  );
  if (seq === navSeq) {
    state.statuses = new Map(entries);
  }
}

function renderCurrentView() {
  const view = document.getElementById('view');
  const nodes = ROUTES[state.route].render();
  view.replaceChildren(...(Array.isArray(nodes) ? nodes : [nodes]).filter(Boolean));
}

/* ---------- 通用小组件 ---------- */

function option(value, label) {
  return h('option', { value }, label);
}

function actionButton(iconName, label, onClick, variant = '') {
  const cls =
    variant === 'danger'
      ? 'btn btn-danger btn-sm'
      : variant === 'ghost'
        ? 'btn btn-ghost btn-sm'
        : 'btn btn-secondary btn-sm';
  return h('button', { type: 'button', class: cls, title: label, onClick }, icon(iconName, 15), label);
}

function kv(label, value) {
  return h('div', { class: 'kv' }, h('dt', {}, label), h('dd', {}, value));
}

function statCard({ label, value, meta, iconName, tone = '', href, alert = false }) {
  return h(
    'a',
    { class: `stat-card${alert ? ' is-alert' : ''}`, href },
    h(
      'div',
      { class: 'stat-card-top' },
      h('span', { class: 'stat-label' }, label),
      h('span', { class: `stat-icon ${tone}` }, icon(iconName)),
    ),
    h('div', { class: 'stat-value' }, String(value)),
    meta ? h('div', { class: 'stat-meta' }, meta) : null,
  );
}

async function runAction(button, action) {
  if (button.disabled) {
    return;
  }
  button.disabled = true;
  try {
    await action();
  } catch (error) {
    if (error.status !== 401) {
      toast(error.message || '操作失败', 'error');
    }
  } finally {
    button.disabled = false;
  }
}

function syncButton({ name, services, disabled = false, label = '立即同步', onDone }) {
  const button = h(
    'button',
    {
      type: 'button',
      class: 'btn btn-secondary btn-sm',
      disabled,
      title: disabled ? '订阅已停用' : label,
    },
    icon('refresh', 15),
    label,
  );
  button.addEventListener('click', async () => {
    const spin = button.querySelector('.icon');
    button.disabled = true;
    spin.classList.add('spin');
    try {
      const result = await api.triggerSync(name, services && services.length ? services : undefined);
      const triggered = result?.triggered || [];
      toast(
        triggered.length ? `已触发同步：${triggered.join('、')}` : '已提交同步请求，当前没有可同步的服务',
        triggered.length ? 'success' : 'info',
      );
      if (onDone) {
        window.setTimeout(onDone, 700);
      }
    } catch (error) {
      if (error.status !== 401) {
        toast(error.message || '触发同步失败', 'error');
      }
    } finally {
      button.disabled = disabled;
      spin.classList.remove('spin');
    }
  });
  return button;
}

function graceLabel(seconds) {
  if (seconds === -1) {
    return '永不摘除';
  }
  if (seconds === 0) {
    return '5s 复查后摘除';
  }
  return `${seconds}s`;
}

function normalizeSegment(raw) {
  const cleaned = String(raw ?? '')
    .toLowerCase()
    .replace(/[^a-z0-9-]/g, '-')
    .replace(/^-+|-+$/g, '');
  if (!cleaned) {
    throw new Error('segment empty');
  }
  return cleaned.length > 63 ? cleaned.slice(0, 57) : cleaned;
}

function deriveUpstream(registry, namespace, group, service) {
  try {
    const parts = ['nacos', normalizeSegment(registry), normalizeSegment(namespace)];
    if (group && group !== 'DEFAULT_GROUP') {
      parts.push(normalizeSegment(group));
    }
    parts.push(normalizeSegment(service));
    return parts.join('.');
  } catch {
    return '';
  }
}

function parseServiceLines(value) {
  return String(value || '')
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter(Boolean);
}

function targetBox(title, targets, showId = false) {
  const list = targets || [];
  return h(
    'div',
    { class: 'target-box' },
    h('h4', {}, h('span', {}, title), h('span', {}, `${list.length}`)),
    list.length
      ? h(
          'div',
          { class: 'target-list' },
          list.map((target) =>
            h(
              'div',
              { class: 'target-row' },
              h(
                'span',
                { class: 'target-addr' },
                target.target,
                showId && target.id ? h('span', { class: 'target-id' }, `id: ${target.id}`) : null,
              ),
              h('span', { class: 'target-weight' }, `权重 ${target.weight}`),
            ),
          ),
        )
      : h('div', { class: 'target-empty' }, '无'),
  );
}

function subscriptionChips(sub) {
  return [
    tag(sub.discover_all ? '通配符 *' : `显式服务 ${sub.services?.length || 0}`),
    tag(`namespace: ${sub.namespace}`),
    tag(`group: ${sub.group}`),
    tag(`空宽限: ${graceLabel(sub.empty_grace_sec)}`),
    sub.adopt_existing ? tag('接管已有 upstream') : null,
  ];
}

/* ---------- 总览 ---------- */

function renderOverview() {
  const nodes = [];
  const statusItems = state.subscriptions.map((sub) => ({ sub, status: state.statuses.get(sub.name) }));
  const allServices = statusItems.flatMap((item) => item.status?.services || []);
  const syncedCount = allServices.filter((svc) => svc.state === 'synced').length;
  const errorCount = allServices.filter((svc) => svc.state === 'error' || svc.state === 'unconfigured').length;
  const pendingCount = allServices.filter((svc) => svc.state === 'pending').length;
  const readonlyCount = state.clusters.filter((cluster) => cluster.readonly).length;
  const pushCount = state.registries.filter((reg) => (reg.effective_transport || reg.transport) === 'push').length;
  const wildcardCount = state.subscriptions.filter((sub) => sub.discover_all).length;
  const enabledCount = state.subscriptions.filter((sub) => sub.enabled).length;

  nodes.push(
    h(
      'section',
      { class: 'stat-grid', 'aria-label': '关键指标' },
      statCard({
        label: 'Kong 集群',
        value: state.clusters.length,
        meta: readonlyCount ? `${readonlyCount} 个只读集群` : '全部可写 · 点击管理',
        iconName: 'kong',
        href: '#/kong',
      }),
      statCard({
        label: 'Nacos 注册中心',
        value: state.registries.length,
        meta: pushCount ? `${pushCount} 个推送通道` : '点击管理注册中心',
        iconName: 'registry',
        tone: 'green',
        href: '#/registries',
      }),
      statCard({
        label: '订阅',
        value: state.subscriptions.length,
        meta: `${enabledCount} 个启用 · ${wildcardCount} 个通配符`,
        iconName: 'subscription',
        tone: 'violet',
        href: '#/subscriptions',
      }),
      statCard({
        label: '服务同步',
        value: `${syncedCount}/${allServices.length}`,
        meta: errorCount
          ? `${errorCount} 个异常 · ${pendingCount} 个待同步`
          : `${pendingCount} 个待同步 · 点击查看详情`,
        iconName: 'activity',
        tone: errorCount ? 'red' : 'amber',
        href: '#/subscriptions',
        alert: errorCount > 0,
      }),
    ),
  );

  if (!state.clusters.length || !state.registries.length || !state.subscriptions.length) {
    nodes.push(renderOnboarding());
  }

  const issues = collectIssues(statusItems);
  nodes.push(
    h(
      'div',
      { class: 'overview-grid' },
      renderOverviewSubscriptions(statusItems),
      h(
        'section',
        { class: 'card' },
        h(
          'div',
          { class: 'card-header' },
          h(
            'div',
            {},
            h('h2', {}, '需要关注'),
            h('p', {}, issues.length ? `${issues.length} 条待处理或需留意的状态` : '订阅与服务状态正常'),
          ),
        ),
        issues.length
          ? h(
              'div',
              { class: 'issue-list' },
              issues.map((issue) =>
                h(
                  'button',
                  {
                    type: 'button',
                    class: `issue-item${issue.level === 'error' ? ' is-error' : issue.level === 'info' ? ' is-info' : ''}`,
                    onClick: () => openSubscriptionStatus(issue.sub),
                  },
                  h(
                    'span',
                    { class: 'issue-main' },
                    h('span', { class: 'issue-title' }, issue.title),
                    h('span', { class: 'issue-desc' }, issue.desc),
                  ),
                  icon('chevron-right', 16),
                ),
              ),
            )
          : h(
              'div',
              { class: 'empty-state' },
              h('div', { class: 'empty-icon' }, icon('check', 25)),
              h('h3', {}, '暂无异常'),
              h('p', {}, '所有已发现服务的同步状态正常。可在订阅页面查看完整期望/实际 targets。'),
            ),
      ),
    ),
  );
  return nodes;
}

function renderOnboarding() {
  const steps = [
    {
      done: state.clusters.length > 0,
      title: '登记 Kong 集群',
      desc: '填写 Kong 3.x Admin API 地址，新增时会探测版本并校验连接。',
      href: '#/kong',
    },
    {
      done: state.registries.length > 0,
      title: '登记 Nacos 注册中心',
      desc: '填写地址、版本、传输方式与可选 VPort 端口覆盖。',
      href: '#/registries',
    },
    {
      done: state.subscriptions.length > 0,
      title: '创建订阅',
      desc: '选择 Kong 集群 + Nacos，填写服务列表或使用通配符 * 自动发现。',
      href: '#/subscriptions',
    },
  ];
  return h(
    'section',
    { class: 'card' },
    h(
      'div',
      { class: 'card-header' },
      h('div', {}, h('h2', {}, '快速开始'), h('p', {}, '三步完成从 Nacos 到 Kong 的服务发现同步')),
    ),
    h(
      'div',
      { class: 'onboarding-steps' },
      steps.map((step, index) =>
        h(
          'a',
          { class: `onboarding-step${step.done ? ' done' : ''}`, href: step.href },
          h('span', { class: 'step-number' }, step.done ? icon('check', 14) : String(index + 1)),
          h('span', {}, h('strong', {}, step.title), h('p', {}, step.desc)),
        ),
      ),
    ),
  );
}

function collectIssues(statusItems) {
  const issues = [];
  for (const { sub, status } of statusItems) {
    if (!sub.enabled) {
      issues.push({
        level: 'info',
        title: `订阅 ${sub.name} 已停用`,
        desc: '同步器不会运行，Kong 保留最后一次同步结果。',
        sub: sub.name,
      });
      continue;
    }
    if (!status) {
      issues.push({
        level: 'warning',
        title: `订阅 ${sub.name} 状态未知`,
        desc: '尚未获取到状态快照，可刷新页面重试。',
        sub: sub.name,
      });
      continue;
    }
    if (status.error && !(status.services || []).length) {
      issues.push({ level: 'error', title: `订阅 ${sub.name} 状态获取失败`, desc: status.error, sub: sub.name });
    }
    for (const svc of status.services || []) {
      if (svc.state === 'error') {
        issues.push({
          level: 'error',
          title: `${sub.name} / ${svc.service} 同步失败`,
          desc: svc.error || '对账执行失败',
          sub: sub.name,
        });
      } else if (svc.state === 'unconfigured') {
        issues.push({
          level: 'error',
          title: `${sub.name} / ${svc.service} 凭据未配置`,
          desc: svc.error || '请检查环境变量或凭据目录中的密钥文件',
          sub: sub.name,
        });
      } else if (svc.state === 'empty' && svc.reason && svc.reason !== 'no_instances') {
        issues.push({
          level: 'warning',
          title: `${sub.name} / ${svc.service} 暂无有效目标`,
          desc: `${reasonLabel(svc.reason)}（${svc.reason}）`,
          sub: sub.name,
        });
      }
    }
  }
  const rank = { error: 0, warning: 1, info: 2 };
  return issues.sort((a, b) => rank[a.level] - rank[b.level]).slice(0, 8);
}

function renderOverviewSubscriptions(statusItems) {
  const rows = statusItems;
  const columns = [
    {
      label: '订阅',
      render: ({ sub }) =>
        h(
          'div',
          { class: 'cell-content' },
          h(
            'div',
            { class: 'cell-title' },
            h('button', { type: 'button', class: 'link-button', onClick: () => openSubscriptionStatus(sub.name) }, sub.name),
            sub.discover_all ? tag('*') : null,
          ),
          h('div', { class: 'cell-sub' }, `${sub.services?.length || 0} 个显式服务`),
        ),
    },
    {
      label: '关联',
      render: ({ sub }) =>
        h(
          'div',
          { class: 'cell-content' },
          h('div', { class: 'cell-code' }, `${sub.kong_cluster} → ${sub.registry}`),
          h('div', { class: 'cell-sub' }, `${sub.namespace} / ${sub.group}`),
        ),
    },
    {
      label: '状态',
      render: ({ sub, status }) => {
        if (!sub.enabled) {
          return badge('disabled', '已停用');
        }
        const overall = status?.state || 'pending';
        const services = status?.services || [];
        const synced = services.filter((svc) => svc.state === 'synced').length;
        return h(
          'div',
          { class: 'cell-content' },
          badge(overall),
          h('div', { class: 'cell-sub' }, services.length ? `${synced}/${services.length} 个服务已同步` : '暂无服务'),
        );
      },
    },
    {
      label: '最近成功',
      render: ({ status }) => {
        const times = (status?.services || [])
          .map((svc) => svc.last_success_at)
          .filter(Boolean)
          .sort();
        const last = times.length ? times[times.length - 1] : null;
        return h('span', { title: formatFullTime(last) }, formatTime(last));
      },
    },
    {
      label: '操作',
      render: ({ sub }) =>
        h(
          'div',
          { class: 'table-actions' },
          actionButton('activity', '详情', () => openSubscriptionStatus(sub.name)),
        ),
    },
  ];
  return h(
    'section',
    { class: 'card' },
    h(
      'div',
      { class: 'card-header' },
      h('div', {}, h('h2', {}, '订阅同步'), h('p', {}, `${state.subscriptions.length} 条订阅的实时状态概览`)),
      h('button', { type: 'button', class: 'link-button', onClick: () => (location.hash = '#/subscriptions') }, '查看全部', icon('arrow-right', 15)),
    ),
    dataTable({
      columns,
      rows,
      empty: emptyState({
        iconName: 'subscription',
        title: '还没有订阅',
        description: '登记 Kong 集群和 Nacos 注册中心后，创建订阅即可把服务实例同步到 Kong。',
        actions: [
          h('button', { type: 'button', class: 'btn btn-primary', onClick: handleNewSubscription }, icon('plus'), '新建订阅'),
        ],
      }),
    }),
  );
}

/* ---------- Kong 集群 ---------- */

function renderKongClusters() {
  if (!state.clusters.length) {
    return [
      h(
        'section',
        { class: 'card' },
        emptyState({
          iconName: 'kong',
          title: '还没有 Kong 集群',
          description: '登记 Kong 3.x Admin API 后即可创建订阅；新增时会探测版本并校验连通性。',
          actions: [
            h(
              'button',
              { type: 'button', class: 'btn btn-primary', onClick: () => openKongForm(null) },
              icon('plus'),
              '新建 Kong 集群',
            ),
          ],
        }),
      ),
    ];
  }
  const columns = [
    {
      label: '名称',
      render: (cluster) =>
        h(
          'div',
          { class: 'cell-content' },
          h(
            'div',
            { class: 'cell-title' },
            cluster.name,
            badge(cluster.readonly ? 'disabled' : 'synced', cluster.readonly ? '只读' : '可写'),
          ),
          h('div', { class: 'cell-sub' }, cluster.version ? `探测版本 ${cluster.version}` : '版本未知'),
        ),
    },
    {
      label: 'Admin API',
      render: (cluster) =>
        h(
          'div',
          { class: 'cell-content' },
          h('div', { class: 'cell-code' }, cluster.admin_url),
          h(
            'div',
            { class: 'cell-sub' },
            `timeout ${cluster.timeout_sec}s${cluster.tls_insecure_skip_verify ? ' · 跳过 TLS 校验' : ''}`,
          ),
        ),
    },
    {
      label: '认证',
      render: (cluster) =>
        cluster.secret_env
          ? h(
              'div',
              { class: 'cell-content' },
              h('div', { class: 'cell-title' }, tag(cluster.secret_env)),
              h('div', { class: 'cell-sub' }, cluster.auth_header ? `Header: ${cluster.auth_header}` : '凭据环境变量'),
            )
          : h('div', { class: 'cell-content' }, tag('无认证')),
    },
    {
      label: '操作',
      render: (cluster) =>
        h(
          'div',
          { class: 'table-actions' },
          actionButton('activity', '状态', () => openKongStatus(cluster.name)),
          actionButton('edit', '编辑', () => openKongForm(cluster)),
          actionButton('trash', '删除', () => deleteKong(cluster.name), 'danger'),
        ),
    },
  ];
  return [dataTable({ columns, rows: state.clusters })];
}

function openKongForm(existing) {
  const isEdit = Boolean(existing);
  const nameInput = h('input', {
    type: 'text',
    value: existing?.name || '',
    required: true,
    pattern: '[a-z0-9]([a-z0-9\\-]*[a-z0-9])?',
    placeholder: 'kong-prod',
    autocomplete: 'off',
    disabled: isEdit,
  });
  const urlInput = h('input', {
    type: 'url',
    value: existing?.admin_url || '',
    required: true,
    placeholder: 'http://kong-admin.example.com:8001',
    autocomplete: 'off',
  });
  const authHeaderInput = h('input', {
    type: 'text',
    value: existing?.auth_header || '',
    placeholder: 'Kong-Admin-Token',
    autocomplete: 'off',
  });
  const secretEnvInput = h('input', {
    type: 'text',
    value: existing?.secret_env || '',
    placeholder: 'KONG_PROD_ADMIN_TOKEN',
    autocomplete: 'off',
  });
  const timeoutInput = h('input', {
    type: 'number',
    min: '1',
    max: '300',
    value: existing?.timeout_sec ?? 10,
    required: true,
  });
  const tlsCheckbox = h('input', { type: 'checkbox', checked: Boolean(existing?.tls_insecure_skip_verify) });
  const readonlyCheckbox = h('input', { type: 'checkbox', checked: Boolean(existing?.readonly) });
  const content = h(
    'div',
    { class: 'form-grid' },
    field({
      label: '名称',
      input: nameInput,
      hint: '仅小写字母、数字和连字符，创建后不可修改',
    }),
    field({ label: 'Admin API 地址', input: urlInput, hint: 'Kong 3.x Admin API 根地址，例如 http://kong-admin:8001' }),
    field({
      label: '认证 Header 名（可选）',
      input: authHeaderInput,
      hint: '例如 Kong-Admin-Token；需与凭据环境变量同时设置或同时留空',
    }),
    field({
      label: '凭据环境变量/文件名（可选）',
      input: secretEnvInput,
      hint: '只填环境变量名或 NKS_SECRET_DIR 下的文件名，不填真实密钥',
    }),
    field({ label: '超时（秒）', input: timeoutInput, hint: '1–300 秒' }),
    h(
      'div',
      { class: 'field' },
      h('span', { class: 'field-label' }, '选项'),
      checkbox({ label: '跳过 TLS 证书校验', input: tlsCheckbox, hint: '仅测试或自签名证书环境使用' }),
      checkbox({
        label: '只读模式',
        input: readonlyCheckbox,
        hint: '仍拉取并计算期望状态，但不向 Kong 写入；待写变更显示 readonly',
      }),
    ),
  );
  openFormDialog({
    title: isEdit ? `编辑 Kong 集群 · ${existing.name}` : '新建 Kong 集群',
    subtitle: isEdit ? '修改后会重新探测版本并重载受影响订阅' : '新增时会连接 Admin API 探测版本，仅接受 Kong 3.x',
    content,
    submitLabel: isEdit ? '保存修改' : '创建集群',
    onSubmit: async () => {
      const authHeader = authHeaderInput.value.trim();
      const secretEnv = secretEnvInput.value.trim();
      if (Boolean(authHeader) !== Boolean(secretEnv)) {
        throw new Error('认证 Header 与凭据环境变量必须同时填写或同时留空');
      }
      const body = {
        admin_url: urlInput.value.trim(),
        auth_header: authHeader,
        secret_env: secretEnv,
        timeout_sec: Number(timeoutInput.value),
        tls_insecure_skip_verify: tlsCheckbox.checked,
        readonly: readonlyCheckbox.checked,
      };
      if (!isEdit) {
        body.name = nameInput.value.trim();
      }
      return isEdit ? api.updateKongCluster(existing.name, body) : api.createKongCluster(body);
    },
    onSuccess: () => {
      toast(isEdit ? 'Kong 集群已更新' : 'Kong 集群已创建', 'success');
      refreshRoute({ spinner: false });
    },
  });
}

async function openKongStatus(name) {
  const panel = openPanel({
    title: `Kong 集群 · ${name}`,
    subtitle: '连通性检测与挂载订阅状态',
    drawer: true,
  });
  const load = async () => {
    if (!panel.dialog.open) {
      return;
    }
    panel.body.replaceChildren(loadingBlock('正在检测 Kong Admin API 连通性…'));
    try {
      const status = await api.getKongClusterStatus(name);
      if (!panel.dialog.open) {
        return;
      }
      panel.body.replaceChildren(renderKongStatus(status, load));
    } catch (error) {
      if (error.status !== 401 && panel.dialog.open) {
        panel.body.replaceChildren(errorBlock(error.message, load, '检测失败'));
      }
    }
  };
  await load();
}

function renderKongStatus(status, reload) {
  const connected = status.connected !== false;
  return h(
    'div',
    { class: 'stack' },
    h(
      'div',
      { class: 'panel-toolbar' },
      h(
        'div',
        { class: 'status-summary' },
        badge(connected ? 'synced' : 'error', connected ? '已连接' : '连接失败'),
        status.version ? tag(`Kong ${status.version}`) : null,
        tag(status.readonly ? '只读' : '可写'),
        status.tls_insecure_skip_verify ? tag('跳过 TLS 校验') : null,
      ),
      h('button', { type: 'button', class: 'btn btn-secondary btn-sm', onClick: () => reload() }, icon('refresh', 15), '重新检测'),
    ),
    status.error ? errorBlock(status.error, null, '连接失败') : null,
    h(
      'dl',
      { class: 'kv-grid' },
      kv('名称', status.name),
      kv('版本', status.version || '—'),
      kv('连接状态', connected ? '正常' : '异常'),
      kv('只读', status.readonly ? '是' : '否'),
      kv('跳过 TLS 校验', status.tls_insecure_skip_verify ? '是' : '否'),
      kv('错误', status.error || '无'),
    ),
    h(
      'div',
      { class: 'detail-section' },
      h('h3', {}, `挂载订阅（${status.subscriptions?.length || 0}）`),
      renderAttachedSubscriptions(status.subscriptions),
    ),
  );
}

async function deleteKong(name) {
  const confirmed = await confirmDialog({
    title: '删除 Kong 集群',
    message: `确认删除 Kong 集群「${name}」？仍被订阅引用时服务端会返回 409 并保留配置。`,
    confirmLabel: '删除',
    danger: true,
  });
  if (!confirmed) {
    return;
  }
  try {
    await api.deleteKongCluster(name);
    toast(`Kong 集群「${name}」已删除`, 'success');
    await refreshRoute({ spinner: false });
  } catch (error) {
    if (error.status !== 401) {
      toast(error.message || '删除失败', 'error');
    }
  }
}

/* ---------- Nacos 注册中心 ---------- */

function registryVportSummary(vport) {
  const configured = vport && (vport.default || (vport.services && vport.services.length));
  if (!configured) {
    return h('div', { class: 'cell-content' }, h('span', { class: 'cell-sub' }, '未配置'));
  }
  const chips = [];
  if (vport.default) {
    chips.push(tag(`默认 :${vport.default}`));
  }
  if (vport.services?.length) {
    chips.push(tag(`${vport.services.length} 个覆盖`));
  }
  return h(
    'div',
    { class: 'cell-content' },
    h('div', { class: 'inline-meta' }, chips),
    vport.services?.length
      ? h('div', { class: 'cell-sub' }, vport.services.map((item) => `${item.name} → ${item.value}`).join(' · '))
      : null,
  );
}

function renderRegistries() {
  if (!state.registries.length) {
    return [
      h(
        'section',
        { class: 'card' },
        emptyState({
          iconName: 'registry',
          title: '还没有 Nacos 注册中心',
          description: '登记 Nacos 地址与版本后即可创建订阅；新增时会自动探测版本并真实查询验凭据。',
          actions: [
            h(
              'button',
              { type: 'button', class: 'btn btn-primary', onClick: () => openRegistryForm(null) },
              icon('plus'),
              '新建注册中心',
            ),
          ],
        }),
      ),
    ];
  }
  const columns = [
    {
      label: '名称',
      render: (registry) =>
        h(
          'div',
          { class: 'cell-content' },
          h('div', { class: 'cell-title' }, registry.name, registry.version ? badge('info', registry.version) : badge('neutral', '自动')),
          h('div', { class: 'cell-sub' }, registry.context_path || '/nacos'),
        ),
    },
    {
      label: '地址',
      render: (registry) =>
        h(
          'div',
          { class: 'cell-content' },
          (registry.addresses || []).map((address) => h('div', { class: 'cell-code' }, address)),
        ),
    },
    {
      label: '传输',
      render: (registry) =>
        h(
          'div',
          { class: 'cell-content' },
          h('div', { class: 'cell-title' }, tag(`transport: ${registry.transport}`), tag(`实际: ${registry.effective_transport}`)),
          h('div', { class: 'cell-sub' }, `poll ${registry.poll_interval_sec}s · timeout ${registry.timeout_sec}s`),
        ),
    },
    {
      label: 'VPort',
      render: (registry) => registryVportSummary(registry.vport),
    },
    {
      label: '认证',
      render: (registry) =>
        registry.secret_env
          ? h(
              'div',
              { class: 'cell-content' },
              h('div', { class: 'cell-title' }, tag(registry.username || '—'), tag(registry.secret_env)),
            )
          : h('div', { class: 'cell-content' }, tag('无认证')),
    },
    {
      label: '操作',
      render: (registry) =>
        h(
          'div',
          { class: 'table-actions' },
          actionButton('activity', '状态', () => openRegistryStatus(registry.name)),
          actionButton('edit', '编辑', () => openRegistryForm(registry)),
          actionButton('trash', '删除', () => deleteRegistry(registry.name), 'danger'),
        ),
    },
  ];
  return [dataTable({ columns, rows: state.registries })];
}

function openRegistryForm(existing) {
  const isEdit = Boolean(existing);
  const nameInput = h('input', {
    type: 'text',
    value: existing?.name || '',
    required: true,
    pattern: '[a-z0-9]([a-z0-9\\-]*[a-z0-9])?',
    placeholder: 'nacos-a',
    autocomplete: 'off',
    disabled: isEdit,
  });
  const addressesInput = h(
    'textarea',
    { rows: '3', required: true, placeholder: 'nacos-a1.example.com:8848\nnacos-a2.example.com:8848', autocomplete: 'off' },
    existing?.addresses?.join('\n') || '',
  );
  const versionSelect = h(
    'select',
    option('', '自动探测'),
    option('1.x', '1.x'),
    option('2.x', '2.x'),
    option('3.x', '3.x'),
  );
  versionSelect.value = existing?.version || '';
  const transportSelect = h(
    'select',
    { required: true },
    option('auto', 'auto（默认：1.x 轮询 / 2.x、3.x 推送）'),
    option('push', 'push（gRPC 通知）'),
    option('poll', 'poll（HTTP 轮询）'),
  );
  transportSelect.value = existing?.transport || 'auto';
  const pollIntervalInput = h('input', {
    type: 'number',
    min: '1',
    max: '3600',
    value: existing?.poll_interval_sec ?? 10,
    required: true,
  });
  const contextPathInput = h('input', {
    type: 'text',
    value: existing?.context_path || '/nacos',
    placeholder: '/nacos',
    autocomplete: 'off',
  });
  const timeoutInput = h('input', {
    type: 'number',
    min: '1',
    max: '300',
    value: existing?.timeout_sec ?? 10,
    required: true,
  });
  const tlsCheckbox = h('input', { type: 'checkbox', checked: Boolean(existing?.tls_insecure_skip_verify) });
  const usernameInput = h('input', {
    type: 'text',
    value: existing?.username || '',
    placeholder: 'nacos',
    autocomplete: 'off',
  });
  const secretEnvInput = h('input', {
    type: 'text',
    value: existing?.secret_env || '',
    placeholder: 'NACOS_A_PASSWORD',
    autocomplete: 'off',
  });
  const vportDefaultInput = h('input', {
    type: 'number',
    min: '1',
    max: '65535',
    value: existing?.vport?.default ?? '',
    placeholder: '例如 8080（可选）',
  });
  const vportRows = h('div', { class: 'repeat-list' });
  function addVportRow(name = '', value = '') {
    const nameInputRow = h('input', {
      type: 'text',
      value: name,
      placeholder: '服务名或 upstream 名',
      'aria-label': 'VPort 服务名或 upstream 名',
      autocomplete: 'off',
    });
    const valueInputRow = h('input', {
      type: 'number',
      min: '1',
      max: '65535',
      value: value ?? '',
      placeholder: '端口',
      'aria-label': 'VPort 端口',
    });
    const row = h(
      'div',
      { class: 'repeat-row' },
      nameInputRow,
      valueInputRow,
      h(
        'button',
        { type: 'button', class: 'icon-btn', 'aria-label': '删除此 VPort 覆盖', onClick: () => row.remove() },
        icon('trash', 16),
      ),
    );
    vportRows.appendChild(row);
    return row;
  }
  for (const item of existing?.vport?.services || []) {
    addVportRow(item.name, item.value);
  }
  const content = h(
    'div',
    { class: 'stack' },
    h(
      'div',
      { class: 'form-grid' },
      field({ label: '名称', input: nameInput, hint: '仅小写字母、数字和连字符，创建后不可修改' }),
      field({ label: '版本', input: versionSelect, hint: '留空自动探测；1.x 不支持 push' }),
      field({
        label: '地址列表',
        input: addressesInput,
        hint: '每行一个 host:port，可带 http(s)://；按顺序作为集群地址',
        full: true,
      }),
      field({
        label: '传输方式',
        input: transportSelect,
        hint: 'auto：1.x 轮询、2.x/3.x 推送；push 仅 2.x/3.x 可用',
      }),
      field({ label: '轮询间隔（秒）', input: pollIntervalInput, hint: '1–3600，默认 10' }),
      field({ label: 'Context Path', input: contextPathInput, hint: 'Nacos HTTP 上下文路径，默认 /nacos' }),
      field({ label: '超时（秒）', input: timeoutInput, hint: '1–300，默认 10' }),
      field({ label: '用户名（可选）', input: usernameInput, hint: '需与凭据环境变量同时设置或同时留空' }),
      field({
        label: '凭据环境变量/文件名（可选）',
        input: secretEnvInput,
        hint: '只填环境变量名或 NKS_SECRET_DIR 下的文件名，不填真实密钥',
      }),
      h(
        'div',
        { class: 'field-full' },
        checkbox({ label: '跳过 TLS 证书校验', input: tlsCheckbox, hint: '仅测试或自签名证书环境使用' }),
      ),
    ),
    h(
      'div',
      { class: 'form-section' },
      h('div', { class: 'form-section-title' }, 'VPort 虚拟端口（可选，Higress 风格）'),
      h('p', { class: 'field-hint' }, '覆盖 Nacos 实例注册端口：优先匹配 services 中的服务名或解析后的 upstream 名（忽略大小写），否则使用默认端口。端口范围 1–65535。'),
      h(
        'div',
        { class: 'form-grid' },
        field({ label: '默认端口', input: vportDefaultInput, hint: '留空表示不设置默认端口' }),
      ),
      vportRows,
      h(
        'div',
        {},
        h(
          'button',
          { type: 'button', class: 'btn btn-secondary btn-sm', onClick: () => addVportRow().querySelector('input').focus() },
          icon('plus', 15),
          '添加服务端口覆盖',
        ),
      ),
    ),
  );
  openFormDialog({
    title: isEdit ? `编辑注册中心 · ${existing.name}` : '新建 Nacos 注册中心',
    subtitle: isEdit
      ? '修改后会重新探测版本、验凭据并重载受影响订阅'
      : '新增时会探测 Nacos 版本并用真实实例查询验证凭据',
    content,
    submitLabel: isEdit ? '保存修改' : '创建注册中心',
    onSubmit: async () => {
      const addresses = addressesInput.value
        .split(/[\n,]+/)
        .map((item) => item.trim())
        .filter(Boolean);
      if (!addresses.length) {
        throw new Error('至少填写一个注册中心地址');
      }
      const username = usernameInput.value.trim();
      const secretEnv = secretEnvInput.value.trim();
      if (Boolean(username) !== Boolean(secretEnv)) {
        throw new Error('用户名与凭据环境变量必须同时填写或同时留空');
      }
      const defaultRaw = vportDefaultInput.value.trim();
      let defaultPort = null;
      if (defaultRaw) {
        const parsed = Number(defaultRaw);
        if (!Number.isInteger(parsed) || parsed < 1 || parsed > 65535) {
          throw new Error('VPort 默认端口必须是 1–65535 的整数');
        }
        defaultPort = parsed;
      }
      const services = [];
      const seen = new Set();
      const rows = [...vportRows.querySelectorAll('.repeat-row')];
      for (let index = 0; index < rows.length; index += 1) {
        const inputs = rows[index].querySelectorAll('input');
        const serviceName = inputs[0].value.trim();
        const portRaw = inputs[1].value.trim();
        if (!serviceName && !portRaw) {
          continue;
        }
        if (!serviceName || !portRaw) {
          throw new Error(`VPort 第 ${index + 1} 行的服务名与端口必须同时填写`);
        }
        const port = Number(portRaw);
        if (!Number.isInteger(port) || port < 1 || port > 65535) {
          throw new Error(`VPort 第 ${index + 1} 行端口必须是 1–65535 的整数`);
        }
        const key = serviceName.toLowerCase();
        if (seen.has(key)) {
          throw new Error(`VPort 服务名重复：${serviceName}`);
        }
        seen.add(key);
        services.push({ name: serviceName, value: port });
      }
      const body = {
        addresses,
        version: versionSelect.value,
        transport: transportSelect.value,
        poll_interval_sec: Number(pollIntervalInput.value),
        username,
        secret_env: secretEnv,
        context_path: contextPathInput.value.trim(),
        timeout_sec: Number(timeoutInput.value),
        tls_insecure_skip_verify: tlsCheckbox.checked,
        vport: { default: defaultPort, services },
      };
      if (!isEdit) {
        body.name = nameInput.value.trim();
      }
      return isEdit ? api.updateRegistry(existing.name, body) : api.createRegistry(body);
    },
    onSuccess: () => {
      toast(isEdit ? '注册中心已更新' : '注册中心已创建', 'success');
      refreshRoute({ spinner: false });
    },
  });
}

async function openRegistryStatus(name) {
  const panel = openPanel({
    title: `Nacos 注册中心 · ${name}`,
    subtitle: '连通性、版本与挂载订阅状态',
    drawer: true,
  });
  const load = async () => {
    if (!panel.dialog.open) {
      return;
    }
    panel.body.replaceChildren(loadingBlock('正在检测 Nacos 连通性…'));
    try {
      const status = await api.getRegistryStatus(name);
      if (!panel.dialog.open) {
        return;
      }
      panel.body.replaceChildren(renderRegistryStatus(status, load));
    } catch (error) {
      if (error.status !== 401 && panel.dialog.open) {
        panel.body.replaceChildren(errorBlock(error.message, load, '检测失败'));
      }
    }
  };
  await load();
}

function renderRegistryStatus(status, reload) {
  const connected = status.connected !== false;
  return h(
    'div',
    { class: 'stack' },
    h(
      'div',
      { class: 'panel-toolbar' },
      h(
        'div',
        { class: 'status-summary' },
        badge(connected ? 'synced' : 'error', connected ? '已连接' : '连接失败'),
        status.version ? tag(`Nacos ${status.version}`) : null,
        status.transport ? tag(`transport: ${status.transport}`) : null,
        status.effective_transport ? tag(`实际: ${status.effective_transport}`) : null,
        status.tls_insecure_skip_verify ? tag('跳过 TLS 校验') : null,
      ),
      h('button', { type: 'button', class: 'btn btn-secondary btn-sm', onClick: () => reload() }, icon('refresh', 15), '重新检测'),
    ),
    status.error ? errorBlock(status.error, null, '连接失败') : null,
    h(
      'dl',
      { class: 'kv-grid' },
      kv('名称', status.name),
      kv('版本', status.version || '—'),
      kv('连接状态', connected ? '正常' : '异常'),
      kv('传输方式', `${status.transport || '—'} → ${status.effective_transport || '—'}`),
      kv('跳过 TLS 校验', status.tls_insecure_skip_verify ? '是' : '否'),
      kv('错误', status.error || '无'),
    ),
    h(
      'div',
      { class: 'detail-section' },
      h('h3', {}, `挂载订阅（${status.subscriptions?.length || 0}）`),
      renderAttachedSubscriptions(status.subscriptions),
    ),
  );
}

async function deleteRegistry(name) {
  const confirmed = await confirmDialog({
    title: '删除 Nacos 注册中心',
    message: `确认删除注册中心「${name}」？仍被订阅引用时服务端会返回 409 并保留配置。`,
    confirmLabel: '删除',
    danger: true,
  });
  if (!confirmed) {
    return;
  }
  try {
    await api.deleteRegistry(name);
    toast(`注册中心「${name}」已删除`, 'success');
    await refreshRoute({ spinner: false });
  } catch (error) {
    if (error.status !== 401) {
      toast(error.message || '删除失败', 'error');
    }
  }
}

/* ---------- 订阅 ---------- */

function renderSubscriptions() {
  if (!state.subscriptions.length) {
    return [
      h(
        'section',
        { class: 'card' },
        emptyState({
          iconName: 'subscription',
          title: '还没有订阅',
          description: '选择 Kong 集群与 Nacos 注册中心，指定服务列表或通配符自动发现即可开始同步。',
          actions: [
            h(
              'button',
              { type: 'button', class: 'btn btn-primary', onClick: handleNewSubscription },
              icon('plus'),
              '新建订阅',
            ),
          ],
        }),
      ),
    ];
  }
  const columns = [
    {
      label: '订阅',
      render: (sub) =>
        h(
          'div',
          { class: 'cell-content' },
          h(
            'div',
            { class: 'cell-title' },
            h('button', { type: 'button', class: 'link-button', onClick: () => openSubscriptionStatus(sub.name) }, sub.name),
            sub.enabled ? badge('synced', '启用') : badge('disabled', '已停用'),
          ),
          h(
            'div',
            { class: 'inline-meta' },
            sub.discover_all ? tag('通配符 *') : tag('显式服务'),
            sub.adopt_existing ? tag('adopt_existing') : null,
          ),
        ),
    },
    {
      label: '关联',
      render: (sub) =>
        h(
          'div',
          { class: 'cell-content' },
          h('div', { class: 'cell-code' }, `${sub.kong_cluster} → ${sub.registry}`),
          h('div', { class: 'cell-sub' }, `namespace: ${sub.namespace} · group: ${sub.group}`),
        ),
    },
    {
      label: '服务',
      render: (sub) => {
        const status = state.statuses.get(sub.name);
        if (sub.discover_all) {
          const discovered = status?.services?.length || 0;
          return h(
            'div',
            { class: 'cell-content' },
            h('div', { class: 'cell-title' }, tag('自动发现')),
            h('div', { class: 'cell-sub' }, discovered ? `已发现 ${discovered} 个服务` : '等待服务发现'),
          );
        }
        const services = sub.services || [];
        return h(
          'div',
          { class: 'cell-content' },
          h('div', { class: 'cell-title' }, `${services.length} 个服务`),
          h(
            'div',
            { class: 'cell-sub' },
            services
              .slice(0, 2)
              .map((item) => item.service)
              .join('、') + (services.length > 2 ? ' 等' : ''),
          ),
        );
      },
    },
    {
      label: '同步状态',
      render: (sub) => {
        if (!sub.enabled) {
          return h('div', { class: 'cell-content' }, badge('disabled', '已停用'), h('div', { class: 'cell-sub' }, '同步器已停止'));
        }
        const status = state.statuses.get(sub.name);
        if (!status) {
          return badge('pending', '加载中');
        }
        const services = status.services || [];
        const synced = services.filter((svc) => svc.state === 'synced').length;
        return h(
          'div',
          { class: 'cell-content' },
          badge(status.state || 'pending'),
          h(
            'div',
            { class: 'cell-sub' },
            services.length ? `${synced}/${services.length} 个服务已同步` : status.error || '暂无服务',
          ),
        );
      },
    },
    {
      label: '空宽限',
      render: (sub) => h('div', { class: 'cell-content' }, tag(graceLabel(sub.empty_grace_sec))),
    },
    {
      label: '操作',
      render: (sub) =>
        h(
          'div',
          { class: 'table-actions' },
          actionButton('activity', '详情', () => openSubscriptionStatus(sub.name)),
          actionButton('edit', '编辑', () => openSubscriptionForm(sub)),
          actionButton('trash', '删除', () => deleteSubscription(sub.name), 'danger'),
        ),
    },
  ];
  return [dataTable({ columns, rows: state.subscriptions })];
}

function openSubscriptionForm(existing) {
  const isEdit = Boolean(existing);
  const nameInput = h('input', {
    type: 'text',
    value: existing?.name || '',
    required: true,
    pattern: '[a-z0-9]([a-z0-9\\-]*[a-z0-9])?',
    placeholder: 'demo',
    autocomplete: 'off',
    disabled: isEdit,
  });
  const clusterSelect = h(
    'select',
    { required: true, disabled: isEdit },
    ...state.clusters.map((cluster) => option(cluster.name, `${cluster.name}${cluster.version ? ` · ${cluster.version}` : ''}`)),
  );
  if (existing) {
    clusterSelect.value = existing.kong_cluster;
  }
  const registrySelect = h(
    'select',
    { required: true, disabled: isEdit },
    ...state.registries.map((registry) =>
      option(registry.name, `${registry.name}${registry.version ? ` · ${registry.version}` : ''}`),
    ),
  );
  if (existing) {
    registrySelect.value = existing.registry;
  }
  const namespaceInput = h('input', {
    type: 'text',
    value: existing?.namespace || 'public',
    required: true,
    placeholder: 'public',
    autocomplete: 'off',
    disabled: isEdit,
  });
  const groupInput = h('input', {
    type: 'text',
    value: existing?.group || 'DEFAULT_GROUP',
    required: true,
    placeholder: 'DEFAULT_GROUP',
    autocomplete: 'off',
  });
  const graceInput = h('input', {
    type: 'number',
    min: '-1',
    step: '1',
    value: existing?.empty_grace_sec ?? 300,
    required: true,
  });
  const adoptCheckbox = h('input', { type: 'checkbox', checked: Boolean(existing?.adopt_existing) });
  const enabledCheckbox = h('input', { type: 'checkbox', checked: existing ? Boolean(existing.enabled) : true });

  const radioName = uniqueId('service-mode');
  const modeExplicit = h('input', {
    type: 'radio',
    name: radioName,
    value: 'explicit',
    checked: !existing?.discover_all,
  });
  const modeWildcard = h('input', {
    type: 'radio',
    name: radioName,
    value: 'wildcard',
    checked: Boolean(existing?.discover_all),
  });

  const servicesTextarea = h('textarea', {
    rows: '3',
    placeholder: 'demo-svc\nuser-svc',
    autocomplete: 'off',
  });
  const customUpstreams = h('input', { type: 'checkbox' });
  const serviceRows = h('div', { class: 'repeat-list' });
  function addServiceRow(service = '', upstream = '') {
    const serviceInput = h('input', {
      type: 'text',
      value: service,
      placeholder: '服务名',
      'aria-label': '服务名',
      autocomplete: 'off',
    });
    const upstreamInput = h('input', {
      type: 'text',
      value: upstream,
      placeholder: 'upstream 名（可选）',
      'aria-label': 'upstream 名',
      autocomplete: 'off',
    });
    const row = h(
      'div',
      { class: 'repeat-row service-row' },
      serviceInput,
      upstreamInput,
      h(
        'button',
        { type: 'button', class: 'icon-btn', 'aria-label': '删除此服务行', onClick: () => row.remove() },
        icon('trash', 16),
      ),
    );
    serviceRows.appendChild(row);
    return row;
  }

  if (existing && !existing.discover_all) {
    const services = existing.services || [];
    const hasCustom = services.some(
      (item) =>
        item.upstream && item.upstream !== deriveUpstream(existing.registry, existing.namespace, existing.group, item.service),
    );
    if (hasCustom) {
      customUpstreams.checked = true;
      for (const item of services) {
        const derived = deriveUpstream(existing.registry, existing.namespace, existing.group, item.service);
        addServiceRow(item.service, item.upstream && item.upstream !== derived ? item.upstream : '');
      }
    } else {
      servicesTextarea.value = services.map((item) => item.service).join('\n');
    }
  }

  const simpleArea = h(
    'div',
    { class: 'stack' },
    field({
      label: '服务列表（每行一个服务名）',
      input: servicesTextarea,
      hint: '例如 demo-svc、user-svc；upstream 名按 nacos.<registry>.<namespace>[.<group>].<service> 自动生成',
    }),
  );
  const customArea = h(
    'div',
    { class: 'stack' },
    h(
      'div',
      { class: 'field' },
      h('span', { class: 'field-label' }, '服务 → upstream 映射'),
      h('p', { class: 'field-hint' }, 'upstream 留空时按默认规则生成；可填写 Higress 风格如 demo-svc.DEFAULT_GROUP.public.nacos'),
      serviceRows,
      h(
        'div',
        {},
        h(
          'button',
          { type: 'button', class: 'btn btn-secondary btn-sm', onClick: () => addServiceRow().querySelector('input').focus() },
          icon('plus', 15),
          '添加服务',
        ),
      ),
    ),
  );
  const explicitArea = h(
    'div',
    { class: 'stack' },
    checkbox({
      label: '自定义 upstream 映射',
      input: customUpstreams,
      hint: '未勾选时提交服务名数组；勾选后提交服务名 → upstream 名映射',
    }),
    simpleArea,
    customArea,
  );
  function syncEditors() {
    simpleArea.hidden = customUpstreams.checked;
    customArea.hidden = !customUpstreams.checked;
  }
  customUpstreams.addEventListener('change', () => {
    if (customUpstreams.checked && serviceRows.children.length === 0) {
      parseServiceLines(servicesTextarea.value).forEach((line) => addServiceRow(line, ''));
    }
    syncEditors();
  });
  function syncMode() {
    explicitArea.hidden = modeWildcard.checked;
  }
  modeExplicit.addEventListener('change', syncMode);
  modeWildcard.addEventListener('change', syncMode);
  syncEditors();
  syncMode();

  const upstream = existing?.upstream_config || {};
  const algorithmInput = h('input', {
    type: 'text',
    value: upstream.algorithm || '',
    placeholder: 'round-robin',
    autocomplete: 'off',
  });
  const hashOnInput = h('input', {
    type: 'text',
    value: upstream.hash_on || '',
    placeholder: 'none',
    autocomplete: 'off',
  });
  const hashFallbackInput = h('input', {
    type: 'text',
    value: upstream.hash_fallback || '',
    placeholder: 'none',
    autocomplete: 'off',
  });
  const hashOnHeaderInput = h('input', {
    type: 'text',
    value: upstream.hash_on_header || '',
    placeholder: 'X-Custom-Header',
    autocomplete: 'off',
  });
  const hashFallbackHeaderInput = h('input', {
    type: 'text',
    value: upstream.hash_fallback_header || '',
    placeholder: 'X-Custom-Fallback',
    autocomplete: 'off',
  });
  const healthchecksInput = h(
    'textarea',
    { rows: '3', placeholder: '{\n  "active": { "type": "http", "http_path": "/health" }\n}', autocomplete: 'off' },
    upstream.healthchecks ? JSON.stringify(upstream.healthchecks, null, 2) : '',
  );

  const content = h(
    'div',
    { class: 'stack' },
    h(
      'div',
      { class: 'form-grid' },
      field({ label: '名称', input: nameInput, hint: '仅小写字母、数字和连字符，创建后不可修改' }),
      field({
        label: '空宽限（秒）',
        input: graceInput,
        hint: '-1 永不摘除；0 表示 5 秒复查后摘除；默认 300',
      }),
      field({
        label: 'Kong 集群',
        input: clusterSelect,
        hint: isEdit ? '创建后不可修改' : '目标 Kong 3.x 集群',
      }),
      field({
        label: 'Nacos 注册中心',
        input: registrySelect,
        hint: isEdit ? '创建后不可修改' : '实例来源注册中心',
      }),
      field({
        label: 'Namespace',
        input: namespaceInput,
        hint: isEdit ? '创建后不可修改' : '默认 public',
      }),
      field({
        label: 'Group',
        input: groupInput,
        hint: '默认 DEFAULT_GROUP；非默认 group 会进入自动 upstream 名',
      }),
    ),
    h(
      'div',
      { class: 'form-section' },
      h('div', { class: 'form-section-title' }, '服务范围'),
      h(
        'div',
        { class: 'radio-cards' },
        h(
          'label',
          { class: 'radio-card' },
          modeExplicit,
          h(
            'span',
            {},
            h('strong', {}, '显式服务'),
            h('small', {}, '指定一个或多个 Nacos 服务名，可选自定义 upstream 映射'),
          ),
        ),
        h(
          'label',
          { class: 'radio-card' },
          modeWildcard,
          h(
            'span',
            {},
            h('strong', {}, '通配符自动发现 (*)'),
            h('small', {}, '发现当前 namespace + group 下全部服务，自动跳过 consumers: 前缀'),
          ),
        ),
      ),
      explicitArea,
    ),
    h(
      'div',
      { class: 'field-full' },
      checkbox({
        label: '接管已有 upstream（adopt_existing）',
        input: adoptCheckbox,
        hint: '仅显式指定 upstream 名且 Kong 上已存在外部 upstream 时使用；会为 upstream 合并本订阅标签',
      }),
    ),
    h(
      'details',
      { class: 'details' },
      h('summary', {}, icon('info', 16), '高级 Kong Upstream 配置（可选）'),
      h(
        'div',
        { class: 'details-body' },
        h(
          'div',
          { class: 'form-grid' },
          field({ label: 'Algorithm', input: algorithmInput, hint: '如 round-robin、consistent-hashing；留空使用 Kong 默认' }),
          field({ label: 'Hash on', input: hashOnInput, hint: '如 none、consumer、ip、header、cookie' }),
          field({ label: 'Hash fallback', input: hashFallbackInput, hint: '如 none、consumer、ip' }),
          field({ label: 'Hash on header', input: hashOnHeaderInput, hint: 'hash_on=header 时使用' }),
          field({ label: 'Hash fallback header', input: hashFallbackHeaderInput, hint: 'hash_fallback=header 时使用' }),
          field({
            label: 'Healthchecks（JSON）',
            input: healthchecksInput,
            hint: '整块透传给 Kong upstream healthchecks；必须是 JSON 对象',
            full: true,
          }),
        ),
      ),
    ),
    h(
      'div',
      { class: 'field-full' },
      checkbox({ label: '启用订阅', input: enabledCheckbox, hint: '停用后同步器停止，Kong 保留最后一次同步结果' }),
    ),
  );

  openFormDialog({
    title: isEdit ? `编辑订阅 · ${existing.name}` : '新建订阅',
    subtitle: isEdit
      ? '可修改 group、services、空宽限与 upstream 配置；kong_cluster / registry / namespace 不可修改'
      : '选择 Kong 集群与 Nacos 注册中心，指定服务或通配符自动发现',
    size: 'dialog-lg',
    content,
    submitLabel: isEdit ? '保存修改' : '创建订阅',
    onSubmit: async () => {
      let servicesPayload;
      if (modeWildcard.checked) {
        servicesPayload = '*';
      } else if (!customUpstreams.checked) {
        const lines = parseServiceLines(servicesTextarea.value);
        if (!lines.length) {
          throw new Error('至少填写一个服务名');
        }
        servicesPayload = lines;
      } else {
        const rows = [...serviceRows.querySelectorAll('.service-row')];
        const map = {};
        const seen = new Set();
        for (const row of rows) {
          const inputs = row.querySelectorAll('input');
          const serviceName = inputs[0].value.trim();
          const upstreamName = inputs[1].value.trim();
          if (!serviceName && !upstreamName) {
            continue;
          }
          if (!serviceName) {
            throw new Error('自定义映射中存在未填写服务名的行');
          }
          if (seen.has(serviceName)) {
            throw new Error(`服务名重复：${serviceName}`);
          }
          seen.add(serviceName);
          map[serviceName] = upstreamName || null;
        }
        if (!Object.keys(map).length) {
          throw new Error('至少填写一个服务名');
        }
        servicesPayload = map;
      }
      const graceRaw = graceInput.value.trim();
      if (!/^-?\d+$/.test(graceRaw)) {
        throw new Error('空宽限必须为整数：-1 或 >= 0');
      }
      const grace = Number(graceRaw);
      if (grace < -1) {
        throw new Error('空宽限必须为 -1 或 >= 0');
      }
      const upstreamConfig = {};
      const upstreamFields = [
        ['algorithm', algorithmInput],
        ['hash_on', hashOnInput],
        ['hash_fallback', hashFallbackInput],
        ['hash_on_header', hashOnHeaderInput],
        ['hash_fallback_header', hashFallbackHeaderInput],
      ];
      for (const [key, input] of upstreamFields) {
        if (input.value.trim()) {
          upstreamConfig[key] = input.value.trim();
        }
      }
      const healthchecksRaw = healthchecksInput.value.trim();
      if (healthchecksRaw) {
        let parsed;
        try {
          parsed = JSON.parse(healthchecksRaw);
        } catch {
          throw new Error('healthchecks 必须是合法 JSON');
        }
        if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
          throw new Error('healthchecks 必须是 JSON 对象');
        }
        upstreamConfig.healthchecks = parsed;
      }
      const body = {
        kong_cluster: clusterSelect.value,
        registry: registrySelect.value,
        namespace: namespaceInput.value.trim(),
        group: groupInput.value.trim(),
        services: servicesPayload,
        adopt_existing: adoptCheckbox.checked,
        empty_grace_sec: grace,
        enabled: enabledCheckbox.checked,
        upstream_config: upstreamConfig,
      };
      if (!isEdit) {
        body.name = nameInput.value.trim();
      }
      return isEdit ? api.updateSubscription(existing.name, body) : api.createSubscription(body);
    },
    onSuccess: () => {
      toast(isEdit ? '订阅已更新' : '订阅已创建', 'success');
      refreshRoute({ spinner: false });
    },
  });
}

async function deleteSubscription(name) {
  const confirmed = await confirmDialog({
    title: '删除订阅',
    message: `确认删除订阅「${name}」？删除后同步器停止，Kong 上已有的 upstream 和 targets 会保留。`,
    confirmLabel: '删除',
    danger: true,
  });
  if (!confirmed) {
    return;
  }
  try {
    await api.deleteSubscription(name);
    toast(`订阅「${name}」已删除`, 'success');
    await refreshRoute({ spinner: false });
  } catch (error) {
    if (error.status !== 401) {
      toast(error.message || '删除失败', 'error');
    }
  }
}

function openSubscriptionStatus(name) {
  const sub = state.subscriptions.find((item) => item.name === name);
  const panel = openPanel({
    title: `订阅 · ${name}`,
    subtitle: sub ? `${sub.kong_cluster} → ${sub.registry} · ${sub.namespace} / ${sub.group}` : '同步状态与 Targets',
    drawer: true,
  });
  const reload = async (showLoading = false) => {
    if (!panel.dialog.open) {
      return;
    }
    if (showLoading) {
      panel.body.replaceChildren(loadingBlock('正在读取订阅状态…'));
    }
    try {
      const status = await api.getSubscriptionStatus(name);
      if (!panel.dialog.open) {
        return;
      }
      panel.body.replaceChildren(renderSubscriptionDetail(sub, status, reload));
    } catch (error) {
      if (error.status !== 401 && panel.dialog.open) {
        panel.body.replaceChildren(errorBlock(error.message, () => reload(true), '状态获取失败'));
      }
    }
  };
  reload(true);
}

function renderSubscriptionDetail(sub, status, reload) {
  const services = status.services || [];
  const disabled = sub ? sub.enabled === false : false;
  const subscriptionName = sub?.name || status.name;
  const afterSync = () => {
    reload(false);
    refreshRoute({ spinner: false });
  };
  const controls = h(
    'div',
    { class: 'panel-toolbar' },
    h(
      'div',
      { class: 'status-summary' },
      badge(disabled ? 'disabled' : status.state || 'pending'),
      h('span', { class: 'cell-sub' }, `${services.length} 个服务`),
    ),
    h(
      'div',
      { class: 'table-actions' },
      h(
        'button',
        { type: 'button', class: 'btn btn-secondary btn-sm', onClick: () => reload(false) },
        icon('refresh', 15),
        '刷新状态',
      ),
      syncButton({
        name: subscriptionName,
        services: null,
        disabled,
        label: '全部同步',
        onDone: afterSync,
      }),
    ),
  );
  const nodes = [controls];
  if (sub) {
    const metaChips = subscriptionChips(sub);
    nodes.push(
      h(
        'div',
        { class: 'subscription-meta-chips' },
        metaChips.filter(Boolean),
        sub.upstream_config && Object.keys(sub.upstream_config).length
          ? h('span', { class: 'cell-sub' }, `upstream_config: ${JSON.stringify(sub.upstream_config)}`)
          : null,
      ),
    );
  }
  if (status.error && !services.length) {
    nodes.push(errorBlock(status.error, null, '状态获取失败'));
  }
  if (!services.length) {
    const title = disabled ? '订阅已停用' : sub?.discover_all ? '尚未发现服务' : '暂无可同步服务';
    const description = disabled
      ? '启用订阅后同步器会重新启动，Kong 上最后一次同步结果会保留。'
      : sub?.discover_all
        ? '通配符订阅会在下一个发现周期拉取 Nacos 服务列表，发现服务后自动显示同步状态。'
        : '等待同步器完成首次对账。';
    nodes.push(
      h(
        'div',
        { class: 'card' },
        emptyState({ iconName: disabled ? 'info' : 'activity', title, description }),
      ),
    );
  } else {
    nodes.push(
      h(
        'div',
        { class: 'service-grid' },
        services.map((svc) => renderServiceCard(subscriptionName, sub, svc, reload, afterSync)),
      ),
    );
  }
  return h('div', { class: 'stack' }, ...nodes);
}

function renderServiceCard(subscriptionName, sub, svc, reload, afterSync) {
  const disabled = sub ? sub.enabled === false : false;
  const name = subscriptionName;
  const reasonRow = svc.reason ? h('div', { class: 'cell-sub' }, `原因：${reasonLabel(svc.reason)}（${svc.reason}）`) : null;
  const errorNode = svc.error
    ? h(
        'div',
        { class: 'service-error error-block', role: 'alert' },
        icon('alert'),
        h('div', { class: 'error-block-body' }, svc.error),
      )
    : null;
  return h(
    'article',
    { class: 'service-card' },
    h(
      'div',
      { class: 'service-head' },
      h(
        'div',
        { class: 'service-title' },
        h('div', { class: 'service-name' }, svc.service),
        h('div', { class: 'service-upstream' }, svc.upstream || '—'),
      ),
      h(
        'div',
        { class: 'service-actions' },
        badge(svc.state),
        syncButton({
          name,
          services: [svc.service],
          disabled,
          label: '同步此服务',
          onDone: afterSync,
        }),
      ),
    ),
    reasonRow,
    errorNode,
    h(
      'div',
      { class: 'service-meta' },
      h('span', {}, '期望 ', h('strong', {}, `${svc.desired?.length || 0}`)),
      h('span', {}, '实际 ', h('strong', {}, `${svc.actual?.length || 0}`)),
      h(
        'span',
        {},
        '最近对账 ',
        h('strong', { title: formatFullTime(svc.last_reconcile_at) }, formatTime(svc.last_reconcile_at)),
      ),
      h(
        'span',
        {},
        '最近成功 ',
        h('strong', { title: formatFullTime(svc.last_success_at) }, formatTime(svc.last_success_at)),
      ),
      svc.pending_writes ? h('span', {}, '待写 ', h('strong', {}, `${svc.pending_writes}`)) : null,
    ),
    h(
      'div',
      { class: 'targets-grid' },
      targetBox('期望 Targets（Nacos 实例）', svc.desired),
      targetBox('实际 Targets（Kong）', svc.actual, true),
    ),
  );
}

function renderAttachedSubscriptions(subscriptions) {
  if (!subscriptions || !subscriptions.length) {
    return h('p', { class: 'field-hint' }, '暂无挂载订阅');
  }
  return h(
    'div',
    { class: 'subscriptions-mini' },
    subscriptions.map((status) =>
      h(
        'div',
        { class: 'subscription-mini' },
        h(
          'div',
          { class: 'subscription-mini-head' },
          h(
            'button',
            { type: 'button', class: 'link-button', onClick: () => openSubscriptionStatus(status.name) },
            status.name,
          ),
          badge(status.state || 'pending'),
        ),
        status.services?.length
          ? h(
              'div',
              { class: 'inline-meta' },
              status.services.map((svc) =>
                h(
                  'button',
                  {
                    type: 'button',
                    class: 'tag',
                    title: `${svc.service} · ${svc.error || reasonLabel(svc.reason) || stateLabel(svc.state)}`,
                    onClick: () => openSubscriptionStatus(status.name),
                  },
                  svc.service,
                  ' · ',
                  stateLabel(svc.state),
                ),
              ),
            )
          : h('div', { class: 'cell-sub' }, status.error || '暂无服务状态'),
      ),
    ),
  );
}
