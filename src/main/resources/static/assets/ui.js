const SVG_NS = 'http://www.w3.org/2000/svg';
let idCounter = 0;

const STATE_LABELS = {
  synced: '已同步',
  pending: '等待中',
  empty: '空结果',
  draining: '摘流中',
  drained: '已摘除',
  error: '错误',
  unconfigured: '未配置凭据',
  disabled: '已停用',
};

const REASON_LABELS = {
  no_instances: '无可用实例',
  all_unhealthy: '全部实例不健康',
  all_disabled: '无有效实例',
  all_filtered: '实例全部为 mcp-bridge 资源，被过滤',
  readonly: '只读集群存在待写变更',
};

export function uniqueId(prefix = 'ui') {
  idCounter += 1;
  return `${prefix}-${idCounter}`;
}

export function h(tag, props = {}, ...children) {
  const element = document.createElement(tag);
  for (const [key, value] of Object.entries(props || {})) {
    if (value === null || value === undefined || value === false) {
      continue;
    }
    if (key === 'class') {
      element.className = value;
    } else if (key === 'dataset') {
      Object.assign(element.dataset, value);
    } else if (key === 'style' && typeof value === 'object') {
      Object.assign(element.style, value);
    } else if (key.startsWith('on') && typeof value === 'function') {
      element.addEventListener(key.slice(2).toLowerCase(), value);
    } else if (value === true) {
      element.setAttribute(key, '');
    } else {
      element.setAttribute(key, String(value));
    }
  }
  appendChildren(element, children);
  return element;
}

function appendChildren(parent, children) {
  for (const child of children) {
    if (child === null || child === undefined || child === false) {
      continue;
    }
    if (Array.isArray(child)) {
      appendChildren(parent, child);
    } else if (child instanceof Node) {
      parent.appendChild(child);
    } else {
      parent.appendChild(document.createTextNode(String(child)));
    }
  }
}

export function icon(name, size = 18, extraClass = '') {
  const svg = document.createElementNS(SVG_NS, 'svg');
  svg.setAttribute('class', `icon${extraClass ? ` ${extraClass}` : ''}`);
  svg.setAttribute('width', String(size));
  svg.setAttribute('height', String(size));
  svg.setAttribute('aria-hidden', 'true');
  svg.setAttribute('focusable', 'false');
  const use = document.createElementNS(SVG_NS, 'use');
  use.setAttribute('href', `#icon-${name}`);
  svg.appendChild(use);
  return svg;
}

export function stateLabel(state) {
  return STATE_LABELS[state] || state || '未知';
}

export function reasonLabel(reason) {
  if (!reason) {
    return '';
  }
  return REASON_LABELS[reason] || reason;
}

export function badge(state, label) {
  const value = state || 'neutral';
  return h(
    'span',
    { class: `badge badge-${value}`, title: state ? `${state}${label ? ` · ${label}` : ''}` : '' },
    h('span', { class: 'badge-dot', 'aria-hidden': 'true' }),
    label || stateLabel(state),
  );
}

export function tag(text, title = '') {
  return h('span', { class: 'tag', title }, text);
}

export function field({ label, input, hint, full = false }) {
  if (!input.id) {
    input.id = uniqueId('field');
  }
  return h(
    'div',
    { class: `field${full ? ' field-full' : ''}` },
    h('label', { for: input.id }, label),
    input,
    hint ? h('p', { class: 'field-hint' }, hint) : null,
  );
}

export function checkbox({ label, input, hint }) {
  if (!input.id) {
    input.id = uniqueId('check');
  }
  return h(
    'label',
    { class: 'checkbox-row', for: input.id },
    input,
    h('span', {}, label, hint ? h('small', {}, hint) : null),
  );
}

export function dataTable({ columns, rows, empty = null }) {
  if (!rows || rows.length === 0) {
    return empty || emptyState({ title: '暂无数据', description: '当前没有可展示的记录。' });
  }
  const table = h('table', { class: 'data-table' });
  table.appendChild(
    h(
      'thead',
      {},
      h(
        'tr',
        {},
        ...columns.map((column) => h('th', { scope: 'col' }, column.label)),
      ),
    ),
  );
  const tbody = h('tbody');
  for (const row of rows) {
    const tr = h('tr');
    for (const column of columns) {
      const content = typeof column.render === 'function' ? column.render(row) : row[column.key] ?? '—';
      tr.appendChild(
        h(
          'td',
          { 'data-label': column.label, class: column.className || '' },
          h('div', { class: 'cell-content' }, content),
        ),
      );
    }
    tbody.appendChild(tr);
  }
  table.appendChild(tbody);
  return h('div', { class: 'table-wrap' }, table);
}

