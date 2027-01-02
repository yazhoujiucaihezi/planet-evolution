// 星球演化 · 前端逻辑（Civ VI 皇家海军蓝鎏金 HUD + 真实数值地形 + 五纪四脉科技树）
const MAJOR_THRESHOLD = 60;
let maxGameYear = 3000;
let endlessMode = false;
const MAX_EVENTS_SHOWN = 200;
const BATCH_YEARS = 50;
let eventFilter = 'mine'; // 'mine' | 'major' | 'all'
let _silentSeedEvents = true;
let _timelapseActive = false;
let _lastToastMs = 0;
let _lastPeriodicSyncMs = 0;
let _activeInteractiveEventId = null;
let _pausedForInteractive = false;
const AUTO_REFRESH_INTERVAL_MS = 3000;
const NARRATIVE_POLL_INTERVAL_MS = 1000;
const NARRATIVE_POLL_TIMES = 5;
const SYNC_INTERVAL_MS = 1000;
const TECH_RING_CIRCUMFERENCE = 2 * Math.PI * 28; // r = 28 -> 175.93
const SVG_NS = 'http://www.w3.org/2000/svg';

const RARITY_LABELS = {
  CIVILIZATION_BIRTH: '文明诞生',
  DISASTER: '灾害',
  WAR: '战争',
  TECH_BREAKTHROUGH: '科技突破',
  EXTINCTION: '文明灭亡',
  AI_NARRATIVE: 'AI叙事',
  AI_EVENT: '世界事件',
};

// 会话与联机状态
let sessionId = localStorage.getItem('planet_session_id');
let playerCivId = null;
let playerName = localStorage.getItem('planet_player_name') || '';
let onlineCount = 1;
let lastWorldYear = 0;
let lastWorldState = null;
let lastDiplomacy = null;
let lastRegions = [];

// 画质与性能模式：smooth（默认，轻薄本推荐）/ refined（精致全特效）
const GFX_MODE_STORAGE_KEY = 'planet_graphics_mode';
let graphicsMode = (localStorage.getItem(GFX_MODE_STORAGE_KEY) === 'refined') ? 'refined' : 'smooth';
let _mainMapDomInitialized = false;
let _mainMapRegionEls = [];
let _regionCentersReady = false;
let _lastMainMapSig = '';
let _miniMapDomInitialized = false;
let _miniMapRegionEls = [];
let _miniViewportRect = null;
let _lastMiniMapSig = '';
let _isMapDragging = false;
let _viewRafPending = false;
let _panIdleTimer = null;
let _lastSyncCallMs = 0;

function isSmoothMode() {
  return graphicsMode === 'smooth';
}

function invalidateMapCache() {
  _lastMainMapSig = '';
  _lastMiniMapSig = '';
}

function updateGraphicsModeUi() {
  const smoothBtn = $('gfxModeSmooth');
  const refinedBtn = $('gfxModeRefined');
  const desc = $('gfxModeDesc');
  const smooth = isSmoothMode();
  if (smoothBtn) smoothBtn.classList.toggle('active', smooth);
  if (refinedBtn) refinedBtn.classList.toggle('active', !smooth);
  if (desc) {
    desc.textContent = smooth
      ? '当前：流畅模式（轻薄本/核显推荐）。纯矢量地形色块、关闭 SVG 滤镜与装饰纹理、单层描边、精简动画，拖动与缩放最省资源。'
      : '当前：精致模式。保留手绘地形纹理、羊皮纸迷雾、经纬网与罗盘、双层疆界及全特效（拖动/缩放时自动暂停阴影以保流畅）。';
  }
}

function applyGraphicsMode(mode, persist = true) {
  graphicsMode = mode === 'refined' ? 'refined' : 'smooth';
  if (persist) {
    try { localStorage.setItem(GFX_MODE_STORAGE_KEY, graphicsMode); } catch (e) { /* ignore */ }
  }
  document.body.classList.toggle('gfx-smooth', graphicsMode === 'smooth');
  document.body.classList.toggle('gfx-refined', graphicsMode === 'refined');
  updateGraphicsModeUi();
  invalidateMapCache();

  const oceanRect = $('mapOceanRect');
  if (oceanRect) {
    oceanRect.setAttribute('fill', graphicsMode === 'smooth' ? '#142c42' : 'url(#oceanGrad)');
  }
  if (Array.isArray(lastRegions) && lastRegions.length > 0 && mapSvgSource) {
    renderMiniMap(lastRegions, true);
    renderMainMap(lastRegions, true);
  }
}

const $ = (id) => document.getElementById(id);

/** HTML 转义：所有动态文本进入 innerHTML 前必须经过此函数。 */
function escapeHtml(value) {
  if (value === null || value === undefined) return '';
  return String(value)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

function showError(message) {
  const box = $('error');
  if (!box) return;
  box.classList.remove('notice-bar');
  box.textContent = message;
  box.hidden = !message;
}

let noticeTimer = null;

function showNotice(message, durationMs = 2200) {
  const box = $('error');
  if (!box) return;
  box.classList.add('notice-bar');
  box.textContent = message;
  box.hidden = !message;
  if (noticeTimer !== null) clearTimeout(noticeTimer);
  noticeTimer = setTimeout(() => {
    noticeTimer = null;
    box.classList.remove('notice-bar');
    box.textContent = '';
    box.hidden = true;
  }, durationMs);
}

function num(value) {
  return Number(value).toLocaleString('zh-CN');
}

async function api(path, options) {
  const response = await fetch(path, options);
  if (!response.ok) {
    const err = new Error(`${path} 返回 ${response.status}`);
    err.status = response.status;
    throw err;
  }
  return response.status === 204 ? null : response.json();
}

function post(path, body) {
  return api(path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body || {}),
  });
}

function withSession(path) {
  if (!sessionId) return path;
  const sep = path.includes('?') ? '&' : '?';
  return `${path}${sep}sessionId=${encodeURIComponent(sessionId)}`;
}

// ==================== 多槽位存档管理模态框（对接 /api/saves） ====================

function setSaveStatusText(message, kind) {
  const el = $('saveSlotsStatus');
  if (!el) return;
  el.textContent = message || '';
  el.classList.remove('ai-status-ok', 'ai-status-err');
  if (kind === 'ok') el.classList.add('ai-status-ok');
  else if (kind === 'err') el.classList.add('ai-status-err');
}

function formatSaveTimestamp(raw) {
  if (!raw) return '-';
  const d = new Date(raw);
  if (Number.isNaN(d.getTime())) return String(raw);
  return d.toLocaleString('zh-CN', { hour12: false });
}

function renderSaveSlotsList(slots) {
  const list = $('saveSlotsList');
  if (!list) return;
  list.textContent = '';

  const items = Array.isArray(slots) ? slots : [];
  if (items.length === 0) {
    const empty = document.createElement('li');
    empty.className = 'save-empty';
    empty.textContent = '暂无 SQLite 存档，点击上方「保存新档」创建第一份档案。';
    list.appendChild(empty);
    return;
  }

  for (const slot of items) {
    if (!slot) continue;
    const li = document.createElement('li');
    li.className = 'save-slot-card';

    const info = document.createElement('div');
    info.className = 'save-slot-info';

    const title = document.createElement('div');
    title.className = 'save-slot-title';
    title.textContent = `${slot.name || ('存档 #' + slot.id)}`;

    const meta = document.createElement('div');
    meta.className = 'save-slot-meta';
    const yearText = typeof slot.year === 'number' ? `Y${num(slot.year)}` : 'Y?';
    const eraText = slot.era || '未知时代';
    const civText = typeof slot.civCount === 'number' ? `${slot.civCount} 个文明` : '- 文明';
    meta.textContent = `#${slot.id} · ${yearText} · ${eraText} · ${civText} · ${formatSaveTimestamp(slot.createdAt)}`;

    info.appendChild(title);
    info.appendChild(meta);

    const actions = document.createElement('div');
    actions.className = 'save-slot-actions';

    const loadBtn = document.createElement('button');
    loadBtn.type = 'button';
    loadBtn.className = 'btn-primary-gold';
    loadBtn.textContent = '读取';
    loadBtn.addEventListener('click', () => loadSaveSlot(slot));

    const delBtn = document.createElement('button');
    delBtn.type = 'button';
    delBtn.className = 'btn-war-sm';
    delBtn.textContent = '删除';
    delBtn.addEventListener('click', () => deleteSaveSlot(slot));

    actions.appendChild(loadBtn);
    actions.appendChild(delBtn);

    li.appendChild(info);
    li.appendChild(actions);
    list.appendChild(li);
  }
}

async function fetchSaveSlots() {
  setSaveStatusText('正在读取存档列表…', '');
  try {
    const slots = await api('/api/saves', { cache: 'no-store' });
    renderSaveSlotsList(slots);
    setSaveStatusText(`共 ${Array.isArray(slots) ? slots.length : 0} 份存档（SQLite 本地持久化）。`, '');
  } catch (err) {
    renderSaveSlotsList([]);
    setSaveStatusText('存档接口暂不可用：' + err.message, 'err');
    if (err && err.status === 404) {
      showNotice('多槽位存档接口尚未就绪（404）', 3000);
    }
  }
}

async function openSaveSlotsModal() {
  const modal = $('saveSlotsModal');
  if (!modal) return;
  modal.hidden = false;
  await fetchSaveSlots();
  setTimeout(() => $('saveSlotName')?.focus(), 30);
}

function closeSaveSlotsModal() {
  const modal = $('saveSlotsModal');
  if (modal) modal.hidden = true;
}

async function createSaveSlotAction() {
  const input = $('saveSlotName');
  const btn = $('createSaveSlot');
  const name = input ? input.value.trim() : '';
  if (btn) btn.disabled = true;
  setSaveStatusText('正在写入存档…', '');
  try {
    const res = await post('/api/saves', { name });
    if (res && res.ok) {
      if (input) input.value = '';
      const slotName = (res.slot && res.slot.name) || name || '新存档';
      setSaveStatusText(`✓ 已保存「${slotName}」`, 'ok');
      showNotice(`已保存：${slotName}`, 2500);
      await fetchSaveSlots();
    } else {
      const msg = (res && (res.message || res.error)) || '保存失败';
      setSaveStatusText('✗ ' + msg, 'err');
      showError('保存存档失败：' + msg);
    }
  } catch (err) {
    setSaveStatusText('✗ 保存失败：' + err.message, 'err');
    showError('保存存档失败：' + err.message);
  } finally {
    if (btn) btn.disabled = false;
  }
}

async function loadSaveSlot(slot) {
  const label = slot.name || ('存档 #' + slot.id);
  const ok = await openConfirmModal(
    `读取存档：${label}`,
    `确认读取「${label}」（Y${slot.year ?? '?'} · ${slot.era || '未知时代'}）？当前世界状态将被覆盖。`,
    '立即读取',
    '取消'
  );
  if (!ok) return;

  setSaveStatusText(`正在读取「${label}」…`, '');
  try {
    const res = await post(`/api/saves/${encodeURIComponent(slot.id)}/load`, {});
    if (res && res.ok) {
      closeSaveSlotsModal();
      hasAutoCenteredOnPlayer = false;
      showNotice(res.message || `已读取存档「${label}」`, 3500);
      await Promise.all([refresh(), refreshTechRingSilently()]);
      if (!$('techPanel').hidden) await loadTechTree();
      notifyWorldReset();
    } else {
      const msg = (res && (res.message || res.error)) || '读取失败';
      setSaveStatusText('✗ ' + msg, 'err');
      showError('读取存档失败：' + msg);
    }
  } catch (err) {
    setSaveStatusText('✗ 读取失败：' + err.message, 'err');
    showError('读取存档失败：' + err.message);
  }
}

async function deleteSaveSlot(slot) {
  const label = slot.name || ('存档 #' + slot.id);
  const ok = await openConfirmModal(
    `删除存档：${label}`,
    `确认永久删除存档「${label}」？此操作不可撤销。`,
    '确认删除',
    '取消'
  );
  if (!ok) return;

  try {
    const res = await api(`/api/saves/${encodeURIComponent(slot.id)}`, { method: 'DELETE' });
    if (res && res.ok) {
      showNotice(res.message || `已删除存档「${label}」`, 2500);
      await fetchSaveSlots();
    } else {
      const msg = (res && (res.message || res.error)) || '删除失败';
      setSaveStatusText('✗ ' + msg, 'err');
      showError('删除存档失败：' + msg);
    }
  } catch (err) {
    setSaveStatusText('✗ 删除失败：' + err.message, 'err');
    showError('删除存档失败：' + err.message);
  }
}

function bindSaveSlotsModal() {
  $('openSaveSlots').addEventListener('click', openSaveSlotsModal);
  $('closeSaveSlots').addEventListener('click', closeSaveSlotsModal);
  $('saveSlotsModal').addEventListener('click', (e) => {
    if (e.target === $('saveSlotsModal')) closeSaveSlotsModal();
  });
  $('createSaveSlot').addEventListener('click', createSaveSlotAction);
  $('saveSlotName').addEventListener('keydown', (e) => {
    if (e.key === 'Enter') {
      e.preventDefault();
      createSaveSlotAction();
    }
  });
}

// ==================== 通用游戏内模态框（替代原生 prompt / confirm） ====================

let _modalResolve = null;

function closeAppModal(result) {
  const modal = $('appModal');
  if (modal) modal.hidden = true;
  if (_modalResolve) {
    const fn = _modalResolve;
    _modalResolve = null;
    fn(result);
  }
}

function setupModalShell({ title, message, confirmText = '确定', cancelText = '取消', showCancel = true }) {
  const modal = $('appModal');
  $('appModalTitle').textContent = title || '提示';
  $('appModalMessage').textContent = message || '';
  $('appModalBody').textContent = '';
  const okBtn = $('appModalConfirm');
  const cancelBtn = $('appModalCancel');
  okBtn.textContent = confirmText;
  cancelBtn.textContent = cancelText;
  cancelBtn.hidden = !showCancel;
  modal.hidden = false;
  return { modal, body: $('appModalBody'), okBtn, cancelBtn };
}

function openConfirmModal(title, message, confirmText = '确定', cancelText = '取消') {
  return new Promise((resolve) => {
    _modalResolve = resolve;
    const { okBtn } = setupModalShell({ title, message, confirmText, cancelText });
    okBtn.onclick = () => closeAppModal(true);
    $('appModalCancel').onclick = () => closeAppModal(false);
    $('appModalClose').onclick = () => closeAppModal(false);
    okBtn.focus();
  });
}

function openInputModal(title, message, placeholder = '', defaultValue = '') {
  return new Promise((resolve) => {
    _modalResolve = resolve;
    const { body, okBtn } = setupModalShell({ title, message, confirmText: '进入世界', cancelText: '匿名加入' });
    const input = document.createElement('input');
    input.type = 'text';
    input.placeholder = placeholder;
    input.value = defaultValue;
    body.appendChild(input);

    const submit = () => closeAppModal(input.value.trim() || defaultValue || '匿名');
    okBtn.onclick = submit;
    $('appModalCancel').onclick = () => closeAppModal(null);
    $('appModalClose').onclick = () => closeAppModal(null);
    input.addEventListener('keydown', (e) => {
      if (e.key === 'Enter') { e.preventDefault(); submit(); }
    });
    setTimeout(() => input.focus(), 30);
  });
}

function openChoiceModal(title, message, choices) {
  return new Promise((resolve) => {
    _modalResolve = resolve;
    const { body, okBtn } = setupModalShell({ title, message, confirmText: '确定', cancelText: '取消' });
    let selected = choices && choices.length > 0 ? choices[0].value : null;

    const list = document.createElement('div');
    list.className = 'modal-choice-list';
    for (const c of choices || []) {
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'modal-choice-btn' + (c.value === selected ? ' selected' : '');

      const labelSpan = document.createElement('span');
      labelSpan.textContent = c.label;
      btn.appendChild(labelSpan);

      if (c.sub) {
        const subSpan = document.createElement('span');
        subSpan.className = 'modal-choice-sub';
        subSpan.textContent = c.sub;
        btn.appendChild(subSpan);
      }

      btn.addEventListener('click', () => {
        selected = c.value;
        list.querySelectorAll('.modal-choice-btn').forEach((b) => b.classList.remove('selected'));
        btn.classList.add('selected');
      });
      btn.addEventListener('dblclick', () => closeAppModal(c.value));
      list.appendChild(btn);
    }
    body.appendChild(list);

    okBtn.onclick = () => closeAppModal(selected);
    $('appModalCancel').onclick = () => closeAppModal(null);
    $('appModalClose').onclick = () => closeAppModal(null);
  });
}

// ==================== AI 模型设置模态框（对接 /api/ai/*） ====================

const DEFAULT_AI_PROVIDERS = [
  { id: 'deepseek', label: 'DeepSeek', defaultBaseUrl: 'https://api.deepseek.com/v1', defaultFastModel: 'deepseek-chat', defaultSmartModel: 'deepseek-reasoner', requiresKey: true },
  { id: 'minimax', label: 'MiniMax', defaultBaseUrl: 'https://api.minimax.chat/v1', defaultFastModel: 'MiniMax-M2.5', defaultSmartModel: 'MiniMax-M2.5', requiresKey: true },
  { id: 'siliconflow', label: 'SiliconFlow', defaultBaseUrl: 'https://api.siliconflow.cn/v1', defaultFastModel: 'Qwen/Qwen2.5-7B-Instruct', defaultSmartModel: 'Qwen/Qwen2.5-72B-Instruct', requiresKey: true },
  { id: 'openai', label: 'OpenAI / Custom', defaultBaseUrl: 'https://api.openai.com/v1', defaultFastModel: 'gpt-4o-mini', defaultSmartModel: 'gpt-4o', requiresKey: true },
  { id: 'ollama', label: 'Ollama (本地)', defaultBaseUrl: 'http://127.0.0.1:11434/v1', defaultFastModel: 'qwen2.5:7b', defaultSmartModel: 'qwen2.5:14b', requiresKey: false },
];

let aiProvidersCatalog = DEFAULT_AI_PROVIDERS.slice();
let aiLastSettings = null;

function setAiStatusText(message, kind) {
  const el = $('aiSettingsStatus');
  if (!el) return;
  el.textContent = message || '';
  el.classList.remove('ai-status-ok', 'ai-status-err');
  if (kind === 'ok') el.classList.add('ai-status-ok');
  else if (kind === 'err') el.classList.add('ai-status-err');
}

function populateAiProviderSelect(providers, selectedId) {
  const sel = $('aiProvider');
  if (!sel) return;
  const list = Array.isArray(providers) && providers.length > 0 ? providers : DEFAULT_AI_PROVIDERS;
  aiProvidersCatalog = list;
  sel.textContent = '';
  for (const p of list) {
    const opt = document.createElement('option');
    opt.value = p.id;
    opt.textContent = p.label || p.id;
    sel.appendChild(opt);
  }
  if (selectedId && list.some((p) => p.id === selectedId)) {
    sel.value = selectedId;
  }
}

function updateAiKeyHints(settings) {
  const hint = $('aiKeyHint');
  const clearBtn = $('aiClearKey');
  const keyInput = $('aiApiKey');
  const providerObj = aiProvidersCatalog.find((p) => p.id === $('aiProvider').value);
  const requiresKey = providerObj ? providerObj.requiresKey !== false : true;
  const hasKey = Boolean(settings && settings.hasApiKey);
  const masked = (settings && settings.apiKeyMasked) || '';

  if (clearBtn) clearBtn.hidden = !hasKey;
  if (keyInput) {
    keyInput.value = '';
    if (hasKey) {
      keyInput.placeholder = `已配置 ${masked || '***'}，留空保持不变`;
    } else if (!requiresKey) {
      keyInput.placeholder = '本地模型无需 API Key（可留空）';
    } else {
      keyInput.placeholder = '输入 API Key';
    }
  }
  if (hint) {
    if (hasKey) hint.textContent = `已配置 ${masked || '***'}，留空保持不变`;
    else if (!requiresKey) hint.textContent = '当前服务商免密钥（本地部署）';
    else hint.textContent = '尚未配置 API Key';
  }
}

function applyAiSettingsToForm(settings) {
  aiLastSettings = settings || null;
  if (settings && Array.isArray(settings.providers) && settings.providers.length > 0) {
    populateAiProviderSelect(settings.providers, settings.provider);
  } else {
    populateAiProviderSelect(aiProvidersCatalog, settings && settings.provider);
  }
  const providerObj = aiProvidersCatalog.find((p) => p.id === $('aiProvider').value) || DEFAULT_AI_PROVIDERS[0];
  $('aiBaseUrl').value = (settings && settings.baseUrl) || providerObj.defaultBaseUrl || '';
  $('aiFastModel').value = (settings && settings.fastModel) || providerObj.defaultFastModel || '';
  $('aiSmartModel').value = (settings && settings.smartModel) || providerObj.defaultSmartModel || '';
  const timeoutVal = settings && typeof settings.timeoutSeconds === 'number' ? settings.timeoutSeconds : 25;
  $('aiTimeoutSeconds').value = String(Math.max(5, Math.min(120, Math.round(timeoutVal))));
  updateAiKeyHints(settings);
}

async function openAiSettingsModal() {
  updateGraphicsModeUi();
  $('aiSettingsModal').hidden = false;
  setAiStatusText('正在加载服务端 AI 配置…', '');
  try {
    const data = await api('/api/ai/settings', { cache: 'no-store' });
    applyAiSettingsToForm(data);
    setAiStatusText('配置保存于服务端本地文件 ai-config.local.json（密钥全程脱敏）。', '');
  } catch (err) {
    applyAiSettingsToForm(aiLastSettings || { provider: 'deepseek', hasApiKey: false, timeoutSeconds: 25 });
    setAiStatusText('读取服务端配置失败：' + err.message, 'err');
  }
}

function closeAiSettingsModal() {
  $('aiSettingsModal').hidden = true;
}

function buildAiOverridePayload() {
  const payload = {
    provider: $('aiProvider').value,
    baseUrl: $('aiBaseUrl').value.trim(),
    fastModel: $('aiFastModel').value.trim(),
    smartModel: $('aiSmartModel').value.trim(),
    timeoutSeconds: Math.max(5, Math.min(120, Math.round(Number($('aiTimeoutSeconds').value) || 25))),
  };
  const rawKey = $('aiApiKey').value.trim();
  if (rawKey && !rawKey.includes('***')) {
    payload.apiKey = rawKey;
  }
  return payload;
}

function bindAiSettingsModal() {
  $('openAiSettings').addEventListener('click', openAiSettingsModal);
  $('closeAiSettings').addEventListener('click', closeAiSettingsModal);
  $('aiSettingsModal').addEventListener('click', (e) => {
    if (e.target === $('aiSettingsModal')) closeAiSettingsModal();
  });

  const smoothBtn = $('gfxModeSmooth');
  const refinedBtn = $('gfxModeRefined');
  if (smoothBtn) {
    smoothBtn.addEventListener('click', () => {
      applyGraphicsMode('smooth', true);
      showNotice('已切换为「流畅」模式（轻薄本推荐）', 2000);
    });
  }
  if (refinedBtn) {
    refinedBtn.addEventListener('click', () => {
      applyGraphicsMode('refined', true);
      showNotice('已切换为「精致」模式', 2000);
    });
  }

  $('aiProvider').addEventListener('change', (e) => {
    const preset = aiProvidersCatalog.find((p) => p.id === e.target.value);
    if (!preset) return;
    $('aiBaseUrl').value = preset.defaultBaseUrl || '';
    $('aiFastModel').value = preset.defaultFastModel || '';
    $('aiSmartModel').value = preset.defaultSmartModel || '';
    updateAiKeyHints(aiLastSettings);
  });

  $('saveAiSettings').addEventListener('click', async () => {
    const btn = $('saveAiSettings');
    btn.disabled = true;
    setAiStatusText('正在保存配置…', '');
    try {
      const payload = buildAiOverridePayload();
      const res = await post('/api/ai/settings', payload);
      if (res && res.ok) {
        applyAiSettingsToForm(res.settings || aiLastSettings);
        setAiStatusText('✓ 配置已保存到服务端并即时生效。', 'ok');
        showNotice('AI 模型配置已保存', 2500);
      } else {
        setAiStatusText('✗ 保存失败：' + ((res && (res.error || res.message)) || '未知错误'), 'err');
      }
    } catch (err) {
      setAiStatusText('✗ 保存失败：' + err.message, 'err');
    } finally {
      btn.disabled = false;
    }
  });

  $('aiClearKey').addEventListener('click', async () => {
    const ok = await openConfirmModal(
      '清除已保存的 API Key',
      '确认清除服务端本地保存的 API Key 吗？需要重新填写后才能调用需要密钥的模型服务商。',
      '确认清除',
      '取消'
    );
    if (!ok) return;
    const btn = $('aiClearKey');
    btn.disabled = true;
    try {
      const res = await post('/api/ai/settings', { clearApiKey: true });
      if (res && res.ok) {
        applyAiSettingsToForm(res.settings || { ...aiLastSettings, hasApiKey: false, apiKeyMasked: '' });
        setAiStatusText('✓ 已清除服务端保存的 API Key。', 'ok');
        showNotice('API Key 已清除', 2500);
      } else {
        setAiStatusText('✗ 清除失败：' + ((res && (res.error || res.message)) || '未知错误'), 'err');
      }
    } catch (err) {
      setAiStatusText('✗ 清除失败：' + err.message, 'err');
    } finally {
      btn.disabled = false;
    }
  });

  $('testAiConnection').addEventListener('click', async () => {
    const btn = $('testAiConnection');
    btn.disabled = true;
    btn.textContent = '测试中…';
    setAiStatusText('正在向目标模型端点发送连通性探测（最多 8 秒）…', '');
    try {
      const payload = buildAiOverridePayload();
      const res = await post('/api/ai/test', payload);
      const latency = res && typeof res.latencyMs === 'number' ? `${res.latencyMs}ms` : '-';
      const model = (res && res.model) || payload.fastModel || '-';
      const detail = (res && res.message) || '';
      if (res && res.ok) {
        setAiStatusText(`✓ 连接成功 · 模型 ${model} · 延迟 ${latency}${detail ? ' · ' + detail : ''}`, 'ok');
      } else {
        setAiStatusText(`✗ 连接失败 · 模型 ${model} · 延迟 ${latency}${detail ? ' · ' + detail : ''}`, 'err');
      }
    } catch (err) {
      setAiStatusText('✗ 测试请求失败：' + err.message, 'err');
    } finally {
      btn.disabled = false;
      btn.textContent = '测试连接';
    }
  });
}

// ==================== 顶部 / 左栏 / 领袖丝带 ====================

function renderWorld(state) {
  lastWorldState = state;
  const world = state.world;
  lastWorldYear = world.year;
  if (typeof state.onlineCount === 'number') onlineCount = Math.max(1, state.onlineCount);
  else if (typeof state.playerCount === 'number') onlineCount = Math.max(1, state.playerCount);

  $('planetName').textContent = world.planet;
  $('year').textContent = num(world.year);
  $('era').textContent = world.era || '-';
  $('population').textContent = num(world.population);
  $('techTotal').textContent = num(world.techTotal);
  const climateBtn = $('climateHudStat');
  const climateTxt = $('globalClimateText');
  if (climateBtn && climateTxt) {
    const tempVal = typeof world.temperature === 'number' ? world.temperature : 15.0;
    const phase = String(world.climatePhase || 'STABLE').toUpperCase();
    const phaseLabel = world.climatePhaseLabel || '气候温和';
    const shortLabel = phaseLabel.replace('气候', '').replace('全球', '');
    climateTxt.textContent = `${tempVal.toFixed(1)}°C ${shortLabel}`;
    climateBtn.classList.remove('climate-ice', 'climate-cool', 'climate-stable', 'climate-warm', 'climate-hot');
    const cls = phase === 'ICE_AGE' ? 'climate-ice'
      : (phase === 'COOLING' ? 'climate-cool'
      : (phase === 'WARMING' ? 'climate-warm'
      : (phase === 'EXTREME_HEAT' ? 'climate-hot' : 'climate-stable')));
    climateBtn.classList.add(cls);
    const co2 = Math.round(typeof world.carbonLevel === 'number' ? world.carbonLevel : 280);
    const hab = (typeof world.habitability === 'number' ? world.habitability : 1.0).toFixed(2);
    const anom = world.activeClimateAnomaly
      ? ` · 异象：${world.activeClimateAnomaly}${world.anomalyYearsLeft ? `（余${world.anomalyYearsLeft}年）` : ''}`
      : '';
    if (world.activeClimateAnomaly) {
      climateTxt.textContent = `${tempVal.toFixed(1)}°C · ${world.activeClimateAnomaly}`;
    }
    climateBtn.title = `全球气候：${tempVal.toFixed(1)}°C · ${phaseLabel} · CO₂ ${co2}ppm · 宜居 ${hab}${anom}（点击管理）`;
  }
  updateClimateAtmosphere(world);
  renderPillars(state.pillars);

  const player = state.player;
  $('myTech').textContent = player ? num(player.techLevel) : '-';
  renderTotalPoints(player);
  renderPoints(player);
  $('myEra').textContent = player && player.era ? player.era : '-';
  $('worldEra').textContent = world.era || '-';

  const speedInput = $('speed');
  if (speedInput && typeof state.speed === 'number' && document.activeElement !== speedInput) {
    speedInput.value = state.speed;
  }
  if (typeof state.speed === 'number') updateActiveSpeedPill(state.speed);

  if (typeof state.maxYear === 'number' && state.maxYear > 0) maxGameYear = state.maxYear;
  endlessMode = Boolean(state.endlessMode);
  const left = Math.max(0, maxGameYear - world.year);
  const leftBox = $('yearsLeft');
  if (leftBox) {
    leftBox.textContent = endlessMode ? '∞' : num(left);
    leftBox.style.color = (!endlessMode && left <= 100) ? '#ff6b6b' : '';
  }
  const credBox = $('myCredibility');
  if (credBox) {
    const cred = player && player.indicators && typeof player.indicators.credibility === 'number'
      ? player.indicators.credibility : null;
    credBox.textContent = cred === null ? '-' : `${cred}/100`;
    credBox.style.color = cred === null ? '' : (cred >= 75 ? '#73d18d' : (cred >= 45 ? '#e8be6b' : '#ff6b6b'));
  }

  if (playerName) {
    const playerInfo = $('playerInfo');
    if (playerInfo) {
      playerInfo.hidden = false;
      $('playerName').textContent = playerName;
      const myCiv = (state.civilizations || []).find((c) => c && c.id === playerCivId);
      $('playerCiv').textContent = myCiv ? myCiv.name : (playerCivId ? '文明-' + playerCivId : '旁观');
    }
  }

  renderLeaderRibbon(state);
  renderGameOver(state);
}

/** 计算某个文明对玩家的外交姿态：'self' | 'allied' | 'war' | 'neutral' */
function diplomaticStanceOf(civId) {
  if (playerCivId != null && civId === playerCivId) return 'self';
  const dip = lastDiplomacy;
  if (dip) {
    if (Array.isArray(dip.atWar) && dip.atWar.includes(civId)) return 'war';
    if (Array.isArray(dip.warCivIds) && dip.warCivIds.includes(civId)) return 'war';
    if (Array.isArray(dip.allies) && dip.allies.includes(civId)) return 'allied';
    if (Array.isArray(dip.allyCivIds) && dip.allyCivIds.includes(civId)) return 'allied';
    if (dip.pending && (dip.civId === civId || dip.fromCivId === civId)) {
      const act = String(dip.action || '').toUpperCase();
      return (act === 'WAR' || act === 'ULTIMATUM' || act === 'THREATEN') ? 'war' : 'diplomacy';
    }
  }
  return 'neutral';
}

function renderLeaderRibbon(state) {
  const ribbon = $('leaderRibbon');
  if (!ribbon) return;
  ribbon.textContent = '';

  const civs = ((state && state.civilizations) || [])
    .filter((c) => c && c.population > 0)
    .sort((a, b) => {
      if (a.id === playerCivId) return -1;
      if (b.id === playerCivId) return 1;
      return (b.population || 0) - (a.population || 0);
    })
    .slice(0, 8);

  const terrByCiv = new Map();
  for (const r of lastRegions || []) {
    if (r && r.ownerCivId > 0) {
      terrByCiv.set(r.ownerCivId, (terrByCiv.get(r.ownerCivId) || 0) + 1);
    }
  }

  for (const civ of civs) {
    const isPlayer = playerCivId != null && civ.id === playerCivId;
    const btn = document.createElement('button');
    btn.type = 'button';
    btn.className = 'leader-medallion' + (isPlayer ? ' is-player' : '');
    const civColor = colorForCiv(civ.id);
    btn.style.borderColor = isPlayer ? '#e5c678' : civColor;
    btn.style.background = `radial-gradient(circle at 35% 30%, ${civColor}, #0b1626)`;

    const name = String(civ.name || ('文明' + civ.id));
    btn.textContent = name.replace(/^文明[-·\s]*/, '').charAt(0) || name.charAt(0) || '文';

    const stance = diplomaticStanceOf(civ.id);
    const stanceLabel = stance === 'self' ? '己方' : stance === 'allied' ? '盟友'
      : stance === 'diplomacy' ? '使节来访' : stance === 'war' ? '敌对/通牒' : '中立';
    btn.title = `${name}（${stanceLabel}）\n人口：${num(civ.population)} · 科技：${num(civ.techLevel)} · 领土：${terrByCiv.get(civ.id) || 0}`;

    const dot = document.createElement('span');
    dot.className = `leader-badge-dot ${stance}`;
    btn.appendChild(dot);

// 点击他国徽章 → 打开快捷外交浮层；点击己方徽章 → 直接定位首都
    btn.addEventListener('click', () => {
      if (isPlayer) {
        closeLeaderDipPopover();
        focusCivilization(civ.id, name);
      } else {
        openLeaderDipPopover(civ, name, stanceLabel, terrByCiv.get(civ.id) || 0);
      }
    });
    ribbon.appendChild(btn);
  }
  refreshChatTargetOptions(state);
}

// ==================== 领袖外交快捷浮层 & PvP 外交 ====================

let _dipTargetCiv = null;

function openLeaderDipPopover(civ, civName, stanceLabel, terrCount) {
  const pop = $('leaderDipPopover');
  if (!pop || !civ) return;
  _dipTargetCiv = { id: civ.id, name: civName };
  $('ldpName').textContent = civName;
  $('ldpMeta').textContent = `${stanceLabel} · 人口 ${num(civ.population)} · 科技 ${num(civ.techLevel)} · 领土 ${terrCount}`;
  pop.hidden = false;
}

function closeLeaderDipPopover() {
  const pop = $('leaderDipPopover');
  if (pop) pop.hidden = true;
  _dipTargetCiv = null;
}

const DIP_ACTION_LABELS = {
  alliance: '结盟',
  trade: '贸易',
  peace: '媾和',
  war: '宣战',
};

async function showDiplomacyFeedback(res, targetCivId, targetName, label) {
  if (!res) return;
  if (res.status === 'CONDITIONAL' && res.counterOffer) {
    const offer = res.counterOffer;
    const reasonText = Array.isArray(res.reasons) && res.reasons.length > 0
      ? `\n评估依据：${res.reasons.join('；')}` : '';
    const choice = await openChoiceModal(
      `${targetName} 提出附加条件（意愿 ${res.score || 0}/100）`,
      `${offer.summary}${reasonText}`,
      [
        { value: 'accept', label: '接受条件并签约', sub: `立即扣除 ${offer.costPoints} 资源点达成${label}` },
        { value: 'negotiate', label: '上谈判桌讨价还价', sub: '进入多轮自由谈判桌细谈条款' },
      ]
    );
    if (choice === 'accept') {
      const acc = await post('/api/diplomacy/counter/accept', { sessionId, offerId: offer.offerId });
      if (acc && acc.ok) {
        showNotice(acc.message || '已接受条件并缔约', 4000);
        closeLeaderDipPopover();
        await refresh();
      } else {
        showError((acc && acc.message) || '履行条件失败');
      }
    } else if (choice === 'negotiate' && window.PlanetOpenIntrigue) {
      closeLeaderDipPopover();
      window.PlanetOpenIntrigue('neg', targetCivId);
    }
    return;
  }
  const reasons = Array.isArray(res.reasons) && res.reasons.length > 0
    ? `\n依据：${res.reasons.join('；')}` : '';
  showError((res.message || `${label}遭拒`) + reasons);
}

async function proposeDiplomacy(targetCivId, targetName, action) {
  if (!targetCivId || !action) return;
  if (!sessionId) await ensureLoggedIn();
  const label = DIP_ACTION_LABELS[action] || action;
  if (action === 'war') {
    const ok = await openConfirmModal(
      `确认宣战：${targetName}`,
      `确认向【${targetName}】正式宣战？若当前处于同盟或互不侵犯状态，将立即撕毁并承受违约惩罚！`,
      '立即宣战',
      '取消'
    );
    if (!ok) return;
  }
  try {
    const res = await post('/api/diplomacy/propose', { sessionId, targetCivId, action });
    if (res && res.ok) {
      showNotice(res.message || `已向【${targetName}】发起${label}`, 3500);
      closeLeaderDipPopover();
      await refresh();
    } else {
      await showDiplomacyFeedback(res, targetCivId, targetName, label);
    }
  } catch (err) {
    showError(`${label}请求失败：${err.message}`);
  }
}

function openDirectChatWith(civId, civName) {
  closeLeaderDipPopover();
  const panel = $('eventsPanel');
  const toggle = $('toggleEvents');
  if (panel && !panel.classList.contains('open')) {
    panel.classList.add('open');
    if (toggle) toggle.setAttribute('aria-expanded', 'true');
  }
  switchDrawerTab('chat');
  const ch = $('chatChannel');
  if (ch) ch.value = 'DIRECT';
  syncChatTargetVisibility();
  const targetSel = $('chatTargetCiv');
  if (targetSel && civId) {
    let found = false;
    for (const opt of targetSel.options) {
      if (Number(opt.value) === Number(civId)) { found = true; break; }
    }
    if (!found) {
      const opt = document.createElement('option');
      opt.value = String(civId);
      opt.textContent = civName || ('文明-' + civId);
      targetSel.appendChild(opt);
    }
    targetSel.value = String(civId);
  }
  $('chatInput')?.focus();
}

function focusCivilization(civId, civName) {
  const owned = (lastRegions || []).find((r) => r && r.ownerCivId === civId && r.explored !== false);
  if (!owned) {
    showNotice(`${civName || '该文明'} 暂无已探索领土`, 2000);
    return;
  }
  let center = getRegionCenter(owned.id);
  if (!center) {
    for (const nid of REGION_NEIGHBORS[owned.id] || []) {
      const c = getRegionCenter(nid);
      if (c && Number.isFinite(c.x) && Number.isFinite(c.y)) { center = c; break; }
    }
  }
  if (!center) {
    for (const r of lastRegions || []) {
      if (!r || r.explored === false) continue;
      const c = getRegionCenter(r.id);
      if (c && Number.isFinite(c.x) && Number.isFinite(c.y)) { center = c; break; }
    }
  }
  if (center) {
    if (mainView.scale < 2.2) mainView.scale = 2.2;
    centerMainAt(center.x, center.y);
  }
  onRegionClick(owned.id);
}

// ==================== 结算画面 ====================

const GAME_OVER_DISABLED_IDS = ['advance', 'resume', 'skipEra', 'commandText', 'sendCommand'];

function setPlayDisabled(disabled) {
  for (const id of GAME_OVER_DISABLED_IDS) {
    const el = $(id);
    if (el) el.disabled = disabled;
  }
}

function renderGameOver(state) {
  const overlay = $('gameOverOverlay');
  if (!state || !state.gameOver) {
    overlay.hidden = true;
    setPlayDisabled(false);
    return;
  }
  const player = state.player;
  $('gameOverReason').textContent = state.gameOverReason || '这一局结束了。';
  $('overName').textContent = player ? player.name : '-';
  $('overYears').textContent = player
    ? num(Math.max(0, state.world.year - player.foundedYear)) + ' 年'
    : '-';
  $('overPop').textContent = player ? num(player.population) : '-';
  $('overTech').textContent = player ? num(player.techLevel) : '-';
  const endlessBtn = $('continueEndless');
  if (endlessBtn) {
    const reason = String(state.gameOverReason || '');
    endlessBtn.hidden = reason.includes('灭亡') || Boolean(state.endlessMode);
  }
  overlay.hidden = false;
  setPlayDisabled(true);
}

// ==================== 开局选时代 ====================

const START_ERAS = [
  { key: 'savage', label: '蒙昧' },
  { key: 'agrarian', label: '农业' },
  { key: 'ancient', label: '古典' },
  { key: 'medieval', label: '中世纪' },
  { key: 'industrial', label: '工业' },
  { key: 'information', label: '信息' },
  { key: 'interstellar', label: '星际' },
];

const RANDOM_NATION_NAMES = [
  '大华联邦', '星辰共和', '苍穹帝国', '泰拉合众国', '昆仑神朝', '新长安城邦',
  '北境铁盟', '东海贸易联邦', '曙光共同体', '极昼议会', '炎黄圣邦', '青冥王朝',
  '赤潮联合体', '翡翠行省联盟', '黄金海岸共和', '凛冬大公国',
];
let _selectedStartEra = 'ancient';
let _selectedArchetype = 'BALANCED';

function syncCustomCivSliderUi() {
  const isDef = $('customCivDefault')?.checked ?? true;
  const slider = $('customCivCount');
  const lbl = $('customCivCountVal');
  if (slider) slider.disabled = isDef;
  if (lbl) lbl.textContent = isDef ? '时代默认' : `${slider ? slider.value : 10} 国`;
}

function openEraPicker() {
  const list = $('eraPickerList');
  list.textContent = '';
  for (const era of START_ERAS) {
    const btn = document.createElement('button');
    btn.type = 'button';
    btn.textContent = era.label;
    btn.classList.toggle('active', era.key === _selectedStartEra);
    btn.addEventListener('click', () => {
      _selectedStartEra = era.key;
      list.querySelectorAll('button').forEach((b) => b.classList.remove('active'));
      btn.classList.add('active');
    });
    list.appendChild(btn);
  }
  syncCustomCivSliderUi();
  $('eraPicker').hidden = false;
}

function closeEraPicker() {
  $('eraPicker').hidden = true;
}

async function startNewGame(key) {
  closeEraPicker();
  $('gameOverOverlay').hidden = true;
  hasAutoCenteredOnPlayer = false;
  await run(async () => {
    const result = await post('/api/world/new-game-with-era', { startEra: key });
    if (result && result.error) {
      showError('开局失败：' + result.error);
      return;
    }
    showNotice(result && result.result ? result.result : '已重开一局。', 5000);
    notifyWorldReset();
  });
  if (!$('techPanel').hidden) await loadTechTree();
}

async function startCustomNewGame() {
  const nationName = $('customNationName')?.value?.trim() || '';
  const motto = $('customNationMotto')?.value?.trim() || '';
  const useDefaultCiv = $('customCivDefault')?.checked ?? true;
  const civCount = useDefaultCiv ? null : Number($('customCivCount')?.value || 10);
  const resourceScale = Number($('customResourceScale')?.value || 1.0);
  closeEraPicker();
  $('gameOverOverlay').hidden = true;
  hasAutoCenteredOnPlayer = false;
  await run(async () => {
    const result = await post('/api/world/new-game-custom', {
      startEra: _selectedStartEra || 'ancient',
      nationName: nationName || null,
      motto: motto || null,
      archetype: _selectedArchetype || 'BALANCED',
      civCount,
      resourceScale,
    });
    if (result && result.error) {
      showError('自定义建国失败：' + result.error);
      return;
    }
    SoundFX.expand();
    showNotice(result && result.result ? result.result : '自定义帝国已建国！', 5500);
    notifyWorldReset();
  });
  if (!$('techPanel').hidden) await loadTechTree();
}

// ==================== 五种资源点 & 世界混乱度（直接绑定 index.html） ====================

const POINT_LABELS = { food: '农业', production: '工业', military: '军事', culture: '文化', science: '科学' };
const POINT_ORDER = ['food', 'production', 'military', 'culture', 'science'];

function renderPoints(player) {
  const line = $('pointsLine');
  if (!line) return;
  const points = player && player.points ? player.points : null;
  if (!points) {
    line.textContent = '-';
    return;
  }
  line.textContent = POINT_ORDER.map((k) => `${POINT_LABELS[k]} ${num(points[k] || 0)}`).join(' / ');
}

function renderTotalPoints(player) {
  const box = $('myTechPoints');
  const label = $('myPointsLabel');
  if (!box) return;
  const points = player && player.points ? player.points : null;
  if (!points) {
    box.textContent = '-';
    return;
  }
  let total = 0;
  for (const key of POINT_ORDER) total += Number(points[key]) || 0;
  box.textContent = num(total);
  if (label) label.textContent = '资源点';
}

function chaosColor(level) {
  if (level < 20) return '#3fb950';
  if (level < 50) return '#e5c678';
  if (level < 80) return '#f08c3a';
  return '#d93832';
}

function chaosTierLabel(level) {
  if (level < 20) return '稳定';
  if (level < 50) return '警觉';
  if (level < 80) return '恐慌';
  return '崩坏';
}

function renderChaos(data) {
  const fill = $('chaosFill');
  const line = $('chaosLine');
  if (!fill || !line) return;
  const level = data && typeof data.chaosLevel === 'number'
    ? Math.max(0, Math.min(100, data.chaosLevel)) : 0;
  fill.style.width = level + '%';
  fill.style.background = chaosColor(level);
  fill.style.animation = level > 50 ? 'chaosBlink 0.9s infinite alternate' : '';
  line.textContent = `${level} / 100 · ${chaosTierLabel(level)}`;
}

function showChaosToast(change) {
  if (!change) return;
  showEventToast({ year: lastWorldYear, type: 'AI_EVENT', description: '混乱度 ' + change });
}

// 王国四柱
const PILLAR_KEYS = ['science', 'welfare', 'resource', 'military'];

function pillarLevel(value) {
  if (value <= 20 || value >= 80) return 'danger';
  if (value < 40 || value > 60) return 'warn';
  return 'ok';
}

function renderPillars(pillars) {
  for (const key of PILLAR_KEYS) {
    const cap = key.charAt(0).toUpperCase() + key.slice(1);
    const fill = $('pillar' + cap);
    const valueBox = $('pillar' + cap + 'Value');
    if (!fill || !valueBox) continue;
    if (!pillars || typeof pillars[key] !== 'number') {
      fill.className = 'pillar-fill';
      fill.style.width = '0%';
      valueBox.textContent = '-';
      continue;
    }
    const value = Math.max(0, Math.min(100, Math.round(pillars[key])));
    fill.className = 'pillar-fill ' + pillarLevel(value);
    fill.style.width = value + '%';
    valueBox.textContent = String(value);
  }
}

// ==================== 五纪四脉科技树面板（Civ VI 横卷矩阵） ====================

const TECH_ERAS = ['古典时代', '中世纪', '工业时代', '信息时代', '星际时代'];
const TECH_LANES = [
  { key: 'military', label: '军事' },
  { key: 'economy', label: '经济' },
  { key: 'society', label: '社会' },
  { key: 'space', label: '科技' },
];
const TECH_ERA_COL = {
  // 军事
  mil_bronze: 0, mil_iron: 0, mil_cavalry: 1, mil_castle: 1, mil_gunpowder: 2, mil_rifle: 2, mil_tank: 3, mil_nuke: 4,
  // 经济
  eco_agriculture: 0, eco_irrigation: 0, eco_factory: 1, eco_banking: 1, eco_railway: 2, eco_steamship: 2, eco_automation: 3, eco_grid: 4,
  // 社会
  soc_philosophy: 0, soc_writing: 0, soc_law: 1, soc_currency: 1, soc_education: 2, soc_university: 2, soc_democracy: 3, soc_welfare: 3,
  // 科技/太空
  spc_compass: 0, spc_printing: 0, spc_astronomy: 1, spc_physics: 2, spc_electricity: 2, spc_computer: 3, spc_satellite: 4, spc_rocket: 4,
};
const EXCLUSIVE_PAIRS = new Set([
  'mil_cavalry', 'mil_castle',
  'soc_law', 'soc_currency',
  'soc_democracy', 'soc_welfare',
]);

let techTreeCache = null;

function updateTechProgressRing(unlockedCount, totalCount) {
  const ring = $('techProgressRing');
  if (!ring) return;
  const ratio = totalCount > 0 ? Math.max(0, Math.min(1, unlockedCount / totalCount)) : 0;
  ring.setAttribute('stroke-dasharray', String(TECH_RING_CIRCUMFERENCE));
  ring.setAttribute('stroke-dashoffset', String(TECH_RING_CIRCUMFERENCE * (1 - ratio)));
}

function techNodeNames(branches) {
  const names = new Map();
  for (const nodes of Object.values(branches || {})) {
    for (const node of nodes || []) names.set(node.id, node.name);
  }
  return names;
}

function nodeCosts(node) {
  const costs = node.actualCosts || node.costs;
  return costs && typeof costs === 'object' ? costs : {};
}

function costDetail(costs) {
  const safe = costs || {};
  const entries = POINT_ORDER
    .filter((key) => Number(safe[key]) > 0)
    .map((key) => `${POINT_LABELS[key]} ${num(safe[key])}`);
  for (const [key, value] of Object.entries(safe)) {
    if (!POINT_ORDER.includes(key) && Number(value) > 0) entries.push(`${key} ${num(value)}`);
  }
  return entries.length ? entries.join('、') : '免费';
}

function canAfford(costs, points) {
  const safe = costs || {};
  return POINT_ORDER.every((key) => (Number(points[key]) || 0) >= (Number(safe[key]) || 0));
}

function lackingType(costs, points) {
  const safe = costs || {};
  for (const key of POINT_ORDER) {
    const need = Number(safe[key]) || 0;
    if (need > 0 && (Number(points[key]) || 0) < need) return POINT_LABELS[key];
  }
  return null;
}

function techTooltip(node, state, names, points) {
  const prereqName = node.prerequisite ? (names.get(node.prerequisite) || node.prerequisite) : '无（树根）';
  const costs = nodeCosts(node);
  const lines = [node.name, `花费：${costDetail(costs)}`, `前置：${prereqName}`];
  if (EXCLUSIVE_PAIRS.has(node.id) || node.penalized) {
    lines.push(node.penalized ? '互斥惩罚：同组已选，每种资源 ×2' : '互斥分支：选其一后另一支 ×2');
  }
  if (state === 'unlocked') lines.push('状态：已研究');
  else if (state === 'locked') lines.push(`状态：需先解锁 ${prereqName}`);
  else if (canAfford(costs, points)) lines.push('状态：可研究');
  else lines.push('状态：资源点不足');
  return lines.join('\n');
}

function renderTechTree(tree) {
  const branches = (tree && tree.branches) || {};
  const unlockedIds = new Set((tree && tree.playerUnlocked) || []);
  const points = (tree && tree.playerPoints) || {};
  const playerEra = (tree && tree.playerEra) || '';
  const names = techNodeNames(branches);

  const allNodes = [];
  for (const nodes of Object.values(branches)) {
    for (const node of nodes || []) allNodes.push(node);
  }
  updateTechProgressRing(unlockedIds.size, allNodes.length);

  const host = $('techMatrixHost');
  if (!host) return;
  host.textContent = '';

  const canvas = document.createElement('div');
  canvas.className = 'tech-matrix-canvas';

  // 时代列头
  const headers = document.createElement('div');
  headers.className = 'tech-era-headers';
  const corner = document.createElement('div');
  corner.className = 'tech-era-corner';
  corner.textContent = '脉络 \\ 纪元';
  headers.appendChild(corner);
  for (const eraName of TECH_ERAS) {
    const col = document.createElement('div');
    col.className = 'tech-era-col-head';
    col.textContent = eraName;
    headers.appendChild(col);
  }
  canvas.appendChild(headers);

  const body = document.createElement('div');
  body.className = 'tech-matrix-body';

  const svg = document.createElementNS(SVG_NS, 'svg');
  svg.setAttribute('class', 'tech-matrix-svg');
  body.appendChild(svg);

  const cardEls = new Map();
  const nodeStateMap = new Map();

  for (const lane of TECH_LANES) {
    const laneRow = document.createElement('div');
    laneRow.className = 'tech-row-lane';

    const label = document.createElement('div');
    label.className = `tech-lane-label ${lane.key}`;
    label.textContent = lane.label;
    laneRow.appendChild(label);

    const grid = document.createElement('div');
    grid.className = 'tech-lane-grid';
    const cells = [];
    for (let i = 0; i < TECH_ERAS.length; i++) {
      const cell = document.createElement('div');
      cell.className = 'tech-cell';
      cells.push(cell);
      grid.appendChild(cell);
    }

    const laneNodes = (branches[lane.key] || []).slice();
    for (const node of laneNodes) {
      const colIdx = typeof TECH_ERA_COL[node.id] === 'number' ? TECH_ERA_COL[node.id] : 0;
      const unlocked = unlockedIds.has(node.id);
      const prereqMet = !node.prerequisite || unlockedIds.has(node.prerequisite);
      const affordable = canAfford(nodeCosts(node), points);
      const state = unlocked ? 'unlocked' : (prereqMet ? 'available' : 'locked');
      nodeStateMap.set(node.id, state);

      const card = document.createElement('button');
      card.type = 'button';
      card.className = 'tm-card ' + (state === 'available' && !affordable ? 'costly' : state);
      card.title = techTooltip(node, state, names, points);

      const top = document.createElement('div');
      top.className = 'tm-card-top';
      const nameSpan = document.createElement('span');
      nameSpan.className = 'tm-name';
      nameSpan.textContent = node.name;
      const mark = document.createElement('span');
      mark.className = 'tm-state-mark';
      mark.textContent = unlocked ? '✓' : (state === 'available' ? '◆' : '◇');
      top.appendChild(nameSpan);
      top.appendChild(mark);
      card.appendChild(top);

      const costSpan = document.createElement('span');
      costSpan.className = 'tm-cost';
      if (unlocked) {
        costSpan.textContent = '已掌握';
      } else if (state === 'available') {
        costSpan.textContent = costDetail(nodeCosts(node));
      } else {
        const prereqName = node.prerequisite ? (names.get(node.prerequisite) || node.prerequisite) : '前置';
        costSpan.textContent = `需 ${prereqName}`;
      }
      card.appendChild(costSpan);

      if (node.penalized || EXCLUSIVE_PAIRS.has(node.id)) {
        const badge = document.createElement('span');
        badge.className = 'tm-excl-badge';
        badge.textContent = node.penalized ? '互斥 ×2' : '互斥分支';
        card.appendChild(badge);
      }

      card.addEventListener('click', () => onTechNodeClick(node, state, names, points));
      cells[colIdx].appendChild(card);
      cardEls.set(node.id, card);
    }

    laneRow.appendChild(grid);
    body.appendChild(laneRow);
  }

  canvas.appendChild(body);
  host.appendChild(canvas);

  // 布局完成后绘制 SVG 正交前置连线
  requestAnimationFrame(() => drawTechConnectors(svg, body, allNodes, cardEls, nodeStateMap));

  $('techSummary').textContent =
    `已解锁 ${unlockedIds.size}/${allNodes.length} · ${costDetail(points)}` +
    (playerEra ? ` · 我的时代 ${playerEra}` : '');
}

function drawTechConnectors(svg, body, allNodes, cardEls, nodeStateMap) {
  const bodyRect = body.getBoundingClientRect();
  if (!bodyRect.width || !bodyRect.height) return;
  svg.setAttribute('viewBox', `0 0 ${bodyRect.width} ${bodyRect.height}`);
  svg.textContent = '';

  for (const node of allNodes) {
    if (!node.prerequisite || node.prerequisite === 'basic_fire') continue;
    const fromEl = cardEls.get(node.prerequisite);
    const toEl = cardEls.get(node.id);
    if (!fromEl || !toEl) continue;

    const fr = fromEl.getBoundingClientRect();
    const tr = toEl.getBoundingClientRect();
    const x1 = fr.right - bodyRect.left;
    const y1 = fr.top + fr.height / 2 - bodyRect.top;
    const x2 = tr.left - bodyRect.left;
    const y2 = tr.top + tr.height / 2 - bodyRect.top;

    const path = document.createElementNS(SVG_NS, 'path');
    const st = nodeStateMap.get(node.id);
    path.setAttribute('class', 'tech-conn ' + (st === 'unlocked' ? 'unlocked' : st === 'available' ? 'available' : ''));
    if (x2 >= x1 + 6) {
      const mx = (x1 + x2) / 2;
      path.setAttribute('d', `M ${x1} ${y1} L ${mx} ${y1} L ${mx} ${y2} L ${x2} ${y2}`);
    } else {
      // 同列垂直连接（从下/上边连接）
      const vx = fr.left + fr.width / 2 - bodyRect.left;
      const vy1 = (y2 >= y1 ? fr.bottom : fr.top) - bodyRect.top;
      const vy2 = (y2 >= y1 ? tr.top : tr.bottom) - bodyRect.top;
      path.setAttribute('d', `M ${vx} ${vy1} L ${vx} ${vy2}`);
    }
    svg.appendChild(path);
  }
}

async function refreshTechRingSilently() {
  try {
    const tree = await api(withSession('/api/world/tech-tree'), { cache: 'no-store' });
    techTreeCache = tree;
    const branches = (tree && tree.branches) || {};
    let total = 0;
    for (const nodes of Object.values(branches)) total += (nodes || []).length;
    updateTechProgressRing(((tree && tree.playerUnlocked) || []).length, total);
  } catch (e) {
    // 静默忽略
  }
}

async function openTechTree() {
  $('techPanel').hidden = false;
  await loadTechTree();
}

function closeTechTree() {
  $('techPanel').hidden = true;
}

async function loadTechTree() {
  try {
    const tree = await api(withSession('/api/world/tech-tree'), { cache: 'no-store' });
    techTreeCache = tree;
    renderTechTree(tree);
  } catch (error) {
    showError('科技树加载失败：' + error.message);
  }
}

async function onTechNodeClick(node, state, names, points) {
  if (state === 'unlocked') {
    showNotice(`【${node.name}】已掌握`);
    return;
  }
  if (state === 'locked') {
    const prereqName = node.prerequisite ? (names.get(node.prerequisite) || node.prerequisite) : '前置';
    showNotice(`需要先解锁【${prereqName}】`, 3500);
    return;
  }
  const costs = nodeCosts(node);
  const missing = lackingType(costs, points);
  if (missing) {
    showNotice(`${missing}点不够（需要 ${costDetail(costs)}）`, 3000);
    return;
  }
  const ok = await openConfirmModal(
    `研究科技：${node.name}`,
    `确认花费 ${costDetail(costs)} 研究【${node.name}】？${node.penalized ? '（互斥组已选，×2）' : ''}`,
    '开始研究',
    '取消'
  );
  if (!ok) return;

  try {
    const result = await post('/api/world/research', { techId: node.id, sessionId });
    if (result && result.result) {
      SoundFX.tech();
    }
    const message = result && result.result
      ? result.result
      : '研究失败：' + ((result && result.error) || '未知错误');
    $('commandResult').textContent = message;
    showNotice(message, 5000);
  } catch (error) {
    showError('研究请求失败：' + error.message);
  } finally {
    await Promise.all([loadTechTree(), refresh().catch(() => {})]);
  }
}

// ==================== 历史事件（帝国编年史） ====================

function isPlayerRelevantEvent(event, myCivName) {
  if (!event) return false;
  const desc = String(event.description || '');
  if (myCivName && desc.includes(myCivName)) return true;
  if (desc.includes('【你】') || desc.includes('玩家') || desc.includes('终局') || desc.includes('终局天灾')
      || desc.includes('核打击') || desc.includes('核冬') || desc.includes('世界议会')
      || desc.includes('国策抉择') || desc.includes('史诗胜利') || desc.includes('迈入')) {
    return true;
  }
  return event.type === 'PLAYER_COMMAND' || event.type === 'AI_NARRATIVE';
}

function renderEvents(events) {
  const list = $('events');
  list.textContent = '';
  const allValid = (Array.isArray(events) ? events : []).filter(Boolean);
  const myCiv = lastWorldState && lastWorldState.player ? lastWorldState.player.name : '';
  const items = allValid.filter((e) => {
    if (eventFilter === 'all') return true;
    if (eventFilter === 'major') return e.rarity >= MAJOR_THRESHOLD || e.type === 'AI_NARRATIVE';
    return isPlayerRelevantEvent(e, myCiv);
  });
  $('eventCount').textContent = `${items.length}/${allValid.length}`;

  if (items.length === 0) {
    const li = document.createElement('li');
    li.className = 'event';
    li.innerHTML = `<span class="empty">${eventFilter === 'mine' ? '暂无与你相关的事件（可切换「全部」查看世界动态）' : '暂无历史事件'}</span>`;
    list.appendChild(li);
    return;
  }

  for (const event of items.slice(-MAX_EVENTS_SHOWN).reverse()) {
    const major = event.rarity >= MAJOR_THRESHOLD;
    const li = document.createElement('li');
    li.className = major ? 'event major' : 'event';
    li.innerHTML =
      `<span class="meta">Y${escapeHtml(event.year)} · ${escapeHtml(RARITY_LABELS[event.type] || event.type)}</span>` +
      `<span class="rarity">稀有度 ${escapeHtml(event.rarity)}${major ? ' · 重大' : ''}</span> ` +
      `<span class="desc">${escapeHtml(event.description)}</span>`;
    list.appendChild(li);
  }
}

// ==================== 世界地图（6 大手绘地形 + 羊皮纸迷雾 + 实时产出胶囊） ====================

const REGION_COUNTRIES = {
  1: ['cn', 'jp', 'kr', 'kp', 'mn', 'tw'],
  2: ['vn', 'th', 'ph', 'id', 'my', 'sg', 'mm', 'kh', 'la', 'bn', 'tl'],
  3: ['in', 'pk', 'bd', 'lk', 'np', 'bt', 'mv', 'af'],
  4: ['kz', 'uz', 'tm', 'kg', 'tj'],
  5: ['sa', 'ir', 'iq', 'tr', 'sy', 'jo', 'lb', 'il', 'ye', 'om', 'ae', 'qa', 'kw', 'bh', 'am', 'az', 'ge'],
  6: ['ru'],
  7: ['gb', 'ie', 'fr', 'nl', 'be', 'lu', 'pt', 'es'],
  8: ['it', 'gr', 'hr', 'rs', 'ba', 'me', 'mk', 'al', 'bg', 'ro', 'si', 'mt', 'cy'],
  9: ['ua', 'by', 'md', 'lt', 'lv', 'ee', 'pl', 'sk', 'hu', 'cz'],
  10: ['de', 'at', 'ch', 'li'],
  11: ['se', 'no', 'fi', 'dk', 'is'],
  12: ['eg', 'ly', 'tn', 'dz', 'ma', 'sd'],
  13: ['ng', 'gh', 'ci', 'sn', 'ml', 'ne', 'bf', 'gn', 'gw', 'sl', 'lr', 'tg', 'bj', 'mr', 'gm'],
  14: ['cd', 'cf', 'td', 'cm', 'ga', 'cg', 'gq', 'ao'],
  15: ['et', 'ke', 'tz', 'ug', 'rw', 'bi', 'so', 'ss', 'er', 'dj', 'mg', '_somaliland', 'km', 'mu', 'sc'],
  16: ['za', 'na', 'bw', 'zw', 'mz', 'zm', 'mw', 'ls', 'sz'],
  17: ['us'],
  18: ['ca'],
  19: ['mx', 'gt', 'bz', 'sv', 'hn', 'ni', 'cr', 'pa'],
  20: ['cu', 'jm', 'ht', 'do', 'pr', 'tt', 'bb', 'bs', 'dm', 'lc', 'vc'],
  21: ['co', 've', 'gy', 'sr', 'gf'],
  22: ['pe', 'ec', 'bo'],
  23: ['br'],
  24: ['ar', 'cl', 'uy', 'py', 'fk'],
  25: ['au'],
  26: ['nz'],
  27: ['pg', 'fj', 'sb', 'vu', 'ws', 'to', 'nc', 'pf'],
  28: ['aq'],
  29: ['gl'],
  30: ['cv', 'st'],
};

const COUNTRY_REGION = new Map();
for (const [regionId, codes] of Object.entries(REGION_COUNTRIES)) {
  for (const code of codes) COUNTRY_REGION.set(code, Number(regionId));
}

const REGION_NEIGHBORS = {
  1: [2, 6, 7, 8],
  2: [1, 3, 4, 19],
  3: [2, 4, 6, 19],
  4: [2, 3, 5, 6],
  5: [4, 6, 11, 13, 17],
  6: [1, 3, 4, 5, 7],
  7: [1, 6, 8, 10, 11, 17],
  8: [1, 7, 10, 13],
  9: [6, 7, 10, 12],
  10: [7, 8, 9, 11, 12],
  11: [5, 7, 10, 12],
  12: [9, 10, 11, 13, 14],
  13: [5, 8, 12, 14, 15],
  14: [12, 13, 15, 16],
  15: [13, 14, 16, 17],
  16: [14, 15],
  17: [5, 7, 12, 18, 20],
  18: [17, 19, 20],
  19: [2, 3, 18, 21],
  20: [17, 18, 21],
  21: [19, 20, 22, 23],
  22: [21, 23, 24],
  23: [21, 22, 24],
  24: [22, 23],
  25: [2, 26, 30],
  26: [25, 30],
  27: [2, 25, 30],
  28: [24, 30],
  29: [6, 11, 17],
  30: [25, 26, 27, 28],
};

const PLAYER_COLOR = '#c43b35';
const DEFAULT_TERRAINS = [
  { id: 'plains', label: '平原', foodYield: 3, productionYield: 2, scienceYield: 1, defenseBonus: 0, moveCost: 1.0, habitability: 1.25, description: '沃野千里，人口增长核心，但易攻难守' },
  { id: 'forest', label: '森林', foodYield: 2, productionYield: 3, scienceYield: 1, defenseBonus: 25, moveCost: 1.3, habitability: 1.05, description: '林木丰茂，产能均衡且具备天然伏击防御' },
  { id: 'jungle', label: '雨林', foodYield: 2, productionYield: 1, scienceYield: 3, defenseBonus: 25, moveCost: 1.5, habitability: 0.95, description: '生物多样、科研加成高，行军推进受阻' },
  { id: 'mountain', label: '山地', foodYield: 0, productionYield: 3, scienceYield: 2, defenseBonus: 60, moveCost: 2.0, habitability: 0.70, description: '天然天险要塞与矿脉科研高地，极难攻克' },
  { id: 'desert', label: '沙漠', foodYield: 0, productionYield: 2, scienceYield: 1, defenseBonus: 10, moveCost: 1.6, habitability: 0.60, description: '干旱严酷低宜居，但深藏矿产与能源潜力' },
  { id: 'tundra', label: '苔原', foodYield: 1, productionYield: 1, scienceYield: 2, defenseBonus: 20, moveCost: 1.7, habitability: 0.65, description: '寒带低承载力，防守稳固且具寒地科研价值' },
];
const TERRAIN_FALLBACK_COLORS = {
  plains: '#8fa354',
  forest: '#355f3b',
  jungle: '#1e6244',
  mountain: '#7c7061',
  desert: '#d2ad68',
  tundra: '#9eb0b8',
};
const DEFAULT_CLIMATES = [
  { id: 'tropical', label: '热带湿润', baseTemp: 27.0, baseRainfall: 85, foodMod: 0.10, prodMod: -0.05, sciMod: 0.05, baseMoveAttrition: 0.03, habitabilityMod: 0.98, colorHex: '#16a085', description: '高温多雨，生物繁茂，但湿热行军易损兵' },
  { id: 'arid', label: '干旱荒漠', baseTemp: 25.0, baseRainfall: 18, foodMod: -0.18, prodMod: 0.05, sciMod: 0.00, baseMoveAttrition: 0.05, habitabilityMod: 0.80, colorHex: '#d4943a', description: '酷热少雨，农耕艰难，远征补给损耗高' },
  { id: 'subtropical', label: '亚热带季风', baseTemp: 19.5, baseRainfall: 68, foodMod: 0.15, prodMod: 0.05, sciMod: 0.05, baseMoveAttrition: 0.00, habitabilityMod: 1.12, colorHex: '#5cb85c', description: '雨热同期，沃土丰产，文明摇篮' },
  { id: 'temperate', label: '温带海洋/大陆', baseTemp: 13.5, baseRainfall: 62, foodMod: 0.12, prodMod: 0.10, sciMod: 0.08, baseMoveAttrition: 0.00, habitabilityMod: 1.15, colorHex: '#3a9d6a', description: '四季分明，宜居均衡，农工科全面发展' },
  { id: 'alpine', label: '高原寒旱', baseTemp: 6.5, baseRainfall: 38, foodMod: -0.12, prodMod: 0.08, sciMod: 0.05, baseMoveAttrition: 0.04, habitabilityMod: 0.85, colorHex: '#6b8299', description: '高寒稀薄，易守难攻，行军受寒潮制约' },
  { id: 'polar', label: '极地寒带', baseTemp: -6.0, baseRainfall: 28, foodMod: -0.22, prodMod: -0.08, sciMod: 0.06, baseMoveAttrition: 0.07, habitabilityMod: 0.72, colorHex: '#5dade2', description: '冰封严寒，极地放大效应显著，行军冻伤高' },
];
let climateDefs = DEFAULT_CLIMATES.slice();
let climateById = new Map(climateDefs.map((c) => [c.id, c]));
const RESOURCE_BONUS_NOTES = {
  '黑土': '粮 +1',
  '香料': '粮 +1',
  '铁矿': '产 +1',
  '煤炭': '产 +1',
  '铜矿': '产 +1',
  '橡胶': '产 +1',
  '石油': '产 +1 / 科 +1',
  '天然气': '产 +1 / 科 +1',
  '铀矿': '产 +1 / 科 +1',
  '良马': '行军 -0.1',
  '金矿': '产 +1 / 粮 +1',
};
const TERRAIN_LABELS = {
  plains: '平原',
  mountain: '山地',
  desert: '沙漠',
  forest: '森林',
  tundra: '苔原',
  jungle: '雨林',
};

let terrainDefs = DEFAULT_TERRAINS.slice();
let terrainById = new Map(terrainDefs.map((t) => [t.id, t]));
let currentLens = 'terrain'; // 'terrain' | 'political' | 'defense' | 'climate' | 'diplomacy'
let _ledgerCache = [];
let _ledgerByCivId = new Map();

const DIPLOMACY_COLORS = {
  self: '#d9a441',
  allied: '#2ecc71',
  friendly: '#4aa3df',
  neutral: '#64748b',
  hostile: '#d94343',
  war: '#d94343',
  diplomacy: '#9b72cf',
};

const DIPLOMACY_LEGEND = [
  { id: 'self', label: '己方帝国', colorHex: '#d9a441', desc: '玩家当前控制的疆域（帝王金）' },
  { id: 'allied', label: '同盟邦国', colorHex: '#2ecc71', desc: '已缔结同盟，共同防御并共享战略利益' },
  { id: 'friendly', label: '友好邻邦', colorHex: '#4aa3df', desc: '关系 ≥ +25，利于贸易与结盟谈判' },
  { id: 'neutral', label: '中立列强', colorHex: '#64748b', desc: '态度尚不明朗，可主动外交拉拢' },
  { id: 'hostile', label: '敌对/交战', colorHex: '#d94343', desc: '关系 ≤ -30 或正处于战争状态' },
];

function civStanceForMap(ownerId) {
  if (!ownerId) return 'unowned';
  if (playerCivId != null && ownerId === playerCivId) return 'self';
  const entry = _ledgerByCivId.get(Number(ownerId));
  if (entry && entry.stance) return entry.stance;
  return diplomaticStanceOf(Number(ownerId));
}

function diplomacyRegionColor(region) {
  const ownerId = region ? (region.ownerCivId || 0) : 0;
  if (!ownerId) return '#324152';
  const stance = civStanceForMap(ownerId);
  return DIPLOMACY_COLORS[stance] || DIPLOMACY_COLORS.neutral;
}

async function loadLedger(refreshMap = false) {
  try {
    const data = await api(withSession('/api/world/ledger'), { cache: 'no-store' });
    const entries = (data && Array.isArray(data.entries)) ? data.entries : [];
    _ledgerCache = entries;
    _ledgerByCivId = new Map(entries.map((e) => [Number(e.civId), e]));
    if (!$('ledgerModal')?.hidden) renderLedgerModal();
    if (refreshMap && currentLens === 'diplomacy' && lastRegions.length > 0 && mapSvgSource) {
      renderMiniMap(lastRegions, true);
      renderMainMap(lastRegions, true);
    }
    return entries;
  } catch (e) {
    return _ledgerCache;
  }
}

function openLedgerModal() {
  const modal = $('ledgerModal');
  if (!modal) return;
  modal.hidden = false;
  switchLedgerTab(_ledgerTab);
  if (_ledgerTab === 'trend') {
    loadLedgerTimeline();
  } else {
    renderLedgerModal();
    loadLedger(false);
  }
}

function closeLedgerModal() {
  const modal = $('ledgerModal');
  if (modal) modal.hidden = true;
}

// ==================== 程序化 Web Audio 音效引擎（零外部音频文件） ====================
const SoundFX = (() => {
  const STORAGE_KEY = 'planet_sfx_enabled';
  let enabled = true;
  try {
    const saved = localStorage.getItem(STORAGE_KEY);
    if (saved === '0' || saved === 'false') enabled = false;
  } catch (e) { /* ignore storage errors */ }
  let ctx = null;
  let lastClickAt = 0;
  let lastWarAt = 0;

  function ensureCtx() {
    if (!enabled) return null;
    if (!ctx) {
      const AC = window.AudioContext || window.webkitAudioContext;
      if (!AC) return null;
      ctx = new AC();
    }
    if (ctx.state === 'suspended') {
      ctx.resume().catch(() => {});
    }
    return ctx;
  }

  function tone(freq, endFreq, durSec, type = 'sine', gainPeak = 0.06, delaySec = 0) {
    try {
      const ac = ensureCtx();
      if (!ac) return;
      const now = ac.currentTime + delaySec;
      const osc = ac.createOscillator();
      const gain = ac.createGain();
      osc.type = type;
      osc.frequency.setValueAtTime(freq, now);
      if (endFreq !== freq) {
        osc.frequency.exponentialRampToValueAtTime(Math.max(20, endFreq), now + durSec);
      }
      gain.gain.setValueAtTime(0.0001, now);
      gain.gain.linearRampToValueAtTime(gainPeak, now + Math.min(0.02, durSec * 0.25));
      gain.gain.exponentialRampToValueAtTime(0.0001, now + durSec);
      osc.connect(gain);
      gain.connect(ac.destination);
      osc.start(now);
      osc.stop(now + durSec + 0.02);
    } catch (e) { /* ignore audio errors */ }
  }

  function updateBtn() {
    const btn = $('toggleSfxBtn');
    if (!btn) return;
    btn.textContent = enabled ? '🔊' : '🔇';
    btn.classList.toggle('is-muted', !enabled);
    btn.title = enabled ? '音效已开启（点击静音）' : '音效已静音（点击开启）';
  }

  return {
    isEnabled: () => enabled,
    updateBtn,
    toggle() {
      enabled = !enabled;
      try { localStorage.setItem(STORAGE_KEY, enabled ? '1' : '0'); } catch (e) { /* ignore */ }
      updateBtn();
      if (enabled) tone(520, 680, 0.09, 'triangle', 0.05);
    },
    click() {
      const now = Date.now();
      if (now - lastClickAt < 80) return;
      lastClickAt = now;
      tone(660, 440, 0.045, 'triangle', 0.032);
    },
    expand() {
      tone(392, 392, 0.12, 'triangle', 0.05, 0);
      tone(523, 523, 0.16, 'triangle', 0.055, 0.08);
    },
    tech() {
      tone(523, 523, 0.11, 'sine', 0.055, 0);
      tone(659, 659, 0.12, 'sine', 0.055, 0.07);
      tone(784, 784, 0.2, 'sine', 0.06, 0.14);
    },
    era() {
      tone(294, 294, 0.22, 'triangle', 0.06, 0);
      tone(370, 370, 0.22, 'triangle', 0.06, 0.12);
      tone(440, 440, 0.28, 'triangle', 0.065, 0.24);
      tone(587, 587, 0.45, 'sine', 0.07, 0.36);
    },
    war() {
      const now = Date.now();
      if (now - lastWarAt < 900) return;
      lastWarAt = now;
      tone(155, 118, 0.32, 'sawtooth', 0.045, 0);
      tone(110, 92, 0.36, 'sawtooth', 0.04, 0.16);
    },
    nuke() {
      tone(120, 34, 0.65, 'sawtooth', 0.075, 0);
      tone(72, 26, 0.75, 'triangle', 0.07, 0.1);
    },
    event() {
      tone(440, 440, 0.12, 'sine', 0.045, 0);
      tone(554, 554, 0.18, 'sine', 0.05, 0.09);
    },
  };
})();

// ==================== 气候边缘氛围层 ====================
function updateClimateAtmosphere(world) {
  const el = $('climateAtmosphere');
  if (!el || !world) return;
  const phase = String(world.climatePhase || 'STABLE').toUpperCase();
  const anom = String(world.activeClimateAnomaly || '');
  el.classList.remove('atmo-ice', 'atmo-cool', 'atmo-warm', 'atmo-hot');
  if (phase === 'ICE_AGE' || anom.includes('火山冬')) {
    el.classList.add('atmo-ice');
  } else if (phase === 'EXTREME_HEAT') {
    el.classList.add('atmo-hot');
  } else if (phase === 'COOLING' || anom.includes('拉尼娜')) {
    el.classList.add('atmo-cool');
  } else if (phase === 'WARMING' || anom.includes('厄尔尼诺')) {
    el.classList.add('atmo-warm');
  }
}

// ==================== 地图选区金色高亮 ====================
let _selectedRegionId = null;

function renderSelectedRegionHighlight(regionId) {
  const layer = $('mapSelectionLayer');
  if (!layer) return;
  layer.textContent = '';
  const targetId = Number(regionId);
  if (!targetId) return;
  const frag = document.createDocumentFragment();
  for (const entry of _mainMapRegionEls) {
    if (entry.regionId !== targetId) continue;
    const paths = entry.paths || [];
    for (let i = 0; i < paths.length; i++) {
      const p = document.createElementNS(SVG_NS, 'path');
      p.setAttribute('d', paths[i]);
      p.setAttribute('class', 'selected-region-ring');
      p.style.vectorEffect = 'non-scaling-stroke';
      frag.appendChild(p);
    }
  }
  layer.appendChild(frag);
}

// ==================== 帝国年度产点明细浮层 ====================
const YIELD_ICONS = {
  food: '🌾',
  production: '⚒',
  science: '🔬',
  military: '⚔',
  culture: '🎭',
};

async function loadEconomyBreakdown() {
  const rowsBox = $('ecoPopRows');
  const footBox = $('ecoPopFooter');
  if (!rowsBox || !footBox) return;
  rowsBox.innerHTML = '<div style="opacity:0.7;font-size:11.5px;padding:6px 0;">正在结算年度产出……</div>';
  try {
    const data = await api(withSession('/api/world/economy'), { cache: 'no-store' });
    if (!data || !data.ok) {
      rowsBox.innerHTML = '<div style="opacity:0.75;font-size:11.5px;padding:6px 0;">当前无存活受控文明</div>';
      footBox.textContent = '';
      return;
    }
    const title = $('ecoPopTitle');
    const sub = $('ecoPopSub');
    if (title) title.textContent = `${data.civName || '我的文明'} · 年度产出明细`;
    if (sub) {
      sub.textContent = `Y${data.year} · 领土 ${data.territoryCount} 块 · 人口 ${num(data.population)} · 全球 ${Number(data.globalTemp).toFixed(1)}°C（${data.climatePhaseLabel || '温和'}）`;
    }
    const sovStrip = $('ecoSovereignStrip');
    if (sovStrip) {
      sovStrip.textContent = '';
      const addPill = (label, val) => {
        const el = document.createElement('span');
        el.className = 'eco-sov-pill';
        el.innerHTML = `${escapeHtml(label)} <b>${escapeHtml(String(val))}</b>`;
        sovStrip.appendChild(el);
      };
      addPill('政体', data.regimeLabel || '议会共和制');
      addPill('评级', data.creditRating || 'BBB');
      addPill('国库', Math.round(data.treasury ?? 120));
      addPill('通胀', `${Number(data.inflation ?? 2.2).toFixed(1)}%`);
      addPill('GDP', Math.round(data.gdpIndex ?? 0));
      if (data.blocName) addPill('集团', data.blocName);
      sovStrip.hidden = false;
    }
    rowsBox.textContent = '';
    for (const row of data.yields || []) {
      const card = document.createElement('div');
      card.className = 'eco-row';
      const top = document.createElement('div');
      top.className = 'eco-row-top';
      const nameSpan = document.createElement('span');
      nameSpan.className = 'eco-row-name';
      nameSpan.innerHTML = `${YIELD_ICONS[row.type] || '◆'} ${escapeHtml(row.label || row.type)}<span class="eco-row-stock">存量 ${num(row.currentPoints)}</span>`;
      const netSpan = document.createElement('span');
      netSpan.className = 'eco-net';
      netSpan.textContent = `+${Number(row.netPerYear || 0).toFixed(1)}/年`;
      top.appendChild(nameSpan);
      top.appendChild(netSpan);
      card.appendChild(top);

      const chips = document.createElement('div');
      chips.className = 'eco-chips';
      const addChip = (text, cls = '') => {
        const s = document.createElement('span');
        s.className = 'eco-chip' + (cls ? ' ' + cls : '');
        s.textContent = text;
        chips.appendChild(s);
      };
      addChip(`基础 ${Number(row.basePerYear || 0).toFixed(1)}`);
      if (Math.abs((row.terrainMult || 1) - 1) >= 0.01) {
        addChip(`地形 ×${Number(row.terrainMult).toFixed(2)}`, row.terrainMult >= 1 ? 'pos' : 'neg');
      }
      if (Math.abs((row.climateMult || 1) - 1) >= 0.01) {
        addChip(`气候 ×${Number(row.climateMult).toFixed(2)}`, row.climateMult >= 1 ? 'pos' : 'neg');
      }
      if (Math.abs((row.sabotageMult || 1) - 1) >= 0.01) {
        addChip(`谍战破坏 ×${Number(row.sabotageMult).toFixed(2)}`, 'neg');
      }
      if (Math.abs((row.civMult || 1) - 1) >= 0.01) {
        addChip(`政策/倍率 ×${Number(row.civMult).toFixed(2)}`, row.civMult >= 1 ? 'pos' : 'neg');
      }
      if ((row.tradeBonus || 0) > 0.01) {
        addChip(`商路/大桥 +${Number(row.tradeBonus).toFixed(1)}`, 'pos');
      }
      if (Math.abs(row.govBonus || 0) >= 0.01) {
        const gb = Number(row.govBonus);
        addChip(`执政/国策 ${gb >= 0 ? '+' : ''}${gb.toFixed(1)}`, gb >= 0 ? 'pos' : 'neg');
      }
      card.appendChild(chips);
      rowsBox.appendChild(card);
    }

    footBox.textContent = '';
    const statLine = document.createElement('div');
    statLine.textContent = `地形均值：粮${data.terrainAvgFood} / 产${data.terrainAvgProd} / 科${data.terrainAvgSci} · 宜居倍率 ×${Number(data.climateHabMult || 1).toFixed(2)} · 商路 ${data.tradeRouteCount || 0} 条 · 大桥 ${data.bridgeCount || 0} 座`;
    footBox.appendChild(statLine);

    const resWrap = document.createElement('div');
    resWrap.className = 'eco-res-list';
    const resList = Array.isArray(data.strategicResources) ? data.strategicResources : [];
    const lbl = document.createElement('span');
    lbl.textContent = '掌控战略资源：';
    resWrap.appendChild(lbl);
    if (resList.length === 0) {
      const none = document.createElement('span');
      none.textContent = '暂无';
      resWrap.appendChild(none);
    } else {
      for (const rName of resList) {
        const tag = document.createElement('span');
        tag.className = 'eco-res-tag';
        tag.textContent = rName;
        resWrap.appendChild(tag);
      }
    }
    footBox.appendChild(resWrap);
    if (data.scarcityNote) {
      const sc = document.createElement('div');
      sc.className = 'eco-scarcity';
      sc.textContent = data.scarcityNote;
      footBox.appendChild(sc);
    }
  } catch (err) {
    rowsBox.innerHTML = `<div style="color:#ff8a80;font-size:11.5px;">读取失败：${escapeHtml(err.message)}</div>`;
  }
}

function toggleEconomyPopover() {
  const pop = $('economyPopover');
  if (!pop) return;
  SoundFX.click();
  if (pop.hidden) {
    pop.hidden = false;
    loadEconomyBreakdown();
  } else {
    pop.hidden = true;
  }
}

function closeEconomyPopover() {
  const pop = $('economyPopover');
  if (pop) pop.hidden = true;
}

// ==================== 列强榜 · 历史趋势 SVG 图表 ====================
let _ledgerTab = 'rank';
let _ledgerTrendMetric = 'pop';
let _ledgerTimeline = [];

function switchLedgerTab(tab) {
  _ledgerTab = tab === 'trend' ? 'trend' : 'rank';
  $('ledgerTabRank')?.classList.toggle('active', _ledgerTab === 'rank');
  $('ledgerTabTrend')?.classList.toggle('active', _ledgerTab === 'trend');
  const rankPane = $('ledgerRankPane');
  const trendPane = $('ledgerTrendPane');
  if (rankPane) rankPane.hidden = _ledgerTab !== 'rank';
  if (trendPane) trendPane.hidden = _ledgerTab !== 'trend';
  if (_ledgerTab === 'trend') {
    loadLedgerTimeline();
  }
}

async function loadLedgerTimeline() {
  try {
    const data = await api('/api/chronicle/timeline', { cache: 'no-store' });
    _ledgerTimeline = (data && Array.isArray(data.frames)) ? data.frames : [];
  } catch (e) {
    _ledgerTimeline = [];
  }
  renderLedgerTrendChart();
}

function renderLedgerTrendChart() {
  const wrap = $('ledgerTrendChartWrap');
  const summary = $('ledgerTrendSummary');
  if (!wrap || !summary) return;
  if (!_ledgerTimeline || _ledgerTimeline.length === 0) {
    wrap.innerHTML = '<div style="opacity:0.75;font-size:12px;">暂无历史帧数据，推进年份后将自动采样。</div>';
    summary.textContent = '';
    return;
  }

  const frames = _ledgerTimeline;
  const W = 760, H = 260, PL = 62, PR = 58, PT = 22, PB = 34;
  const cw = W - PL - PR;
  const ch = H - PT - PB;
  const minY = frames[0].year;
  const maxY = frames[frames.length - 1].year;
  const xOf = (i) => frames.length <= 1 ? PL + cw / 2 : PL + (i / (frames.length - 1)) * cw;

  const fmtVal = (v, metric) => {
    if (metric === 'pop') return num(Math.round(v));
    if (metric === 'tech') return String(Math.round(v));
    if (metric === 'civs') return String(Math.round(v));
    return Number(v).toFixed(1);
  };

  let svgParts = [`<svg class="ledger-trend-svg" viewBox="0 0 ${W} ${H}" xmlns="http://www.w3.org/2000/svg">`];
  for (let g = 0; g <= 4; g++) {
    const gy = PT + (g / 4) * ch;
    svgParts.push(`<line x1="${PL}" y1="${gy.toFixed(1)}" x2="${W - PR}" y2="${gy.toFixed(1)}" stroke="rgba(201,162,75,0.16)" stroke-dasharray="3 3"/>`);
  }

  const buildSeries = (vals, color, fillRgba, rightAxis = false) => {
    let minV = Math.min(...vals);
    let maxV = Math.max(...vals);
    if (Math.abs(maxV - minV) < 0.01) { minV -= 1; maxV += 1; }
    const yOf = (v) => PT + ch - ((v - minV) / (maxV - minV)) * ch;
    const pts = vals.map((v, i) => `${xOf(i).toFixed(1)},${yOf(v).toFixed(1)}`);
    if (fillRgba) {
      const areaPts = `${xOf(0).toFixed(1)},${(PT + ch).toFixed(1)} ` + pts.join(' ')
        + ` ${xOf(vals.length - 1).toFixed(1)},${(PT + ch).toFixed(1)}`;
      svgParts.push(`<polygon points="${areaPts}" fill="${fillRgba}"/>`);
    }
    svgParts.push(`<polyline fill="none" stroke="${color}" stroke-width="2.4" stroke-linejoin="round" points="${pts.join(' ')}"/>`);
    const labelX = rightAxis ? (W - PR + 6) : (PL - 6);
    const anchor = rightAxis ? 'start' : 'end';
    svgParts.push(`<text x="${labelX}" y="${PT + 4}" text-anchor="${anchor}" fill="${color}" font-size="10.5">${escapeHtml(fmtVal(maxV, rightAxis ? 'co2' : _ledgerTrendMetric))}</text>`);
    svgParts.push(`<text x="${labelX}" y="${PT + ch + 3}" text-anchor="${anchor}" fill="${color}" font-size="10.5">${escapeHtml(fmtVal(minV, rightAxis ? 'co2' : _ledgerTrendMetric))}</text>`);
    return yOf;
  };

  if (_ledgerTrendMetric === 'climate') {
    const temps = frames.map((f) => Number(f.globalTemp ?? 15.0));
    const co2s = frames.map((f) => Number(f.carbonLevel ?? 280.0));
    const yTemp = buildSeries(temps, '#f59e0b', 'rgba(245,158,11,0.14)', false);
    const yCo2 = buildSeries(co2s, '#ef4444', null, true);
    frames.forEach((f, i) => {
      const tip = `Y${f.year} · 人口 ${num(f.totalPop)} · 平均科技 ${f.avgTech ?? 0} · ${Number(f.globalTemp ?? 15).toFixed(1)}°C · CO₂ ${Math.round(Number(f.carbonLevel ?? 280))}ppm`;
      svgParts.push(`<circle cx="${xOf(i).toFixed(1)}" cy="${yTemp(temps[i]).toFixed(1)}" r="3.1" fill="#f59e0b"><title>${escapeHtml(tip)}</title></circle>`);
      svgParts.push(`<circle cx="${xOf(i).toFixed(1)}" cy="${yCo2(co2s[i]).toFixed(1)}" r="2.6" fill="#ef4444"><title>${escapeHtml(tip)}</title></circle>`);
    });
    svgParts.push(`<text x="${PL + 6}" y="13" fill="#f59e0b" font-size="10.5">● 全球气温 (°C)</text>`);
    svgParts.push(`<text x="${PL + 122}" y="13" fill="#ef4444" font-size="10.5">● 大气 CO₂ (ppm)</text>`);
  } else {
    const colorMap = { pop: ['#69df89', 'rgba(105,223,137,0.16)'], tech: ['#5dd8ff', 'rgba(93,216,255,0.16)'], civs: ['#e5c678', 'rgba(229,198,120,0.16)'] };
    const [col, fill] = colorMap[_ledgerTrendMetric] || colorMap.pop;
    const vals = frames.map((f) => _ledgerTrendMetric === 'pop' ? Number(f.totalPop || 0)
      : (_ledgerTrendMetric === 'tech' ? Number(f.avgTech || 0) : Number(f.aliveCivs || 0)));
    const yFn = buildSeries(vals, col, fill, false);
    frames.forEach((f, i) => {
      const tip = `Y${f.year} · 人口 ${num(f.totalPop)} · 平均科技 ${f.avgTech ?? 0} · 文明 ${f.aliveCivs} · ${Number(f.globalTemp ?? 15).toFixed(1)}°C`;
      svgParts.push(`<circle cx="${xOf(i).toFixed(1)}" cy="${yFn(vals[i]).toFixed(1)}" r="3.2" fill="${col}"><title>${escapeHtml(tip)}</title></circle>`);
    });
  }

  const midIdx = Math.floor((frames.length - 1) / 2);
  svgParts.push(`<text x="${PL}" y="${H - 10}" text-anchor="start" fill="#c6b99c" font-size="10.5">Y${minY}</text>`);
  if (frames.length > 2) {
    svgParts.push(`<text x="${xOf(midIdx).toFixed(1)}" y="${H - 10}" text-anchor="middle" fill="#c6b99c" font-size="10.5">Y${frames[midIdx].year}</text>`);
  }
  svgParts.push(`<text x="${W - PR}" y="${H - 10}" text-anchor="end" fill="#c6b99c" font-size="10.5">Y${maxY}</text>`);
  svgParts.push('</svg>');
  wrap.innerHTML = svgParts.join('');

  const first = frames[0];
  const last = frames[frames.length - 1];
  const popDelta = first.totalPop > 0 ? (((last.totalPop - first.totalPop) / first.totalPop) * 100).toFixed(1) : '0.0';
  summary.innerHTML =
    `<span class="trend-stat-chip">采样跨度 <b>Y${first.year} → Y${last.year}</b>（${frames.length} 帧）</span>` +
    `<span class="trend-stat-chip">人口变动 <b>${Number(popDelta) >= 0 ? '+' : ''}${popDelta}%</b></span>` +
    `<span class="trend-stat-chip">最新科技 <b>${num(last.avgTech ?? 0)}</b></span>` +
    `<span class="trend-stat-chip">当前气候 <b>${Number(last.globalTemp ?? 15).toFixed(1)}°C · CO₂ ${Math.round(Number(last.carbonLevel ?? 280))}ppm</b></span>`;
}

const STANCE_LABELS = {
  self: '己方',
  allied: '同盟',
  friendly: '友好',
  neutral: '中立',
  hostile: '敌对',
};

function renderLedgerModal() {
  const tbody = $('ledgerTableBody');
  if (!tbody) return;
  tbody.textContent = '';
  if (!Array.isArray(_ledgerCache) || _ledgerCache.length === 0) {
    tbody.innerHTML = '<tr><td colspan="10" style="text-align:center;opacity:0.7;">暂无列强数据，点击刷新重试</td></tr>';
    return;
  }
  for (const e of _ledgerCache) {
    const tr = document.createElement('tr');
    const isSelf = e.stance === 'self' || (playerCivId != null && Number(e.civId) === playerCivId);
    if (isSelf) tr.className = 'is-self';
    const stance = escapeHtml(e.stance || 'neutral');
    const stanceLabel = STANCE_LABELS[e.stance] || '中立';
    const relText = isSelf ? '—' : `${e.relation >= 0 ? '+' : ''}${e.relation} · ${stanceLabel}`;
    const vassalTag = (e.suzerainCivId && Number(e.suzerainCivId) > 0)
      ? ' <span class="vassal-badge">⛓ 附庸</span>' : '';
    const regimeTag = e.regimeLabel ? ` <span class="regime-badge">${escapeHtml(e.regimeLabel)}</span>` : '';
    const blocTag = e.blocName ? ` <span class="bloc-badge">🌐 ${escapeHtml(e.blocName)}</span>` : '';
    tr.innerHTML =
      `<td>${e.rank}</td>` +
      `<td><b>${escapeHtml(e.name)}</b>${vassalTag}${regimeTag}${blocTag} <span style="opacity:0.7;font-size:11px;">(${escapeHtml(e.personality || '-')})</span></td>` +
      `<td>${escapeHtml(e.era || '-')}</td>` +
      `<td>${num(e.population)}</td>` +
      `<td>${num(e.techLevel)}</td>` +
      `<td>${e.territoryCount}</td>` +
      `<td><b>${num(e.powerScore)}</b></td>` +
      `<td>${e.credibility}/100</td>` +
      `<td><span class="ledger-stance ${stance}">${escapeHtml(relText)}</span></td>` +
      `<td class="ledger-ops"></td>`;
    const ops = tr.querySelector('.ledger-ops');
    const locBtn = document.createElement('button');
    locBtn.type = 'button';
    locBtn.textContent = '定位';
    locBtn.addEventListener('click', () => {
      closeLedgerModal();
      focusCivilization(e.civId, e.name);
    });
    ops.appendChild(locBtn);
    if (!isSelf) {
      const chatBtn = document.createElement('button');
      chatBtn.type = 'button';
      chatBtn.textContent = '私聊';
      chatBtn.addEventListener('click', () => {
        closeLedgerModal();
        openDirectChatWith(e.civId, e.name);
      });
      ops.appendChild(chatBtn);
      const negBtn = document.createElement('button');
      negBtn.type = 'button';
      negBtn.textContent = '谈判';
      negBtn.addEventListener('click', () => {
        closeLedgerModal();
        if (typeof window.PlanetOpenIntrigue === 'function') {
          window.PlanetOpenIntrigue('neg', e.civId);
        } else {
          proposeDiplomacy(e.civId, e.name, 'alliance');
        }
      });
      ops.appendChild(negBtn);
      const tagBtn = document.createElement('button');
      tagBtn.type = 'button';
      tagBtn.className = 'btn-tag-switch';
      tagBtn.textContent = '切换执政';
      tagBtn.addEventListener('click', async () => {
        const ok = await openConfirmModal('切换执政国家', `确定接管并切换执政「${e.name}」吗？（P社式实时切国，可随时切回）`, '确认接管', '取消');
        if (!ok) return;
        closeLedgerModal();
        await switchToCiv(e.civId, e.name);
      });
      ops.appendChild(tagBtn);
    }
    tbody.appendChild(tr);
  }
}

function findBorderingOwnedRegion(regionId) {
  if (!playerCivId || !Array.isArray(lastRegions)) return null;
  const target = lastRegions.find((r) => r && r.id === Number(regionId));
  if (!target) return null;
  const nbrs = Array.isArray(target.neighbors) && target.neighbors.length > 0
    ? target.neighbors
    : (REGION_NEIGHBORS[target.id] || []);
  for (const nid of nbrs) {
    const r = lastRegions.find((x) => x && x.id === Number(nid));
    if (r && r.ownerCivId === playerCivId) return r;
  }
  return null;
}

function renderRegionQuickActions(detail, regionObj) {
  const box = $('regionQuickActions');
  if (!box) return;
  box.textContent = '';
  const rid = Number(detail && detail.id);
  const ownerId = Number((detail && detail.ownerCivId) || 0);
  if (!rid || !playerCivId) {
    box.hidden = true;
    return;
  }
  const addBtn = (label, cls, onClick) => {
    const b = document.createElement('button');
    b.type = 'button';
    b.textContent = label;
    if (cls) b.className = cls;
    b.addEventListener('click', onClick);
    box.appendChild(b);
  };
  const borderOwned = findBorderingOwnedRegion(rid);

  if (ownerId === 0 && borderOwned) {
    addBtn('🏴 拓荒占领 (12粮/产)', 'qa-expand', async () => {
      try {
        const res = await post(withSession(`/api/world/regions/${rid}/expand`), {});
        if (res && res.ok) {
          SoundFX.expand();
          showNotice(res.message || '拓荒成功！', 3000);
          await refresh();
          onRegionClick(rid);
        } else {
          showError((res && res.message) || '拓荒失败');
        }
      } catch (err) {
        showError('拓荒失败：' + err.message);
      }
    });
  } else if (ownerId > 0 && ownerId !== playerCivId) {
    if (borderOwned) {
      addBtn('⚔ 发起围城', 'qa-siege', async () => {
        try {
          const res = await post('/api/war/campaign', {
            sessionId: sessionId || '',
            fromRegionId: borderOwned.id,
            targetRegionId: rid,
          });
          if (res && res.ok) {
            SoundFX.war();
            showNotice(res.message || '已发起围城战役！', 3200);
            await refresh();
          } else {
            showError((res && (res.message || res.error)) || '发起围城失败');
          }
        } catch (err) {
          showError('发起围城失败：' + err.message);
        }
      });
    }
    addBtn('📜 上谈判桌', '', () => {
      if (typeof window.PlanetOpenIntrigue === 'function') {
        window.PlanetOpenIntrigue('neg', ownerId);
      } else {
        proposeDiplomacy(ownerId, detail.ownerCivName || ('文明-' + ownerId), 'alliance');
      }
    });
    addBtn('⚡ 通牒割地', 'qa-ultimatum', async () => {
      const ok = await openConfirmModal(
        `向「${detail.ownerCivName || ownerId}」发出最后通牒`,
        `强迫对方和平割让「${detail.name || rid}」？（若实力比不足，关系 -45 并直接拉响战火！）`,
        '发出通牒', '取消'
      );
      if (!ok) return;
      try {
        const res = await post('/api/governance/ultimatum', {
          sessionId: sessionId || '',
          targetCivId: ownerId,
          demandType: 'DEMAND_REGION',
          regionId: rid,
        });
        if (res && res.ok) {
          if (res.accepted) SoundFX.expand(); else SoundFX.war();
          showNotice(res.message || '通牒已送达', 4500);
          await refresh();
          onRegionClick(rid);
        } else {
          showError((res && res.message) || '通牒失败');
        }
      } catch (err) {
        showError('通牒失败：' + err.message);
      }
    });
  } else if (ownerId === playerCivId) {
    const td = (detail && detail.terrainDetail) || {};
    const fortBonus = Number(td.fortBonus || 0);
    const infraLevel = Number(td.infraLevel || 0);
    const runGov = async (url, method = 'POST', body = undefined) => {
      try {
        const opts = method === 'DELETE' ? { method: 'DELETE' } : undefined;
        const res = method === 'POST' ? await post(url, body) : await api(url, opts);
        if (res && res.ok) {
          SoundFX.expand();
          showNotice(res.message || '操作已完成', 3200);
          await refresh();
          if (res.state && _govState) {
            _govState = res.state;
            if (!$('governanceModal')?.hidden) renderGovernanceModal();
          }
          onRegionClick(rid);
        } else {
          showError((res && (res.message || res.error)) || '操作失败');
        }
      } catch (err) {
        showError('操作失败：' + err.message);
      }
    };
    const capId = _ledgerByCivId.get(playerCivId)?.capitalRegionId;
    if (capId !== rid) {
      addBtn('🏛 迁都至此', 'qa-gov', () => runGov(withSession(`/api/governance/region/${rid}/capital`), 'POST', {}));
    }
    if (infraLevel < 3) {
      addBtn(`🏗 投资基建 Lv.${infraLevel + 1} (12产)`, 'qa-gov', () => runGov(withSession(`/api/governance/region/${rid}/invest`), 'POST', {}));
    }
    if (fortBonus < 30) {
      addBtn(`🛡 修筑要塞 +10% (10产/军)`, 'qa-fort', () => runGov(withSession(`/api/governance/region/${rid}/fortify`), 'POST', {}));
    }
    addBtn('🌾 开仓赈济 (10粮)', 'qa-gov', () => runGov(withSession(`/api/governance/region/${rid}/pacify`), 'POST', {}));
    const ownedCount = (lastRegions || []).filter((r) => r && r.ownerCivId === playerCivId).length;
    if (ownedCount > 1) {
      addBtn('👑 分封附庸', 'qa-vassal', async () => {
        const vName = await openInputModal(
          `将「${detail.name || rid}」分封为附庸国`,
          '输入附庸国/自治领名称（年进贡 粮+1.2 产+1.2 军+0.8，本国民怨 -10）',
          `${detail.name || rid}自治领`,
          `${detail.name || rid}自治领`
        );
        if (vName === null) return;
        try {
          const res = await post(`/api/governance/region/${rid}/release-vassal`, {
            sessionId: sessionId || '',
            name: vName.trim(),
          });
          if (res && res.ok) {
            SoundFX.expand();
            showNotice(res.message || '已分封附庸国！', 4000);
            await refresh();
            onRegionClick(rid);
          } else {
            showError((res && res.message) || '分封失败');
          }
        } catch (err) {
          showError('分封失败：' + err.message);
        }
      });
      addBtn('🎁 和平赠地', 'qa-gov', async () => {
        const others = ((lastWorldState && lastWorldState.civilizations) || [])
          .filter((c) => c && c.population > 0 && Number(c.id) !== playerCivId);
        if (others.length === 0) {
          showError('当前没有可赠予的存活他国');
          return;
        }
        const picked = await openChoiceModal(
          `和平赠予「${detail.name || rid}」`,
          '选择接收领土的国家（双方关系 +35，威望 +5）',
          others.map((c) => ({ label: `${c.name}（人口 ${num(c.population)}）`, value: String(c.id) }))
        );
        if (!picked) return;
        try {
          const res = await post(`/api/governance/region/${rid}/cede`, {
            sessionId: sessionId || '',
            targetCivId: Number(picked),
          });
          if (res && res.ok) {
            SoundFX.expand();
            showNotice(res.message || '已和平赠地', 3500);
            await refresh();
            onRegionClick(rid);
          } else {
            showError((res && res.message) || '赠地失败');
          }
        } catch (err) {
          showError('赠地失败：' + err.message);
        }
      });
    }

    const terr = String((regionObj && regionObj.terrain) || td.terrain || 'plains').toLowerCase();
    const runGeo = async (projectType, okMsg) => {
      try {
        const res = await post('/api/geo/project', {
          sessionId: sessionId || '',
          projectType,
          regionId: rid,
          targetRegionId: null,
        });
        if (res && res.ok) {
          SoundFX.expand();
          showNotice(res.message || okMsg, 3200);
          await refresh();
          onRegionClick(rid);
        } else {
          showError((res && (res.message || res.error)) || '工程建造失败');
        }
      } catch (err) {
        showError('工程建造失败：' + err.message);
      }
    };
    if (terr === 'desert') {
      addBtn('🌱 沙漠绿化 (15产)', 'qa-eco', () => runGeo('GREENING', '沙漠绿化成功！'));
    }
    if (['plains', 'desert', 'mountain', 'tundra'].includes(terr)) {
      addBtn('🌳 生态造林 (12产)', 'qa-eco', () => runGeo('REFOREST', '生态造林完成！'));
    }
    addBtn('⚡ 清洁能源 (18产10科)', 'qa-eco', () => runGeo('CLEAN_ENERGY', '清洁能源网建成！'));
  }

  box.hidden = box.children.length === 0;
}
let showYieldOverlay = true;
let mapDecorBuilt = false;

const FOG_COLOR = '#c9b48d';
const UNOWNED_FILL = '#4b5a69';
const UNMAPPED_FILL = '#2f3d4d';

function safeTerrainKey(raw) {
  const key = String(raw || 'plains').toLowerCase();
  return terrainById.has(key) ? key : 'plains';
}

function resolveRegionTerrain(region) {
  const key = safeTerrainKey(region && region.terrain);
  const base = terrainById.get(key) || DEFAULT_TERRAINS[0];
  return {
    id: key,
    label: (region && region.terrainLabel) || base.label || TERRAIN_LABELS[key] || key,
    foodYield: typeof (region && region.foodYield) === 'number' ? region.foodYield : base.foodYield,
    productionYield: typeof (region && region.productionYield) === 'number' ? region.productionYield : base.productionYield,
    scienceYield: typeof (region && region.scienceYield) === 'number' ? region.scienceYield : base.scienceYield,
    defenseBonus: typeof (region && region.defenseBonus) === 'number' ? region.defenseBonus : base.defenseBonus,
    moveCost: typeof (region && region.moveCost) === 'number' ? region.moveCost : base.moveCost,
    habitability: typeof (region && region.habitability) === 'number' ? region.habitability : base.habitability,
    elevation: typeof (region && region.elevation) === 'number' ? region.elevation : null,
    fertility: typeof (region && region.fertility) === 'number' ? region.fertility : null,
    strategicResource: (region && region.strategicResource) ? String(region.strategicResource) : null,
    description: (region && region.summary) || base.description || '',
  };
}

async function loadTerrains() {
  try {
    const data = await api('/api/world/terrains', { cache: 'no-store' });
    if (Array.isArray(data) && data.length > 0) {
      terrainDefs = data;
      terrainById = new Map(data.map((t) => [String(t.id).toLowerCase(), t]));
      for (const t of data) {
        if (t && t.id && t.label) TERRAIN_LABELS[String(t.id).toLowerCase()] = t.label;
      }
    }
  } catch (e) {
    // 沿用本地兜底表
  }
  renderTerrainLegend();
}

async function loadClimates() {
  try {
    const data = await api('/api/world/climates', { cache: 'no-store' });
    if (Array.isArray(data) && data.length > 0) {
      climateDefs = data;
      climateById = new Map(data.map((c) => [String(c.id).toLowerCase(), c]));
    }
  } catch (e) {
    // 沿用本地兜底表
  }
  if (currentLens === 'climate') renderTerrainLegend();
}

function climateRegionColor(region) {
  const code = String((region && region.climate) || 'temperate').toLowerCase();
  const temp = typeof (region && region.localTemp) === 'number'
    ? region.localTemp
    : ((climateById.get(code) || {}).baseTemp ?? 15.0);
  if (temp <= -3) return '#2f6fa3';
  if (temp <= 4) return '#5dade2';
  if (temp <= 10) return '#6b8299';
  if (code === 'arid') return temp >= 30 ? '#d9534f' : '#d9923b';
  if (code === 'tropical') return temp >= 30 ? '#e06643' : '#16a085';
  if (temp <= 17) return '#3a9d6a';
  if (temp <= 23) return '#6ab04c';
  if (temp <= 28) return '#d4a34a';
  return '#d9534f';
}

function renderTerrainLegend() {
  const body = $('terrainLegendBody');
  const titleEl = $('terrainLegendTitle');
  const scale = $('defenseScaleNote');
  const cScale = $('climateScaleNote');
  const dScale = $('diplomacyScaleNote');
  if (!body) return;

  if (currentLens === 'diplomacy') {
    if (titleEl) titleEl.textContent = '外交姿态镜片图例';
    body.innerHTML = DIPLOMACY_LEGEND.map((d) => (
      `<div class="legend-row">` +
        `<span class="legend-swatch climate-swatch" style="background:${escapeHtml(d.colorHex)}" aria-hidden="true"></span>` +
        `<span class="legend-name">${escapeHtml(d.label)}</span>` +
        `<div class="legend-desc">${escapeHtml(d.desc)}</div>` +
      `</div>`
    )).join('');
    if (scale) scale.hidden = true;
    if (cScale) cScale.hidden = true;
    if (dScale) dScale.hidden = false;
    return;
  }

  if (currentLens === 'climate') {
    if (titleEl) titleEl.textContent = '六大气候带数值图例';
    body.innerHTML = climateDefs.map((c) => {
      const foodPct = Math.round((Number(c.foodMod) || 0) * 100);
      const attrPct = Math.round((Number(c.baseMoveAttrition) || 0) * 100);
      const foodTxt = `${foodPct >= 0 ? '+' : ''}${foodPct}%`;
      const sw = escapeHtml(c.colorHex || '#3a9d6a');
      return (
        `<div class="legend-row">` +
          `<span class="legend-swatch climate-swatch" style="background:${sw}" aria-hidden="true"></span>` +
          `<span class="legend-name">${escapeHtml(c.label || c.id)}</span>` +
          `<div class="legend-stats">` +
            `<span>均温 ${escapeHtml(Number(c.baseTemp || 15).toFixed(1))}°C</span>` +
            `<span>降水 ${escapeHtml(c.baseRainfall ?? 55)}%</span>` +
            `<span class="y-food">粮 ${foodTxt}</span>` +
            `<span class="y-def">损耗 ${attrPct}%</span>` +
          `</div>` +
          (c.description ? `<div class="legend-desc">${escapeHtml(c.description)}</div>` : '') +
        `</div>`
      );
    }).join('');
    if (scale) scale.hidden = true;
    if (cScale) cScale.hidden = false;
    if (dScale) dScale.hidden = true;
    return;
  }

  if (titleEl) titleEl.textContent = '六大地形数值图例';
  body.innerHTML = terrainDefs.map((t) => {
    const id = safeTerrainKey(t.id);
    const label = escapeHtml(t.label || TERRAIN_LABELS[id] || id);
    const desc = escapeHtml(t.description || '');
    const move = Number(t.moveCost || 1).toFixed(1);
    const hab = Number(t.habitability || 1).toFixed(2);
    return (
      `<div class="legend-row">` +
        `<svg class="legend-swatch" viewBox="0 0 28 22" aria-hidden="true">` +
          `<rect width="28" height="22" fill="url(#terrain-${escapeHtml(id)})"/>` +
        `</svg>` +
        `<span class="legend-name">${label}</span>` +
        `<div class="legend-stats">` +
          `<span class="y-food">粮 ${escapeHtml(t.foodYield)}</span>` +
          `<span class="y-prod">产 ${escapeHtml(t.productionYield)}</span>` +
          `<span class="y-sci">科 ${escapeHtml(t.scienceYield)}</span>` +
          `<span class="y-def">防 +${escapeHtml(t.defenseBonus)}%</span>` +
          `<span>行军 ${escapeHtml(move)}</span>` +
          `<span>宜居 ${escapeHtml(hab)}</span>` +
        `</div>` +
        (desc ? `<div class="legend-desc">${desc}</div>` : '') +
      `</div>`
    );
  }).join('');

  if (scale) scale.hidden = currentLens !== 'defense';
  if (cScale) cScale.hidden = true;
  if (dScale) dScale.hidden = true;
}

function defenseHeatColor(rt) {
  const defScore = Math.max(0, Math.min(60, Number(rt.defenseBonus) || 0)) / 60;
  const elevScore = rt.elevation !== null ? Math.max(0, Math.min(100, rt.elevation)) / 100 : defScore;
  const score = defScore * 0.65 + elevScore * 0.35;
  if (score < 0.2) return '#2f6d52';
  if (score < 0.4) return '#6a994e';
  if (score < 0.6) return '#d4a34a';
  if (score < 0.8) return '#c96f32';
  return '#9e2a2b';
}

function colorForCiv(civId) {
  if (playerCivId != null && civId === playerCivId) return PLAYER_COLOR;
  const palette = ['#3d7ec4', '#5869cc', '#2c93b5', '#8a5fc4', '#4b86a8', '#7a63b8'];
  return palette[Math.abs(Number(civId) || 0) % palette.length];
}

let mapSvgPromise = null;
let mapErrorShown = false;
let mapSvgSource = null;

let baseView = { x: 0, y: 0, w: 1000, h: 500 };
const MIN_SCALE = 1;
const MAX_SCALE = 12;
const INITIAL_SCALE = 1.65;

let mainView = { scale: INITIAL_SCALE, cx: baseView.x + baseView.w / 2, cy: baseView.y + baseView.h / 2 };
let hasAutoCenteredOnPlayer = false;

/** 首次进入 / 切换文明 / 新开局 / 读档后将主地图平滑聚焦到己方领土质心（仅触发一次，不抢后续手动操作）。 */
function centerOnPlayerTerritory(regions, preferredScale = 2.15) {
  if (!playerCivId || playerCivId <= 0 || !Array.isArray(regions) || regions.length === 0) return false;
  let owned = regions.filter((r) => r && r.ownerCivId === playerCivId && r.explored !== false);
  if (owned.length === 0) owned = regions.filter((r) => r && r.ownerCivId === playerCivId);
  if (owned.length === 0) return false;

  const pts = [];
  for (const r of owned) {
    const c = getRegionCenter(r.id);
    if (c && Number.isFinite(c.x) && Number.isFinite(c.y)) pts.push(c);
  }
  if (pts.length === 0) {
    // 兜底：若己方领土无 SVG 路径（如南极洲），改用任意已探索区域的有效中心点
    for (const r of regions) {
      if (!r || r.explored === false) continue;
      const c = getRegionCenter(r.id);
      if (c && Number.isFinite(c.x) && Number.isFinite(c.y)) pts.push(c);
    }
  }
  if (pts.length === 0) return false;

  let sumX = 0;
  let sumY = 0;
  for (const p of pts) { sumX += p.x; sumY += p.y; }
  mainView.scale = Math.max(mainView.scale, preferredScale);
  centerMainAt(sumX / pts.length, sumY / pts.length);
  $('mainMap')?.setAttribute('data-auto-centered', String(playerCivId));
  return true;
}

function loadMapSvg() {
  if (mapSvgPromise === null) {
    mapSvgPromise = (async () => {
      const response = await fetch('/world-map.svg');
      if (!response.ok) throw new Error(`/world-map.svg 返回 ${response.status}`);
      const text = await response.text();
      const parsed = new DOMParser().parseFromString(text, 'image/svg+xml');
      const source = parsed.documentElement;
      if (!source || source.nodeName.toLowerCase() !== 'svg' || parsed.querySelector('parsererror')) {
        throw new Error('world-map.svg 解析失败');
      }
      mapSvgSource = source;
      baseView = parseViewBox(source.getAttribute('viewBox'));
      if (!source.querySelector('#aq')) {
        // 原图底边贴着南美火地岛(y≈692.5)，向下扩展 28 像素留出南大洋与南极洲空间
        baseView = { x: baseView.x, y: baseView.y, w: baseView.w, h: baseView.h + 28 };
      }
      mainView = { scale: INITIAL_SCALE, cx: baseView.x + baseView.w / 2, cy: baseView.y + baseView.h / 2 };
      mapDecorBuilt = false;
      return true;
    })().catch((error) => {
      mapSvgPromise = null;
      throw error;
    });
  }
  return mapSvgPromise;
}

function parseViewBox(text) {
  const parts = (text || '').split(/[\s,]+/).map(Number);
  if (parts.length === 4 && parts.every((n) => Number.isFinite(n)) && parts[2] > 0 && parts[3] > 0) {
    return { x: parts[0], y: parts[1], w: parts[2], h: parts[3] };
  }
  return { x: 0, y: 0, w: 1000, h: 500 };
}

function ensureMainMapDecor() {
  if (mapDecorBuilt) return;
  const oceanLayer = $('mapOceanLayer');
  const decorLayer = $('mapDecorLayer');
  if (!oceanLayer || !decorLayer) return;

  oceanLayer.textContent = '';
  decorLayer.textContent = '';

  const pad = 600;
  const oceanRect = document.createElementNS(SVG_NS, 'rect');
  oceanRect.setAttribute('id', 'mapOceanRect');
  oceanRect.setAttribute('x', baseView.x - pad);
  oceanRect.setAttribute('y', baseView.y - pad);
  oceanRect.setAttribute('width', baseView.w + pad * 2);
  oceanRect.setAttribute('height', baseView.h + pad * 2);
  oceanRect.setAttribute('fill', isSmoothMode() ? '#142c42' : 'url(#oceanGrad)');
  oceanLayer.appendChild(oceanRect);

  const gridRect = document.createElementNS(SVG_NS, 'rect');
  gridRect.setAttribute('id', 'mapGraticuleRect');
  gridRect.setAttribute('x', baseView.x - pad);
  gridRect.setAttribute('y', baseView.y - pad);
  gridRect.setAttribute('width', baseView.w + pad * 2);
  gridRect.setAttribute('height', baseView.h + pad * 2);
  gridRect.setAttribute('fill', 'url(#graticule)');
  oceanLayer.appendChild(gridRect);

  decorLayer.appendChild(buildCompassRose(baseView.x + baseView.w * 0.13, baseView.y + baseView.h * 0.72, 42, 0.24));
  decorLayer.appendChild(buildCompassRose(baseView.x + baseView.w * 0.68, baseView.y + baseView.h * 0.66, 24, 0.16));
  mapDecorBuilt = true;
}

function buildCompassRose(cx, cy, r, opacity) {
  const g = document.createElementNS(SVG_NS, 'g');
  g.setAttribute('transform', `translate(${cx}, ${cy})`);
  g.setAttribute('opacity', String(opacity));
  g.setAttribute('pointer-events', 'none');

  const outer = document.createElementNS(SVG_NS, 'circle');
  outer.setAttribute('r', String(r));
  outer.setAttribute('fill', 'none');
  outer.setAttribute('stroke', '#e5c678');
  outer.setAttribute('stroke-width', '0.9');
  g.appendChild(outer);

  const inner = document.createElementNS(SVG_NS, 'circle');
  inner.setAttribute('r', String(r * 0.78));
  inner.setAttribute('fill', 'none');
  inner.setAttribute('stroke', '#e5c678');
  inner.setAttribute('stroke-width', '0.45');
  inner.setAttribute('stroke-dasharray', '2 2.5');
  g.appendChild(inner);

  for (let i = 0; i < 8; i++) {
    const angle = (Math.PI / 4) * i;
    const isMajor = i % 2 === 0;
    const tip = isMajor ? r * 1.12 : r * 0.72;
    const wing = isMajor ? r * 0.15 : r * 0.1;
    const x1 = Math.sin(angle) * tip;
    const y1 = -Math.cos(angle) * tip;
    const lx = Math.sin(angle - Math.PI / 2) * wing;
    const ly = -Math.cos(angle - Math.PI / 2) * wing;
    const rx = Math.sin(angle + Math.PI / 2) * wing;
    const ry = -Math.cos(angle + Math.PI / 2) * wing;

    const poly1 = document.createElementNS(SVG_NS, 'polygon');
    poly1.setAttribute('points', `0,0 ${lx},${ly} ${x1},${y1}`);
    poly1.setAttribute('fill', '#e5c678');
    g.appendChild(poly1);

    const poly2 = document.createElementNS(SVG_NS, 'polygon');
    poly2.setAttribute('points', `0,0 ${rx},${ry} ${x1},${y1}`);
    poly2.setAttribute('fill', 'none');
    poly2.setAttribute('stroke', '#e5c678');
    poly2.setAttribute('stroke-width', '0.5');
    g.appendChild(poly2);
  }

  const label = document.createElementNS(SVG_NS, 'text');
  label.setAttribute('y', String(-r * 1.24));
  label.setAttribute('text-anchor', 'middle');
  label.setAttribute('fill', '#e5c678');
  label.setAttribute('font-family', 'Georgia, serif');
  label.setAttribute('font-size', String(r * 0.28));
  label.textContent = 'N';
  g.appendChild(label);
  return g;
}

function renderMapToSvg(svg, regions) {
  if (!mapSvgSource) return;
  svg.setAttribute('viewBox', `${baseView.x} ${baseView.y} ${baseView.w} ${baseView.h}`);
  svg.removeAttribute('width');
  svg.removeAttribute('height');
  svg.innerHTML = mapSvgSource.innerHTML;

  const byId = new Map((Array.isArray(regions) ? regions : []).filter(Boolean).map((r) => [r.id, r]));
  for (const element of svg.querySelectorAll('[id]')) {
    const regionId = COUNTRY_REGION.get(element.id);
    if (regionId === undefined) {
      element.setAttribute('fill', UNMAPPED_FILL);
      element.setAttribute('fill-opacity', '1');
      continue;
    }
    const region = byId.get(regionId);
    element.setAttribute('fill', miniRegionFill(region));
    element.setAttribute('fill-opacity', '1');
    ensureTitle(element).textContent = regionHoverText(region, regionId);
  }
}

function miniRegionFill(region) {
  if (region && region.explored === false) return FOG_COLOR;
  const rt = resolveRegionTerrain(region);
  const ownerId = region ? region.ownerCivId : 0;
  if (currentLens === 'diplomacy') return diplomacyRegionColor(region);
  if (currentLens === 'climate') return climateRegionColor(region);
  if (currentLens === 'defense') return defenseHeatColor(rt);
  if (currentLens === 'political' && ownerId) return colorForCiv(ownerId);
  if (ownerId && currentLens === 'terrain') return colorForCiv(ownerId);
  return TERRAIN_FALLBACK_COLORS[rt.id] || UNOWNED_FILL;
}

function ensureTitle(element) {
  for (const child of element.children) {
    if (child.tagName.toLowerCase() === 'title') return child;
  }
  const title = document.createElementNS(SVG_NS, 'title');
  element.insertBefore(title, element.firstChild);
  return title;
}

function regionHoverText(region, regionId) {
  if (region && region.explored === false) return '未探索（战争迷雾）';
  const regionName = region && region.name ? region.name : `区域 ${regionId}`;
  const rt = resolveRegionTerrain(region);
  const ownerName = region && region.ownerCivName ? region.ownerCivName : '无主';
  const climatePart = region && region.climateLabel
    ? ` · ${region.climateLabel}${typeof region.localTemp === 'number' ? ' ' + region.localTemp.toFixed(1) + '°C' : ''}`
    : '';
  return `${regionName} · ${rt.label}${climatePart}（粮${rt.foodYield} 产${rt.productionYield} 科${rt.scienceYield} 防+${rt.defenseBonus}%）· ${ownerName}`;
}

function collectPathStrings(element) {
  if (element.tagName.toLowerCase() === 'path') {
    const d = element.getAttribute('d');
    return d ? [d] : [];
  }
  const list = [];
  for (const p of element.querySelectorAll('path')) {
    const d = p.getAttribute('d');
    if (d) list.push(d);
  }
  return list;
}

function computeMapSignature(regions) {
  let sig = `${graphicsMode}|${currentLens}|${playerCivId || 0}`;
  if (Array.isArray(regions)) {
    for (let i = 0; i < regions.length; i++) {
      const r = regions[i];
      if (!r) continue;
      sig += `;${r.id}:${r.ownerCivId || 0}:${r.explored === false ? 0 : 1}:${r.terrain || ''}:${r.strategicResource || ''}:${r.fortBonus || 0}:${r.infraLevel || 0}:${r.isCapital ? 1 : 0}:${r.suzerainCivId || 0}:${r.blocId || ''}`;
      if (currentLens === 'climate') {
        sig += `:${r.climate || ''}:${Math.round(Number(r.localTemp) || 0)}`;
      } else if (currentLens === 'diplomacy') {
        sig += `:${civStanceForMap(r.ownerCivId || 0)}`;
      }
    }
  }
  return sig;
}

function buildAntarcticaPath(view) {
  const x0 = view.x + view.w * 0.13;
  const w = view.w * 0.77;
  const yTop = view.y + view.h - 22;
  const yBot = view.y + view.h - 2;
  const pts = [
    [0.00, 10], [0.04, 4], [0.09, 6], [0.13, 0], [0.18, 5],
    [0.24, 3], [0.31, 8], [0.38, 2], [0.46, 5], [0.54, 1],
    [0.62, 6], [0.70, 2], [0.78, 7], [0.85, 3], [0.92, 6],
    [0.97, 2], [1.00, 9]
  ];
  let d = `M ${(x0 + pts[0][0] * w).toFixed(1)} ${(yTop + pts[0][1]).toFixed(1)}`;
  for (let i = 1; i < pts.length; i++) {
    d += ` L ${(x0 + pts[i][0] * w).toFixed(1)} ${(yTop + pts[i][1]).toFixed(1)}`;
  }
  d += ` L ${(x0 + w).toFixed(1)} ${yBot.toFixed(1)} L ${x0.toFixed(1)} ${yBot.toFixed(1)} Z`;
  return d;
}

function createAntarcticaElement(view) {
  const aq = document.createElementNS(SVG_NS, 'path');
  aq.setAttribute('id', 'aq');
  aq.setAttribute('d', buildAntarcticaPath(view));
  aq.setAttribute('stroke', '#1c2b3c');
  aq.setAttribute('stroke-width', '0.8');
  return aq;
}

function renderMainMap(regions, force = false) {
  const terrainLayer = $('mapTerrainLayer');
  const tintLayer = $('mapTintLayer');
  const borderLayer = $('mapBorderLayer');
  if (!terrainLayer || !tintLayer || !borderLayer || !mapSvgSource) return;

  ensureMainMapDecor();

  if (!_mainMapDomInitialized) {
    terrainLayer.innerHTML = mapSvgSource.innerHTML;
    if (!terrainLayer.querySelector('#aq')) {
      terrainLayer.appendChild(createAntarcticaElement(baseView));
    }
    _mainMapRegionEls = [];
    for (const element of terrainLayer.querySelectorAll('[id]')) {
      const regionId = COUNTRY_REGION.get(element.id);
      if (regionId === undefined) {
        element.setAttribute('fill', UNMAPPED_FILL);
        element.setAttribute('fill-opacity', '1');
        continue;
      }
      element.classList.add('clickable');
      element.dataset.regionId = regionId;
      _mainMapRegionEls.push({
        el: element,
        regionId,
        paths: collectPathStrings(element),
        titleEl: ensureTitle(element),
      });
    }
    _mainMapDomInitialized = true;
    _regionCentersReady = false;
  }

  if (_timelapseActive) return;
  const sig = computeMapSignature(regions);
  if (!force && sig === _lastMainMapSig) {
    redrawMapOverlays(regions);
    return;
  }
  _lastMainMapSig = sig;

  const smooth = isSmoothMode();
  const byId = new Map((Array.isArray(regions) ? regions : []).filter(Boolean).map((r) => [r.id, r]));
  const tintFrag = document.createDocumentFragment();
  const borderFrag = document.createDocumentFragment();

  for (let i = 0; i < _mainMapRegionEls.length; i++) {
    const entry = _mainMapRegionEls[i];
    const element = entry.el;
    const regionId = entry.regionId;
    const region = byId.get(regionId);
    const isFog = region && region.explored === false;

    if (isFog) {
      element.classList.add('region-fog');
      element.classList.remove('region-explored');
      element.setAttribute('fill', smooth ? FOG_COLOR : 'url(#parchmentFog)');
      element.setAttribute('fill-opacity', '1');
      entry.titleEl.textContent = '未探索（战争迷雾）';
      continue;
    }

    const rt = resolveRegionTerrain(region);
    element.classList.remove('region-fog');
    element.classList.add('region-explored');
    element.setAttribute('fill', smooth ? (TERRAIN_FALLBACK_COLORS[rt.id] || UNOWNED_FILL) : `url(#terrain-${rt.id})`);
    element.setAttribute('fill-opacity', '1');
    entry.titleEl.textContent = regionHoverText(region, regionId);

    const ownerId = region ? (region.ownerCivId || 0) : 0;
    const isPlayer = playerCivId != null && ownerId === playerCivId;
    const paths = entry.paths;

    let tintFill = null;
    let tintOpacity = 0;
    if (currentLens === 'diplomacy') {
      tintFill = diplomacyRegionColor(region);
      tintOpacity = ownerId ? 0.66 : 0.34;
    } else if (currentLens === 'climate') {
      tintFill = climateRegionColor(region);
      tintOpacity = 0.62;
    } else if (currentLens === 'defense') {
      tintFill = defenseHeatColor(rt);
      tintOpacity = 0.60;
    } else if (currentLens === 'political') {
      tintFill = ownerId ? colorForCiv(ownerId) : '#243344';
      tintOpacity = ownerId ? 0.62 : 0.30;
    } else if (ownerId) {
      tintFill = colorForCiv(ownerId);
      tintOpacity = 0.30;
    }

    if (tintFill && tintOpacity > 0) {
      for (let j = 0; j < paths.length; j++) {
        const tp = document.createElementNS(SVG_NS, 'path');
        tp.setAttribute('d', paths[j]);
        tp.setAttribute('fill', tintFill);
        tp.setAttribute('fill-opacity', String(tintOpacity));
        tintFrag.appendChild(tp);
      }
    }

    if (isPlayer) {
      for (let j = 0; j < paths.length; j++) {
        if (smooth) {
          const single = document.createElementNS(SVG_NS, 'path');
          single.setAttribute('d', paths[j]);
          single.setAttribute('stroke', '#e5c678');
          single.setAttribute('stroke-width', '2.1');
          borderFrag.appendChild(single);
        } else {
          const outer = document.createElementNS(SVG_NS, 'path');
          outer.setAttribute('d', paths[j]);
          outer.setAttribute('stroke', '#b82525');
          outer.setAttribute('stroke-width', '2.8');
          outer.style.vectorEffect = 'non-scaling-stroke';
          borderFrag.appendChild(outer);

          const inner = document.createElementNS(SVG_NS, 'path');
          inner.setAttribute('d', paths[j]);
          inner.setAttribute('stroke', '#e5c678');
          inner.setAttribute('stroke-width', '1.15');
          inner.setAttribute('stroke-opacity', '0.92');
          inner.style.vectorEffect = 'non-scaling-stroke';
          borderFrag.appendChild(inner);
        }
      }
    } else if (ownerId && region && hasForeignNeighbor(region, byId)) {
      for (let j = 0; j < paths.length; j++) {
        if (smooth) {
          const single = document.createElementNS(SVG_NS, 'path');
          single.setAttribute('d', paths[j]);
          single.setAttribute('stroke', colorForCiv(ownerId));
          single.setAttribute('stroke-width', '1.5');
          borderFrag.appendChild(single);
        } else {
          const outer = document.createElementNS(SVG_NS, 'path');
          outer.setAttribute('d', paths[j]);
          outer.setAttribute('stroke', '#08111c');
          outer.setAttribute('stroke-width', '2.2');
          outer.style.vectorEffect = 'non-scaling-stroke';
          borderFrag.appendChild(outer);

          const inner = document.createElementNS(SVG_NS, 'path');
          inner.setAttribute('d', paths[j]);
          inner.setAttribute('stroke', colorForCiv(ownerId));
          inner.setAttribute('stroke-width', '0.95');
          inner.setAttribute('stroke-opacity', '0.85');
          inner.style.vectorEffect = 'non-scaling-stroke';
          borderFrag.appendChild(inner);
        }
      }
    }
  }

  tintLayer.textContent = '';
  tintLayer.appendChild(tintFrag);
  borderLayer.textContent = '';
  borderLayer.appendChild(borderFrag);

  if (!_regionCentersReady) {
    rebuildRegionCenters();
    _regionCentersReady = true;
  }
  renderYieldOverlay(regions);
  renderStrategicOverlay(regions);
  renderCivLabels(regions);
  if (_selectedRegionId != null) renderSelectedRegionHighlight(_selectedRegionId);
  for (const fn of _mapOverlayCallbacks) {
    try { fn(regions); } catch (e) { /* ignore overlay errors */ }
  }
  updateMainMapView();
}

const _mapOverlayCallbacks = [];
const _regionDetailHooks = [];
const _worldResetHooks = [];
const _periodicSyncHooks = [];
function registerMapOverlay(fn) {
  if (typeof fn === 'function') _mapOverlayCallbacks.push(fn);
}
function registerRegionDetailHook(fn) {
  if (typeof fn === 'function') _regionDetailHooks.push(fn);
}
function registerWorldResetHook(fn) {
  if (typeof fn === 'function') _worldResetHooks.push(fn);
}
function registerPeriodicSyncHook(fn) {
  if (typeof fn === 'function') _periodicSyncHooks.push(fn);
}
function redrawMapOverlays(regions) {
  const target = Array.isArray(regions) ? regions : lastRegions;
  for (const fn of _mapOverlayCallbacks) {
    try { fn(target); } catch (e) { /* ignore overlay errors */ }
  }
}
function notifyWorldReset() {
  _seenEventIds.clear();
  _wsEventsCache = [];
  _prevEra = null;
  _silentSeedEvents = true;
  _activeInteractiveEventId = null;
  _selectedRegionId = null;
  renderSelectedRegionHighlight(null);
  closeInteractiveEventModal(false);
  invalidateMapCache();
  for (const fn of _worldResetHooks) {
    try { fn(); } catch (e) { /* ignore hook errors */ }
  }
}

function rebuildRegionCenters() {
  for (const key of Object.keys(REGION_CENTERS)) delete REGION_CENTERS[key];
  const terrainLayer = $('mapTerrainLayer');
  if (!terrainLayer) return;

  const bestArea = new Map();
  for (const el of terrainLayer.querySelectorAll('[data-region-id]')) {
    const rid = Number(el.dataset.regionId);
    try {
      const bbox = el.getBBox();
      const area = bbox.width * bbox.height;
      if (bbox.width > 0 && area > (bestArea.get(rid) || 0)) {
        bestArea.set(rid, area);
        REGION_CENTERS[rid] = { x: bbox.x + bbox.width / 2, y: bbox.y + bbox.height / 2 };
      }
    } catch (e) {
      // 忽略异常元素
    }
  }
}

function renderYieldOverlay(regions) {
  const layer = $('yieldOverlayLayer');
  if (!layer) return;
  layer.classList.toggle('hidden', !showYieldOverlay);
  if (!showYieldOverlay) return;
  layer.textContent = '';

  const smooth = isSmoothMode();
  const frag = document.createDocumentFragment();
  const placed = [];
  for (const region of Array.isArray(regions) ? regions : []) {
    if (!region || region.explored === false) continue;
    const rawCenter = REGION_CENTERS[region.id];
    if (!rawCenter) continue;

    let cx = rawCenter.x;
    let cy = rawCenter.y;
    for (let iter = 0; iter < 3; iter++) {
      for (const p of placed) {
        const dx = cx - p.x;
        const dy = cy - p.y;
        if (Math.abs(dx) < 34 && Math.abs(dy) < 13) {
          cy += (dy >= 0 ? 1 : -1) * (13 - Math.abs(dy)) * 0.6;
        }
      }
    }
    placed.push({ x: cx, y: cy });

    const rt = resolveRegionTerrain(region);
    const hasDef = rt.defenseBonus >= 20;
    const isPlayer = playerCivId != null && region.ownerCivId === playerCivId;
    const pillW = hasDef ? 50 : 34;
    const pillH = 10.5;

    const g = document.createElementNS(SVG_NS, 'g');
    g.setAttribute('transform', `translate(${cx}, ${cy})`);
    if (!smooth) g.setAttribute('filter', 'url(#yieldShadow)');

    const bg = document.createElementNS(SVG_NS, 'rect');
    bg.setAttribute('x', String(-pillW / 2));
    bg.setAttribute('y', String(-pillH / 2));
    bg.setAttribute('width', String(pillW));
    bg.setAttribute('height', String(pillH));
    bg.setAttribute('rx', '5.2');
    bg.setAttribute('class', 'yield-pill-bg' + (isPlayer ? ' is-player' : ''));
    g.appendChild(bg);

    const startX = -pillW / 2 + 4.5;
    const addChip = (offsetX, color, value, cls) => {
      const dot = document.createElementNS(SVG_NS, 'circle');
      dot.setAttribute('cx', String(offsetX));
      dot.setAttribute('cy', '0');
      dot.setAttribute('r', '1.8');
      dot.setAttribute('fill', color);
      g.appendChild(dot);

      const txt = document.createElementNS(SVG_NS, 'text');
      txt.setAttribute('x', String(offsetX + 3));
      txt.setAttribute('y', '1.8');
      txt.setAttribute('class', `yield-val ${cls}`);
      txt.textContent = String(value);
      g.appendChild(txt);
    };

    addChip(startX, '#69df89', rt.foodYield, 'food');
    addChip(startX + 9.5, '#f6bd60', rt.productionYield, 'prod');
    addChip(startX + 19, '#5dd8ff', rt.scienceYield, 'sci');

    if (hasDef) {
      const sBg = document.createElementNS(SVG_NS, 'rect');
      sBg.setAttribute('x', String(pillW / 2 - 15.8));
      sBg.setAttribute('y', '-3.8');
      sBg.setAttribute('width', '14.5');
      sBg.setAttribute('height', '7.6');
      sBg.setAttribute('rx', '3.5');
      sBg.setAttribute('class', 'yield-shield-bg');
      g.appendChild(sBg);

      const sTxt = document.createElementNS(SVG_NS, 'text');
      sTxt.setAttribute('x', String(pillW / 2 - 8.5));
      sTxt.setAttribute('y', '1.5');
      sTxt.setAttribute('text-anchor', 'middle');
      sTxt.setAttribute('class', 'yield-shield-txt');
      sTxt.textContent = `+${rt.defenseBonus}%`;
      g.appendChild(sTxt);
    }

    if (rt.strategicResource) {
      const resG = document.createElementNS(SVG_NS, 'g');
      resG.setAttribute('class', 'yield-res-group');
      const resText = rt.strategicResource;
      const resW = Math.max(18, resText.length * 5.2 + 6);

      const rBg = document.createElementNS(SVG_NS, 'rect');
      rBg.setAttribute('x', String(-resW / 2));
      rBg.setAttribute('y', String(pillH / 2 + 1.4));
      rBg.setAttribute('width', String(resW));
      rBg.setAttribute('height', '7.8');
      rBg.setAttribute('rx', '3.8');
      rBg.setAttribute('class', 'yield-res-bg');
      resG.appendChild(rBg);

      const rTxt = document.createElementNS(SVG_NS, 'text');
      rTxt.setAttribute('x', '0');
      rTxt.setAttribute('y', String(pillH / 2 + 6.9));
      rTxt.setAttribute('text-anchor', 'middle');
      rTxt.setAttribute('class', 'yield-res-txt');
      rTxt.textContent = resText;
      resG.appendChild(rTxt);
      g.appendChild(resG);
    }
    frag.appendChild(g);
  }
  layer.appendChild(frag);
}

function renderStrategicOverlay(regions) {
  const layer = $('mapStrategicLayer');
  if (!layer) return;
  layer.textContent = '';
  const list = Array.isArray(regions) ? regions : [];
  if (list.length === 0) return;

  const capByCiv = new Map();
  const blocCaps = new Map();
  for (const r of list) {
    if (r && r.explored !== false && r.ownerCivId > 0 && r.isCapital) {
      const c = REGION_CENTERS[r.id];
      if (c) {
        capByCiv.set(Number(r.ownerCivId), { x: c.x, y: c.y, suzerainCivId: Number(r.suzerainCivId || 0) });
        if (r.blocId) {
          if (!blocCaps.has(r.blocId)) blocCaps.set(r.blocId, []);
          blocCaps.get(r.blocId).push({ x: c.x, y: c.y });
        }
      }
    }
  }

  const frag = document.createDocumentFragment();
  // 外交视图：同国际集团成员首都青色虚线连线（零 SVG filter）
  if (currentLens === 'diplomacy') {
    for (const members of blocCaps.values()) {
      for (let i = 0; i < members.length; i++) {
        for (let j = i + 1; j < members.length; j++) {
          const a = members[i];
          const b = members[j];
          const mx = (a.x + b.x) / 2;
          const my = (a.y + b.y) / 2 - 18;
          const bp = document.createElementNS(SVG_NS, 'path');
          bp.setAttribute('d', `M ${a.x.toFixed(1)} ${a.y.toFixed(1)} Q ${mx.toFixed(1)} ${my.toFixed(1)} ${b.x.toFixed(1)} ${b.y.toFixed(1)}`);
          bp.setAttribute('class', 'strategic-bloc-link');
          frag.appendChild(bp);
        }
      }
    }
  }
  // 附庸-宗主金色虚线（零 SVG filter 保丝滑）
  for (const [cid, info] of capByCiv.entries()) {
    if (info.suzerainCivId > 0 && info.suzerainCivId !== cid) {
      const suz = capByCiv.get(info.suzerainCivId);
      if (suz) {
        const path = document.createElementNS(SVG_NS, 'path');
        const mx = (info.x + suz.x) / 2;
        const my = (info.y + suz.y) / 2 - 14;
        path.setAttribute('d', `M ${info.x.toFixed(1)} ${info.y.toFixed(1)} Q ${mx.toFixed(1)} ${my.toFixed(1)} ${suz.x.toFixed(1)} ${suz.y.toFixed(1)}`);
        path.setAttribute('class', 'strategic-vassal-link');
        frag.appendChild(path);
      }
    }
  }

  // 首都金星 / 要塞盾牌 / 基建菱形
  for (const r of list) {
    if (!r || r.explored === false) continue;
    const c = REGION_CENTERS[r.id];
    if (!c) continue;
    if (r.isCapital && r.ownerCivId > 0) {
      const star = document.createElementNS(SVG_NS, 'text');
      star.setAttribute('x', c.x.toFixed(1));
      star.setAttribute('y', (c.y - 11.5).toFixed(1));
      star.setAttribute('fill', playerCivId != null && r.ownerCivId === playerCivId ? '#ffd466' : '#e0eaf8');
      star.setAttribute('class', 'strategic-cap-star');
      star.textContent = '★';
      frag.appendChild(star);
    }
    const fort = Number(r.fortBonus || 0);
    if (fort > 0) {
      const fg = document.createElementNS(SVG_NS, 'g');
      fg.setAttribute('transform', `translate(${(c.x - 16).toFixed(1)}, ${(c.y + 10.5).toFixed(1)})`);
      const bg = document.createElementNS(SVG_NS, 'rect');
      bg.setAttribute('x', '-10');
      bg.setAttribute('y', '-4.2');
      bg.setAttribute('width', '20');
      bg.setAttribute('height', '8.4');
      bg.setAttribute('rx', '3');
      bg.setAttribute('class', 'strategic-fort-badge-bg');
      const txt = document.createElementNS(SVG_NS, 'text');
      txt.setAttribute('class', 'strategic-fort-badge-txt');
      txt.textContent = `🛡${fort}`;
      fg.appendChild(bg);
      fg.appendChild(txt);
      frag.appendChild(fg);
    }
    const infra = Number(r.infraLevel || 0);
    if (infra > 0) {
      for (let i = 0; i < Math.min(3, infra); i++) {
        const dx = c.x + 12 + i * 5.2;
        const dy = c.y + 10.5;
        const poly = document.createElementNS(SVG_NS, 'polygon');
        poly.setAttribute('points', `${dx},${dy - 2.6} ${dx + 2.4},${dy} ${dx},${dy + 2.6} ${dx - 2.4},${dy}`);
        poly.setAttribute('class', 'strategic-infra-dot');
        frag.appendChild(poly);
      }
    }
  }
  layer.appendChild(frag);
}

function renderCivLabels(regions) {
  const layer = $('civLabelLayer');
  if (!layer) return;
  layer.textContent = '';
  const groups = new Map();
  for (const r of Array.isArray(regions) ? regions : []) {
    if (!r || r.explored === false || !r.ownerCivId || r.ownerCivId <= 0) continue;
    const c = REGION_CENTERS[r.id];
    if (!c || !Number.isFinite(c.x) || !Number.isFinite(c.y)) continue;
    let g = groups.get(r.ownerCivId);
    if (!g) {
      g = { id: r.ownerCivId, name: r.ownerCivName || ('文明-' + r.ownerCivId), sumX: 0, sumY: 0, count: 0, isVassal: false, blocName: '' };
      groups.set(r.ownerCivId, g);
    }
    if (Number(r.suzerainCivId || 0) > 0) g.isVassal = true;
    if (r.blocName) g.blocName = r.blocName;
    g.sumX += c.x;
    g.sumY += c.y;
    g.count += 1;
  }
  const frag = document.createDocumentFragment();
  for (const g of groups.values()) {
    const isPlayer = playerCivId != null && g.id === playerCivId;
    const cx = g.sumX / g.count;
    const cy = (g.sumY / g.count) - 20;
    const fontSize = Math.min(11.5, Math.max(7.5, 7.2 + g.count * 0.7));
    const txt = document.createElementNS(SVG_NS, 'text');
    txt.setAttribute('x', cx.toFixed(1));
    txt.setAttribute('y', cy.toFixed(1));
    txt.setAttribute('text-anchor', 'middle');
    txt.setAttribute('dominant-baseline', 'middle');
    txt.setAttribute('font-size', fontSize.toFixed(1));
    txt.setAttribute('class', isPlayer ? 'civ-map-label self' : 'civ-map-label');
    const icon = g.isVassal ? '⛓ ' : (isPlayer ? '♛ ' : '★ ');
    const bShort = g.blocName ? ` [${g.blocName.slice(0, 4)}]` : '';
    txt.textContent = `${icon}${g.name}${bShort}`;
    frag.appendChild(txt);
  }
  layer.appendChild(frag);
}

function setMapLens(lens) {
  currentLens = lens;
  SoundFX.click();
  document.querySelectorAll('[data-lens]').forEach((btn) => {
    btn.classList.toggle('active', btn.dataset.lens === lens);
  });
  renderTerrainLegend();
  if (lens === 'diplomacy') {
    loadLedger(true);
  }
  if (lastRegions.length > 0 && mapSvgSource) {
    renderMiniMap(lastRegions, true);
    renderMainMap(lastRegions, true);
  }
}

function toggleYieldOverlay() {
  showYieldOverlay = !showYieldOverlay;
  const layer = $('yieldOverlayLayer');
  if (layer) layer.classList.toggle('hidden', !showYieldOverlay);
  const btn = $('toggleYields');
  if (btn) btn.classList.toggle('active', showYieldOverlay);
  if (showYieldOverlay && lastRegions.length > 0) renderYieldOverlay(lastRegions);
}

function hasForeignNeighbor(region, byId) {
  const myOwner = region.ownerCivId || 0;
  const nbrs = (Array.isArray(region.neighbors) && region.neighbors.length > 0)
    ? region.neighbors
    : (REGION_NEIGHBORS[region.id] || []);
  for (const nid of nbrs) {
    const n = byId.get(nid);
    if (!n) continue;
    const nOwner = n.explored === false ? -1 : (n.ownerCivId || 0);
    if (nOwner !== myOwner) return true;
  }
  return false;
}

function renderMiniMap(regions, force = false) {
  const miniMap = $('miniMap');
  if (!miniMap || !mapSvgSource) return;

  if (!_miniMapDomInitialized) {
    miniMap.setAttribute('viewBox', `${baseView.x} ${baseView.y} ${baseView.w} ${baseView.h}`);
    miniMap.removeAttribute('width');
    miniMap.removeAttribute('height');
    miniMap.innerHTML = mapSvgSource.innerHTML;
    if (!miniMap.querySelector('#aq')) {
      miniMap.appendChild(createAntarcticaElement(baseView));
    }
    _miniMapRegionEls = [];
    for (const element of miniMap.querySelectorAll('[id]')) {
      const regionId = COUNTRY_REGION.get(element.id);
      if (regionId === undefined) {
        element.setAttribute('fill', UNMAPPED_FILL);
        element.setAttribute('fill-opacity', '1');
        continue;
      }
      _miniMapRegionEls.push({
        el: element,
        regionId,
        titleEl: ensureTitle(element),
      });
    }
    _miniViewportRect = document.createElementNS(SVG_NS, 'rect');
    _miniViewportRect.setAttribute('id', 'miniViewport');
    _miniViewportRect.setAttribute('class', 'mini-viewport');
    miniMap.appendChild(_miniViewportRect);
    _miniMapDomInitialized = true;
  }

  const sig = computeMapSignature(regions);
  if (force || sig !== _lastMiniMapSig) {
    _lastMiniMapSig = sig;
    const byId = new Map((Array.isArray(regions) ? regions : []).filter(Boolean).map((r) => [r.id, r]));
    for (let i = 0; i < _miniMapRegionEls.length; i++) {
      const entry = _miniMapRegionEls[i];
      const region = byId.get(entry.regionId);
      entry.el.setAttribute('fill', miniRegionFill(region));
      entry.el.setAttribute('fill-opacity', '1');
      entry.titleEl.textContent = regionHoverText(region, entry.regionId);
    }
  }
  updateMainMapView();
}

function markMapPanning() {
  const mainMap = $('mainMap');
  if (!mainMap) return;
  mainMap.classList.add('is-panning');
  if (_panIdleTimer !== null) clearTimeout(_panIdleTimer);
  _panIdleTimer = setTimeout(() => {
    mainMap.classList.remove('is-panning');
    _panIdleTimer = null;
  }, 140);
}

function scheduleMainMapViewUpdate() {
  markMapPanning();
  if (_viewRafPending) return;
  _viewRafPending = true;
  requestAnimationFrame(() => {
    _viewRafPending = false;
    updateMainMapView();
  });
}

function updateMainMapView() {
  const mainMap = $('mainMap');
  if (!mainMap) return;
  const w = baseView.w / mainView.scale;
  const h = baseView.h / mainView.scale;
  const vx = mainView.cx - w / 2;
  const vy = mainView.cy - h / 2;
  mainMap.setAttribute('viewBox', `${vx} ${vy} ${w} ${h}`);
  const yieldLayer = $('yieldOverlayLayer');
  if (yieldLayer) yieldLayer.classList.toggle('zoomed-in', mainView.scale >= 1.9);
  updateMiniViewport(vx, vy, w, h);
}

function updateMiniViewport(vx, vy, w, h) {
  const rect = _miniViewportRect || document.getElementById('miniViewport');
  if (!rect) return;
  rect.setAttribute('x', vx);
  rect.setAttribute('y', vy);
  rect.setAttribute('width', w);
  rect.setAttribute('height', h);
}

function clampCenter(cx, cy) {
  const w = baseView.w / mainView.scale;
  const h = baseView.h / mainView.scale;
  return {
    cx: Math.max(baseView.x + w / 2, Math.min(baseView.x + baseView.w - w / 2, cx)),
    cy: Math.max(baseView.y + h / 2, Math.min(baseView.y + baseView.h - h / 2, cy)),
  };
}

function centerMainAt(cx, cy) {
  const c = clampCenter(cx, cy);
  mainView.cx = c.cx;
  mainView.cy = c.cy;
  updateMainMapView();
}

function zoomBy(factor) {
  const next = Math.max(MIN_SCALE, Math.min(MAX_SCALE, mainView.scale * factor));
  if (next === mainView.scale) return;
  mainView.scale = next;
  const c = clampCenter(mainView.cx, mainView.cy);
  mainView.cx = c.cx;
  mainView.cy = c.cy;
  updateMainMapView();
}

function resetMapView() {
  mainView.scale = INITIAL_SCALE;
  mainView.cx = baseView.x + baseView.w / 2;
  mainView.cy = baseView.y + baseView.h / 2;
  updateMainMapView();
}

function onMiniMapClick(event) {
  const miniMap = $('miniMap');
  const ctm = miniMap.getScreenCTM();
  if (!ctm) return;
  const point = miniMap.createSVGPoint();
  point.x = event.clientX;
  point.y = event.clientY;
  const worldPt = point.matrixTransform(ctm.inverse());
  centerMainAt(worldPt.x, worldPt.y);
}

function initMapEvents() {
  const mainMap = $('mainMap');
  let dragging = false;
  let dragMoved = false;
  let lastX = 0;
  let lastY = 0;
  let cachedRect = null;

  const refreshMapRect = () => {
    cachedRect = mainMap.getBoundingClientRect();
    return cachedRect;
  };
  window.addEventListener('resize', () => { cachedRect = null; });

  mainMap.addEventListener('mousedown', (event) => {
    dragging = true;
    _isMapDragging = true;
    dragMoved = false;
    lastX = event.clientX;
    lastY = event.clientY;
    refreshMapRect();
    const tip = $('mapTooltip');
    if (tip) tip.hidden = true;
    event.preventDefault();
  });

  window.addEventListener('mousemove', (event) => {
    if (!dragging) return;
    const dx = event.clientX - lastX;
    const dy = event.clientY - lastY;
    if (Math.abs(dx) + Math.abs(dy) > 2) dragMoved = true;
    const rect = cachedRect || refreshMapRect();
    if (!rect.width || !rect.height) return;
    const w = baseView.w / mainView.scale;
    const h = baseView.h / mainView.scale;
    const c = clampCenter(mainView.cx - (dx / rect.width) * w, mainView.cy - (dy / rect.height) * h);
    mainView.cx = c.cx;
    mainView.cy = c.cy;
    lastX = event.clientX;
    lastY = event.clientY;
    scheduleMainMapViewUpdate();
  });

  window.addEventListener('mouseup', () => {
    if (!dragging) return;
    dragging = false;
    _isMapDragging = false;
    mainMap.classList.remove('is-panning');
    if (_panIdleTimer !== null) {
      clearTimeout(_panIdleTimer);
      _panIdleTimer = null;
    }
  });

  mainMap.addEventListener('click', (event) => {
    if (dragMoved) return;
    const target = event.target.closest('[data-region-id]');
    if (target && target.dataset.regionId) {
      // 点击打开详情时立刻隐藏悬停提示（修复 QA 发现的遮挡问题）
      const tip = $('mapTooltip');
      if (tip) tip.hidden = true;
      onRegionClick(target.dataset.regionId);
    }
  });

  mainMap.addEventListener('wheel', (event) => {
    event.preventDefault();
    const rect = cachedRect || refreshMapRect();
    if (!rect.width || !rect.height) return;
    const ratioX = (event.clientX - rect.left) / rect.width;
    const ratioY = (event.clientY - rect.top) / rect.height;

    const w = baseView.w / mainView.scale;
    const h = baseView.h / mainView.scale;
    const worldX = (mainView.cx - w / 2) + ratioX * w;
    const worldY = (mainView.cy - h / 2) + ratioY * h;

    const newScale = Math.max(MIN_SCALE, Math.min(MAX_SCALE, mainView.scale * (event.deltaY > 0 ? 0.88 : 1.12)));
    if (newScale === mainView.scale) return;

    const nw = baseView.w / newScale;
    const nh = baseView.h / newScale;
    const c = clampCenter(worldX + (0.5 - ratioX) * nw, worldY + (0.5 - ratioY) * nh);
    mainView.scale = newScale;
    mainView.cx = c.cx;
    mainView.cy = c.cy;
    scheduleMainMapViewUpdate();
  }, { passive: false });

  $('miniMap').addEventListener('click', onMiniMapClick);
  $('zoomIn').addEventListener('click', () => zoomBy(1.28));
  $('zoomOut').addEventListener('click', () => zoomBy(0.78));
  $('zoomReset').addEventListener('click', resetMapView);

  $('lensTerrain').addEventListener('click', () => setMapLens('terrain'));
  $('lensPolitical').addEventListener('click', () => setMapLens('political'));
  $('lensDefense').addEventListener('click', () => setMapLens('defense'));
  $('lensClimate')?.addEventListener('click', () => setMapLens('climate'));
  $('lensDiplomacy')?.addEventListener('click', () => setMapLens('diplomacy'));
  $('openGovernanceModal')?.addEventListener('click', openGovernanceModal);
  $('closeGovernanceModal')?.addEventListener('click', closeGovernanceModal);
  $('refreshGovernanceBtn')?.addEventListener('click', () => loadGovernanceState());
  $('governanceModal')?.addEventListener('click', (e) => {
    if (e.target === $('governanceModal')) closeGovernanceModal();
  });
  document.querySelectorAll('.gov-tab').forEach((btn) => {
    btn.addEventListener('click', () => switchGovTab(btn.dataset.govTab || 'policies'));
  });
  $('govSaveIdentityBtn')?.addEventListener('click', saveGovIdentity);
  $('govEnactDecreeBtn')?.addEventListener('click', enactGovDecree);
  document.querySelectorAll('.decree-chip').forEach((chip) => {
    chip.addEventListener('click', () => {
      if ($('govDecreeTitle')) $('govDecreeTitle').value = chip.dataset.title || '';
      if ($('govDecreeContent')) $('govDecreeContent').value = chip.dataset.content || '';
    });
  });
  $('govAidBtn')?.addEventListener('click', () => runGovForeignOp('FOREIGN_AID'));
  $('govSanctionBtn')?.addEventListener('click', () => runGovForeignOp('SANCTION'));
  $('govInstigateBtn')?.addEventListener('click', () => runGovForeignOp('INSTIGATE'));
  $('govProxyBtn')?.addEventListener('click', () => runGovForeignOp('PROXY_ARMS'));
  $('govUltimatumBtn')?.addEventListener('click', runGovUltimatum);

  // 自定义建国工坊绑定
  $('customRandomNameBtn')?.addEventListener('click', () => {
    const pick = RANDOM_NATION_NAMES[Math.floor(Math.random() * RANDOM_NATION_NAMES.length)];
    if ($('customNationName')) $('customNationName').value = pick;
  });
  document.querySelectorAll('.archetype-card').forEach((card) => {
    card.addEventListener('click', () => {
      _selectedArchetype = card.dataset.arch || 'BALANCED';
      document.querySelectorAll('.archetype-card').forEach((c) => c.classList.remove('active'));
      card.classList.add('active');
    });
  });
  $('customCivDefault')?.addEventListener('change', syncCustomCivSliderUi);
  $('customCivCount')?.addEventListener('input', syncCustomCivSliderUi);
  $('startDefaultEraBtn')?.addEventListener('click', () => startNewGame(_selectedStartEra || 'ancient'));
  $('startCustomGameBtn')?.addEventListener('click', startCustomNewGame);

  // Wave 2：情报暗战与导演沙盒按钮绑定
  $('govIntelStealBtn')?.addEventListener('click', () => runGovCovertOp('STEAL_TECH'));
  $('govIntelRebelBtn')?.addEventListener('click', () => runGovCovertOp('FOMENT_REBELLION'));
  $('govIntelSabotageBtn')?.addEventListener('click', () => runGovCovertOp('CYBER_SABOTAGE'));
  $('govIntelPropBtn')?.addEventListener('click', () => runGovCovertOp('PROPAGANDA_CAMPAIGN'));
  $('sbSpawnBtn')?.addEventListener('click', runSandboxSpawn);
  $('sbEventBtn')?.addEventListener('click', runSandboxEvent);
  $('sbClimateBtn')?.addEventListener('click', runSandboxClimate);
  $('sbGrantBtn')?.addEventListener('click', runSandboxGrant);
  $('sbTransferBtn')?.addEventListener('click', runSandboxTransfer);

  // Wave 3：主权央行与目标按钮绑定
  $('macroRateBtn')?.addEventListener('click', () => runMacroAction('/api/macro/rate', { sessionId: sessionId || '', rate: Number($('macroRateInput')?.value || 4) }));
  document.querySelectorAll('[data-mpol]').forEach((b) => {
    b.addEventListener('click', () => runMacroAction('/api/macro/policy', { sessionId: sessionId || '', policy: b.dataset.mpol }));
  });
  $('macroStabilizeBtn')?.addEventListener('click', () => runMacroAction('/api/macro/stabilize', { sessionId: sessionId || '' }));
  $('macroSwfInvestBtn')?.addEventListener('click', () => runMacroAction('/api/macro/swf/invest', { sessionId: sessionId || '', amount: 50 }));
  $('macroSwfRedeemBtn')?.addEventListener('click', () => runMacroAction('/api/macro/swf/redeem', { sessionId: sessionId || '', amount: 50 }));
  $('macroAllocBtn')?.addEventListener('click', () => runMacroAction('/api/macro/allocate', { sessionId: sessionId || '', pointType: $('macroAllocType')?.value || 'science' }));
  $('macroLoanBtn')?.addEventListener('click', () => runMacroAction('/api/macro/loan', { sessionId: sessionId || '', targetCivId: Number($('macroLoanTarget')?.value || 0), principal: Number($('macroLoanAmount')?.value || 80) }));
  $('macroGoalAddBtn')?.addEventListener('click', () => runMacroAction('/api/macro/goal', { sessionId: sessionId || '', title: $('macroGoalTitle')?.value?.trim() || '', metric: $('macroGoalMetric')?.value || 'TERRITORY', targetValue: Number($('macroGoalTarget')?.value || 5) }));
  $('cyberCbdcBtn')?.addEventListener('click', () => runCyberAction('/api/cyber-finance/cbdc', {
    sessionId: sessionId || '', enabled: !(_cyberState && _cyberState.cbdcEnabled),
  }));
  $('cyberUpgradeBtn')?.addEventListener('click', () => runCyberAction('/api/cyber-finance/upgrade-compute', { sessionId: sessionId || '' }));
  $('cyberSwapBtn')?.addEventListener('click', () => runCyberAction('/api/cyber-finance/swap', {
    sessionId: sessionId || '', targetCivId: Number($('cyberTargetSelect')?.value || 0),
  }));
  $('cyberSwiftBtn')?.addEventListener('click', () => runCyberAction('/api/cyber-finance/op', {
    sessionId: sessionId || '', kind: 'SWIFT_FREEZE', targetCivId: Number($('cyberTargetSelect')?.value || 0),
  }));
  $('cyberEspionageBtn')?.addEventListener('click', () => runCyberAction('/api/cyber-finance/op', {
    sessionId: sessionId || '', kind: 'CYBER_ESPIONAGE', targetCivId: Number($('cyberTargetSelect')?.value || 0),
  }));
  $('cyberGridBtn')?.addEventListener('click', () => runCyberAction('/api/cyber-finance/op', {
    sessionId: sessionId || '', kind: 'GRID_DISRUPTION', targetCivId: Number($('cyberTargetSelect')?.value || 0),
  }));

  // Wave 4：大宗商品市场与自由条约起草室绑定
  $('marketEmbargoBtn')?.addEventListener('click', () => runMarketAction('/api/market/embargo', {
    sessionId: sessionId || '',
    targetCivId: Number($('marketEmbargoTarget')?.value || 0),
    commodity: $('marketEmbargoComm')?.value || 'ENERGY',
  }, true));
  $('treatyTarget')?.addEventListener('change', () => { syncTreatyRegions(); evaluateTreatyDraft(); });
  ['treatyOfferGold', 'treatyOfferFood', 'treatyOfferProd', 'treatyOfferTech', 'treatyDemandGold', 'treatyDemandRegion', 'treatyNonAgg', 'treatyDefPact']
    .forEach((id) => $(id)?.addEventListener('change', evaluateTreatyDraft));
  $('treatyEvalBtn')?.addEventListener('click', evaluateTreatyDraft);
  $('treatySignBtn')?.addEventListener('click', signTreatyDraft);

  $('openLedgerModal')?.addEventListener('click', openLedgerModal);
  $('closeLedgerModal')?.addEventListener('click', closeLedgerModal);
  $('refreshLedgerBtn')?.addEventListener('click', () => {
    if (_ledgerTab === 'trend') loadLedgerTimeline();
    else loadLedger(true);
  });
  $('ledgerTabRank')?.addEventListener('click', () => switchLedgerTab('rank'));
  $('ledgerTabTrend')?.addEventListener('click', () => switchLedgerTab('trend'));
  document.querySelectorAll('.trend-pill').forEach((btn) => {
    btn.addEventListener('click', () => {
      _ledgerTrendMetric = btn.dataset.metric || 'pop';
      document.querySelectorAll('.trend-pill').forEach((b) => b.classList.toggle('active', b === btn));
      renderLedgerTrendChart();
    });
  });
  $('ledgerModal')?.addEventListener('click', (e) => {
    if (e.target === $('ledgerModal')) closeLedgerModal();
  });
  $('toggleSfxBtn')?.addEventListener('click', () => SoundFX.toggle());
  $('economyHudBtn')?.addEventListener('click', (e) => {
    e.stopPropagation();
    toggleEconomyPopover();
  });
  $('closeEconomyPop')?.addEventListener('click', closeEconomyPopover);
  $('ecoRefreshBtn')?.addEventListener('click', loadEconomyBreakdown);
  $('ecoOpenGovBtn')?.addEventListener('click', () => {
    closeEconomyPopover();
    openGovernanceModal();
  });
  $('summitConveneBtn')?.addEventListener('click', () => {
    const topic = $('summitTopic')?.value || 'CLIMATE_SUMMIT';
    const title = $('summitTitle')?.value?.trim() || '';
    const invited = Array.from(document.querySelectorAll('#summitInviteList input[type="checkbox"]:checked'))
      .map((el) => Number(el.value))
      .filter((n) => Number.isFinite(n) && n > 0);
    runSummitAction('/api/summit/convene', { sessionId: sessionId || '', topic, title, invitedCivIds: invited });
  });
  document.querySelectorAll('[data-budget-preset]').forEach((btn) => {
    btn.addEventListener('click', () => runProgramAction('/api/programs/budget/preset', {
      sessionId: sessionId || '', preset: btn.dataset.budgetPreset || 'BALANCED',
    }));
  });
  ['Defense', 'Research', 'Welfare', 'Industry', 'Diplomacy'].forEach((k) => {
    $('bud' + k)?.addEventListener('input', syncBudgetSliderLabels);
  });
  $('budSaveBtn')?.addEventListener('click', () => runProgramAction('/api/programs/budget', {
    sessionId: sessionId || '',
    defense: Number($('budDefense')?.value || 20),
    research: Number($('budResearch')?.value || 20),
    welfare: Number($('budWelfare')?.value || 20),
    industry: Number($('budIndustry')?.value || 20),
    diplomacy: Number($('budDiplomacy')?.value || 20),
  }));
  $('progCustomLaunchBtn')?.addEventListener('click', () => {
    const title = $('progCustomTitle')?.value?.trim() || '';
    if (!title) { showError('请填写五年计划名称'); return; }
    runProgramAction('/api/programs/custom-plan', {
      sessionId: sessionId || '',
      title,
      focus: $('progCustomFocus')?.value || 'PRODUCTION',
      durationYears: Number($('progCustomYears')?.value || 5),
    });
  });
  $('nucPostureSaveBtn')?.addEventListener('click', () => runProgramAction('/api/programs/nuclear/posture', {
    sessionId: sessionId || '', posture: $('nucPostureSelect')?.value || 'NO_FIRST_USE',
  }));
  $('nucBuildBtn')?.addEventListener('click', () => runProgramAction('/api/programs/nuclear/build', { sessionId: sessionId || '' }, true));
  $('nucTestBtn')?.addEventListener('click', () => runProgramAction('/api/programs/nuclear/test', { sessionId: sessionId || '' }, true));
  $('nucDismantleBtn')?.addEventListener('click', () => runProgramAction('/api/programs/nuclear/dismantle', { sessionId: sessionId || '' }));
  $('spaceJointBtn')?.addEventListener('click', () => runSpaceAction('/api/space-agency/joint-mission', {
    sessionId: sessionId || '',
    targetCivId: Number($('spacePartnerSelect')?.value || 0),
  }));
  document.querySelectorAll('[data-media-stance]').forEach((btn) => {
    btn.addEventListener('click', () => runMediaAction('/api/media/stance', {
      sessionId: sessionId || '', stance: btn.dataset.mediaStance || 'PUBLIC_BROADCAST',
    }));
  });
  document.querySelectorAll('[data-ref-topic]').forEach((btn) => {
    btn.addEventListener('click', () => runMediaAction('/api/media/referendum', {
      sessionId: sessionId || '', topic: btn.dataset.refTopic || 'TAX_CUT_MANDATE',
    }));
  });
  $('mediaExpoBtn')?.addEventListener('click', () => runMediaAction('/api/media/soft-power', {
    sessionId: sessionId || '', kind: 'CULTURAL_FESTIVAL', targetCivId: null,
  }));
  $('mediaScholarBtn')?.addEventListener('click', () => runMediaAction('/api/media/soft-power', {
    sessionId: sessionId || '', kind: 'FOREIGN_SCHOLARSHIPS', targetCivId: Number($('mediaSoftTarget')?.value || 0),
  }));
  $('mediaReliefBtn')?.addEventListener('click', () => runMediaAction('/api/media/soft-power', {
    sessionId: sessionId || '', kind: 'HUMANITARIAN_RELIEF', targetCivId: Number($('mediaSoftTarget')?.value || 0),
  }));
  document.querySelectorAll('[data-mil-doctrine]').forEach((btn) => {
    btn.addEventListener('click', () => runMilitaryAction('/api/military/doctrine', {
      sessionId: sessionId || '', doctrine: btn.dataset.milDoctrine || 'TERRITORIAL_DEFENSE',
    }));
  });
  document.querySelectorAll('[data-mil-law]').forEach((btn) => {
    btn.addEventListener('click', () => runMilitaryAction('/api/military/conscription', {
      sessionId: sessionId || '', law: btn.dataset.milLaw || 'VOLUNTEER_PRO',
    }));
  });
  $('milWargameBtn')?.addEventListener('click', () => runMilitaryAction('/api/military/exercise', {
    sessionId: sessionId || '', kind: 'JOINT_WARGAME',
  }));
  $('milFonopBtn')?.addEventListener('click', () => runMilitaryAction('/api/military/exercise', {
    sessionId: sessionId || '', kind: 'FREEDOM_OF_NAV',
  }));
  $('milExportLightBtn')?.addEventListener('click', () => runMilitaryAction('/api/military/arms-export', {
    sessionId: sessionId || '', targetCivId: Number($('milTargetSelect')?.value || 0), tier: 'LIGHT_ARMS',
  }));
  $('milExportHeavyBtn')?.addEventListener('click', () => runMilitaryAction('/api/military/arms-export', {
    sessionId: sessionId || '', targetCivId: Number($('milTargetSelect')?.value || 0), tier: 'HEAVY_SYSTEMS',
  }));
  $('milPeacekeepBtn')?.addEventListener('click', () => runMilitaryAction('/api/military/expedition', {
    sessionId: sessionId || '', kind: 'PEACEKEEPING', targetCivId: Number($('milTargetSelect')?.value || 0),
  }));
  $('milAdvisorBtn')?.addEventListener('click', () => runMilitaryAction('/api/military/expedition', {
    sessionId: sessionId || '', kind: 'MILITARY_ADVISORS', targetCivId: Number($('milTargetSelect')?.value || 0),
  }));
  $('milBaseBtn')?.addEventListener('click', () => runMilitaryAction('/api/military/expedition', {
    sessionId: sessionId || '', kind: 'DETERRENCE_BASE', targetCivId: Number($('milTargetSelect')?.value || 0),
  }));
  document.querySelectorAll('[data-sotu-focus]').forEach((btn) => {
    btn.addEventListener('click', () => deliverSotuAddress(btn.dataset.sotuFocus || 'ECONOMIC_REVIVAL'));
  });
  $('councilLobbyBtn')?.addEventListener('click', () => runCouncilAction('/api/security-council/lobby', {
    sessionId: sessionId || '',
    targetCivId: Number($('councilTargetSelect')?.value || 0),
  }));
  document.querySelectorAll('[data-council-res]').forEach((btn) => {
    btn.addEventListener('click', () => runCouncilAction('/api/security-council/propose', {
      sessionId: sessionId || '',
      type: btn.dataset.councilRes || 'GLOBAL_CARBON_ACCORD',
      targetCivId: Number($('councilTargetSelect')?.value || 0) || null,
      customTitle: '',
    }));
  });
  $('ecoOpenTechBtn')?.addEventListener('click', () => {
    closeEconomyPopover();
    openTechTree();
  });
  $('ecoOpenTradeBtn')?.addEventListener('click', () => {
    closeEconomyPopover();
    $('openTradeGeoModal')?.click();
  });
  document.addEventListener('click', (e) => {
    const pop = $('economyPopover');
    if (!pop || pop.hidden) return;
    if (!pop.contains(e.target) && e.target !== $('economyHudBtn') && !$('economyHudBtn')?.contains(e.target)) {
      closeEconomyPopover();
    }
  });
  document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape') closeEconomyPopover();
  });
  SoundFX.updateBtn();
  $('toggleYields').addEventListener('click', toggleYieldOverlay);
  $('toggleTerrainLegend').addEventListener('click', () => {
    const legend = $('terrainLegend');
    if (legend) legend.hidden = !legend.hidden;
  });
  $('closeTerrainLegend').addEventListener('click', () => {
    const legend = $('terrainLegend');
    if (legend) legend.hidden = true;
  });

  document.addEventListener('keydown', (event) => {
    if (event.ctrlKey || event.metaKey || event.altKey) return;
    const tag = event.target && event.target.tagName ? event.target.tagName.toUpperCase() : '';
    if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || (event.target && event.target.isContentEditable)) return;
    if (document.querySelector('.tech-overlay:not([hidden])')) return;
    if (event.key === 'y' || event.key === 'Y') toggleYieldOverlay();
  });

  initKeyboardMapPan();
}

const PAN_KEY_MAP = {
  w: [0, -1],
  s: [0, 1],
  a: [-1, 0],
  d: [1, 0],
  arrowup: [0, -1],
  arrowdown: [0, 1],
  arrowleft: [-1, 0],
  arrowright: [1, 0],
};

function isAnyModalOpen() {
  if (document.querySelector('.tech-overlay:not([hidden])')) return true;
  const modalIds = ['techPanel', 'eraPicker', 'aiSettingsModal', 'saveSlotsModal', 'appModal', 'gameOverOverlay',
    'interactiveEventModal', 'arenaModal', 'councilModal', 'gazetteModal', 'crisisVictoryModal',
    'warModal', 'tradeGeoModal', 'courtModal', 'intrigueModal', 'forgeModal', 'ledgerModal', 'governanceModal'];
  for (const id of modalIds) {
    const el = $(id);
    if (el && !el.hidden) return true;
  }
  return false;
}

function isTypingContext(target) {
  const el = target || document.activeElement;
  if (!el) return false;
  const tag = el.tagName ? el.tagName.toUpperCase() : '';
  return tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || Boolean(el.isContentEditable);
}

/** WASD / 方向键连续平滑平移主地图（按当前缩放比例自适应速度，斜向归一化）。 */
function initKeyboardMapPan() {
  const held = new Set();
  let rafId = null;
  let lastTs = null;

  const stopPan = () => {
    held.clear();
    if (rafId !== null) {
      cancelAnimationFrame(rafId);
      rafId = null;
    }
    lastTs = null;
  };

  const stepPan = (ts) => {
    if (held.size === 0 || isAnyModalOpen() || isTypingContext()) {
      stopPan();
      return;
    }
    if (lastTs === null) lastTs = ts;
    const dt = Math.min(0.05, Math.max(0, (ts - lastTs) / 1000));
    lastTs = ts;

    let vx = 0;
    let vy = 0;
    for (const k of held) {
      const vec = PAN_KEY_MAP[k];
      if (!vec) continue;
      vx += vec[0];
      vy += vec[1];
    }

    if ((vx !== 0 || vy !== 0) && dt > 0) {
      const mag = Math.hypot(vx, vy) || 1;
      const viewW = baseView.w / mainView.scale;
      // 随当前缩放比例动态调整速度，放大与缩小时手感一致
      const worldSpeed = viewW * 0.58;
      const dx = (vx / mag) * worldSpeed * dt;
      const dy = (vy / mag) * worldSpeed * dt;
      markMapPanning();
      centerMainAt(mainView.cx + dx, mainView.cy + dy);
    }

    rafId = requestAnimationFrame(stepPan);
  };

  const startPanIfNeeded = () => {
    if (rafId !== null || held.size === 0) return;
    lastTs = null;
    rafId = requestAnimationFrame(stepPan);
  };

  window.addEventListener('keydown', (event) => {
    if (event.ctrlKey || event.metaKey || event.altKey) {
      stopPan();
      return;
    }
    const key = String(event.key || '').toLowerCase();
    if (!PAN_KEY_MAP[key]) return;
    if (isTypingContext(event.target) || isAnyModalOpen()) return;

    if (key.startsWith('arrow')) event.preventDefault();
    held.add(key);
    startPanIfNeeded();
  });

  window.addEventListener('keyup', (event) => {
    const key = String(event.key || '').toLowerCase();
    if (!held.has(key)) return;
    held.delete(key);
    if (held.size === 0) stopPan();
  });

  window.addEventListener('blur', stopPan);
  document.addEventListener('visibilitychange', () => {
    if (document.hidden) stopPan();
  });
}

// ==================== 区域详情（含完整数值地形卡） ====================

function closeRegionDetail() {
  _selectedRegionId = null;
  renderSelectedRegionHighlight(null);
  $('regionDetail').hidden = true;
}

async function onRegionClick(regionId) {
  SoundFX.click();
  const tip = $('mapTooltip');
  if (tip) tip.hidden = true;

  const byId = new Map(lastRegions.map((r) => [r.id, r]));
  const region = byId.get(Number(regionId));
  if (!region || region.explored === false) {
    showNotice('未探索区域（战争迷雾）', 2000);
    return;
  }

  try {
    const detail = await api(withSession(`/api/world/regions/${regionId}/detail`));
    showRegionDetail(detail);
    for (const fn of _regionDetailHooks) {
      try { fn(detail); } catch (e) { /* ignore hook errors */ }
    }
  } catch (error) {
    showError('获取区域详情失败：' + error.message);
  }
}

function showRegionDetail(detail) {
  _selectedRegionId = Number(detail && detail.id) || null;
  renderSelectedRegionHighlight(_selectedRegionId);
  const panel = $('regionDetail');
  panel.hidden = false;
  $('regionName').textContent = detail.name || '-';

  if (detail.ownerCivId && detail.ownerCivId !== 0) {
    $('civColor').style.backgroundColor = colorForCiv(detail.ownerCivId);
    $('civName').textContent = detail.ownerCivName || '未知文明';
    $('civStats').hidden = false;
    if (detail.ownerStats) {
      $('civPop').textContent = num(detail.ownerStats.population);
      $('civTech').textContent = num(detail.ownerStats.techLevel);
      $('civTerr').textContent = detail.ownerStats.territoryCount;
    }
  } else {
    $('civColor').style.backgroundColor = UNOWNED_FILL;
    $('civName').textContent = '无主';
    $('civStats').hidden = true;
  }

  // 他国领土内嵌快捷外交行
  const dipRow = $('regionDipActions');
  if (dipRow) {
    dipRow.textContent = '';
    if (detail.ownerCivId && detail.ownerCivId > 0 && detail.ownerCivId !== playerCivId) {
      const tName = detail.ownerCivName || ('文明-' + detail.ownerCivId);
      const actions = [
        { key: 'alliance', label: '结盟' },
        { key: 'trade', label: '贸易' },
        { key: 'peace', label: '媾和' },
        { key: 'war', label: '宣战', cls: 'btn-war-sm' },
      ];
      for (const a of actions) {
        const b = document.createElement('button');
        b.type = 'button';
        b.textContent = a.label;
        if (a.cls) b.className = a.cls;
        b.addEventListener('click', () => proposeDiplomacy(detail.ownerCivId, tName, a.key));
        dipRow.appendChild(b);
      }
      const chatBtn = document.createElement('button');
      chatBtn.type = 'button';
      chatBtn.textContent = '私聊';
      chatBtn.addEventListener('click', () => openDirectChatWith(detail.ownerCivId, tName));
      dipRow.appendChild(chatBtn);
      dipRow.hidden = false;
    } else {
      dipRow.hidden = true;
    }
  }

  const regionObj = (lastRegions || []).find((r) => r && r.id === Number(detail.id));
  renderRegionQuickActions(detail, regionObj);
  if (detail.ownerCivId && detail.ownerCivId === playerCivId) {
    loadRegionGovernanceWidget(Number(detail.id));
  } else if ($('regionGovWidget')) {
    $('regionGovWidget').hidden = true;
  }
  const merged = Object.assign({}, regionObj || {}, (detail && detail.terrainDetail) || {});
  const rt = resolveRegionTerrain(merged);
  const tCard = $('regionTerrainStats');
  if (tCard) {
    const elevVal = rt.elevation !== null ? Math.max(0, Math.min(100, rt.elevation)) : 0;
    const fertVal = rt.fertility !== null ? Math.max(0, Math.min(100, rt.fertility)) : 0;
    const bonusNote = rt.strategicResource ? (RESOURCE_BONUS_NOTES[rt.strategicResource] || '资源加成') : '';
    const moveStr = Number(rt.moveCost || 1).toFixed(1);
    const habStr = Number(rt.habitability || 1).toFixed(2);
    const climateLabel = merged.climateLabel || '';
    const localTemp = typeof merged.localTemp === 'number' ? merged.localTemp.toFixed(1) : null;
    const rainfall = typeof merged.rainfall === 'number' ? merged.rainfall : null;
    const cFoodPct = typeof merged.climateFoodMult === 'number'
      ? Math.round((merged.climateFoodMult - 1) * 100) : null;
    const cAttrPct = typeof merged.climateAttrition === 'number'
      ? Math.round(merged.climateAttrition * 100) : null;
    const cColor = merged.climateColor || '#5dade2';
    const climateBox = climateLabel
      ? `<div class="td-climate-box" style="border-left-color:${escapeHtml(cColor)}">` +
          `<div class="td-climate-head"><span>气候带：<b>${escapeHtml(climateLabel)}</b></span>` +
          (localTemp !== null ? `<span class="td-climate-temp">${escapeHtml(localTemp)}°C</span>` : '') +
          `</div>` +
          `<div class="td-climate-metrics">` +
            (rainfall !== null ? `<span>降水 ${escapeHtml(rainfall)}%</span>` : '') +
            (cFoodPct !== null ? `<span>粮产 ${cFoodPct >= 0 ? '+' : ''}${cFoodPct}%</span>` : '') +
            (cAttrPct !== null ? `<span>行军损耗 ${cAttrPct}%</span>` : '') +
          `</div>` +
        `</div>`
      : '';
    tCard.innerHTML =
      `<div class="td-head">` +
        `<svg class="td-swatch" viewBox="0 0 28 22" aria-hidden="true">` +
          `<rect width="28" height="22" fill="url(#terrain-${escapeHtml(rt.id)})"/>` +
        `</svg>` +
        `<div>` +
          `<div class="td-title">${escapeHtml(rt.label)}</div>` +
          `<div class="td-sub">${rt.defenseBonus >= 20 ? '易守难攻 · 地形防御显著' : '开阔地带 · 利于通行'}</div>` +
        `</div>` +
      `</div>` +
      `<div class="td-yield-grid">` +
        `<div class="td-chip food"><span class="lbl">粮食</span><span class="val">${escapeHtml(rt.foodYield)}</span></div>` +
        `<div class="td-chip prod"><span class="lbl">产能</span><span class="val">${escapeHtml(rt.productionYield)}</span></div>` +
        `<div class="td-chip sci"><span class="lbl">科研</span><span class="val">${escapeHtml(rt.scienceYield)}</span></div>` +
      `</div>` +
      `<div class="td-metrics">` +
        `<span>防御 <b>+${escapeHtml(rt.defenseBonus)}%</b></span>` +
        `<span>行军 <b>${escapeHtml(moveStr)}</b></span>` +
        `<span>宜居 <b>${escapeHtml(habStr)}</b></span>` +
      `</div>` +
      climateBox +
      (rt.elevation !== null
        ? `<div class="td-bar-row"><span>海拔</span><div class="td-bar-track"><div class="td-bar-fill elev" style="width:${elevVal}%"></div></div><span>${escapeHtml(rt.elevation)}</span></div>`
        : '') +
      (rt.fertility !== null
        ? `<div class="td-bar-row"><span>肥沃</span><div class="td-bar-track"><div class="td-bar-fill fert" style="width:${fertVal}%"></div></div><span>${escapeHtml(rt.fertility)}</span></div>`
        : '') +
      (rt.strategicResource
        ? `<div class="td-resource-badge">◆ 战略资源：${escapeHtml(rt.strategicResource)}${bonusNote ? '（' + escapeHtml(bonusNote) + '）' : ''}</div>`
        : '') +
      ((Number(merged.fortBonus || 0) > 0 || Number(merged.infraLevel || 0) > 0)
        ? `<div class="td-resource-badge" style="background:rgba(43,78,130,0.45);border-color:rgba(130,177,255,0.45);color:#cfe4ff;">` +
            (Number(merged.fortBonus || 0) > 0 ? `🛡 边防要塞 +${escapeHtml(merged.fortBonus)}% ` : '') +
            (Number(merged.infraLevel || 0) > 0 ? `🏗 地方基建 Lv.${escapeHtml(merged.infraLevel)}` : '') +
          `</div>`
        : '') +
      (rt.description ? `<p class="td-desc">${escapeHtml(rt.description)}</p>` : '');
    tCard.hidden = false;
  }

  const neighborsList = $('neighborsList');
  neighborsList.textContent = '';
  const neighbors = detail.neighbors || [];
  if (neighbors.length === 0) {
    neighborsList.innerHTML = '<li class="note">无邻接区域</li>';
  } else {
    for (const neighborName of neighbors) {
      const li = document.createElement('li');
      li.textContent = neighborName;
      li.addEventListener('click', () => {
        const neighborRegion = lastRegions.find((r) => r.name === neighborName);
        if (neighborRegion) {
          closeRegionDetail();
          onRegionClick(neighborRegion.id);
        }
      });
      neighborsList.appendChild(li);
    }
  }

  const eventsList = $('regionEvents');
  eventsList.textContent = '';
  const events = detail.recentEvents || [];
  if (events.length === 0) {
    eventsList.innerHTML = '<li class="note">暂无相关事件</li>';
  } else {
    for (const event of events.slice(-10)) {
      const li = document.createElement('li');
      li.innerHTML = `<span class="year">Y${escapeHtml(event.year)}</span> <span class="type">${escapeHtml(RARITY_LABELS[event.type] || event.type)}</span><span class="desc">${escapeHtml(event.description)}</span>`;
      eventsList.appendChild(li);
    }
  }
}

// ==================== 外交使节条（优先直调 /api/diplomacy/respond） ====================

function renderDiplomacy(diplomacy) {
  lastDiplomacy = diplomacy || null;
  const bar = $('diplomacyBar');
  if (!bar) return;
  if (diplomacy && diplomacy.pending) {
    const text = $('diplomacyText');
    if (text) {
      const countNote = diplomacy.remainingCount > 1 ? `（另有 ${diplomacy.remainingCount - 1} 封待议）` : '';
      text.textContent = '外交使节来访：' + (diplomacy.prompt || diplomacy.civName || '') + countNote;
    }
    bar.hidden = false;
  } else {
    bar.hidden = true;
  }
}

async function respondDiplomacy(accept) {
  const word = accept ? '同意' : '拒绝';
  try {
    const res = await post('/api/diplomacy/respond', { sessionId, accept });
    if (res && typeof res.ok === 'boolean') {
      if (res.ok) showNotice(res.message || `已${word}外交提议`, 3000);
      else showError(res.message || '外交回应失败');
      await refresh();
      return;
    }
  } catch (err) {
    // 后端尚未上线 /api/diplomacy/respond 时优雅回退到 /api/command
    if (err && err.status !== 404 && err.status !== 405) {
      showError('外交回应失败：' + err.message);
      return;
    }
  }
  $('commandText').value = word;
  $('sendCommand').click();
}

// ==================== 主刷新逻辑 ====================

function worldUrl() {
  return withSession('/api/world');
}

async function refresh() {
  const [state, events, regions, diplomacy, chaos] = await Promise.all([
    api(worldUrl(), { cache: 'no-store' }),
    api('/api/world/events', { cache: 'no-store' }),
    api(withSession('/api/world/regions'), { cache: 'no-store' }),
    api(withSession('/api/diplomacy'), { cache: 'no-store' }).catch(() => null),
    api('/api/chaos', { cache: 'no-store' }).catch(() => null),
  ]);

  playerCivId = state && state.player && state.player.id > 0 ? state.player.id : null;
  renderDiplomacy(diplomacy);
  renderChaos(chaos);

  _prevRegions = Array.isArray(regions) ? regions.map((r) => ({ ...r })) : [];
  lastRegions = _prevRegions;

  renderWorldWithRolling(state);
  renderEventsWithToast(events);
  if (Array.isArray(events)) _wsEventsCache = events.slice(-500);
  _lastFullRefreshMs = Date.now();
  detectEraUpgrade(state);

  try {
    await loadMapSvg();
    mapErrorShown = false;
    renderMiniMap(regions);
    renderMainMap(regions);
    if (!hasAutoCenteredOnPlayer && playerCivId > 0 && centerOnPlayerTerritory(regions)) {
      hasAutoCenteredOnPlayer = true;
    }
  } catch (error) {
    if (!mapErrorShown) {
      mapErrorShown = true;
      showError('世界地图加载失败：' + error.message);
    }
  }

  if (_pendingCombatEvents) {
    playCombatEvents(_pendingCombatEvents);
    _pendingCombatEvents = null;
  }
}

async function run(action) {
  showError('');
  try {
    await action();
    await refresh();
  } catch (error) {
    showError('操作失败：' + error.message);
  }
}

function setAdvanceLabel(text) {
  const label = $('advanceLabel');
  if (label) label.textContent = text;
  else $('advance').textContent = text;
}

async function advanceYears() {
  const total = Math.min(10000, Math.max(1, Number($('years').value) || 1));
  $('years').value = total;
  const btn = $('advance');
  let done = 0;
  btn.disabled = true;
  setAdvanceLabel(`0/${total}年`);
  try {
    while (done < total) {
      const chunk = Math.min(BATCH_YEARS, total - done);
      const result = await post('/api/world/advance', { years: chunk });
      done += chunk;
      if (result && result.year !== undefined) $('year').textContent = num(result.year);
      setAdvanceLabel(`${done}/${total}年`);
      await refresh();
    }
  } finally {
    btn.disabled = false;
    setAdvanceLabel('下一纪');
  }
  for (let i = 1; i <= NARRATIVE_POLL_TIMES; i++) {
    setTimeout(() => refresh().catch(() => {}), NARRATIVE_POLL_INTERVAL_MS * i);
  }
}

// ==================== 速度控制（多人走投票，单人直设） ====================

function updateActiveSpeedPill(speed) {
  document.querySelectorAll('.speed-pill').forEach((pill) => {
    pill.classList.toggle('active', Number(pill.dataset.speed) === Number(speed));
  });
}

async function applySpeed(rawSpeed) {
  const numSpeed = Number(rawSpeed);
  const speed = Number.isNaN(numSpeed) ? 1 : Math.min(100, Math.max(0, Math.round(numSpeed)));
  const speedInput = $('speed');
  if (speedInput) speedInput.value = speed;
  updateActiveSpeedPill(speed);
  const label = speed === 0 ? '0.5x' : `${speed}x`;

  if (onlineCount > 1) {
    if (!sessionId) await ensureLoggedIn();
    const result = await api(withSession('/api/world/vote/propose'), {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ type: 'speed', targetEraIndex: speed }),
    });
    if (result && result.ok) {
      showNotice(result.message || `已发起调速投票（${label}）`, 3000);
      syncWorld();
    } else if (!handleIfSessionExpired(result)) {
      showError((result && result.message) || '发起调速投票失败');
    }
  } else {
    await post('/api/world/speed', { speed });
    showNotice(`演化速度已设为 ${label}`, 1500);
  }
}

// ==================== 面板切换与输入暂停 ====================

function toggleSidebar() {
  $('sidePanel').classList.toggle('collapsed');
}

function toggleEvents() {
  const panel = $('eventsPanel');
  const toggle = $('toggleEvents');
  const isOpen = panel.classList.contains('open');
  panel.classList.toggle('open');
  toggle.setAttribute('aria-expanded', !isOpen ? 'true' : 'false');
}

function toggleTimePopover() {
  const popover = $('timePopover');
  if (popover) popover.hidden = !popover.hidden;
}

let _pausedForInput = false;

/** 单人模式下输入指令自动暂停；绝不解除玩家原本手动设置的暂停状态。 */
async function setInputPause(paused) {
  if (paused) {
    if (onlineCount > 1 || _pausedForInput) return;
    if (!lastWorldState || lastWorldState.paused) return;
    _pausedForInput = true;
    try { await post('/api/world/pause'); } catch (e) { _pausedForInput = false; }
  } else {
    if (!_pausedForInput) return;
    _pausedForInput = false;
    if (_pausedForInteractive) return;
    try { await post('/api/world/resume'); } catch (e) { _pausedForInput = false; }
  }
}

// ==================== 互动国策抉择卡弹窗 ====================

function closeInteractiveEventModal(shouldResume = true) {
  const modal = $('interactiveEventModal');
  if (modal) modal.hidden = true;
  if (shouldResume && _pausedForInteractive) {
    _pausedForInteractive = false;
    if (onlineCount <= 1 && !_pausedForInput) {
      post('/api/world/resume').catch(() => {});
    }
  }
}

function showInteractiveEvent(ev) {
  if (!ev || !ev.id) return;
  if (_activeInteractiveEventId === ev.id) return;
  const modal = $('interactiveEventModal');
  if (!modal) return;
  _activeInteractiveEventId = ev.id;
  SoundFX.event();
  $('ievTitle').textContent = ev.title || '国策抉择';
  $('ievYear').textContent = `Y${ev.year ?? lastWorldYear}`;
  $('ievDesc').textContent = ev.description || '';
  const box = $('ievOptions');
  box.textContent = '';
  for (const opt of ev.options || []) {
    const btn = document.createElement('button');
    btn.type = 'button';
    btn.className = 'iev-option-btn';
    btn.innerHTML =
      `<strong>${escapeHtml(opt.label)}</strong>` +
      `<small>${escapeHtml(opt.preview || '')}</small>` +
      `<span class="iev-effect">${escapeHtml(opt.effectSummary || '')}</span>`;
    btn.addEventListener('click', async () => {
      btn.disabled = true;
      try {
        const res = await post('/api/interactive-events/choose', {
          sessionId,
          eventId: ev.id,
          optionKey: opt.key,
        });
        if (res && res.ok) showNotice(res.message || '国策已执行', 3500);
        else showError((res && res.message) || '执行国策失败');
      } catch (err) {
        showError('国策抉择失败：' + err.message);
      } finally {
        _activeInteractiveEventId = null;
        closeInteractiveEventModal(true);
        refresh().catch(() => {});
      }
    });
    box.appendChild(btn);
  }
  if (onlineCount <= 1 && !_pausedForInteractive && lastWorldState && !lastWorldState.paused) {
    _pausedForInteractive = true;
    post('/api/world/pause').catch(() => { _pausedForInteractive = false; });
  }
  modal.hidden = false;
}

async function checkPendingInteractiveEvent() {
  try {
    const data = await api('/api/interactive-events/pending', { cache: 'no-store' });
    if (data && data.pending && data.event) showInteractiveEvent(data.event);
  } catch (e) { /* ignore */ }
}

// ==================== 事件绑定 ====================

function bind() {
  $('toggleSidebar').addEventListener('click', toggleSidebar);
  $('sidebarCollapseBtn').addEventListener('click', toggleSidebar);
  $('toggleEvents').addEventListener('click', toggleEvents);
  $('closeEventsPanel').addEventListener('click', toggleEvents);
  $('closeRegionDetail').addEventListener('click', closeRegionDetail);
  $('toggleTimeSettings').addEventListener('click', toggleTimePopover);

  $('advance').addEventListener('click', () => run(advanceYears));
  $('runToMajor').addEventListener('click', () => run(async () => {
    const result = await post('/api/world/run-to-major', { maxYears: 5000 });
    if (result && !result.found) showError(result.message || '达到最大搜索年限，未出现重大事件');
  }));
  $('pause').addEventListener('click', () => run(() => post('/api/world/pause')));
  $('resume').addEventListener('click', () => run(() => post('/api/world/resume')));
  $('setSpeed').addEventListener('click', () => run(() => applySpeed($('speed').value)));

  document.querySelectorAll('.speed-pill').forEach((pill) => {
    pill.addEventListener('click', () => run(() => applySpeed(pill.dataset.speed)));
  });

  // 跳过时代（游戏内弹窗选择，走投票接口）
  $('skipEra').addEventListener('click', async () => {
    if (!sessionId) await ensureLoggedIn();
    const options = await api('/api/world/eras');
    if (!options || !options.targets || options.targets.length === 0) {
      showError('已经是最后一个时代，没有可跳的目标。');
      return;
    }
    const chosen = await openChoiceModal(
      '跨越时代',
      `当前时代：${options.currentEra}，选择要跃迁的目标时代：`,
      options.targets.map((t) => ({ value: t.index, label: t.name, sub: `纪元 #${t.index}` }))
    );
    if (chosen === null || chosen === undefined) return;
    const result = await api(withSession('/api/world/vote/propose'), {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ type: 'skip_era', targetEraIndex: chosen }),
    });
    if (result && result.ok) {
      showNotice(result.message || '投票已发起，等待其他玩家同意', 3000);
      syncWorld();
    } else if (!handleIfSessionExpired(result)) {
      showError((result && result.message) || '发起投票失败');
    }
  });

  // 切换文明（游戏内弹窗选择）
  $('switchCiv').addEventListener('click', async () => {
    if (!sessionId) await ensureLoggedIn();
    const [state, players] = await Promise.all([
      api(worldUrl(), { cache: 'no-store' }),
      api('/api/world/player/list').catch(() => null),
    ]);
    if (Array.isArray(players)) onlineCount = Math.max(1, players.length);
    const civs = ((state && state.civilizations) || []).filter((c) => c && c.population > 0);
    if (civs.length === 0) {
      showError('当前没有存活的文明');
      return;
    }
    const ownerOf = new Map();
    (players || []).forEach((p) => {
      if (p && p.civId > 0 && !ownerOf.has(p.civId)) ownerOf.set(p.civId, p.name);
    });
    const chosenId = await openChoiceModal(
      '切换控制的文明',
      '选择一个存活文明进行接管：',
      civs.map((c) => ({
        value: c.id,
        label: c.name,
        sub: `${ownerOf.get(c.id) ? ownerOf.get(c.id) + ' 控制' : '无主'} · 人口 ${num(c.population)}`,
      }))
    );
    if (chosenId === null || chosenId === undefined) return;
    const civ = civs.find((c) => c.id === chosenId);
    if (civ) await switchToCiv(civ.id, civ.name);
  });

  $('saveWorld').addEventListener('click', openSaveSlotsModal);

  $('aiLevel').addEventListener('change', (event) => run(() => setAiLevel(event.target.value)));

  $('newGame').addEventListener('click', openEraPicker);
  $('closeEraPicker').addEventListener('click', closeEraPicker);
  $('eraPicker').addEventListener('click', (event) => {
    if (event.target === $('eraPicker')) closeEraPicker();
  });
  $('playAgain').addEventListener('click', () => {
    $('gameOverOverlay').hidden = true;
    openEraPicker();
  });
  $('continueEndless')?.addEventListener('click', () => run(async () => {
    const res = await post('/api/world/endless');
    if (res && res.ok) {
      $('gameOverOverlay').hidden = true;
      showNotice(res.message || '已开启无尽纪元！', 3500);
    } else {
      showError((res && res.message) || '无法开启无尽模式');
    }
  }));
  document.querySelectorAll('.event-filter-btn').forEach((btn) => {
    btn.addEventListener('click', () => {
      eventFilter = btn.dataset.filter || 'mine';
      document.querySelectorAll('.event-filter-btn').forEach((b) => b.classList.toggle('active', b === btn));
      renderEvents(_wsEventsCache);
    });
  });

  $('openTechTree').addEventListener('click', () => run(openTechTree));
  $('closeTechTree').addEventListener('click', closeTechTree);
  $('techPanel').addEventListener('click', (event) => {
    if (event.target === $('techPanel')) closeTechTree();
  });

  $('appModal').addEventListener('click', (event) => {
    if (event.target === $('appModal')) closeAppModal(null);
  });

  // 统一单层 Escape 关闭栈（按 z-index 从顶到底一次只关一层）
  document.addEventListener('keydown', (event) => {
    if (event.key !== 'Escape') return;
    if ($('appModal') && !$('appModal').hidden) { closeAppModal(null); return; }
    for (const id of ['saveSlotsModal', 'aiSettingsModal', 'techPanel', 'eraPicker',
      'arenaModal', 'councilModal', 'gazetteModal', 'crisisVictoryModal',
      'warModal', 'tradeGeoModal', 'courtModal', 'intrigueModal', 'forgeModal']) {
      const el = $(id);
      if (el && !el.hidden) { el.hidden = true; return; }
    }
    if ($('timePopover') && !$('timePopover').hidden) { $('timePopover').hidden = true; return; }
    if ($('timelapseBar') && !$('timelapseBar').hidden && window.PlanetCloseTimelapse) {
      window.PlanetCloseTimelapse();
    }
  });

  document.addEventListener('click', (event) => {
    const popover = $('timePopover');
    if (!popover || popover.hidden) return;
    if (!popover.contains(event.target) && event.target !== $('toggleTimeSettings')) popover.hidden = true;
  });

  const sendCommand = () => run(async () => {
    const text = $('commandText').value.trim();
    if (!text) {
      $('commandResult').textContent = '请先输入一条指令。';
      return;
    }
    if (!sessionId) await ensureLoggedIn();
    const button = $('sendCommand');
    button.disabled = true;
    $('commandResult').textContent = '正在颁布诏令……';
    try {
      const result = await post('/api/command', { text, sessionId });
      if (result && result.result) {
        $('commandResult').textContent = result.result;
        if (Array.isArray(result.combatEvents) && result.combatEvents.length > 0) {
          _pendingCombatEvents = result.combatEvents;
        }
        if (result.chaosChange) showChaosToast(result.chaosChange);
        if (result.diplomacyResult && result.diplomacyResult.status === 'CONDITIONAL' && result.diplomacyResult.counterOffer) {
          const co = result.diplomacyResult.counterOffer;
          await showDiplomacyFeedback(result.diplomacyResult, co.targetCivId, co.targetName, DIP_ACTION_LABELS[co.action] || co.action);
        }
      } else if (!handleIfSessionExpired(result)) {
        $('commandResult').textContent = '指令失败：' + ((result && result.error) || '未知错误');
      }
    } finally {
      button.disabled = false;
      setInputPause(false);
    }
  });

  $('sendCommand').addEventListener('click', sendCommand);
  $('commandText').addEventListener('keydown', (event) => { if (event.key === 'Enter') sendCommand(); });
  $('commandText').addEventListener('focus', () => setInputPause(true));
  $('commandText').addEventListener('blur', () => setInputPause(false));
  $('commandText').addEventListener('input', () => {
    if (document.activeElement === $('commandText')) setInputPause(true);
  });

  $('diplomacyAgree').addEventListener('click', () => respondDiplomacy(true));
  $('diplomacyReject').addEventListener('click', () => respondDiplomacy(false));
  $('diplomacyNegotiate')?.addEventListener('click', () => {
    if (lastDiplomacy && lastDiplomacy.civId && window.PlanetOpenIntrigue) {
      window.PlanetOpenIntrigue('neg', lastDiplomacy.civId);
    }
  });

  // 领袖外交快捷浮层按钮
  $('closeLeaderDip').addEventListener('click', closeLeaderDipPopover);
  $('ldpAlliance').addEventListener('click', () => _dipTargetCiv && proposeDiplomacy(_dipTargetCiv.id, _dipTargetCiv.name, 'alliance'));
  $('ldpTrade').addEventListener('click', () => _dipTargetCiv && proposeDiplomacy(_dipTargetCiv.id, _dipTargetCiv.name, 'trade'));
  $('ldpPeace').addEventListener('click', () => _dipTargetCiv && proposeDiplomacy(_dipTargetCiv.id, _dipTargetCiv.name, 'peace'));
  $('ldpWar').addEventListener('click', () => _dipTargetCiv && proposeDiplomacy(_dipTargetCiv.id, _dipTargetCiv.name, 'war'));
  $('ldpChat').addEventListener('click', () => _dipTargetCiv && openDirectChatWith(_dipTargetCiv.id, _dipTargetCiv.name));
  $('ldpLocate').addEventListener('click', () => {
    if (!_dipTargetCiv) return;
    const { id, name } = _dipTargetCiv;
    closeLeaderDipPopover();
    focusCivilization(id, name);
  });

  // 编年史 / 外交聊天 Tab 与发送
  $('tabChronicle').addEventListener('click', () => switchDrawerTab('chronicle'));
  $('tabChat').addEventListener('click', () => switchDrawerTab('chat'));
  $('chatChannel').addEventListener('change', syncChatTargetVisibility);
  $('chatSendBtn').addEventListener('click', sendChatMessage);
  $('chatInput').addEventListener('keydown', (event) => {
    if (event.key === 'Enter') {
      event.preventDefault();
      sendChatMessage();
    }
  });

  document.addEventListener('click', (event) => {
    const pop = $('leaderDipPopover');
    if (!pop || pop.hidden) return;
    if (!pop.contains(event.target) && !event.target.closest('.leader-medallion')) {
      closeLeaderDipPopover();
    }
  });

  bindSaveSlotsModal();
  bindAiSettingsModal();
  initMapEvents();
  initMapTooltip();
}

function initMapTooltip() {
  const tooltip = $('mapTooltip');
  const mainMap = $('mainMap');
  if (!tooltip || !mainMap) return;

  let lastKey = '';
  let tipW = 0;
  let tipH = 0;

  mainMap.addEventListener('mousemove', (event) => {
    if (_isMapDragging) {
      tooltip.hidden = true;
      return;
    }
    const target = event.target.closest('[data-region-id]');
    if (!target) {
      tooltip.hidden = true;
      return;
    }
    const regionId = Number(target.dataset.regionId);
    const region = (lastRegions || []).find((r) => r && r.id === regionId);
    const key = (!region || region.explored === false)
      ? `fog:${regionId}`
      : `${regionId}:${region.ownerCivId || 0}:${region.terrain || ''}:${region.strategicResource || ''}:${region.name || ''}`;

    if (key !== lastKey || tooltip.hidden) {
      lastKey = key;
      if (!region || region.explored === false) {
        tooltip.innerHTML = '<div class="tooltip-name">未探索（战争迷雾）</div>';
      } else {
        const rt = resolveRegionTerrain(region);
        const ownerName = region.ownerCivName || '无主';
        const moveStr = Number(rt.moveCost || 1).toFixed(1);
        const habStr = Number(rt.habitability || 1).toFixed(2);
        const metaParts = [rt.label];
        if (rt.elevation !== null) metaParts.push(`海拔 ${rt.elevation}`);
        if (rt.fertility !== null) metaParts.push(`肥沃 ${rt.fertility}`);
        const resNote = rt.strategicResource ? (RESOURCE_BONUS_NOTES[rt.strategicResource] || '') : '';
        tooltip.innerHTML =
          `<div class="tooltip-name"><span>${escapeHtml(region.name || ('区域 ' + regionId))}</span></div>` +
          `<div class="tooltip-owner">归属：${escapeHtml(ownerName)}</div>` +
          `<div class="tooltip-terrain-badge">${escapeHtml(metaParts.join(' · '))}</div>` +
          `<div class="tooltip-yields">` +
            `<span class="y-food">粮 ${escapeHtml(rt.foodYield)}</span>` +
            `<span class="y-prod">产 ${escapeHtml(rt.productionYield)}</span>` +
            `<span class="y-sci">科 ${escapeHtml(rt.scienceYield)}</span>` +
            `<span class="y-def">防 +${escapeHtml(rt.defenseBonus)}%</span>` +
            `<span>行军 ${escapeHtml(moveStr)}</span>` +
            `<span>宜居 ${escapeHtml(habStr)}</span>` +
          `</div>` +
          (rt.strategicResource
            ? `<div class="tooltip-resource">◆ ${escapeHtml(rt.strategicResource)}${resNote ? '（' + escapeHtml(resNote) + '）' : ''}</div>`
            : '');
      }
      tooltip.hidden = false;
      tipW = tooltip.offsetWidth;
      tipH = tooltip.offsetHeight;
    }

    const pad = 14;
    let x = event.clientX + pad;
    let y = event.clientY + pad;
    if (x + tipW > window.innerWidth) x = event.clientX - tipW - pad;
    if (y + tipH > window.innerHeight) y = event.clientY - tipH - pad;
    tooltip.style.transform = `translate3d(${Math.round(x)}px, ${Math.round(y)}px, 0)`;
  });

  mainMap.addEventListener('mouseleave', () => {
    tooltip.hidden = true;
    lastKey = '';
  });
}

let autoRefreshTimer = null;

function startAutoRefresh() {
  if (autoRefreshTimer !== null) return;
  autoRefreshTimer = setInterval(() => {
    if ($('advance').disabled) return;
    // WebSocket 实时在线时降低冗余全量轮询频率（仅每 9 秒校准地图/状态）
    if (wsConnected && Date.now() - _lastFullRefreshMs < 9000) return;
    refresh().catch(() => {});
  }, AUTO_REFRESH_INTERVAL_MS);
}

// ==================== 多人外交聊天 Tab ====================

let _activeDrawerTab = 'chronicle';
let _chatMessages = [];
const _seenChatIds = new Set();
let _lastChatId = 0;

function switchDrawerTab(tab) {
  _activeDrawerTab = tab === 'chat' ? 'chat' : 'chronicle';
  const isChat = _activeDrawerTab === 'chat';
  $('tabChronicle').classList.toggle('active', !isChat);
  $('tabChronicle').setAttribute('aria-selected', !isChat ? 'true' : 'false');
  $('tabChat').classList.toggle('active', isChat);
  $('tabChat').setAttribute('aria-selected', isChat ? 'true' : 'false');
  $('eventsBody').hidden = isChat;
  $('chatPane').hidden = !isChat;
  if (isChat) {
    $('chatUnreadBadge').hidden = true;
    loadChatMessages().catch(() => {});
    scrollChatToBottom();
  }
}

function syncChatTargetVisibility() {
  const ch = $('chatChannel');
  const wrap = $('chatTargetWrap');
  if (wrap && ch) wrap.hidden = ch.value !== 'DIRECT';
}

function refreshChatTargetOptions(state) {
  const sel = $('chatTargetCiv');
  if (!sel) return;
  const prev = sel.value;
  sel.textContent = '';
  const civs = ((state && state.civilizations) || []).filter((c) => c && c.population > 0 && c.id !== playerCivId);
  for (const c of civs) {
    const opt = document.createElement('option');
    opt.value = String(c.id);
    opt.textContent = c.name || ('文明-' + c.id);
    sel.appendChild(opt);
  }
  if (prev && Array.from(sel.options).some((o) => o.value === prev)) {
    sel.value = prev;
  }
}

const CHAT_CH_LABELS = { WORLD: '世界', ALLIANCE: '同盟', DIRECT: '私聊' };

function appendChatMessage(msg, fromLivePush) {
  if (!msg || !msg.text) return;
  const id = msg.id != null ? String(msg.id) : `${msg.timestamp || ''}-${msg.fromName || ''}-${msg.text}`;
  if (_seenChatIds.has(id)) return;
  _seenChatIds.add(id);
  if (typeof msg.id === 'number' && msg.id > _lastChatId) _lastChatId = msg.id;

  _chatMessages.push(msg);
  if (_chatMessages.length > 200) _chatMessages = _chatMessages.slice(-200);
  renderChatMessages();

  if (fromLivePush) {
    const panelOpen = $('eventsPanel')?.classList.contains('open');
    if (!panelOpen || _activeDrawerTab !== 'chat') {
      const badge = $('chatUnreadBadge');
      if (badge) badge.hidden = false;
    }
  }
}

function renderChatMessages() {
  const list = $('chatMessages');
  if (!list) return;
  list.textContent = '';
  if (_chatMessages.length === 0) {
    const empty = document.createElement('li');
    empty.className = 'chat-empty';
    empty.textContent = '暂无外交消息，开启世界或私聊对话吧。';
    list.appendChild(empty);
    return;
  }

  for (const m of _chatMessages) {
    const chKey = String(m.channel || 'WORLD').toUpperCase();
    const li = document.createElement('li');
    li.className = 'chat-msg ch-' + chKey.toLowerCase();

    const head = document.createElement('div');
    head.className = 'chat-msg-head';

    const pill = document.createElement('span');
    pill.className = 'chat-ch-pill';
    pill.textContent = CHAT_CH_LABELS[chKey] || chKey;
    head.appendChild(pill);

    const sender = document.createElement('span');
    sender.className = 'chat-sender';
    sender.textContent = String(m.fromName || ('文明-' + (m.fromCivId || '?')));
    head.appendChild(sender);

    if (m.timestamp) {
      const ts = document.createElement('span');
      const d = new Date(m.timestamp);
      ts.textContent = Number.isNaN(d.getTime()) ? '' : d.toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' });
      head.appendChild(ts);
    }

    const body = document.createElement('div');
    body.textContent = String(m.text || '');

    li.appendChild(head);
    li.appendChild(body);
    list.appendChild(li);
  }
  scrollChatToBottom();
}

function scrollChatToBottom() {
  const list = $('chatMessages');
  if (list) list.scrollTop = list.scrollHeight;
}

async function loadChatMessages() {
  try {
    const params = new URLSearchParams();
    if (sessionId) params.set('sessionId', sessionId);
    if (_lastChatId > 0) params.set('afterId', String(_lastChatId));
    params.set('limit', '50');
    const res = await api(`/api/chat/messages?${params.toString()}`, { cache: 'no-store' });
    const items = Array.isArray(res) ? res : (res && Array.isArray(res.items) ? res.items : []);
    for (const m of items) appendChatMessage(m, false);
    if (_chatMessages.length === 0) renderChatMessages();
  } catch (e) {
    // 后端未就绪时保持安静
  }
}

async function sendChatMessage() {
  const input = $('chatInput');
  if (!input) return;
  const text = input.value.trim().slice(0, 300);
  if (!text) return;
  if (!sessionId) await ensureLoggedIn();

  const channel = $('chatChannel')?.value || 'WORLD';
  let toCivId = null;
  if (channel === 'DIRECT') {
    const val = Number($('chatTargetCiv')?.value || 0);
    if (!val) {
      showError('请先选择私聊对象文明');
      return;
    }
    toCivId = val;
  }

  try {
    const res = await post('/api/chat/send', { sessionId, channel, toCivId, text });
    if (res && res.ok) {
      input.value = '';
      if (res.message) appendChatMessage(res.message, false);
      else await loadChatMessages();
    } else {
      showError((res && (res.error || res.message)) || '发送消息失败');
    }
  } catch (err) {
    showError('发送消息失败：' + err.message);
  }
}

// ==================== WebSocket 实时推送 + 心跳 + 降级轮询 ====================

let _ws = null;
let wsConnected = false;
let _wsBackoffMs = 1000;
let _wsReconnectTimer = null;
let _heartbeatTimer = null;
let _lastFullRefreshMs = 0;
let _wsEventsCache = [];
let _wsTickRefreshTimer = null;

function setWsStatus(live) {
  wsConnected = Boolean(live);
  const badge = $('wsStatusBadge');
  const txt = $('wsStatusText');
  if (badge) {
    badge.classList.toggle('live', wsConnected);
    badge.classList.toggle('polling', !wsConnected);
    badge.title = wsConnected ? '连接状态：WebSocket 实时推送已连接' : '连接状态：已自动降级为 HTTP 轮询';
  }
  if (txt) txt.textContent = wsConnected ? '实时' : '轮询';
}

function eventDedupKey(item) {
  if (item && typeof item.id === 'number' && item.id > 0) return 'id:' + item.id;
  return `${item.year}-${item.type}-${item.description}`;
}

function connectWorldWebSocket() {
  if (typeof WebSocket === 'undefined') { setWsStatus(false); return; }
  if (_ws && (_ws.readyState === WebSocket.OPEN || _ws.readyState === WebSocket.CONNECTING)) return;

  const proto = location.protocol === 'https:' ? 'wss:' : 'ws:';
  const url = `${proto}//${location.host}/ws/world${sessionId ? '?sessionId=' + encodeURIComponent(sessionId) : ''}`;
  let sock;
  try {
    sock = new WebSocket(url);
  } catch (e) {
    scheduleWsReconnect();
    return;
  }
  _ws = sock;

  sock.addEventListener('open', () => {
    _wsBackoffMs = 1000;
    setWsStatus(true);
    loadChatMessages().catch(() => {});
  });

  sock.addEventListener('message', (ev) => {
    let msg;
    try { msg = JSON.parse(ev.data); } catch (e) { return; }
    if (!msg || !msg.type) return;

    if (msg.type === 'tick') {
      if (typeof msg.year === 'number') {
        lastWorldYear = msg.year;
        $('year').textContent = num(msg.year);
        const left = Math.max(0, maxGameYear - msg.year);
        const leftBox = $('yearsLeft');
        if (leftBox) {
          leftBox.textContent = endlessMode ? '∞' : num(left);
          leftBox.style.color = (!endlessMode && left <= 100) ? '#ff6b6b' : '';
        }
      }
      if (msg.era) {
        $('era').textContent = msg.era;
        $('worldEra').textContent = msg.era;
        detectEraUpgrade({ world: { era: msg.era } });
      }
      if (typeof msg.speed === 'number') {
        const sp = $('speed');
        if (sp && document.activeElement !== sp) sp.value = msg.speed;
        updateActiveSpeedPill(msg.speed);
      }
      if (!_wsTickRefreshTimer) {
        _wsTickRefreshTimer = setTimeout(() => {
          _wsTickRefreshTimer = null;
          refresh().catch(() => {});
        }, 1200);
      }
    } else if (msg.type === 'events' && Array.isArray(msg.items)) {
      let changed = false;
      for (const item of msg.items) {
        if (!item) continue;
        const eid = eventDedupKey(item);
        if (!_seenEventIds.has(eid)) {
          _seenEventIds.add(eid);
          _wsEventsCache.push(item);
          if (item.rarity >= 80 && shouldToastEvent(item)) showEventToast(item);
          changed = true;
        }
      }
      if (_wsEventsCache.length > 500) _wsEventsCache = _wsEventsCache.slice(-500);
      if (changed) renderEvents(_wsEventsCache);
    } else if (msg.type === 'interactive_event' && msg.event) {
      showInteractiveEvent(msg.event);
    } else if (msg.type === 'diplomacy') {
      if (!msg.civId || msg.civId === playerCivId) {
        api(withSession('/api/diplomacy'), { cache: 'no-store' })
          .then((d) => renderDiplomacy(d))
          .catch(() => { if (msg.proposal) renderDiplomacy(msg.proposal); });
      }
    } else if (msg.type === 'chat' && msg.message) {
      appendChatMessage(msg.message, true);
    }
  });

  sock.addEventListener('close', () => {
    if (_ws === sock) _ws = null;
    setWsStatus(false);
    scheduleWsReconnect();
  });

  sock.addEventListener('error', () => {
    try { sock.close(); } catch (e) { /* ignore */ }
  });
}

function scheduleWsReconnect() {
  if (_wsReconnectTimer !== null) return;
  const delay = _wsBackoffMs;
  _wsBackoffMs = Math.min(30000, _wsBackoffMs * 2);
  _wsReconnectTimer = setTimeout(() => {
    _wsReconnectTimer = null;
    connectWorldWebSocket();
  }, delay);
}

function startHeartbeat() {
  if (_heartbeatTimer !== null) return;
  _heartbeatTimer = setInterval(() => {
    if (!sessionId) return;
    post('/api/world/heartbeat', { sessionId }).catch(() => {});
  }, 30000);
}

async function loadAiLevel() {
  try {
    const result = await api('/api/world/ai-level', { cache: 'no-store' });
    if (result && result.level) $('aiLevel').value = result.level;
  } catch (error) {
    // 忽略
  }
}

async function setAiLevel(level) {
  const result = await post('/api/world/ai-level', { level });
  if (result && result.error) {
    showError('设置 AI 参与度失败：' + result.error);
    return;
  }
  if (result && result.level) $('aiLevel').value = result.level;
  showNotice(result && result.level === 'high' ? 'AI 参与度：高（每 10 年一次，参与国家更多）' : 'AI 参与度：普通', 4000);
}

// ==================== 动画系统 ====================

const REGION_CENTERS = {};

function getRegionCenter(regionId) {
  if (REGION_CENTERS[regionId]) return REGION_CENTERS[regionId];
  const terrainLayer = $('mapTerrainLayer');
  if (!terrainLayer) return null;
  for (const el of terrainLayer.querySelectorAll('[data-region-id]')) {
    if (Number(el.dataset.regionId) === Number(regionId)) {
      try {
        const bbox = el.getBBox();
        if (bbox && bbox.width > 0) {
          REGION_CENTERS[regionId] = { x: bbox.x + bbox.width / 2, y: bbox.y + bbox.height / 2 };
          return REGION_CENTERS[regionId];
        }
      } catch (e) {
        // 忽略
      }
    }
  }
  return null;
}

let _prevRegions = [];
let _prevEra = null;
let _seenEventIds = new Set();
let _pendingCombatEvents = null;

function animateAttackArrow(fromRegionId, toRegionId, delayMs) {
  SoundFX.war();
  const fxLayer = $('fxLayer');
  const from = getRegionCenter(fromRegionId);
  const to = getRegionCenter(toRegionId);
  if (!fxLayer || !from || !to) return;

  const sx = from.x, sy = from.y, ex = to.x, ey = to.y;
  const mx = (sx + ex) / 2, my = (sy + ey) / 2;
  const dx = ex - sx, dy = ey - sy;
  const len = Math.sqrt(dx * dx + dy * dy) || 1;
  const offset = Math.min(len * 0.25, 80);
  const cx = mx + (-dy / len) * offset;
  const cy = my + (dx / len) * offset;

  const path = document.createElementNS(SVG_NS, 'path');
  path.setAttribute('class', 'attack-arrow');
  path.setAttribute('d', `M ${sx} ${sy} Q ${cx} ${cy} ${ex} ${ey}`);
  path.setAttribute('stroke-dasharray', '12 6');
  path.setAttribute('stroke-dashoffset', '0');

  const angle = Math.atan2(ey - cy, ex - cx);
  const arrowSize = 12;
  const ax1 = ex - arrowSize * Math.cos(angle - 0.4);
  const ay1 = ey - arrowSize * Math.sin(angle - 0.4);
  const ax2 = ex - arrowSize * Math.cos(angle + 0.4);
  const ay2 = ey - arrowSize * Math.sin(angle + 0.4);
  const arrow = document.createElementNS(SVG_NS, 'polygon');
  arrow.setAttribute('points', `${ex},${ey} ${ax1},${ay1} ${ax2},${ay2}`);
  arrow.setAttribute('fill', '#ff3b30');

  fxLayer.appendChild(path);
  fxLayer.appendChild(arrow);

  const totalLen = path.getTotalLength();
  path.style.strokeDasharray = `${totalLen} ${totalLen}`;
  path.style.strokeDashoffset = totalLen;

  setTimeout(() => {
    path.classList.add('animating');
    path.style.transition = 'stroke-dashoffset 0.5s ease-out';
    path.style.strokeDashoffset = '0';
    arrow.style.transition = 'opacity 0.5s ease-out';
    arrow.style.opacity = '1';
  }, delayMs);

  setTimeout(() => {
    path.style.transition = 'opacity 0.3s ease-out';
    path.style.opacity = '0';
    arrow.style.transition = 'opacity 0.3s ease-out';
    arrow.style.opacity = '0';
    setTimeout(() => { path.remove(); arrow.remove(); }, 300);
  }, delayMs + 1300);
}

function animateNukeExplosion(regionId) {
  const terrainLayer = $('mapTerrainLayer');
  if (!terrainLayer) return;
  let targetEl = null;
  for (const el of terrainLayer.querySelectorAll('[data-region-id]')) {
    if (Number(el.dataset.regionId) === Number(regionId)) { targetEl = el; break; }
  }
  if (!targetEl) return;

  const originalFill = targetEl.getAttribute('fill') || '#2a2d35';
  targetEl.style.setProperty('--region-color', originalFill);
  targetEl.classList.add('nuke-flash');
  setTimeout(() => {
    targetEl.classList.remove('nuke-flash');
    targetEl.setAttribute('fill', originalFill);
  }, 1000);

  const center = getRegionCenter(regionId);
  if (center) {
    const fxLayer = $('fxLayer');
    const circle = document.createElementNS(SVG_NS, 'circle');
    circle.setAttribute('cx', center.x);
    circle.setAttribute('cy', center.y);
    circle.setAttribute('r', '0');
    circle.setAttribute('class', 'nuke-ring animating');
    fxLayer.appendChild(circle);
    setTimeout(() => circle.remove(), 600);
  }
}

function showNukePopup(count) {
  SoundFX.nuke();
  const popup = $('nukePopup');
  popup.textContent = `☢ ${count} 个国家化为焦土`;
  popup.classList.add('animating');
  setTimeout(() => popup.classList.remove('animating'), 3000);
}

const _rollingValues = {};

function animateValue(elementId, newValue) {
  const el = $(elementId);
  if (!el) return;
  const target = Number(newValue) || 0;
  if (isSmoothMode()) {
    el.textContent = num(target);
    el.classList.remove('rolling');
    return;
  }
  const prev = Number(el.textContent.replace(/,/g, '')) || 0;
  if (prev === target) return;

  _rollingValues[elementId] = { from: prev, to: target, start: null, duration: 300 };
  el.classList.add('rolling');
  if (!_rollingValues._rafActive) {
    _rollingValues._rafActive = true;
    requestAnimationFrame(tickRolling);
  }
}

function tickRolling(timestamp) {
  let hasActive = false;
  for (const id in _rollingValues) {
    if (id === '_rafActive') continue;
    const r = _rollingValues[id];
    if (!r.start) r.start = timestamp;
    const progress = Math.min(1, (timestamp - r.start) / r.duration);
    const ease = progress < 0.5 ? 2 * progress * progress : 1 - Math.pow(-2 * progress + 2, 2) / 2;
    const current = Math.round(r.from + (r.to - r.from) * ease);
    const el = $(id);
    if (el) el.textContent = num(current);
    if (progress < 1) hasActive = true;
    else {
      if (el) { el.textContent = num(r.to); el.classList.remove('rolling'); }
      delete _rollingValues[id];
    }
  }
  if (hasActive) requestAnimationFrame(tickRolling);
  else _rollingValues._rafActive = false;
}

function shouldToastEvent(event) {
  if (!event) return false;
  const myCiv = lastWorldState && lastWorldState.player ? lastWorldState.player.name : '';
  return isPlayerRelevantEvent(event, myCiv);
}

function showEventToast(event) {
  const now = Date.now();
  if (now - _lastToastMs < 1500) return;
  _lastToastMs = now;
  const container = $('eventToasts');
  const toast = document.createElement('div');
  toast.className = 'event-toast';
  toast.innerHTML =
    `<span class="toast-year">Y${escapeHtml(event.year)}</span>` +
    `<span class="toast-type">${escapeHtml(RARITY_LABELS[event.type] || event.type)}</span>` +
    `<div class="toast-desc">${escapeHtml(event.description)}</div>`;
  container.appendChild(toast);

  const toasts = container.querySelectorAll('.event-toast:not(.out)');
  if (toasts.length > 2) {
    toasts[0].classList.add('out');
    setTimeout(() => toasts[0].remove(), 200);
  }
  setTimeout(() => {
    toast.classList.add('out');
    setTimeout(() => toast.remove(), 200);
  }, 3500);
}

/** 黄金时代晋升横幅（简洁、顶部非阻塞） */
function animateEraUpgrade(newEra) {
  SoundFX.era();
  const banner = $('eraFlash');
  if (!banner) return;
  banner.textContent = `✦ 迈入 ${newEra} 时代 ✦`;
  banner.classList.remove('animating');
  void banner.offsetWidth;
  banner.classList.add('animating');
  setTimeout(() => banner.classList.remove('animating'), 2650);
}

function renderWorldWithRolling(state) {
  renderWorld(state);
  const world = state.world;
  const player = state.player;
  if (world) {
    if (world.population !== undefined) animateValue('population', world.population);
    if (world.techTotal !== undefined) animateValue('techTotal', world.techTotal);
  }
  if (player) {
    if (player.techLevel !== undefined) animateValue('myTech', player.techLevel);
    if (player.points) {
      let total = 0;
      for (const key of POINT_ORDER) total += Number(player.points[key]) || 0;
      animateValue('myTechPoints', total);
    }
  }
}

function renderEventsWithToast(events) {
  renderEvents(events);
  if (!Array.isArray(events)) return;
  if (_silentSeedEvents) {
    for (const event of events) {
      if (event) _seenEventIds.add(eventDedupKey(event));
    }
    _silentSeedEvents = false;
    return;
  }
  for (const event of events) {
    if (!event) continue;
    const eid = eventDedupKey(event);
    if (!_seenEventIds.has(eid)) {
      _seenEventIds.add(eid);
      if (event.rarity >= 80 && shouldToastEvent(event)) showEventToast(event);
    }
  }
}

function playCombatEvents(events) {
  if (!Array.isArray(events) || events.length === 0) return;
  const regions = lastRegions;
  let delay = 0;
  const nukeRegions = [];

  for (const ev of events) {
    if (!ev) continue;
    if (ev.type === 'nuke') {
      if (ev.regionId) nukeRegions.push(ev.regionId);
    } else if (ev.type === 'attack') {
      const fromRid = getAttackerRegionId(ev.attackerCivId, ev.regionId, regions);
      if (fromRid && ev.regionId) {
        animateAttackArrow(fromRid, ev.regionId, delay);
        delay += 200;
      }
    }
  }

  if (nukeRegions.length > 0) {
    for (const rid of nukeRegions) animateNukeExplosion(rid);
    showNukePopup(nukeRegions.length);
  }
}

function getAttackerRegionId(civId, excludeRegionId, regions) {
  if (!Array.isArray(regions) || !civId) return null;
  const owned = regions.find((r) => r && r.ownerCivId === civId && r.id !== excludeRegionId);
  if (owned) return owned.id;
  const any = regions.find((r) => r && r.ownerCivId === civId);
  return any ? any.id : null;
}

function detectEraUpgrade(state) {
  if (!state || !state.world || !state.world.era) return;
  if (_prevEra && _prevEra !== state.world.era) animateEraUpgrade(state.world.era);
  _prevEra = state.world.era;
}

async function initAnimationState() {
  try {
    const state = await api(worldUrl(), { cache: 'no-store' });
    const events = await api('/api/world/events', { cache: 'no-store' });
    const regions = await api(withSession('/api/world/regions'), { cache: 'no-store' });

    if (state && state.world) _prevEra = state.world.era;
    if (Array.isArray(regions)) _prevRegions = regions.map((r) => ({ ...r }));
    if (Array.isArray(events)) {
      events.forEach((e) => { if (e) _seenEventIds.add(eventDedupKey(e)); });
    }
  } catch (e) {
    // 忽略
  }
}

// ==================== 玩家登录与同步 ====================

let _syncState = null;
let _syncInterval = null;
const SESSION_EXPIRED_MARKER = '登录已失效';
let _reloginInFlight = false;

function handleIfSessionExpired(result) {
  const msg = (result && (result.error || result.message)) || '';
  if (typeof msg === 'string' && msg.includes(SESSION_EXPIRED_MARKER)) {
    handleSessionExpired();
    return true;
  }
  return false;
}

async function handleSessionExpired() {
  if (_reloginInFlight) return;
  _reloginInFlight = true;
  localStorage.removeItem('planet_session_id');
  sessionId = null;
  playerCivId = null;
  _syncState = null;
  showError('登录已失效，请重新加入');
  try { await ensureLoggedIn(); } finally { _reloginInFlight = false; }
}

async function ensureLoggedIn() {
  if (sessionId) return;

  const inputName = await openInputModal(
    '欢迎降临星球演化',
    '请输入你的统治者名称，开启文明史诗：',
    '例如：始皇帝 / 凯撒 / 匿名',
    playerName || '匿名'
  );
  const name = (inputName || '匿名').trim() || '匿名';
  playerName = name;
  localStorage.setItem('planet_player_name', name);

  try {
    const result = await api('/api/world/player/join', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ name }),
    });
    if (result && result.sessionId) {
      sessionId = result.sessionId;
      localStorage.setItem('planet_session_id', sessionId);
      playerCivId = result.civId;
      if (playerCivId > 0) {
        showNotice(`欢迎 ${name}！你控制${result.civName || ('文明 ' + playerCivId)}`, 4000);
      } else {
        showNoCivNotice(result.aliveCivCount);
      }
    }
  } catch (e) {
    showError('加入游戏失败：' + e.message);
  }
}

async function syncWorld() {
  if (!sessionId) return;
  const now = Date.now();
  // WebSocket 实时在线时降低冗余同步请求频率（5s 校准一次），断开时保持 1s 快速兜底
  if (wsConnected && now - _lastSyncCallMs < 5000) return;
  _lastSyncCallMs = now;
  try {
    const result = await api(withSession('/api/world/sync'));
    if (!result) return;
    if (typeof result.playerCount === 'number') onlineCount = Math.max(1, result.playerCount);
    if (result.sessionValid === false) { handleSessionExpired(); return; }

    // WS 健康连接时跳过冗余全量拉取，只保留投票检测与兜底同步
    const needsFullRefresh = !wsConnected && (
      !_syncState ||
      _syncState.year !== result.year ||
      _syncState.gameOver !== result.gameOver ||
      JSON.stringify(_syncState.regionOwners) !== JSON.stringify(result.regionOwners)
    );

    if (needsFullRefresh) await refresh();

    const voteStatus = await api('/api/world/vote/status');
    if (voteStatus) showVoteBar(voteStatus);
    else hideVoteBar();
    _syncState = result;
    if (now - _lastPeriodicSyncMs >= 8000) {
      _lastPeriodicSyncMs = now;
      checkPendingInteractiveEvent();
      for (const fn of _periodicSyncHooks) {
        try { fn(); } catch (e) { /* ignore */ }
      }
    }
  } catch (e) {
    // 忽略
  }
}

function showVoteBar(status) {
  let bar = document.getElementById('voteBar');
  if (!bar) {
    bar = document.createElement('div');
    bar.id = 'voteBar';
    bar.className = 'vote-bar';
    const info = document.createElement('div');
    info.id = 'voteBarInfo';
    info.className = 'vote-info';
    const btn = document.createElement('button');
    btn.id = 'voteAgree';
    btn.type = 'button';
    btn.textContent = '同意';
    btn.addEventListener('click', async () => {
      const result = await api(withSession('/api/world/vote/agree'), {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
      });
      if (result && result.ok) showNotice('已同意投票', 2000);
      else if (!handleIfSessionExpired(result)) showError((result && result.message) || '同意投票失败');
      syncWorld();
    });
    bar.appendChild(info);
    bar.appendChild(btn);
    document.body.appendChild(bar);
  }
  const actionLabel = status.type === 'skip_era'
    ? '跳过时代'
    : `调整速度 → ${Number(status.targetValue) === 0 ? '0.5' : escapeHtml(status.targetValue)}x`;
  const infoEl = document.getElementById('voteBarInfo');
  if (infoEl) {
    infoEl.innerHTML =
      `<strong>投票进行中</strong>：${actionLabel}` +
      ` · 发起人: ${escapeHtml(status.proposerId)}` +
      ` | 当前 ${escapeHtml(status.currentVotes)} 票 | 需要 ${escapeHtml(status.neededVotes)} 票` +
      ` | 剩余 ${escapeHtml(status.remainingSeconds)} 秒`;
  }
  bar.style.display = 'flex';
}

function hideVoteBar() {
  const bar = document.getElementById('voteBar');
  if (bar) bar.style.display = 'none';
}

function startSync() {
  if (_syncInterval) return;
  _syncInterval = setInterval(syncWorld, SYNC_INTERVAL_MS);
}

async function initPlayer() {
  await ensureLoggedIn();
  await refresh();
  await checkPendingInteractiveEvent();
  await syncWorld();
  startSync();
  connectWorldWebSocket();
  startHeartbeat();
}

async function switchToCiv(civId, label) {
  if (!sessionId) await ensureLoggedIn();
  const result = await api(withSession('/api/world/player/choose-civ'), {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ civId }),
  });
  if (result && result.ok) {
    playerCivId = civId;
    hasAutoCenteredOnPlayer = false;
    showNotice(`已切换到 ${label || ('文明 ' + civId)}`, 2000);
    await refresh();
    return true;
  }
  if (!handleIfSessionExpired(result)) showError((result && result.message) || '切换文明失败');
  return false;
}

async function firstAliveCiv() {
  const state = await api(worldUrl(), { cache: 'no-store' });
  const civs = (state && state.civilizations) || [];
  return civs.find((c) => c && c.population > 0) || null;
}

function showNoCivNotice(aliveCivCount) {
  const n = typeof aliveCivCount === 'number' ? aliveCivCount : '?';
  const old = document.getElementById('joinChoice');
  if (old) old.remove();

  const box = document.createElement('div');
  box.id = 'joinChoice';
  box.className = 'vote-bar';
  box.style.flexDirection = 'column';
  box.style.alignItems = 'flex-start';
  box.innerHTML =
    `<div class="vote-info">` +
    `<strong>当前只有 ${escapeHtml(n)} 个文明</strong>，暂时没有可分给你的独立文明。你可以：` +
    `<br>a) 和朋友共用一个文明` +
    `<br>b) 等新文明诞生后，点「切换文明」再选` +
    `</div>` +
    `<div style="display:flex;gap:8px;margin-top:8px;">` +
    `<button id="joinShareCiv" type="button">a) 共用一个文明</button>` +
    `<button id="joinWaitCiv" type="button">b) 等新文明诞生</button>` +
    `</div>`;
  document.body.appendChild(box);

  document.getElementById('joinShareCiv')?.addEventListener('click', async () => {
    const civ = await firstAliveCiv();
    if (!civ) { showError('当前没有可加入的文明'); return; }
    if (await switchToCiv(civ.id, civ.name)) box.remove();
  });
  document.getElementById('joinWaitCiv')?.addEventListener('click', () => box.remove());
}

// ==================== 国家执政台控制器（真国执政 & 自由国策） ====================
let _govState = null;
let _blocState = null;
let _macroState = null;
let _marketState = null;
let _summitState = null;
let _programState = null;
let _mediaState = null;
let _militaryState = null;
let _sotuState = null;
let _councilState = null;
let _spaceState = null;
let _cyberState = null;
let _govTab = 'briefing';

function switchGovTab(tab) {
  _govTab = ['briefing', 'policies', 'decrees', 'factions', 'foreign', 'bloc', 'sandbox', 'macro', 'market', 'summit', 'budget', 'media', 'military'].includes(tab) ? tab : 'briefing';
  document.querySelectorAll('.gov-tab').forEach((b) => {
    b.classList.toggle('active', b.dataset.govTab === _govTab);
  });
  const map = {
    briefing: $('govPaneBriefing'),
    policies: $('govPanePolicies'),
    decrees: $('govPaneDecrees'),
    factions: $('govPaneFactions'),
    foreign: $('govPaneForeign'),
    bloc: $('govPaneBloc'),
    sandbox: $('govPaneSandbox'),
    macro: $('govPaneMacro'),
    market: $('govPaneMarket'),
    summit: $('govPaneSummit'),
    budget: $('govPaneBudget'),
    media: $('govPaneMedia'),
    military: $('govPaneMilitary'),
  };
  Object.entries(map).forEach(([k, el]) => {
    if (el) el.hidden = k !== _govTab;
  });
  if (_govTab === 'briefing') {
    loadSotuState();
  } else if (_govTab === 'bloc' || _govTab === 'sandbox') {
    loadBlocIntelState();
  } else if (_govTab === 'macro') {
    loadMacroState();
    loadCyberState();
  } else if (_govTab === 'market') {
    loadMarketState();
  } else if (_govTab === 'summit') {
    loadSummitState();
    loadCouncilState();
  } else if (_govTab === 'budget') {
    loadProgramState();
    loadSpaceState();
  } else if (_govTab === 'media') {
    loadMediaState();
  } else if (_govTab === 'military') {
    loadMilitaryState();
  }
}

async function openGovernanceModal() {
  const modal = $('governanceModal');
  if (!modal) return;
  SoundFX.click();
  modal.hidden = false;
  switchGovTab(_govTab);
  await Promise.all([loadSotuState(), loadGovernanceState(), loadBlocIntelState(), loadMacroState(), loadCyberState(), loadMarketState(), loadSummitState(), loadCouncilState(), loadProgramState(), loadSpaceState(), loadMediaState(), loadMilitaryState()]);
}

function closeGovernanceModal() {
  const modal = $('governanceModal');
  if (modal) modal.hidden = true;
}

async function loadGovernanceState() {
  try {
    const data = await api(withSession('/api/governance'), { cache: 'no-store' });
    _govState = data;
    renderGovernanceModal();
  } catch (err) {
    showError('读取国家执政台失败：' + err.message);
  }
}

function renderGovernanceModal() {
  const st = _govState;
  if (!st || !st.ok) return;
  if ($('govNationName')) $('govNationName').textContent = st.civName || '-';
  if ($('govMottoPreview')) {
    const regTxt = st.regimeLabel ? `政体：${st.regimeLabel} · ` : '';
    $('govMottoPreview').textContent = st.motto
      ? `${regTxt}国训：「${st.motto}」 · 首都：${st.capitalRegionName || '-'}`
      : `${regTxt}主权在我 · 首都：${st.capitalRegionName || '-'}`;
  }
  if ($('govRenameInput') && document.activeElement !== $('govRenameInput')) {
    $('govRenameInput').value = st.civName || '';
  }
  if ($('govMottoInput') && document.activeElement !== $('govMottoInput')) {
    $('govMottoInput').value = st.motto || '';
  }

  // 五种宪制政体改革条
  const regBar = $('govRegimeBar');
  if (regBar) {
    regBar.textContent = '';
    const regimes = Array.isArray(st.regimeCatalog) ? st.regimeCatalog : [];
    for (const r of regimes) {
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'gov-regime-btn' + (st.regime === r.id ? ' active' : '');
      btn.innerHTML = `<b>${escapeHtml(r.label)}</b><span>${escapeHtml(r.hint)}</span>`;
      btn.addEventListener('click', () => changeGovRegime(r.id));
      regBar.appendChild(btn);
    }
  }

  // 年度综合加成条
  const b = st.annualBonus || {};
  const preview = $('govBonusPreview');
  if (preview) {
    const chip = (lbl, val, suffix = '/年', invert = false) => {
      const n = Number(val || 0);
      const cls = n === 0 ? '' : ((invert ? n < 0 : n > 0) ? 'pos' : 'neg');
      return `<span class="eco-chip ${cls}">${escapeHtml(lbl)} ${n >= 0 ? '+' : ''}${n.toFixed(1)}${suffix}</span>`;
    };
    preview.innerHTML =
      chip('粮', b.foodPerYear) +
      chip('产', b.prodPerYear) +
      chip('科', b.sciPerYear) +
      chip('军', b.milPerYear) +
      chip('文', b.culPerYear) +
      chip('CO₂', b.carbonPerYear, 'ppm/年', true) +
      chip('民怨', b.unrestPer5Yr, '/5年', true) +
      `<span class="eco-chip">平均民意 ${b.avgApproval ?? 60}/100</span>` +
      `<span class="eco-chip">生效国策 ${b.activeDecreeCount ?? 0}/8</span>`;
  }

  // 国家紧急红钮栏
  const emBar = $('govEmergencyBar');
  if (emBar) {
    emBar.textContent = '';
    const em = st.emergency || {};
    const bondLeft = Number(em.bondYearsLeft || 0);
    const mobLeft = Number(em.mobilizationYearsLeft || 0);
    const martial = Boolean(em.martialLawActive);

    const makeEmBtn = (label, active, disabled, action) => {
      const b = document.createElement('button');
      b.type = 'button';
      b.className = 'gov-emergency-btn' + (active ? ' active' : '');
      b.disabled = disabled;
      b.textContent = label;
      b.addEventListener('click', () => runGovEmergency(action));
      emBar.appendChild(b);
    };
    makeEmBtn(
      bondLeft > 0 ? `💸 主权国债偿还中（剩 ${bondLeft} 年）` : '💸 发行主权国债 (产+28 粮+24 军+18)',
      bondLeft > 0, bondLeft > 0, 'EMERGENCY_BOND'
    );
    makeEmBtn(
      mobLeft > 0 ? `🚨 全国总动员中（剩 ${mobLeft} 年）` : '🚨 全国总动员 (军+35 · 6年战时 Buff)',
      mobLeft > 0, mobLeft > 0, 'GENERAL_MOBILIZATION'
    );
    makeEmBtn(
      martial ? '🛑 解除全国戒严（当前军管维稳中）' : '🛑 宣布全国戒严 (冻结危机/罢工 · 信誉-6)',
      martial, false, 'MARTIAL_LAW'
    );
  }

  // 六大政策杠杆
  const grid = $('govLeversGrid');
  if (grid) {
    grid.textContent = '';
    const labels = st.leverLabels || {};
    const catalog = st.policyCatalog || {};
    const current = st.policies || {};
    for (const [key, opts] of Object.entries(catalog)) {
      const card = document.createElement('div');
      card.className = 'gov-lever-card';
      const title = document.createElement('div');
      title.className = 'gov-lever-title';
      title.textContent = labels[key] || key;
      card.appendChild(title);
      const optWrap = document.createElement('div');
      optWrap.className = 'gov-lever-opts';
      for (const opt of opts || []) {
        const btn = document.createElement('button');
        btn.type = 'button';
        btn.className = 'gov-opt-btn' + (current[key] === opt.value ? ' active' : '');
        btn.innerHTML = `<span class="gov-opt-label">${escapeHtml(opt.label)}</span>` +
          `<span class="gov-opt-hint">${escapeHtml(opt.effectHint)}</span>`;
        btn.addEventListener('click', () => updateGovPolicy(key, opt.value));
        optWrap.appendChild(btn);
      }
      card.appendChild(optWrap);
      grid.appendChild(card);
    }
  }

  // 生效国策列表
  const dList = $('govActiveDecreesList');
  if (dList) {
    dList.textContent = '';
    const decrees = Array.isArray(st.decrees) ? st.decrees : [];
    if (decrees.length === 0) {
      dList.innerHTML = '<div style="opacity:0.7;font-size:12px;padding:8px 0;">尚未颁布自定义国策，在上方写下你的第一道法令吧！</div>';
    } else {
      for (const d of decrees) {
        const card = document.createElement('div');
        card.className = 'gov-decree-card';
        const durTxt = d.durationYears > 0 ? `持续 ${d.durationYears} 年` : '永久生效';
        card.innerHTML =
          `<div class="gov-decree-main">` +
            `<div class="gov-decree-title">${escapeHtml(d.title)}<span class="gov-decree-meta">Y${d.enactedYear} 颁布 · ${durTxt}</span></div>` +
            `<div class="gov-decree-desc">${escapeHtml(d.summary || d.content)}</div>` +
          `</div>`;
        const repeal = document.createElement('button');
        repeal.type = 'button';
        repeal.className = 'btn-repeal';
        repeal.textContent = '废止';
        repeal.addEventListener('click', () => repealGovDecree(d.id, d.title));
        card.appendChild(repeal);
        dList.appendChild(card);
      }
    }
  }

  // 五大国内民意阶层
  const banner = $('govApprovalBanner');
  if (banner) {
    const avg = Number(st.avgApproval ?? 60);
    const tip = avg >= 72 ? '政通人和！享有全国凝聚力加成（年产粮+0.8 产+0.8 科+0.8，民怨-1/5年）'
      : (avg >= 45 ? '国内各阶层整体可控，留意单项支持度低于 25 的群体。' : '警告：民意危机！部分阶层可能罢工、外流或抗令。');
    banner.innerHTML = `综合民意支持度：<b>${avg}/100</b> · ${tip}`;
  }
  const fList = $('govFactionsList');
  if (fList) {
    fList.textContent = '';
    for (const f of st.factions || []) {
      const cls = f.approval >= 65 ? 'good' : (f.approval >= 30 ? 'mid' : 'bad');
      const card = document.createElement('div');
      card.className = 'gov-faction-card';
      card.innerHTML =
        `<div class="gov-faction-head">` +
          `<span class="gov-faction-name">${escapeHtml(f.label)} ${f.suppressed ? '<span class="eco-chip neg">弹压中</span>' : ''}</span>` +
          `<span><b>${f.approval}/100</b> · ${escapeHtml(f.mood)}</span>` +
        `</div>` +
        `<div class="gov-faction-bar-track"><div class="gov-faction-bar-fill ${cls}" style="width:${f.approval}%"></div></div>` +
        `<div class="gov-faction-reason">影响因素：${escapeHtml(f.reason)}</div>`;
      const ops = document.createElement('div');
      ops.className = 'gov-faction-ops';
      const appease = document.createElement('button');
      appease.type = 'button';
      appease.textContent = '安抚让步 (10点 → 支持+15)';
      appease.addEventListener('click', () => runGovFactionAction(f.id, 'APPEASE'));
      const crack = document.createElement('button');
      crack.type = 'button';
      crack.className = 'btn-crackdown';
      crack.textContent = '强硬整肃 (信誉-5 维稳12年)';
      crack.addEventListener('click', () => runGovFactionAction(f.id, 'CRACKDOWN'));
      ops.appendChild(appease);
      ops.appendChild(crack);
      card.appendChild(ops);
      fList.appendChild(card);
    }
  }

  // 附庸国与宗主国状态
  const vSec = $('govVassalSection');
  if (vSec) {
    vSec.textContent = '';
    if (st.suzerainCivId && Number(st.suzerainCivId) > 0) {
      const banner = document.createElement('div');
      banner.className = 'gov-vassal-banner';
      banner.innerHTML = `<span>⛓ 当前我国处于宗主国 <b>${escapeHtml(st.suzerainName || ('文明-' + st.suzerainCivId))}</b> 管辖之下（每年进贡）。</span>`;
      const indepBtn = document.createElement('button');
      indepBtn.type = 'button';
      indepBtn.className = 'btn-war-sm';
      indepBtn.textContent = '⚔ 宣布独立';
      indepBtn.addEventListener('click', runGovIndependence);
      banner.appendChild(indepBtn);
      vSec.appendChild(banner);
    }
    const vassals = Array.isArray(st.vassals) ? st.vassals : [];
    const header = document.createElement('div');
    header.className = 'exp-section-title';
    header.textContent = `下辖附庸国（${vassals.length}）· 可在地图点击己方非首都行省「👑 分封附庸」或通过「最后通牒」逼迫称臣`;
    vSec.appendChild(header);
    if (vassals.length === 0) {
      const empty = document.createElement('div');
      empty.style.cssText = 'opacity:0.7;font-size:12px;padding:4px 0 6px;';
      empty.textContent = '暂无附庸国。';
      vSec.appendChild(empty);
    } else {
      const list = document.createElement('div');
      list.className = 'gov-vassal-list';
      for (const v of vassals) {
        const card = document.createElement('div');
        card.className = 'gov-vassal-card';
        card.innerHTML =
          `<div class="gov-vassal-card-head"><span>⛓ ${escapeHtml(v.name)}</span><span>关系 ${v.relation >= 0 ? '+' : ''}${v.relation}</span></div>` +
          `<div style="opacity:0.86;">领土 ${v.territoryCount} · 人口 ${num(v.population)} · 岁贡 粮+${v.tributeFood}/产+${v.tributeProd}/军+${v.tributeMil}</div>`;
        const ops = document.createElement('div');
        ops.className = 'gov-vassal-card-ops';
        const annexBtn = document.createElement('button');
        annexBtn.type = 'button';
        annexBtn.className = 'btn-primary-gold';
        annexBtn.textContent = '和平吞并 (15点)';
        annexBtn.addEventListener('click', () => runGovVassalAction(v.civId, v.name, 'annex'));
        const libBtn = document.createElement('button');
        libBtn.type = 'button';
        libBtn.textContent = '释放独立 (信誉+8)';
        libBtn.addEventListener('click', () => runGovVassalAction(v.civId, v.name, 'liberate'));
        ops.appendChild(annexBtn);
        ops.appendChild(libBtn);
        card.appendChild(ops);
        list.appendChild(card);
      }
      vSec.appendChild(list);
    }
  }

  // 国际暗棋目标下拉
  const others = Array.isArray(st.otherCivs) ? st.otherCivs : [];
  ['govAidTarget', 'govSanctionTarget', 'govInstigateA', 'govInstigateB', 'govUltimatumTarget', 'govProxyBeneficiary', 'govProxyRival'].forEach((id) => {
    const sel = $(id);
    if (!sel) return;
    const prev = sel.value;
    sel.textContent = '';
    if (others.length === 0) {
      const op = document.createElement('option');
      op.value = '';
      op.textContent = '（暂无其他存活国家）';
      sel.appendChild(op);
      return;
    }
    others.forEach((c) => {
      const op = document.createElement('option');
      op.value = String(c.civId);
      op.textContent = `${c.name}（关系 ${c.relation >= 0 ? '+' : ''}${c.relation}${c.allied ? ' · 盟' : ''}）`;
      sel.appendChild(op);
    });
    if (prev && others.some((c) => String(c.civId) === prev)) sel.value = prev;
    else if ((id === 'govInstigateB' || id === 'govProxyRival') && others.length > 1) sel.value = String(others[1].civId);
  });
}

async function updateGovPolicy(key, value) {
  try {
    const res = await post('/api/governance/policy', { sessionId: sessionId || '', key, value });
    if (res && res.ok) {
      SoundFX.click();
      showNotice(res.message || '国策已调整', 2600);
      if (res.state) _govState = res.state;
      renderGovernanceModal();
      await refresh();
    } else {
      showError((res && res.message) || '调整失败');
    }
  } catch (err) {
    showError('调整国策失败：' + err.message);
  }
}

async function saveGovIdentity() {
  const name = $('govRenameInput')?.value?.trim() || '';
  const motto = $('govMottoInput')?.value?.trim() ?? '';
  try {
    const res = await post('/api/governance/rename', { sessionId: sessionId || '', name, motto });
    if (res && res.ok) {
      SoundFX.expand();
      showNotice(res.message || '已更新国号与格言', 2800);
      if (res.state) _govState = res.state;
      renderGovernanceModal();
      await refresh();
    } else {
      showError((res && res.message) || '更新失败');
    }
  } catch (err) {
    showError('更新国家身份失败：' + err.message);
  }
}

async function enactGovDecree() {
  const title = $('govDecreeTitle')?.value?.trim() || '';
  const content = $('govDecreeContent')?.value?.trim() || '';
  if (!title && !content) {
    showError('请输入你想颁布的国策标题或条文');
    return;
  }
  const btn = $('govEnactDecreeBtn');
  if (btn) btn.disabled = true;
  try {
    const res = await post('/api/governance/decree', { sessionId: sessionId || '', title, content });
    if (res && res.ok) {
      SoundFX.expand();
      showNotice(res.message || '国策已颁布！', 4000);
      if ($('govDecreeTitle')) $('govDecreeTitle').value = '';
      if ($('govDecreeContent')) $('govDecreeContent').value = '';
      if (res.state) _govState = res.state;
      renderGovernanceModal();
      await refresh();
    } else {
      showError((res && res.message) || '颁布国策失败');
    }
  } catch (err) {
    showError('颁布国策失败：' + err.message);
  } finally {
    if (btn) btn.disabled = false;
  }
}

async function repealGovDecree(decreeId, title) {
  const ok = await openConfirmModal('废止国策', `确定废止国策「${title}」吗？（过渡期民怨 +1）`, '确认废止', '取消');
  if (!ok) return;
  try {
    const res = await api(withSession(`/api/governance/decree/${encodeURIComponent(decreeId)}`), { method: 'DELETE' });
    if (res && res.ok) {
      SoundFX.click();
      showNotice(res.message || '已废止国策', 2800);
      if (res.state) _govState = res.state;
      renderGovernanceModal();
      await refresh();
    } else {
      showError((res && res.message) || '废止失败');
    }
  } catch (err) {
    showError('废止失败：' + err.message);
  }
}

async function runGovFactionAction(factionId, action) {
  try {
    const res = await post('/api/governance/faction', { sessionId: sessionId || '', factionId, action });
    if (res && res.ok) {
      if (action === 'APPEASE') SoundFX.expand(); else SoundFX.war();
      showNotice(res.message || '操作已完成', 3200);
      if (res.state) _govState = res.state;
      renderGovernanceModal();
      await refresh();
    } else {
      showError((res && res.message) || '操作失败');
    }
  } catch (err) {
    showError('阶层操作失败：' + err.message);
  }
}

async function runGovForeignOp(opType) {
  let targetCivId = 0;
  let secondCivId = null;
  if (opType === 'FOREIGN_AID') targetCivId = Number($('govAidTarget')?.value || 0);
  else if (opType === 'SANCTION') targetCivId = Number($('govSanctionTarget')?.value || 0);
  else if (opType === 'INSTIGATE') {
    targetCivId = Number($('govInstigateA')?.value || 0);
    secondCivId = Number($('govInstigateB')?.value || 0);
  } else if (opType === 'PROXY_ARMS') {
    targetCivId = Number($('govProxyBeneficiary')?.value || 0);
    secondCivId = Number($('govProxyRival')?.value || 0);
  }
  if (!targetCivId) {
    showError('请先选择有效的外国目标');
    return;
  }
  try {
    const res = await post('/api/governance/foreign-op', {
      sessionId: sessionId || '',
      opType,
      targetCivId,
      secondCivId,
    });
    if (res && res.ok) {
      if (opType === 'FOREIGN_AID') SoundFX.expand(); else SoundFX.war();
      showNotice(res.message || '国际行动完成', 3800);
      if (res.state) _govState = res.state;
      renderGovernanceModal();
      await refresh();
    } else {
      showError((res && res.message) || '操作失败');
    }
  } catch (err) {
    showError('国际操作失败：' + err.message);
  }
}

async function runGovEmergency(action) {
  try {
    const res = await post('/api/governance/emergency', { sessionId: sessionId || '', action });
    if (res && res.ok) {
      if (action === 'MARTIAL_LAW') SoundFX.war(); else SoundFX.expand();
      showNotice(res.message || '应急指令已执行', 4200);
      if (res.state) _govState = res.state;
      renderGovernanceModal();
      await refresh();
    } else {
      showError((res && res.message) || '执行应急指令失败');
    }
  } catch (err) {
    showError('执行应急指令失败：' + err.message);
  }
}

async function runGovUltimatum() {
  const targetCivId = Number($('govUltimatumTarget')?.value || 0);
  const demandType = $('govUltimatumType')?.value || 'DEMAND_REGION';
  if (!targetCivId) { showError('请先选择有效的外国目标'); return; }
  const ok = await openConfirmModal('发出最后通牒', '对方将依据综合军力对比与我国信誉决定屈服还是开战。确认发送？', '发出通牒', '取消');
  if (!ok) return;
  try {
    const res = await post('/api/governance/ultimatum', {
      sessionId: sessionId || '', targetCivId, demandType, regionId: null,
    });
    if (res && res.ok) {
      if (res.accepted) SoundFX.expand(); else SoundFX.war();
      showNotice(res.message || '最后通牒已答复', 4800);
      if (res.state) _govState = res.state;
      renderGovernanceModal();
      await refresh();
    } else {
      showError((res && res.message) || '最后通牒失败');
    }
  } catch (err) {
    showError('最后通牒失败：' + err.message);
  }
}

async function runGovVassalAction(vassalCivId, name, action) {
  const label = action === 'annex' ? `和平吞并附庸「${name}」` : `释放附庸「${name}」独立`;
  const ok = await openConfirmModal(label, `确定执行「${label}」吗？`, '确认执行', '取消');
  if (!ok) return;
  try {
    const res = await post(withSession(`/api/governance/vassal/${vassalCivId}/${action}`), {});
    if (res && res.ok) {
      SoundFX.expand();
      showNotice(res.message || '操作已完成', 4000);
      if (res.state) _govState = res.state;
      renderGovernanceModal();
      await refresh();
    } else {
      showError((res && res.message) || '操作失败');
    }
  } catch (err) {
    showError('附庸操作失败：' + err.message);
  }
}

async function runGovIndependence() {
  const ok = await openConfirmModal('宣布独立', '确定脱离宗主国独立吗？（双边关系 -35，威望 +15）', '宣布独立', '取消');
  if (!ok) return;
  try {
    const res = await post(withSession('/api/governance/independence'), {});
    if (res && res.ok) {
      SoundFX.war();
      showNotice(res.message || '已宣布独立！', 4000);
      if (res.state) _govState = res.state;
      renderGovernanceModal();
      await refresh();
    } else {
      showError((res && res.message) || '独立宣言失败');
    }
  } catch (err) {
    showError('独立宣言失败：' + err.message);
  }
}

async function changeGovRegime(regime) {
  try {
    const res = await post('/api/governance/regime', { sessionId: sessionId || '', regime });
    if (res && res.ok) {
      SoundFX.expand();
      showNotice(res.message || '修宪改制完成！', 4000);
      if (res.state) _govState = res.state;
      renderGovernanceModal();
      await refresh();
    } else {
      showError((res && res.message) || '修宪改制失败');
    }
  } catch (err) {
    showError('修宪改制失败：' + err.message);
  }
}

async function loadBlocIntelState() {
  try {
    const data = await api(withSession('/api/bloc-intel'), { cache: 'no-store' });
    _blocState = data;
    renderBlocIntelPanes();
  } catch (err) {
    showError('读取国际集团与情报台失败：' + err.message);
  }
}

function renderBlocIntelPanes() {
  const st = _blocState;
  if (!st || !st.ok) return;

  // 国际集团面板
  const sec = $('govBlocSection');
  if (sec) {
    sec.textContent = '';
    if (!st.playerBlocId) {
      const form = document.createElement('div');
      form.className = 'gov-bloc-create';
      form.innerHTML =
        `<input id="blocCreateName" type="text" maxlength="20" placeholder="创立集团名称，如：星辰防务公约">` +
        `<select id="blocCreateType">` +
          `<option value="DEFENSE_PACT">防务公约（军+1.2 · 联合军演）</option>` +
          `<option value="TRADE_UNION">经贸同盟（产+1.4 粮+1.0 科+0.6）</option>` +
          `<option value="TECH_ALLIANCE">科研联盟（科+1.8 文+0.8）</option>` +
          `<option value="AXIS_HEGEMONY">霸权轴心（盟主按成员数获军+产）</option>` +
        `</select>` +
        `<button id="blocCreateBtn" class="btn-primary-gold" type="button">创立国际集团</button>`;
      sec.appendChild(form);
      form.querySelector('#blocCreateBtn')?.addEventListener('click', runCreateBloc);
    }

    const blocs = Array.isArray(st.blocs) ? st.blocs : [];
    const title = document.createElement('div');
    title.className = 'exp-section-title';
    title.textContent = `当前世界国际集团（${blocs.length}）`;
    sec.appendChild(title);
    if (blocs.length === 0) {
      const empty = document.createElement('div');
      empty.style.cssText = 'opacity:0.7;font-size:12px;padding:4px 0;';
      empty.textContent = '尚未诞生国际集团，率先创立属于你的多边联盟吧！';
      sec.appendChild(empty);
    } else {
      const list = document.createElement('div');
      list.className = 'gov-bloc-list';
      for (const b of blocs) {
        const card = document.createElement('div');
        card.className = 'gov-bloc-card' + (b.isPlayerMember ? ' is-mine' : '');
        const memHtml = (b.members || []).map((m) =>
          `<span class="bloc-badge">${escapeHtml(m.name)}${m.civId === b.leaderCivId ? '★' : ''}</span>`
        ).join('');
        card.innerHTML =
          `<div class="gov-bloc-head"><span>🌐 ${escapeHtml(b.name)}（${escapeHtml(b.typeLabel)}）</span><span>${b.memberCount} 国</span></div>` +
          `<div style="opacity:0.8;font-size:11px;">${escapeHtml(b.bonusHint)}</div>` +
          `<div class="gov-bloc-members">${memHtml}</div>`;
        if (b.isPlayerMember) {
          const ops = document.createElement('div');
          ops.className = 'gov-vassal-card-ops';
          if (b.isPlayerLeader) {
            const invSel = document.createElement('select');
            invSel.style.cssText = 'flex:1.2;font-size:11px;padding:3px 6px;border-radius:5px;background:#0a1828;color:#eaf3fb;border:1px solid #35587a;';
            for (const c of st.otherCivs || []) {
              const op = document.createElement('option');
              op.value = String(c.civId);
              op.textContent = `${c.name}(${c.relation >= 0 ? '+' : ''}${c.relation})`;
              invSel.appendChild(op);
            }
            const invBtn = document.createElement('button');
            invBtn.type = 'button';
            invBtn.className = 'btn-primary-gold';
            invBtn.textContent = '邀约';
            invBtn.addEventListener('click', () => runInviteBloc(Number(invSel.value || 0)));

            const exBtn = document.createElement('button');
            exBtn.type = 'button';
            exBtn.className = 'btn-war-sm';
            exBtn.disabled = Number(b.exerciseCooldownLeft || 0) > 0;
            exBtn.textContent = b.exerciseCooldownLeft > 0 ? `军演冷却(${b.exerciseCooldownLeft}y)` : '联合军演';
            exBtn.addEventListener('click', runJointExercise);
            ops.appendChild(invSel);
            ops.appendChild(invBtn);
            ops.appendChild(exBtn);
          }
          const lvBtn = document.createElement('button');
          lvBtn.type = 'button';
          lvBtn.textContent = b.isPlayerLeader && b.memberCount <= 1 ? '解散' : '退盟';
          lvBtn.addEventListener('click', runLeaveBloc);
          ops.appendChild(lvBtn);
          card.appendChild(ops);
        }
        list.appendChild(card);
      }
      sec.appendChild(list);
    }
  }

  // 情报暗战目标下拉
  const others = Array.isArray(st.otherCivs) ? st.otherCivs : [];
  ['govIntelStealTarget', 'govIntelRebelTarget', 'govIntelSabotageTarget'].forEach((id) => {
    const sel = $(id);
    if (!sel) return;
    const prev = sel.value;
    sel.textContent = '';
    if (others.length === 0) {
      const op = document.createElement('option');
      op.value = '';
      op.textContent = '（暂无存活他国）';
      sel.appendChild(op);
      return;
    }
    others.forEach((c) => {
      const op = document.createElement('option');
      op.value = String(c.civId);
      op.textContent = `${c.name}（${c.territoryCount}省 · 关系${c.relation >= 0 ? '+' : ''}${c.relation}）`;
      sel.appendChild(op);
    });
    if (prev && others.some((c) => String(c.civId) === prev)) sel.value = prev;
  });

  // 导演沙盒面板填充
  if ($('sbClimateStatus')) {
    $('sbClimateStatus').textContent = `当前均温 ${Number(st.globalTemp || 15).toFixed(1)}°C · CO₂ ${Math.round(Number(st.carbonLevel || 280))} ppm`;
  }
  const spawnReg = $('sbSpawnRegion');
  if (spawnReg) {
    spawnReg.textContent = '';
    const unowned = Array.isArray(st.unownedRegions) ? st.unownedRegions : [];
    if (unowned.length === 0) {
      const op = document.createElement('option');
      op.value = '';
      op.textContent = '（暂无无主行省）';
      spawnReg.appendChild(op);
    } else {
      unowned.forEach((r) => {
        const op = document.createElement('option');
        op.value = String(r.id);
        op.textContent = `${r.name}（${r.terrainLabel}）`;
        spawnReg.appendChild(op);
      });
    }
  }
  const grantSel = $('sbGrantTarget');
  if (grantSel) {
    grantSel.textContent = '';
    const selfOp = document.createElement('option');
    selfOp.value = String(st.playerCivId || 0);
    selfOp.textContent = '我国（当前执政）';
    grantSel.appendChild(selfOp);
    others.forEach((c) => {
      const op = document.createElement('option');
      op.value = String(c.civId);
      op.textContent = c.name;
      grantSel.appendChild(op);
    });
  }
  const trReg = $('sbTransferRegion');
  if (trReg) {
    const prev = trReg.value;
    trReg.textContent = '';
    (st.allRegions || []).forEach((r) => {
      const op = document.createElement('option');
      op.value = String(r.id);
      op.textContent = `${r.name}（现属：${r.ownerName}）`;
      trReg.appendChild(op);
    });
    if (prev) trReg.value = prev;
  }
  const trOwn = $('sbTransferOwner');
  if (trOwn) {
    trOwn.textContent = '';
    const unOp = document.createElement('option');
    unOp.value = '0';
    unOp.textContent = '无主地';
    trOwn.appendChild(unOp);
    const selfOp = document.createElement('option');
    selfOp.value = String(st.playerCivId || 0);
    selfOp.textContent = '我国（当前执政）';
    trOwn.appendChild(selfOp);
    others.forEach((c) => {
      const op = document.createElement('option');
      op.value = String(c.civId);
      op.textContent = c.name;
      trOwn.appendChild(op);
    });
  }
}

async function runBlocAction(url, body, isWar = false) {
  try {
    const res = await post(url, body);
    if (res && res.ok) {
      if (isWar) SoundFX.war(); else SoundFX.expand();
      showNotice(res.message || '操作已完成', 4200);
      if (res.state) { _blocState = res.state; renderBlocIntelPanes(); }
      await refresh();
    } else {
      showError((res && res.message) || '操作失败');
    }
  } catch (err) {
    showError('操作失败：' + err.message);
  }
}

function runCreateBloc() {
  const name = $('blocCreateName')?.value?.trim() || '';
  const type = $('blocCreateType')?.value || 'DEFENSE_PACT';
  return runBlocAction('/api/bloc-intel/bloc/create', { sessionId: sessionId || '', name, type });
}
function runInviteBloc(targetCivId) {
  if (!targetCivId) { showError('请先选择受邀国'); return; }
  return runBlocAction('/api/bloc-intel/bloc/invite', { sessionId: sessionId || '', targetCivId });
}
function runJointExercise() {
  return runBlocAction('/api/bloc-intel/bloc/exercise', { sessionId: sessionId || '' }, true);
}
function runLeaveBloc() {
  return runBlocAction('/api/bloc-intel/bloc/leave', { sessionId: sessionId || '' });
}
function runGovCovertOp(opType) {
  let targetCivId = 0;
  if (opType === 'STEAL_TECH') targetCivId = Number($('govIntelStealTarget')?.value || 0);
  else if (opType === 'FOMENT_REBELLION') targetCivId = Number($('govIntelRebelTarget')?.value || 0);
  else if (opType === 'CYBER_SABOTAGE') targetCivId = Number($('govIntelSabotageTarget')?.value || 0);
  if (opType !== 'PROPAGANDA_CAMPAIGN' && !targetCivId) {
    showError('请先选择有效的外国情报目标');
    return;
  }
  return runBlocAction('/api/bloc-intel/covert', { sessionId: sessionId || '', opType, targetCivId }, opType !== 'PROPAGANDA_CAMPAIGN');
}
function runSandboxSpawn() {
  const name = $('sbSpawnName')?.value?.trim() || '';
  const ridRaw = $('sbSpawnRegion')?.value || '';
  const pts = Number($('sbSpawnPoints')?.value || 40);
  return runBlocAction('/api/bloc-intel/sandbox/spawn-nation', {
    sessionId: sessionId || '', name, regionId: ridRaw ? Number(ridRaw) : null, techLevel: null, startingPoints: pts,
  });
}
function runSandboxEvent() {
  const category = $('sbEventCategory')?.value || 'GOLDEN_OPPORTUNITY';
  return runBlocAction('/api/bloc-intel/sandbox/trigger-event', { sessionId: sessionId || '', category }).then(() => {
    checkPendingInteractiveEvent();
  });
}
function runSandboxClimate() {
  const carbonDelta = Number($('sbCarbonDelta')?.value || 0);
  const tempDelta = Number($('sbTempDelta')?.value || 0);
  return runBlocAction('/api/bloc-intel/sandbox/climate', { sessionId: sessionId || '', carbonDelta, tempDelta });
}
function runSandboxGrant() {
  const targetCivId = Number($('sbGrantTarget')?.value || 0);
  return runBlocAction('/api/bloc-intel/sandbox/grant', { sessionId: sessionId || '', targetCivId, amount: 50 });
}
function runSandboxTransfer() {
  const regionId = Number($('sbTransferRegion')?.value || 0);
  const newOwnerCivId = Number($('sbTransferOwner')?.value || 0);
  return runBlocAction('/api/bloc-intel/sandbox/transfer-region', { sessionId: sessionId || '', regionId, newOwnerCivId });
}

async function loadMacroState() {
  try {
    const data = await api(withSession('/api/macro'), { cache: 'no-store' });
    _macroState = data;
    renderMacroPane();
  } catch (err) {
    showError('读取央行与目标面板失败：' + err.message);
  }
}

async function loadCyberState() {
  try {
    const data = await api(withSession('/api/cyber-finance'), { cache: 'no-store' });
    _cyberState = data;
    renderCyberSection();
  } catch (err) {
    showError('读取数字金融与网电状态失败：' + err.message);
  }
}

async function runCyberAction(url, body) {
  try {
    const res = await post(url, body);
    if (res && res.state) {
      _cyberState = res.state;
      renderCyberSection();
    }
    if (res && res.ok) {
      SoundFX.expand();
      showNotice(res.message || '操作已完成', 4800);
      await refresh();
    } else {
      showError((res && res.message) || '操作失败');
    }
  } catch (err) {
    showError('数字金融/网电操作失败：' + err.message);
  }
}

function renderCyberSection() {
  const st = _cyberState;
  if (!st || !st.ok) return;
  if ($('cyberCbdcStatus')) $('cyberCbdcStatus').textContent = st.cbdcEnabled ? '运行中 (+4金/年)' : '未启用';
  if ($('cyberComputeLabel')) $('cyberComputeLabel').textContent = st.computeLabel || 'T0';
  if ($('cyberDefenseVal')) $('cyberDefenseVal').textContent = String(st.cyberDefense ?? 32);
  if ($('cyberCbdcBtn')) {
    $('cyberCbdcBtn').textContent = st.cbdcEnabled ? '⏸ 暂停数字法币 CBDC' : '💳 启用数字法币 CBDC';
  }
  if ($('cyberUpgradeBtn')) {
    if ((st.computeTier || 0) >= 3) {
      $('cyberUpgradeBtn').textContent = '✓ 智算网已满级 (T3)';
      $('cyberUpgradeBtn').disabled = true;
    } else {
      $('cyberUpgradeBtn').textContent = `🖥 升级智算中心 (-${st.nextComputeCost}金)`;
      $('cyberUpgradeBtn').disabled = false;
    }
  }
  if ($('cyberSwapSummary')) {
    const names = Array.isArray(st.swapPartnerNames) ? st.swapPartnerNames : [];
    $('cyberSwapSummary').textContent = names.length > 0
      ? `本币互换伙伴（${names.length}/4）：${names.join('、')}`
      : '当前无本币互换通道（上限 4 国）。';
  }
  const fBox = $('cyberFreezesList');
  if (fBox) {
    fBox.textContent = '';
    for (const f of st.activeFreezes || []) {
      const row = document.createElement('div');
      row.className = 'summit-conflict-row';
      row.innerHTML = `<span>🏦 SWIFT冻结：<b>${escapeHtml(f.targetName)}</b>（余 ${f.yearsLeft}y）</span>`;
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.textContent = '解冻';
      btn.addEventListener('click', () => runCyberAction('/api/cyber-finance/lift-freeze', {
        sessionId: sessionId || '', targetCivId: f.targetCivId,
      }));
      row.appendChild(btn);
      fBox.appendChild(row);
    }
  }
  const sel = $('cyberTargetSelect');
  if (sel) {
    const prev = sel.value;
    sel.textContent = '';
    for (const c of st.otherCivs || []) {
      const op = document.createElement('option');
      op.value = String(c.civId);
      op.textContent = `${c.name}（关系${c.relation >= 0 ? '+' : ''}${c.relation}）`;
      sel.appendChild(op);
    }
    if (prev && Array.from(sel.options).some((o) => o.value === prev)) sel.value = prev;
  }
  const opCd = st.opCooldownLeft || 0;
  const swCd = st.swapCooldownLeft || 0;
  if ($('cyberSwapBtn')) $('cyberSwapBtn').disabled = swCd > 0 || (st.otherCivs || []).length === 0;
  if ($('cyberSwiftBtn')) $('cyberSwiftBtn').disabled = opCd > 0 || (st.otherCivs || []).length === 0;
  if ($('cyberEspionageBtn')) $('cyberEspionageBtn').disabled = opCd > 0 || (st.otherCivs || []).length === 0;
  if ($('cyberGridBtn')) $('cyberGridBtn').disabled = opCd > 0 || (st.otherCivs || []).length === 0;
  if ($('cyberOpCooldownHint')) {
    $('cyberOpCooldownHint').textContent = `互换冷却：${swCd}y · 网电/SWIFT行动冷却：${opCd}y`;
  }
  const logBox = $('cyberOpsLogList');
  if (logBox) {
    logBox.textContent = '';
    for (const h of st.logs || []) {
      const div = document.createElement('div');
      div.className = 'summit-hist-item ok';
      div.innerHTML = `<b>Y${h.year} [${escapeHtml(h.category)}]</b><div>${escapeHtml(h.summary)}</div>`;
      logBox.appendChild(div);
    }
  }
}

async function runMacroAction(url, body, method = 'POST') {
  try {
    const res = method === 'DELETE'
      ? await api(url, { method: 'DELETE' })
      : await post(url, body);
    if (res && res.ok) {
      SoundFX.expand();
      showNotice(res.message || '操作已完成', 3800);
      if (res.state) { _macroState = res.state; renderMacroPane(); }
      await refresh();
    } else {
      showError((res && res.message) || '操作失败');
    }
  } catch (err) {
    showError('宏观操作失败：' + err.message);
  }
}

function renderMacroPane() {
  const st = _macroState;
  if (!st || !st.ok) return;
  const kpi = $('macroKpiGrid');
  if (kpi) {
    const infCls = st.inflation >= 12 ? 'warn' : (st.inflation <= 4 ? 'good' : '');
    const ratCls = st.creditScore >= 76 ? 'good' : (st.creditScore < 40 ? 'warn' : '');
    kpi.innerHTML =
      `<div class="macro-kpi-card"><span>国库储备</span><b>${Math.round(st.treasury)}</b></div>` +
      `<div class="macro-kpi-card"><span>主权基金(6%)</span><b>${Math.round(st.swfBalance)}</b></div>` +
      `<div class="macro-kpi-card"><span>基准利率</span><b>${Number(st.interestRate).toFixed(1)}%</b></div>` +
      `<div class="macro-kpi-card"><span>通胀率</span><b class="${infCls}">${Number(st.inflation).toFixed(1)}%</b></div>` +
      `<div class="macro-kpi-card"><span>汇率指数</span><b>${Number(st.exchangeRate).toFixed(1)}</b></div>` +
      `<div class="macro-kpi-card"><span>信用评级</span><b class="${ratCls}">${escapeHtml(st.creditRating)} (${st.creditScore})</b></div>` +
      `<div class="macro-kpi-card"><span>GDP 指数</span><b>${Math.round(st.gdpIndex)}</b></div>`;
  }
  if ($('macroRateInput') && document.activeElement !== $('macroRateInput')) {
    $('macroRateInput').value = String(st.interestRate);
  }
  document.querySelectorAll('[data-mpol]').forEach((b) => {
    b.classList.toggle('active', b.dataset.mpol === st.monetaryPolicy);
  });
  const loanSel = $('macroLoanTarget');
  if (loanSel) {
    const prev = loanSel.value;
    loanSel.textContent = '';
    for (const c of st.otherCivs || []) {
      const op = document.createElement('option');
      op.value = String(c.civId);
      op.textContent = `${c.name}（关系${c.relation >= 0 ? '+' : ''}${c.relation}）`;
      loanSel.appendChild(op);
    }
    if (prev) loanSel.value = prev;
  }
  const lList = $('macroLoansList');
  if (lList) {
    const ls = Array.isArray(st.loans) ? st.loans : [];
    lList.textContent = ls.length === 0 ? '暂无进行中的主权贷款。'
      : ls.map((l) => `放贷→${l.borrowerName}：本金${Math.round(l.principal)}，剩${l.yearsLeft}年`).join(' | ');
  }
  const gList = $('macroGoalsList');
  if (gList) {
    gList.textContent = '';
    const goals = Array.isArray(st.customGoals) ? st.customGoals : [];
    if (goals.length === 0) {
      gList.innerHTML = '<div style="opacity:0.7;font-size:12px;">尚未设立自定义战略目标。</div>';
    } else {
      for (const g of goals) {
        const card = document.createElement('div');
        card.className = 'gov-bloc-card' + (g.completed ? ' is-mine' : '');
        card.innerHTML = `<div class="gov-bloc-head"><span>${g.completed ? '✅ ' : '🎯 '}${escapeHtml(g.title)}</span><span>${escapeHtml(g.metric)} ≥ ${g.targetValue}</span></div>`;
        const del = document.createElement('button');
        del.type = 'button';
        del.style.cssText = 'align-self:flex-end;font-size:11px;padding:2px 8px;border-radius:4px;';
        del.textContent = '删除';
        del.addEventListener('click', () => runMacroAction(withSession(`/api/macro/goal/${encodeURIComponent(g.id)}`), null, 'DELETE'));
        card.appendChild(del);
        gList.appendChild(card);
      }
    }
  }
  const mGrid = $('macroMilestonesGrid');
  if (mGrid) {
    mGrid.textContent = '';
    for (const m of st.milestones || []) {
      const card = document.createElement('div');
      card.className = 'milestone-card' + (m.unlocked ? ' unlocked' : '');
      card.innerHTML = `<b>${m.unlocked ? '🏆 ' : '🔒 '}${escapeHtml(m.title)}</b><div>${escapeHtml(m.condition)}</div><div style="opacity:0.78;margin-top:2px;">奖：${escapeHtml(m.reward)}</div>`;
      mGrid.appendChild(card);
    }
  }
}

async function loadMarketState() {
  try {
    const data = await api(withSession('/api/market'), { cache: 'no-store' });
    _marketState = data;
    renderMarketPane();
  } catch (err) {
    showError('读取大宗商品市场失败：' + err.message);
  }
}

async function runMarketAction(url, body, isWar = false) {
  try {
    const res = await post(url, body);
    if (res && res.ok) {
      if (isWar) SoundFX.war(); else SoundFX.expand();
      showNotice(res.message || '交易已完成', 3800);
      if (res.state) { _marketState = res.state; renderMarketPane(); }
      await refresh();
    } else {
      showError((res && res.message) || '操作失败');
    }
  } catch (err) {
    showError('市场操作失败：' + err.message);
  }
}

function renderMarketPane() {
  const st = _marketState;
  if (!st || !st.ok) return;
  if ($('marketTreasuryVal')) $('marketTreasuryVal').textContent = Math.round(st.treasury || 0);

  const grid = $('marketCommoditiesGrid');
  if (grid) {
    grid.textContent = '';
    for (const c of st.commodities || []) {
      const pct = Number(c.changePct || 0);
      const cls = pct > 0 ? 'market-price-up' : (pct < 0 ? 'market-price-down' : '');
      const card = document.createElement('div');
      card.className = 'market-card';
      card.innerHTML =
        `<div class="market-card-head"><span>${escapeHtml(c.label)}</span><span class="${cls}">${Number(c.price).toFixed(1)} (${pct >= 0 ? '+' : ''}${pct.toFixed(0)}%)</span></div>` +
        `<div>库存 <b>${c.playerStock}</b> · 年产 ${c.playerOutput}/${c.globalOutput}${c.cartelActive ? ` · <span class="vassal-badge">限产${c.cartelYearsLeft}y</span>` : ''}</div>` +
        `<div style="opacity:0.75;font-size:10.5px;">${escapeHtml(c.consumeHint)}</div>`;
      const ops = document.createElement('div');
      ops.className = 'market-ops';
      const mkBtn = (txt, fn) => {
        const b = document.createElement('button');
        b.type = 'button';
        b.textContent = txt;
        b.addEventListener('click', fn);
        ops.appendChild(b);
      };
      mkBtn('买入 1', () => runMarketAction('/api/market/trade', { sessionId: sessionId || '', commodity: c.id, side: 'BUY', quantity: 1 }));
      mkBtn('卖出 1', () => runMarketAction('/api/market/trade', { sessionId: sessionId || '', commodity: c.id, side: 'SELL', quantity: 1 }));
      mkBtn('转化国力', () => runMarketAction('/api/market/consume', { sessionId: sessionId || '', commodity: c.id, units: 1 }));
      mkBtn('限产拉价', () => runMarketAction('/api/market/cartel', { sessionId: sessionId || '', commodity: c.id }, true));
      card.appendChild(ops);
      grid.appendChild(card);
    }
  }

  const others = Array.isArray(st.otherCivs) ? st.otherCivs : [];
  ['marketEmbargoTarget', 'treatyTarget'].forEach((id) => {
    const sel = $(id);
    if (!sel) return;
    const prev = sel.value;
    sel.textContent = '';
    for (const c of others) {
      const op = document.createElement('option');
      op.value = String(c.civId);
      op.textContent = `${c.name}（关系${c.relation >= 0 ? '+' : ''}${c.relation} · ${c.personality}）`;
      sel.appendChild(op);
    }
    if (prev && others.some((c) => String(c.civId) === prev)) sel.value = prev;
  });
  const eList = $('marketEmbargoesList');
  if (eList) {
    const ems = Array.isArray(st.embargoes) ? st.embargoes : [];
    eList.textContent = ems.length === 0 ? '当前暂无生效的资源禁运。'
      : '生效禁运：' + ems.map((e) => `${e.issuerName}↛${e.targetName}(${e.commodityLabel},剩${e.yearsLeft}y)`).join(' | ');
  }
  syncTreatyRegions();
}

function syncTreatyRegions() {
  const sel = $('treatyDemandRegion');
  if (!sel || !_marketState) return;
  const tid = Number($('treatyTarget')?.value || 0);
  const target = (_marketState.otherCivs || []).find((c) => Number(c.civId) === tid);
  const prev = sel.value;
  sel.textContent = '';
  const none = document.createElement('option');
  none.value = '';
  none.textContent = '（不索要领土）';
  sel.appendChild(none);
  for (const r of (target && target.cededableRegions) || []) {
    const op = document.createElement('option');
    op.value = String(r.id);
    op.textContent = `${r.name} (防+${r.defenseBonus}%)`;
    sel.appendChild(op);
  }
  if (prev) sel.value = prev;
}

function currentTreatyDraft() {
  const rid = $('treatyDemandRegion')?.value || '';
  return {
    sessionId: sessionId || '',
    targetCivId: Number($('treatyTarget')?.value || 0),
    offerGold: Number($('treatyOfferGold')?.value || 0),
    offerFood: Number($('treatyOfferFood')?.value || 0),
    offerProd: Number($('treatyOfferProd')?.value || 0),
    offerTechShare: Boolean($('treatyOfferTech')?.checked),
    demandGold: Number($('treatyDemandGold')?.value || 0),
    demandRegionId: rid ? Number(rid) : null,
    includeNonAggression: Boolean($('treatyNonAgg')?.checked),
    includeDefensePact: Boolean($('treatyDefPact')?.checked),
  };
}

async function evaluateTreatyDraft() {
  const banner = $('treatyEvalBanner');
  if (!banner) return;
  const draft = currentTreatyDraft();
  if (!draft.targetCivId) { banner.className = 'treaty-eval-banner'; banner.textContent = '暂无可缔约的存活他国。'; return; }
  try {
    const ev = await post('/api/market/treaty/evaluate', draft);
    banner.className = 'treaty-eval-banner ' + (ev && ev.acceptable ? 'ok' : 'no');
    const detail = ev && Array.isArray(ev.breakdown) && ev.breakdown.length > 0 ? ' ｜ ' + ev.breakdown.join(' · ') : '';
    banner.textContent = (ev && ev.verdict ? ev.verdict : '无法评估') + detail;
  } catch (err) {
    banner.textContent = '评估失败：' + err.message;
  }
}

async function signTreatyDraft() {
  const draft = currentTreatyDraft();
  if (!draft.targetCivId) { showError('请先选择缔约对象'); return; }
  try {
    const res = await post('/api/market/treaty/sign', draft);
    if (res && res.ok) {
      SoundFX.expand();
      showNotice(res.message || '条约签署成功！', 4800);
      if (res.state) { _marketState = res.state; renderMarketPane(); }
      await refresh();
      evaluateTreatyDraft();
    } else {
      showError((res && res.message) || '条约被拒签');
      evaluateTreatyDraft();
    }
  } catch (err) {
    showError('签约失败：' + err.message);
  }
}

async function loadSummitState() {
  try {
    const data = await api(withSession('/api/summit'), { cache: 'no-store' });
    _summitState = data;
    renderSummitPane();
  } catch (err) {
    showError('读取峰会与斡旋状态失败：' + err.message);
  }
}

async function loadCouncilState() {
  try {
    const data = await api(withSession('/api/security-council'), { cache: 'no-store' });
    _councilState = data;
    renderCouncilSection();
  } catch (err) {
    showError('读取行星安理会状态失败：' + err.message);
  }
}

async function runCouncilAction(url, body) {
  try {
    const res = await post(url, body);
    if (res && res.state) {
      _councilState = res.state;
      renderCouncilSection();
    }
    if (res && res.ok) {
      SoundFX.expand();
      showNotice(res.message || '安理会决议已通过', 5000);
      await refresh();
    } else {
      showError((res && res.message) || '决议未通过');
    }
  } catch (err) {
    showError('安理会操作失败：' + err.message);
  }
}

function renderCouncilSection() {
  const st = _councilState;
  if (!st || !st.ok) return;
  if ($('councilVetoBadge')) {
    $('councilVetoBadge').textContent = st.playerHasVeto ? '常任理事国 · 享否决权' : '非常任观察员';
  }
  if ($('councilP5Line')) {
    const p5 = (st.permanentMembers || []).map((m) => `${m.name}(${m.powerScore})`).join(' · ');
    $('councilP5Line').textContent = p5 ? `常任理事国（五常）：${p5}` : '暂无常任理事国';
  }
  if ($('councilChartersLine')) {
    const ch = (st.activeCharters || []).map((c) => `${c.title}(余${c.yearsLeft}y)`).join(' · ');
    $('councilChartersLine').textContent = ch ? `生效全球宪章：${ch}` : '当前无生效全球宪章。';
  }
  const sancBox = $('councilSanctionsList');
  if (sancBox) {
    sancBox.textContent = '';
    for (const s of st.activeSanctions || []) {
      const row = document.createElement('div');
      row.className = 'summit-conflict-row';
      row.innerHTML = `<span>🚫 制裁中：<b>${escapeHtml(s.targetName)}</b>（余 ${s.yearsLeft}y）</span>`;
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.textContent = '解除制裁';
      btn.addEventListener('click', () => runCouncilAction('/api/security-council/lift-sanction', {
        sessionId: sessionId || '', targetCivId: s.targetCivId,
      }));
      row.appendChild(btn);
      sancBox.appendChild(row);
    }
  }
  const sel = $('councilTargetSelect');
  if (sel) {
    const prev = sel.value;
    sel.textContent = '';
    for (const c of st.otherCivs || []) {
      const op = document.createElement('option');
      op.value = String(c.civId);
      op.textContent = `${c.name}（关系${c.relation >= 0 ? '+' : ''}${c.relation}）`;
      sel.appendChild(op);
    }
    if (prev && Array.from(sel.options).some((o) => o.value === prev)) sel.value = prev;
  }
  const cd = st.cooldownYearsLeft || 0;
  document.querySelectorAll('[data-council-res]').forEach((b) => { b.disabled = cd > 0; });
  if ($('councilCooldownHint')) {
    $('councilCooldownHint').textContent = cd > 0
      ? `安理会提案冷却中：还需 ${cd} 年（可先外交拉票）`
      : '可立即提交安理会决议并展开全球点名表决。';
  }
  const hBox = $('councilHistoryList');
  if (hBox) {
    hBox.textContent = '';
    for (const h of st.history || []) {
      const div = document.createElement('div');
      div.className = `summit-hist-item ${h.passed ? 'ok' : ''}`;
      div.innerHTML = `<b>Y${h.year} [${h.passed ? '通过' : (h.vetoedBy ? '否决' : '驳回')}] ${escapeHtml(h.title)}</b><div>${escapeHtml(h.summary)}</div>`;
      hBox.appendChild(div);
    }
  }
}

async function runSummitAction(url, body) {
  try {
    const res = await post(url, body);
    if (res && res.state) {
      _summitState = res.state;
      renderSummitPane();
    }
    if (res && res.ok) {
      SoundFX.expand();
      showNotice(res.message || '外交行动已完成', 4800);
      await refresh();
    } else {
      showError((res && res.message) || '外交行动未能达成');
    }
  } catch (err) {
    showError('峰会/斡旋操作失败：' + err.message);
  }
}

function renderSummitPane() {
  const st = _summitState;
  if (!st || !st.ok) return;

  const conflictBox = $('summitConflictsList');
  if (conflictBox) {
    conflictBox.textContent = '';
    const conflicts = Array.isArray(st.activeConflicts) ? st.activeConflicts : [];
    if (conflicts.length === 0) {
      conflictBox.innerHTML = '<div class="exp-hint">当前世界各他国之间暂无显著热战或敌对冲突。</div>';
    } else {
      for (const c of conflicts) {
        const row = document.createElement('div');
        row.className = 'summit-conflict-row';
        const info = document.createElement('div');
        info.innerHTML = `<b>${escapeHtml(c.civAName)}</b> vs <b>${escapeHtml(c.civBName)}</b> ` +
          `<span class="vassal-badge">${escapeHtml(c.severityLabel)}</span> ` +
          `<span style="opacity:0.78;font-size:11px;">关系 ${c.mutualRelation}</span>`;
        const ops = document.createElement('div');
        ops.className = 'summit-conflict-ops';
        const peaceBtn = document.createElement('button');
        peaceBtn.type = 'button';
        peaceBtn.textContent = '🕊 和平斡旋停火';
        peaceBtn.addEventListener('click', () => runSummitAction('/api/summit/mediate', {
          sessionId: sessionId || '', civAId: c.civAId, civBId: c.civBId, mode: 'PEACE_BROKERING',
        }));
        const pressBtn = document.createElement('button');
        pressBtn.type = 'button';
        pressBtn.className = 'btn-war-sm';
        pressBtn.textContent = '🛡 强压停火 (-50金)';
        pressBtn.addEventListener('click', () => runSummitAction('/api/summit/mediate', {
          sessionId: sessionId || '', civAId: c.civAId, civBId: c.civBId, mode: 'ARMS_EMBARGO_PRESSURE',
        }));
        ops.appendChild(peaceBtn);
        ops.appendChild(pressBtn);
        row.appendChild(info);
        row.appendChild(ops);
        conflictBox.appendChild(row);
      }
    }
  }

  const cdHint = $('summitCooldownHint');
  const conveneBtn = $('summitConveneBtn');
  if (cdHint) {
    cdHint.textContent = st.cooldownYearsLeft > 0
      ? `峰会筹备冷却中：还需 ${st.cooldownYearsLeft} 年方可再次主办。`
      : '当前可立即发出峰会邀请函；过半受邀国出席即可达成共识并生效。';
  }
  if (conveneBtn) conveneBtn.disabled = st.cooldownYearsLeft > 0;

  const inviteGrid = $('summitInviteList');
  if (inviteGrid) {
    inviteGrid.textContent = '';
    const cands = Array.isArray(st.inviteCandidates) ? st.inviteCandidates : [];
    for (const c of cands) {
      const lbl = document.createElement('label');
      lbl.className = 'summit-invite-chip';
      const cb = document.createElement('input');
      cb.type = 'checkbox';
      cb.value = String(c.civId);
      cb.checked = true;
      lbl.appendChild(cb);
      const txt = document.createElement('span');
      txt.textContent = `${c.name} (${c.relation >= 0 ? '+' : ''}${c.relation}${c.allied ? '·盟' : ''})`;
      lbl.appendChild(txt);
      inviteGrid.appendChild(lbl);
    }
  }

  const histBox = $('summitHistoryList');
  if (histBox) {
    histBox.textContent = '';
    const items = [];
    for (const s of st.recentSummits || []) {
      items.push({ year: s.year, ok: s.succeeded, tag: s.topicLabel, title: s.title, text: s.outcomeSummary });
    }
    for (const m of st.recentMediations || []) {
      items.push({ year: m.year, ok: m.succeeded, tag: '斡旋', title: `${m.mediatorName} 调停 ${m.civAName}/${m.civBName}`, text: m.summary });
    }
    items.sort((a, b) => b.year - a.year);
    if (items.length === 0) {
      histBox.innerHTML = '<div class="exp-hint">暂无历史峰会或大国斡旋记录。</div>';
    } else {
      for (const it of items.slice(0, 12)) {
        const div = document.createElement('div');
        div.className = 'summit-hist-item ' + (it.ok ? 'ok' : 'no');
        div.innerHTML = `<b>Y${it.year} [${escapeHtml(it.tag)}] ${escapeHtml(it.title)}</b><div>${escapeHtml(it.text)}</div>`;
        histBox.appendChild(div);
      }
    }
  }
}

function syncBudgetSliderLabels() {
  const keys = ['Defense', 'Research', 'Welfare', 'Industry', 'Diplomacy'];
  for (const k of keys) {
    const val = Number($('bud' + k)?.value || 20);
    const lbl = $('bud' + k + 'Val');
    if (lbl) lbl.textContent = `${val}%`;
  }
}

async function loadProgramState() {
  try {
    const data = await api(withSession('/api/programs'), { cache: 'no-store' });
    _programState = data;
    renderProgramPane();
  } catch (err) {
    showError('读取预算与重大专项失败：' + err.message);
  }
}

async function loadSpaceState() {
  try {
    const data = await api(withSession('/api/space-agency'), { cache: 'no-store' });
    _spaceState = data;
    renderSpaceSection();
  } catch (err) {
    showError('读取国家航天局状态失败：' + err.message);
  }
}

async function runSpaceAction(url, body) {
  try {
    const res = await post(url, body);
    if (res && res.state) {
      _spaceState = res.state;
      renderSpaceSection();
    }
    if (res && res.ok) {
      SoundFX.expand();
      showNotice(res.message || '航天指令已完成', 5000);
      await refresh();
    } else {
      showError((res && res.message) || '航天任务未能执行');
    }
  } catch (err) {
    showError('航天操作失败：' + err.message);
  }
}

function renderSpaceSection() {
  const st = _spaceState;
  if (!st || !st.ok) return;
  if ($('spaceCompletedVal')) $('spaceCompletedVal').textContent = String(st.completedCount ?? 0);
  if ($('spaceFirstsLine')) {
    const firsts = (st.globalFirsts || []).map((f) => `${f.title}(${f.civName} Y${f.year})`).join(' · ');
    $('spaceFirstsLine').textContent = firsts ? `全球首创纪录：${firsts}` : '暂无全球首创航天纪录。';
  }
  const cd = st.launchCooldownLeft || 0;
  if ($('spaceCooldownHint')) {
    $('spaceCooldownHint').textContent = cd > 0
      ? `发射窗口整备冷却中：还需 ${cd} 年`
      : '当前可立即执行轨道发射任务；先建成者永久斩获全球首创威望 +15。';
  }
  const grid = $('spaceCatalogGrid');
  if (grid) {
    grid.textContent = '';
    for (const item of st.catalog || []) {
      const card = document.createElement('div');
      card.className = 'market-card';
      const firstTag = item.firstBy ? ` · 首创:${escapeHtml(item.firstBy)}` : '';
      card.innerHTML = `<div class="market-card-head"><b>${escapeHtml(item.title)}</b><span>${item.cost}金</span></div><div class="exp-hint">${escapeHtml(item.rewardHint)}${firstTag}</div>`;
      const btn = document.createElement('button');
      btn.type = 'button';
      if (item.completed) {
        btn.textContent = '✓ 已入轨';
        btn.disabled = true;
      } else if (!item.unlocked) {
        btn.textContent = '前置未解锁';
        btn.disabled = true;
      } else {
        btn.textContent = cd > 0 ? `整备 ${cd}y` : '发射入轨';
        btn.disabled = cd > 0;
        btn.addEventListener('click', () => runSpaceAction('/api/space-agency/launch', {
          sessionId: sessionId || '', milestone: item.code,
        }));
      }
      card.appendChild(btn);
      grid.appendChild(card);
    }
  }
  const sel = $('spacePartnerSelect');
  if (sel) {
    const prev = sel.value;
    sel.textContent = '';
    for (const c of st.otherCivs || []) {
      const op = document.createElement('option');
      op.value = String(c.civId);
      op.textContent = `${c.name}（关系${c.relation >= 0 ? '+' : ''}${c.relation}）`;
      sel.appendChild(op);
    }
    if (prev && Array.from(sel.options).some((o) => o.value === prev)) sel.value = prev;
  }
  if ($('spaceJointBtn')) {
    const jcd = st.jointCooldownLeft || 0;
    $('spaceJointBtn').disabled = jcd > 0 || (st.otherCivs || []).length === 0;
    $('spaceJointBtn').textContent = jcd > 0 ? `联合任务冷却 ${jcd}y` : '🚀 国际联合航天任务 (-35金)';
  }
  const lb = $('spaceLeaderboardList');
  if (lb) {
    const ranks = (st.leaderboard || []).slice(0, 5)
      .map((r, i) => `#${i + 1} ${r.civName}(${r.completedCount}/6 · ${r.spaceScore}分)`).join('  |  ');
    lb.textContent = ranks ? `全球太空竞赛榜：${ranks}` : '';
  }
}

async function runProgramAction(url, body, isWar = false) {
  try {
    const res = await post(url, body);
    if (res && res.state) {
      _programState = res.state;
      renderProgramPane();
    }
    if (res && res.ok) {
      if (isWar) SoundFX.war(); else SoundFX.expand();
      showNotice(res.message || '操作已完成', 4500);
      await refresh();
    } else {
      showError((res && res.message) || '操作失败');
    }
  } catch (err) {
    showError('操作失败：' + err.message);
  }
}

function renderProgramPane() {
  const st = _programState;
  if (!st || !st.ok) return;
  if ($('progTreasuryVal')) $('progTreasuryVal').textContent = Math.round(st.treasury || 0);
  const b = st.budget || { defense: 20, research: 20, welfare: 20, industry: 20, diplomacy: 20 };
  if ($('budDefense')) $('budDefense').value = b.defense;
  if ($('budResearch')) $('budResearch').value = b.research;
  if ($('budWelfare')) $('budWelfare').value = b.welfare;
  if ($('budIndustry')) $('budIndustry').value = b.industry;
  if ($('budDiplomacy')) $('budDiplomacy').value = b.diplomacy;
  syncBudgetSliderLabels();

  const ab = st.annualBonus || {};
  if ($('budBonusPreview')) {
    $('budBonusPreview').textContent =
      `预算与竣工专项年化净增益：粮 ${Number(ab.foodPerYear || 0).toFixed(1)} · 产 ${Number(ab.prodPerYear || 0).toFixed(1)} · ` +
      `科 ${Number(ab.sciPerYear || 0).toFixed(1)} · 军 ${Number(ab.milPerYear || 0).toFixed(1)} · 文 ${Number(ab.culPerYear || 0).toFixed(1)} / 年`;
  }

  const activeBox = $('progActiveList');
  if (activeBox) {
    activeBox.textContent = '';
    const actives = Array.isArray(st.activeProjects) ? st.activeProjects : [];
    if (actives.length === 0) {
      activeBox.innerHTML = '<div class="exp-hint">当前无在建重大专项，可从下方目录立项或自定义五年计划。</div>';
    } else {
      for (const ap of actives) {
        const card = document.createElement('div');
        card.className = 'prog-card';
        card.innerHTML = `<div class="prog-card-head"><b>${escapeHtml(ap.title)}</b><span>${ap.progress}% · ${ap.durationYears}年规划</span></div>` +
          `<div class="prog-bar-wrap"><div class="prog-bar-fill" style="width:${Math.min(100, Math.max(0, ap.progress))}%"></div></div>`;
        const btn = document.createElement('button');
        btn.type = 'button';
        btn.textContent = '⚡ 国库加速 (+35% / -45金)';
        btn.addEventListener('click', () => runProgramAction('/api/programs/rush', {
          sessionId: sessionId || '', projectId: ap.id,
        }));
        card.appendChild(btn);
        activeBox.appendChild(card);
      }
    }
  }

  const catGrid = $('progCatalogGrid');
  if (catGrid) {
    catGrid.textContent = '';
    for (const c of st.catalog || []) {
      const card = document.createElement('div');
      card.className = 'market-card';
      card.innerHTML = `<div class="market-card-head"><span>${escapeHtml(c.title)}</span><span>${c.goldCost}金·${c.durationYears}年</span></div>` +
        `<div style="font-size:11px;opacity:0.82;">${escapeHtml(c.rewardSummary)}</div>`;
      const btn = document.createElement('button');
      btn.type = 'button';
      if (c.completed) {
        btn.textContent = '✅ 已竣工';
        btn.disabled = true;
      } else if (c.active) {
        btn.textContent = '🚧 建设中';
        btn.disabled = true;
      } else {
        btn.textContent = '立项开工';
        btn.addEventListener('click', () => runProgramAction('/api/programs/launch', {
          sessionId: sessionId || '', code: c.code,
        }));
      }
      card.appendChild(btn);
      catGrid.appendChild(card);
    }
  }

  const compBox = $('progCompletedList');
  if (compBox) {
    const done = Array.isArray(st.completedProjects) ? st.completedProjects : [];
    compBox.textContent = done.length === 0
      ? '已竣工专项：暂无'
      : '已竣工专项：' + done.map((d) => `${d.title}(Y${d.completedYear})`).join(' · ');
  }

  if ($('nucWarheadCount')) $('nucWarheadCount').textContent = String(st.warheads || 0);
  if ($('nucPostureLabel')) $('nucPostureLabel').textContent = st.postureLabel || '不首先使用';
  if ($('nucPostureSelect')) $('nucPostureSelect').value = st.nuclearPosture || 'NO_FIRST_USE';
  if ($('nucTestBtn')) {
    $('nucTestBtn').disabled = (st.warheads || 0) <= 0 || (st.nuclearTestCooldownLeft || 0) > 0;
    $('nucTestBtn').textContent = (st.nuclearTestCooldownLeft || 0) > 0
      ? `💥 核试冷却 ${st.nuclearTestCooldownLeft}y`
      : '💥 核试验威慑';
  }
  if ($('nucDismantleBtn')) $('nucDismantleBtn').disabled = (st.warheads || 0) <= 0;
}

async function loadRegionGovernanceWidget(regionId) {
  const box = $('regionGovWidget');
  if (!box || !regionId) return;
  try {
    const v = await api(withSession(`/api/regions-gov/${regionId}`), { cache: 'no-store' });
    if (!v || !v.ownedByPlayer) { box.hidden = true; return; }
    box.textContent = '';
    const head = document.createElement('div');
    head.className = 'rgov-head';
    head.innerHTML = `<span class="vassal-badge">${escapeHtml(v.zoneLabel)}</span> <span class="rgov-tax-badge">${escapeHtml(v.taxLabel)}</span>`;
    box.appendChild(head);

    const hint = document.createElement('div');
    hint.className = 'rgov-hint';
    hint.textContent = v.effectHint || '';
    box.appendChild(hint);

    const doAct = async (url, body) => {
      try {
        const res = await post(url, body);
        if (res && res.ok) {
          SoundFX.expand();
          showNotice(res.message || '行省治理已更新', 4000);
          if (res.region && $('regionName')) $('regionName').textContent = res.region.regionName;
          await refresh();
          loadRegionGovernanceWidget(regionId);
        } else {
          showError((res && res.message) || '操作失败');
        }
      } catch (err) {
        showError('行省治理失败：' + err.message);
      }
    };

    const zRow = document.createElement('div');
    zRow.className = 'rgov-btn-row';
    [
      ['SEZ', '🏙 特区'],
      ['MILITARY_ZONE', '🛡 战区'],
      ['AUTONOMOUS_SAR', '🏛 自治'],
      ['ECO_BREADBASKET', '🌾 粮仓'],
      ['NONE', '↩ 常规'],
    ].forEach(([code, lbl]) => {
      const b = document.createElement('button');
      b.type = 'button';
      b.textContent = lbl;
      if (v.zone === code) b.classList.add('active');
      b.addEventListener('click', () => doAct(`/api/regions-gov/${regionId}/zone`, { sessionId: sessionId || '', zone: code }));
      zRow.appendChild(b);
    });
    box.appendChild(zRow);

    const tRow = document.createElement('div');
    tRow.className = 'rgov-btn-row';
    [['LOW', '低税'], ['STANDARD', '标准税'], ['HEAVY', '重税']].forEach(([code, lbl]) => {
      const b = document.createElement('button');
      b.type = 'button';
      b.textContent = lbl;
      if (v.tax === code) b.classList.add('active');
      b.addEventListener('click', () => doAct(`/api/regions-gov/${regionId}/tax`, { sessionId: sessionId || '', tax: code }));
      tRow.appendChild(b);
    });
    box.appendChild(tRow);

    const rRow = document.createElement('div');
    rRow.className = 'rgov-rename-row';
    const inp = document.createElement('input');
    inp.type = 'text';
    inp.maxLength = 20;
    inp.placeholder = '自定义行省名';
    inp.value = v.regionName || '';
    const rBtn = document.createElement('button');
    rBtn.type = 'button';
    rBtn.textContent = '改名';
    rBtn.addEventListener('click', () => {
      const name = inp.value.trim();
      if (!name) return;
      doAct(`/api/regions-gov/${regionId}/rename`, { sessionId: sessionId || '', name });
    });
    rRow.appendChild(inp);
    rRow.appendChild(rBtn);
    box.appendChild(rRow);
    box.hidden = false;
  } catch {
    box.hidden = true;
  }
}

async function loadMediaState() {
  try {
    const data = await api(withSession('/api/media'), { cache: 'no-store' });
    _mediaState = data;
    renderMediaPane();
  } catch (err) {
    showError('读取舆论与软实力状态失败：' + err.message);
  }
}

async function runMediaAction(url, body) {
  try {
    const res = await post(url, body);
    if (res && res.state) {
      _mediaState = res.state;
      renderMediaPane();
    }
    if (res && res.ok) {
      SoundFX.expand();
      showNotice(res.message || '操作已完成', 4500);
      await refresh();
    } else {
      showError((res && res.message) || '操作失败');
    }
  } catch (err) {
    showError('操作失败：' + err.message);
  }
}

function renderMediaPane() {
  const st = _mediaState;
  if (!st || !st.ok) return;
  if ($('mediaLegitimacyVal')) $('mediaLegitimacyVal').textContent = String(st.legitimacy ?? 60);
  if ($('mediaTreasuryVal')) $('mediaTreasuryVal').textContent = Math.round(st.treasury || 0);
  document.querySelectorAll('[data-media-stance]').forEach((b) => {
    b.classList.toggle('active', b.dataset.mediaStance === st.stance);
  });
  const mBanner = $('mediaMandateBanner');
  if (mBanner) {
    mBanner.textContent = st.activeMandate
      ? `当前生效民意授权：「${st.activeMandate.title}」（剩余 ${st.activeMandate.yearsLeft} 年）`
      : '当前无有效全民公投授权。';
  }
  const cd = $('mediaRefCooldown');
  if (cd) {
    cd.textContent = st.referendumCooldownLeft > 0
      ? `全民公投冷却中：还需 ${st.referendumCooldownLeft} 年`
      : '当前可立即发起全民公投；合法性越高，赞成票比例越高。';
  }
  const sel = $('mediaSoftTarget');
  if (sel) {
    const prev = sel.value;
    sel.textContent = '';
    for (const c of st.otherCivs || []) {
      const op = document.createElement('option');
      op.value = String(c.civId);
      op.textContent = `${c.name}（关系${c.relation >= 0 ? '+' : ''}${c.relation}）`;
      sel.appendChild(op);
    }
    if (prev && Array.from(sel.options).some((o) => o.value === prev)) sel.value = prev;
  }
  if ($('mediaExpoBtn')) {
    $('mediaExpoBtn').disabled = (st.expoCooldownLeft || 0) > 0;
    $('mediaExpoBtn').textContent = (st.expoCooldownLeft || 0) > 0
      ? `🎪 世博会冷却 ${st.expoCooldownLeft}y`
      : '🎪 举办世界博览会 (-50金)';
  }
  const hBox = $('mediaHeadlinesList');
  if (hBox) {
    hBox.textContent = '';
    const list = Array.isArray(st.headlines) ? st.headlines : [];
    if (list.length === 0) {
      hBox.innerHTML = '<div class="exp-hint">暂无主权新闻头条。</div>';
    } else {
      for (const h of list) {
        const div = document.createElement('div');
        div.className = 'summit-hist-item ok';
        div.innerHTML = `<b>Y${h.year} [${escapeHtml(h.category)}]</b><div>${escapeHtml(h.summary)}</div>`;
        hBox.appendChild(div);
      }
    }
  }
}

async function loadMilitaryState() {
  try {
    const data = await api(withSession('/api/military'), { cache: 'no-store' });
    _militaryState = data;
    renderMilitaryPane();
  } catch (err) {
    showError('读取国防与军工状态失败：' + err.message);
  }
}

async function runMilitaryAction(url, body) {
  try {
    const res = await post(url, body);
    if (res && res.state) {
      _militaryState = res.state;
      renderMilitaryPane();
    }
    if (res && res.ok) {
      SoundFX.expand();
      showNotice(res.message || '国防指令已执行', 4500);
      await refresh();
    } else {
      showError((res && res.message) || '操作失败');
    }
  } catch (err) {
    showError('操作失败：' + err.message);
  }
}

function renderMilitaryPane() {
  const st = _militaryState;
  if (!st || !st.ok) return;
  if ($('milReadinessVal')) $('milReadinessVal').textContent = String(st.readiness ?? 55);
  if ($('milTreasuryVal')) $('milTreasuryVal').textContent = Math.round(st.treasury || 0);
  if ($('milExportRevVal')) $('milExportRevVal').textContent = Math.round(st.armsExportRevenue || 0);
  const basesEl = $('milBasesSummary');
  if (basesEl) {
    const bases = Array.isArray(st.overseasBaseNames) ? st.overseasBaseNames : [];
    basesEl.textContent = bases.length > 0
      ? `已部署海外联防基地（${bases.length}/3）：${bases.join('、')}`
      : '当前无海外联防基地（上限 3 处）。';
  }
  document.querySelectorAll('[data-mil-doctrine]').forEach((b) => {
    b.classList.toggle('active', b.dataset.milDoctrine === st.doctrine);
  });
  document.querySelectorAll('[data-mil-law]').forEach((b) => {
    b.classList.toggle('active', b.dataset.milLaw === st.conscription);
  });
  const exCd = st.exerciseCooldownLeft || 0;
  if ($('milWargameBtn')) $('milWargameBtn').disabled = exCd > 0;
  if ($('milFonopBtn')) $('milFonopBtn').disabled = exCd > 0;
  if ($('milExerciseCooldown')) {
    $('milExerciseCooldown').textContent = exCd > 0
      ? `战略演训冷却中：还需 ${exCd} 年`
      : '可立即开展联合军演或远洋自由航行巡航。';
  }
  const sel = $('milTargetSelect');
  if (sel) {
    const prev = sel.value;
    sel.textContent = '';
    for (const c of st.otherCivs || []) {
      const op = document.createElement('option');
      op.value = String(c.civId);
      op.textContent = `${c.name}（关系${c.relation >= 0 ? '+' : ''}${c.relation}）`;
      sel.appendChild(op);
    }
    if (prev && Array.from(sel.options).some((o) => o.value === prev)) sel.value = prev;
  }
  const exportCd = st.exportCooldownLeft || 0;
  const expCd = st.expeditionCooldownLeft || 0;
  if ($('milExportLightBtn')) $('milExportLightBtn').disabled = exportCd > 0;
  if ($('milExportHeavyBtn')) $('milExportHeavyBtn').disabled = exportCd > 0;
  if ($('milPeacekeepBtn')) $('milPeacekeepBtn').disabled = expCd > 0;
  if ($('milAdvisorBtn')) $('milAdvisorBtn').disabled = expCd > 0;
  if ($('milBaseBtn')) $('milBaseBtn').disabled = expCd > 0;
  if ($('milExpCooldown')) {
    const discount = st.doctrine === 'BLUE_WATER_PROJECTION' ? '（蓝水投送享 75 折）' : '';
    $('milExpCooldown').textContent = `军工出口冷却：${exportCd}y · 远征投送冷却：${expCd}y ${discount}`;
  }
  const logBox = $('milOpsLogList');
  if (logBox) {
    logBox.textContent = '';
    const list = Array.isArray(st.opsLog) ? st.opsLog : [];
    if (list.length === 0) {
      logBox.innerHTML = '<div class="exp-hint">暂无国防与远征行动记录。</div>';
    } else {
      for (const h of list) {
        const div = document.createElement('div');
        div.className = 'summit-hist-item ok';
        div.innerHTML = `<b>Y${h.year} [${escapeHtml(h.category)}]</b><div>${escapeHtml(h.summary)}</div>`;
        logBox.appendChild(div);
      }
    }
  }
}

async function loadSotuState() {
  try {
    const data = await api(withSession('/api/state-of-union'), { cache: 'no-store' });
    _sotuState = data;
    renderSotuPane();
  } catch (err) {
    showError('读取国情总览失败：' + err.message);
  }
}

async function deliverSotuAddress(focus) {
  try {
    const theme = ($('sotuThemeInput')?.value || '').trim();
    const res = await post('/api/state-of-union/address', {
      sessionId: sessionId || '',
      focus,
      theme,
    });
    if (res && res.state) {
      _sotuState = res.state;
      renderSotuPane();
    }
    if (res && res.ok) {
      SoundFX.expand();
      showNotice(res.message || '国情咨文已发表', 5000);
      if ($('sotuThemeInput')) $('sotuThemeInput').value = '';
      await refresh();
    } else {
      showError((res && res.message) || '发表失败');
    }
  } catch (err) {
    showError('发表国情咨文失败：' + err.message);
  }
}

function renderSotuPane() {
  const st = _sotuState;
  if (!st || !st.ok) return;
  const sc = st.scores || {};
  if ($('sotuGradeBadge')) $('sotuGradeBadge').textContent = sc.grade || 'B';
  if ($('sotuCompositeVal')) $('sotuCompositeVal').textContent = String(sc.composite ?? 60);
  if ($('sotuMetaLine')) {
    const blocTxt = st.blocName ? ` · 集团：${st.blocName}` : '';
    $('sotuMetaLine').textContent = `${st.civName} · Y${st.year} · 政体：${st.regimeLabel}${blocTxt}`;
  }
  const focusEl = $('sotuActiveFocusBanner');
  if (focusEl) {
    focusEl.textContent = st.activeFocus
      ? `生效纲领：「${st.activeFocus.title}」— ${st.activeFocus.theme}（剩余 ${st.activeFocus.yearsLeft} 年）`
      : '当前无生效国情咨文施政纲领。';
  }
  const pills = $('sotuScorePills');
  if (pills) {
    pills.textContent = '';
    const items = [
      ['经济', sc.economy],
      ['军事', sc.military],
      ['外交', sc.diplomacy],
      ['稳定', sc.stability],
      ['创新', sc.innovation],
    ];
    for (const [label, val] of items) {
      const span = document.createElement('span');
      span.className = 'sotu-score-pill';
      span.textContent = `${label} ${val ?? 0}`;
      pills.appendChild(span);
    }
  }
  const alertBox = $('sotuAlertsList');
  if (alertBox) {
    alertBox.textContent = '';
    for (const a of st.alerts || []) {
      const row = document.createElement('div');
      const sev = (a.severity || 'INFO').toLowerCase();
      row.className = `sotu-alert-item ${sev}`;
      row.innerHTML = `<div><b>${escapeHtml(a.title)}</b>：${escapeHtml(a.detail)}</div><span style="color:var(--gold-bright);white-space:nowrap;">${escapeHtml(a.actionLabel || '查看')} →</span>`;
      row.addEventListener('click', () => {
        if (a.targetTab) switchGovTab(a.targetTab);
      });
      alertBox.appendChild(row);
    }
  }
  const grid = $('sotuCabinetGrid');
  if (grid) {
    grid.textContent = '';
    for (const c of st.cabinetCards || []) {
      const card = document.createElement('button');
      card.type = 'button';
      card.className = 'sotu-card';
      card.innerHTML = `<div class="sotu-card-minister">${escapeHtml(c.minister)}</div><div class="sotu-card-headline">${escapeHtml(c.headline)}</div><div class="sotu-card-metrics">${escapeHtml(c.metrics)}</div>`;
      card.addEventListener('click', () => {
        if (c.targetTab) switchGovTab(c.targetTab);
      });
      grid.appendChild(card);
    }
  }
  const cd = st.addressCooldownLeft || 0;
  document.querySelectorAll('[data-sotu-focus]').forEach((b) => {
    b.disabled = cd > 0;
  });
  if ($('sotuCooldownHint')) {
    $('sotuCooldownHint').textContent = cd > 0
      ? `国情咨文冷却中：还需 ${cd} 年`
      : '可立即发表年度国情咨文（民怨-5、威望+10、信誉+6，并开启 5 年纲领加成）。';
  }
  const hBox = $('sotuHistoryList');
  if (hBox) {
    hBox.textContent = '';
    const hist = Array.isArray(st.history) ? st.history : [];
    if (hist.length === 0) {
      hBox.innerHTML = '<div class="exp-hint">暂无历史国情咨文记录。</div>';
    } else {
      for (const h of hist) {
        const div = document.createElement('div');
        div.className = 'summit-hist-item ok';
        div.innerHTML = `<b>Y${h.year} [${escapeHtml(h.focusTitle)}]</b><div>${escapeHtml(h.summary)}</div>`;
        hBox.appendChild(div);
      }
    }
  }
}

// 供 expansion.js 扩展模块安全接入（不污染核心逻辑）
window.PlanetBridge = {
  api,
  post,
  withSession,
  getSessionId: () => sessionId,
  getPlayerCivId: () => playerCivId,
  getLastRegions: () => lastRegions,
  getLastWorldState: () => lastWorldState,
  getDipTargetCiv: () => _dipTargetCiv,
  closeLeaderDipPopover,
  getRegionCenter,
  getGraphicsMode: () => graphicsMode,
  invalidateMapCache,
  redrawMapOverlays,
  setTimelapseActive: (flag) => { _timelapseActive = Boolean(flag); },
  refresh,
  showNotice,
  showError,
  escapeHtml,
  openConfirmModal,
  registerMapOverlay,
  registerRegionDetailHook,
  registerWorldResetHook,
  registerPeriodicSyncHook,
};

// 启动（统一单次初始化，避免首屏并发拉取 3~4 遍全量状态）
applyGraphicsMode(graphicsMode, false);
bind();
startAutoRefresh();
loadAiLevel();
loadTerrains();
loadClimates();
loadLedger(false);
refreshTechRingSilently();

if (document.readyState === 'loading') {
  document.addEventListener('DOMContentLoaded', initPlayer);
} else {
  initPlayer();
}