export function emptyState({ iconName = 'info', title, description, actions = [] }) {
  return h(
    'div',
    { class: 'empty-state' },
    h('div', { class: 'empty-icon' }, icon(iconName, 25)),
    h('h3', {}, title),
    description ? h('p', {}, description) : null,
    actions.length ? h('div', { class: 'empty-actions' }, actions) : null,
  );
}

export function errorBlock(message, onRetry, title = '加载失败') {
  return h(
    'div',
    { class: 'error-block', role: 'alert' },
    icon('alert'),
    h(
      'div',
      { class: 'error-block-body' },
      h('div', { class: 'error-block-title' }, title),
      h('div', {}, message || '请求失败'),
    ),
    onRetry
      ? h('button', { type: 'button', class: 'btn btn-secondary btn-sm', onClick: onRetry }, '重试')
      : null,
  );
}

export function loadingBlock(text = '加载中…') {
  return h(
    'div',
    { class: 'loading-inline', role: 'status' },
    h('span', { class: 'spinner', 'aria-hidden': 'true' }),
    text,
  );
}

export function pageLoading() {
  return h(
    'div',
    { class: 'loading-page' },
    h(
      'div',
      { class: 'loading-cards' },
      h('div', { class: 'loading-card' }),
      h('div', { class: 'loading-card' }),
      h('div', { class: 'loading-card' }),
      h('div', { class: 'loading-card' }),
    ),
    h(
      'div',
      { class: 'card loading-block' },
      h('div', { class: 'loading-line short' }),
      h('div', { class: 'loading-line wide' }),
      h('div', { class: 'loading-line' }),
      h('div', { class: 'loading-line wide' }),
    ),
  );
}

export function formatTime(value, relative = true) {
  if (!value) {
    return '—';
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return String(value);
  }
  if (relative) {
    const seconds = Math.round((Date.now() - date.getTime()) / 1000);
    if (seconds >= 0 && seconds < 5) {
      return '刚刚';
    }
    if (seconds >= 5 && seconds < 60) {
      return `${seconds} 秒前`;
    }
    if (seconds >= 60 && seconds < 3600) {
      return `${Math.floor(seconds / 60)} 分钟前`;
    }
    if (seconds >= 3600 && seconds < 86400) {
      return `${Math.floor(seconds / 3600)} 小时前`;
    }
  }
  return date.toLocaleString('zh-CN', {
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hour12: false,
  });
}

export function formatFullTime(value) {
  if (!value) {
    return '';
  }
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? String(value) : date.toLocaleString('zh-CN', { hour12: false });
}

export function toast(message, type = 'info') {
  const openDialog = [...document.querySelectorAll('dialog[open]')].pop();
  let stack;
  if (openDialog) {
    stack = openDialog.querySelector('.toast-stack');
    if (!stack) {
      stack = h('div', { class: 'toast-stack', 'aria-live': 'polite' });
      openDialog.appendChild(stack);
    }
  } else {
    stack = document.getElementById('toast-root');
  }
  if (!stack) {
    stack = h('div', { class: 'toast-stack' });
    document.body.appendChild(stack);
  }
  const iconName = type === 'success' ? 'check' : type === 'error' ? 'alert' : 'info';
  const toastEl = h(
    'div',
    { class: `toast toast-${type}`, role: type === 'error' ? 'alert' : 'status' },
    icon(iconName),
    h('span', { class: 'toast-message' }, message),
    h(
      'button',
      { type: 'button', class: 'toast-close', 'aria-label': '关闭通知', onClick: () => toastEl.remove() },
      icon('x', 14),
    ),
  );
  stack.appendChild(toastEl);
  window.setTimeout(() => {
    toastEl.classList.add('toast-out');
    window.setTimeout(() => toastEl.remove(), 190);
  }, 4200);
}

function createDialog(extraClass = '') {
  const dialog = h('dialog', { class: `dialog ${extraClass}`.trim() });
  document.body.appendChild(dialog);
  dialog.addEventListener('click', (event) => {
    if (event.target === dialog) {
      dialog.close();
    }
  });
  dialog.addEventListener('close', () => dialog.remove());
  return dialog;
}

export function openFormDialog({
  title,
  subtitle,
  size = '',
  content,
  submitLabel = '保存',
  danger = false,
  onSubmit,
  onSuccess,
}) {
  const dialog = createDialog(size);
  const errorBox = h('div', { class: 'form-error', role: 'alert', hidden: true });
  const closeBtn = h(
    'button',
    { type: 'button', class: 'icon-btn', 'aria-label': '关闭', onClick: () => dialog.close() },
    icon('x'),
  );
  const cancelBtn = h('button', { type: 'button', class: 'btn btn-secondary' }, '取消');
  const submitBtn = h(
    'button',
    { type: 'submit', class: `btn ${danger ? 'btn-danger-solid' : 'btn-primary'}` },
    submitLabel,
  );
  const form = h(
    'form',
    { class: 'dialog-form' },
    h(
      'header',
      { class: 'dialog-header' },
      h(
        'div',
        {},
        h('h2', { class: 'dialog-title' }, title),
        subtitle ? h('p', { class: 'dialog-subtitle' }, subtitle) : null,
      ),
      closeBtn,
    ),
    h('div', { class: 'dialog-body' }, errorBox, content),
    h('footer', { class: 'dialog-footer' }, cancelBtn, submitBtn),
  );
  dialog.appendChild(form);
  cancelBtn.addEventListener('click', () => dialog.close());
  let submitting = false;
  form.addEventListener('submit', async (event) => {
    event.preventDefault();
    if (submitting) {
      return;
    }
    submitting = true;
    errorBox.hidden = true;
    errorBox.textContent = '';
    submitBtn.disabled = true;
    cancelBtn.disabled = true;
    closeBtn.disabled = true;
    const originalLabel = submitBtn.textContent;
    submitBtn.textContent = '处理中…';
    try {
      const result = await onSubmit({
        form,
        close: () => dialog.close(),
        setError: (message) => {
          errorBox.textContent = message || '';
          errorBox.hidden = !message;
        },
      });
      if (dialog.open) {
        dialog.close();
      }
      if (typeof onSuccess === 'function') {
        onSuccess(result);
      }
    } catch (error) {
      errorBox.textContent = (error && error.message) || '操作失败';
      errorBox.hidden = false;
    } finally {
      submitting = false;
      submitBtn.disabled = false;
      cancelBtn.disabled = false;
      closeBtn.disabled = false;
      submitBtn.textContent = originalLabel;
    }
  });
  dialog.showModal();
  const first = form.querySelector(
    'input:not([type="hidden"]):not([disabled]):not([type="checkbox"]):not([type="radio"]), select, textarea',
  );
  if (first) {
    window.setTimeout(() => first.focus(), 0);
  }
  return { dialog, form, close: () => dialog.close() };
}

export function openPanel({ title, subtitle, drawer = false, size = '' }) {
  const dialog = createDialog(`${drawer ? 'drawer' : ''} ${size}`.trim());
  const titleEl = h('h2', { class: 'dialog-title' }, title);
  const subtitleEl = subtitle ? h('p', { class: 'dialog-subtitle' }, subtitle) : null;
  const closeBtn = h(
    'button',
    { type: 'button', class: 'icon-btn', 'aria-label': '关闭', onClick: () => dialog.close() },
    icon('x'),
  );
  const body = h('div', { class: 'dialog-body panel-body' });
  const panel = h(
    'div',
    { class: 'dialog-form' },
    h('header', { class: 'dialog-header' }, h('div', {}, titleEl, subtitleEl), closeBtn),
    body,
  );
  dialog.appendChild(panel);
  dialog.showModal();
  return { dialog, body, close: () => dialog.close() };
}

export function confirmDialog({ title, message, confirmLabel = '确认', danger = false }) {
  return new Promise((resolve) => {
    let settled = false;
    const finish = (value) => {
      if (!settled) {
        settled = true;
        resolve(value);
      }
    };
    const dialog = createDialog('dialog-sm');
    const close = () => dialog.close();
    const cancelBtn = h('button', { type: 'button', class: 'btn btn-secondary' }, '取消');
    const confirmBtn = h(
      'button',
      { type: 'button', class: `btn ${danger ? 'btn-danger-solid' : 'btn-primary'}` },
      confirmLabel,
    );
    cancelBtn.addEventListener('click', close);
    confirmBtn.addEventListener('click', () => {
      finish(true);
      close();
    });
    dialog.addEventListener('close', () => finish(false));
    dialog.appendChild(
      h(
        'div',
        { class: 'dialog-form' },
        h(
          'header',
          { class: 'dialog-header' },
          h('div', {}, h('h2', { class: 'dialog-title' }, title)),
          h('button', { type: 'button', class: 'icon-btn', 'aria-label': '关闭', onClick: close }, icon('x')),
        ),
        h('div', { class: 'dialog-body' }, h('p', { class: 'confirm-message' }, message)),
        h('footer', { class: 'dialog-footer' }, cancelBtn, confirmBtn),
      ),
    );
    dialog.showModal();
    window.setTimeout(() => (danger ? cancelBtn : confirmBtn).focus(), 0);
  });
}
