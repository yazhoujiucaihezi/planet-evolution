// Wave 1 扩展玩法前端模块（#1 谈判桌 / #2 密约日记 / #3 间谍暗战 / #4 奇观 / #5 创教立法 / #6 自定义兵种）
// 所有动态文本均通过 createElement + textContent 渲染，严格零 XSS。
(function () {
  const B = window.PlanetBridge;
  if (!B) return;

  const SVG_NS = 'http://www.w3.org/2000/svg';
  const $ = (id) => document.getElementById(id);

  let _intrigueState = null;
  let _creationsState = null;
  let _currentOffer = null;
  let _wondersCache = [];

  // ==================== 通用辅助 ====================

  function sessionBody(extra) {
    return Object.assign({ sessionId: B.getSessionId() }, extra || {});
  }

  function aliveCivs(excludeSelf) {
    const state = B.getLastWorldState();
    const myId = B.getPlayerCivId();
    return ((state && state.civilizations) || []).filter((c) => c && c.population > 0 && (!excludeSelf || c.id !== myId));
  }

  function fillSelect(sel, items, getValue, getLabel, keepValue) {
    if (!sel) return;
    const prev = keepValue !== undefined && keepValue !== null ? String(keepValue) : sel.value;
    sel.textContent = '';
    for (const item of items) {
      const opt = document.createElement('option');
      opt.value = String(getValue(item));
      opt.textContent = getLabel(item);
      sel.appendChild(opt);
    }
    if (prev && Array.from(sel.options).some((o) => o.value === prev)) {
      sel.value = prev;
    }
  }

  function civNameById(id) {
    const state = B.getLastWorldState();
    const found = ((state && state.civilizations) || []).find((c) => c && c.id === Number(id));
    return found ? found.name : ('文明-' + id);
  }

  function setListEmpty(container, text) {
    const div = document.createElement('div');
    div.className = 'exp-empty';
    div.textContent = text;
    container.appendChild(div);
  }

  function appendCard(container, titleText, metaText, bodyText) {
    const card = document.createElement('div');
    card.className = 'exp-item-card';
    const top = document.createElement('div');
    top.className = 'exp-item-title';
    const t = document.createElement('span');
    t.textContent = titleText;
    top.appendChild(t);
    if (metaText) {
      const m = document.createElement('span');
      m.className = 'exp-item-meta';
      m.textContent = metaText;
      top.appendChild(m);
    }
    card.appendChild(top);
    if (bodyText) {
      const b = document.createElement('div');
      b.textContent = bodyText;
      card.appendChild(b);
    }
    container.appendChild(card);
  }

  // ==================== 地图奇观星标叠加层 ====================

  function renderWondersOnMap() {
    const layer = $('wonderLayer');
    if (!layer) return;
    layer.textContent = '';
    if (!Array.isArray(_wondersCache) || _wondersCache.length === 0) return;

    const regions = B.getLastRegions() || [];
    const regionMap = new Map(regions.map((r) => [r.id, r]));

    for (const w of _wondersCache) {
      if (!w || !w.regionId) continue;
      const r = regionMap.get(Number(w.regionId));
      if (r && r.explored === false) continue;
      const c = B.getRegionCenter(Number(w.regionId));
      if (!c || !Number.isFinite(c.x) || !Number.isFinite(c.y)) continue;

      const g = document.createElementNS(SVG_NS, 'g');
      g.setAttribute('transform', `translate(${c.x}, ${c.y - 11})`);

      const diamond = document.createElementNS(SVG_NS, 'polygon');
      diamond.setAttribute('points', '0,-4.5 4.2,0 0,4.5 -4.2,0');
      diamond.setAttribute('class', 'wonder-marker-diamond');
      g.appendChild(diamond);

      const label = String(w.name || '奇观');
      const shortName = label.length > 6 ? label.slice(0, 5) + '…' : label;
      const pillW = Math.max(20, shortName.length * 5.2 + 8);

      const bg = document.createElementNS(SVG_NS, 'rect');
      bg.setAttribute('x', String(-pillW / 2));
      bg.setAttribute('y', '-13.2');
      bg.setAttribute('width', String(pillW));
      bg.setAttribute('height', '7.6');
      bg.setAttribute('rx', '3.8');
      bg.setAttribute('class', 'wonder-marker-bg');
      g.appendChild(bg);

      const txt = document.createElementNS(SVG_NS, 'text');
      txt.setAttribute('x', '0');
      txt.setAttribute('y', '-7.8');
      txt.setAttribute('text-anchor', 'middle');
      txt.setAttribute('class', 'wonder-marker-text');
      txt.textContent = shortName;
      g.appendChild(txt);

      layer.appendChild(g);
    }
  }

  async function refreshCreationsSilent() {
    try {
      const data = await B.api(B.withSession('/api/creations'), { cache: 'no-store' });
      if (data && data.ok !== false) {
        _creationsState = data;
        _wondersCache = Array.isArray(data.wonders) ? data.wonders : [];
        renderWondersOnMap();
      }
    } catch (e) { /* ignore */ }
  }

  // ==================== #1 #2 #3 外交博弈 / 密约日记 / 间谍暗战 ====================

  function switchIntrigueTab(tabKey) {
    document.querySelectorAll('[data-itab]').forEach((btn) => {
      btn.classList.toggle('active', btn.dataset.itab === tabKey);
    });
    $('intriguePaneNeg').hidden = tabKey !== 'neg';
    $('intriguePaneDiary').hidden = tabKey !== 'diary';
    $('intriguePaneSpy').hidden = tabKey !== 'spy';
  }

  function populateIntrigueSelectors(preferredTargetId) {
    const others = aliveCivs(true);
    const regions = (B.getLastRegions() || []).filter((r) => r && r.explored !== false);
    fillSelect($('negTargetCiv'), others, (c) => c.id, (c) => c.name, preferredTargetId);
    fillSelect($('pactAllyCiv'), others, (c) => c.id, (c) => c.name);
    fillSelect($('pactVictimCiv'), others, (c) => c.id, (c) => c.name);
    fillSelect($('diaryTargetCiv'), others, (c) => c.id, (c) => c.name, preferredTargetId);
    fillSelect($('spyTargetCiv'), others, (c) => c.id, (c) => c.name, preferredTargetId);
    fillSelect($('spyThirdCiv'), others, (c) => c.id, (c) => c.name);

    const regSel = $('spyRegionId');
    if (regSel) {
      regSel.textContent = '';
      const emptyOpt = document.createElement('option');
      emptyOpt.value = '';
      emptyOpt.textContent = '（默认/任意区域）';
      regSel.appendChild(emptyOpt);
      for (const r of regions) {
        const opt = document.createElement('option');
        opt.value = String(r.id);
        opt.textContent = `${r.name}${r.ownerCivName ? ' · ' + r.ownerCivName : ''}`;
        regSel.appendChild(opt);
      }
    }
    syncSpyMissionFields();
  }

  function syncSpyMissionFields() {
    const m = $('spyMissionType')?.value || '';
    const thirdWrap = $('spyThirdCivWrap');
    if (thirdWrap) thirdWrap.hidden = m !== 'SOW_DISCORD';
    updateSpyIntelBadge();
  }

  function updateSpyIntelBadge() {
    const box = $('spyIntelInfo');
    if (!box) return;
    const tid = Number($('spyTargetCiv')?.value || 0);
    const intelMap = (_intrigueState && _intrigueState.intelLevels) || {};
    const val = tid ? (intelMap[tid] ?? intelMap[String(tid)] ?? 0) : 0;
    box.textContent = tid ? `对【${civNameById(tid)}】情报值：${val}（≥30 可窃阅秘密日记）` : '当前情报值：-';
  }

  async function loadIntrigueState(preferredTargetId) {
    populateIntrigueSelectors(preferredTargetId);
    const tid = Number($('negTargetCiv')?.value || preferredTargetId || 0);
    const query = tid ? `&targetCivId=${encodeURIComponent(tid)}` : '';
    try {
      const url = B.withSession('/api/intrigue/state') + (B.getSessionId() ? query : (tid ? `?targetCivId=${encodeURIComponent(tid)}` : ''));
      const data = await B.api(url, { cache: 'no-store' });
      _intrigueState = data;
      renderIntrigueState(data);
    } catch (err) {
      B.showError('加载外交情报失败：' + err.message);
    }
  }

  function renderIntrigueState(data) {
    const histEl = $('negHistory');
    if (histEl) {
      histEl.textContent = '';
      const history = (data && Array.isArray(data.history)) ? data.history : [];
      if (history.length === 0) {
        setListEmpty(histEl, '尚未开启谈判，输入条件递交第一封国书吧。');
      } else {
        for (const h of history) {
          const role = String(h.role || h.speaker || '').toLowerCase();
          const isPlayer = role === 'player' || role === 'user';
          const div = document.createElement('div');
          div.className = 'exp-msg ' + (isPlayer ? 'player' : 'ai');
          const rl = document.createElement('div');
          rl.className = 'exp-msg-role';
          rl.textContent = isPlayer ? '我方使节' : (civNameById($('negTargetCiv')?.value) + (h.mood ? ` · ${h.mood}` : ''));
          const body = document.createElement('div');
          body.textContent = String(h.content || h.text || h.message || '');
          div.appendChild(rl);
          div.appendChild(body);
          histEl.appendChild(div);
        }
        histEl.scrollTop = histEl.scrollHeight;
      }
    }

    const treatiesEl = $('negTreatiesList');
    if (treatiesEl) {
      treatiesEl.textContent = '';
      const treaties = (data && Array.isArray(data.treaties)) ? data.treaties : [];
      if (treaties.length === 0) {
        setListEmpty(treatiesEl, '暂无生效条约');
      } else {
        for (const t of treaties) {
          appendCard(
            treatiesEl,
            `${t.type || '条约'} · ${t.summary || ''}`,
            t.expiresYear ? `有效期至 Y${t.expiresYear}` : '永久生效',
            t.partyNames || ''
          );
        }
      }
    }

    const pactEl = $('pactList');
    if (pactEl) {
      pactEl.textContent = '';
      const pacts = (data && Array.isArray(data.secretPacts)) ? data.secretPacts : [];
      if (pacts.length === 0) {
        setListEmpty(pactEl, '暂无暗箱密约');
      } else {
        for (const p of pacts) {
          appendCard(
            pactEl,
            `密约：联手【${p.allyName || civNameById(p.allyCivId)}】背刺【${p.victimName || civNameById(p.victimCivId)}】`,
            p.createdYear ? `Y${p.createdYear}` : '',
            p.triggered ? '已触发' : '潜伏待机'
          );
        }
      }
    }

    const intelEl = $('spyIntelList');
    if (intelEl) {
      intelEl.textContent = '';
      const intelMap = (data && data.intelLevels) || {};
      const entries = aliveCivs(true);
      if (entries.length === 0) {
        setListEmpty(intelEl, '暂无其他存活文明');
      } else {
        for (const c of entries) {
          const val = intelMap[c.id] ?? intelMap[String(c.id)] ?? 0;
          appendCard(intelEl, c.name, `情报值 ${val}`, val >= 30 ? '已可窃阅秘密日记' : '需继续渗透至 30 以上');
        }
      }
    }
    updateSpyIntelBadge();
  }

  function renderOfferBox(offer) {
    const box = $('negOfferBox');
    if (!box) return;
    _currentOffer = offer || null;
    box.textContent = '';
    if (!offer || !offer.offerId) {
      box.hidden = true;
      return;
    }
    const text = document.createElement('div');
    text.className = 'exp-offer-text';
    text.textContent = `条约草案 [${offer.type}]：${offer.summary || ''}${offer.expiresYear ? `（至 Y${offer.expiresYear}）` : ''}`;
    const btn = document.createElement('button');
    btn.type = 'button';
    btn.className = 'btn-primary-gold';
    btn.textContent = '签署正式条约';
    btn.addEventListener('click', () => signOffer(offer));
    box.appendChild(text);
    box.appendChild(btn);
    box.hidden = false;
  }

  async function sendNegotiation() {
    const tid = Number($('negTargetCiv')?.value || 0);
    const input = $('negMessageInput');
    const msg = input ? input.value.trim() : '';
    if (!tid) { B.showError('请先选择谈判对象文明'); return; }
    if (!msg) return;

    const btn = $('negSendBtn');
    if (btn) btn.disabled = true;
    try {
      const res = await B.post('/api/intrigue/negotiate', sessionBody({ targetCivId: tid, message: msg }));
      if (res && res.ok) {
        input.value = '';
        const moodBadge = $('negMoodBadge');
        if (moodBadge) moodBadge.textContent = `态度：${res.mood || '中立'} · 关系 ${res.relation ?? '-'}`;
        renderOfferBox(res.offer || null);
        await loadIntrigueState(tid);
      } else {
        B.showError((res && (res.message || res.error)) || '谈判失败');
      }
    } catch (err) {
      B.showError('谈判请求失败：' + err.message);
    } finally {
      if (btn) btn.disabled = false;
    }
  }

  async function signOffer(offer) {
    const ok = await B.openConfirmModal('签署条约', `确认正式签署「${offer.summary || offer.type}」？`, '盖印签署', '取消');
    if (!ok) return;
    try {
      const res = await B.post('/api/intrigue/treaty/sign', sessionBody({ offerId: offer.offerId }));
      if (res && res.ok) {
        renderOfferBox(null);
        B.showNotice(res.message || '条约已正式生效', 3500);
        await Promise.all([loadIntrigueState(), B.refresh()]);
      } else {
        B.showError((res && (res.message || res.error)) || '签署失败');
      }
    } catch (err) {
      B.showError('签署条约失败：' + err.message);
    }
  }

  async function submitSecretPact() {
    const allyCivId = Number($('pactAllyCiv')?.value || 0);
    const victimCivId = Number($('pactVictimCiv')?.value || 0);
    if (!allyCivId || !victimCivId || allyCivId === victimCivId) {
      B.showError('请选择两个不同的文明作为密约盟友与背刺目标');
      return;
    }
    try {
      const res = await B.post('/api/intrigue/secret-pact', sessionBody({ allyCivId, victimCivId }));
      if (res && res.ok) {
        B.showNotice(res.message || '暗箱密约已缔结', 3500);
        await loadIntrigueState();
      } else {
        B.showError((res && (res.message || res.error)) || '缔结密约失败');
      }
    } catch (err) {
      B.showError('缔结密约失败：' + err.message);
    }
  }

  async function loadTargetDiary() {
    const civId = Number($('diaryTargetCiv')?.value || 0);
    const status = $('diaryStatus');
    const list = $('diaryEntries');
    if (!civId || !list) return;
    list.textContent = '';
    try {
      const res = await B.api(B.withSession(`/api/intrigue/diary/${encodeURIComponent(civId)}`), { cache: 'no-store' });
      if (res && res.ok) {
        if (status) status.textContent = `已解锁【${civNameById(civId)}】秘密日记`;
        const entries = Array.isArray(res.entries) ? res.entries : [];
        if (entries.length === 0) setListEmpty(list, '对方暂无秘密日记记录');
        for (const e of entries) {
          appendCard(list, `Y${e.year ?? '?'} · ${e.intent || '独白'}`, '', e.thought || '');
        }
      } else {
        if (status) status.textContent = (res && res.message) || '情报不足，日记已上锁';
        setListEmpty(list, `🔒 当前情报 ${res?.intelLevel ?? 0} / 需 ${res?.requiredIntel ?? 30}`);
      }
    } catch (err) {
      if (status) status.textContent = '读取失败：' + err.message;
    }
  }

  async function executeEspionage() {
    const targetCivId = Number($('spyTargetCiv')?.value || 0);
    const missionType = $('spyMissionType')?.value || 'GATHER_INTEL';
    const regVal = $('spyRegionId')?.value;
    const regionId = regVal ? Number(regVal) : null;
    const thirdCivId = missionType === 'SOW_DISCORD' ? Number($('spyThirdCiv')?.value || 0) : null;
    const resBox = $('spyResultBox');
    if (!targetCivId) { B.showError('请选择目标文明'); return; }

    const btn = $('spyRunBtn');
    if (btn) btn.disabled = true;
    try {
      const res = await B.post('/api/intrigue/espionage', sessionBody({ targetCivId, missionType, regionId, thirdCivId }));
      if (resBox) {
        resBox.hidden = false;
        resBox.classList.toggle('err', !(res && res.ok));
        resBox.textContent = (res && (res.message || res.error)) || '行动完成';
      }
      if (res && res.ok) B.showNotice(res.message || '谍报行动执行完毕', 3500);
      await Promise.all([loadIntrigueState(targetCivId), B.refresh()]);
    } catch (err) {
      if (resBox) { resBox.hidden = false; resBox.classList.add('err'); resBox.textContent = '行动异常：' + err.message; }
    } finally {
      if (btn) btn.disabled = false;
    }
  }

  async function openIntrigueModal(tabKey, preferredTargetId) {
    const modal = $('intrigueModal');
    if (!modal) return;
    modal.hidden = false;
    switchIntrigueTab(tabKey || 'neg');
    await loadIntrigueState(preferredTargetId);
  }

  // ==================== #4 #5 #6 造物工坊 ====================

  function switchForgeTab(tabKey) {
    document.querySelectorAll('[data-ftab]').forEach((btn) => {
      btn.classList.toggle('active', btn.dataset.ftab === tabKey);
    });
    $('forgePaneWonder').hidden = tabKey !== 'wonder';
    $('forgePaneDoctrine').hidden = tabKey !== 'doctrine';
    $('forgePaneUnit').hidden = tabKey !== 'unit';
  }

  function populateForgeRegions() {
    const myId = B.getPlayerCivId();
    const regions = (B.getLastRegions() || []).filter((r) => r && r.ownerCivId === myId);
    fillSelect($('wonderRegionId'), regions, (r) => r.id, (r) => `${r.name}（${r.terrainLabel || r.terrain || ''}）`);
  }

  async function loadCreations() {
    populateForgeRegions();
    try {
      const data = await B.api(B.withSession('/api/creations'), { cache: 'no-store' });
      _creationsState = data;
      _wondersCache = Array.isArray(data && data.wonders) ? data.wonders : [];
      renderCreations(data);
      renderWondersOnMap();
    } catch (err) {
      B.showError('加载造物工坊失败：' + err.message);
    }
  }

  function renderCreations(data) {
    const wEl = $('wonderList');
    if (wEl) {
      wEl.textContent = '';
      const wonders = (data && Array.isArray(data.wonders)) ? data.wonders : [];
      if (wonders.length === 0) setListEmpty(wEl, '尚无已建奇观');
      for (const w of wonders) {
        const bonuses = `防+${w.defenseBonus || 0}% 粮+${w.foodBonus || 0} 产+${w.prodBonus || 0} 科+${w.scienceBonus || 0} 文+${w.cultureBonus || 0}`;
        appendCard(wEl, `${w.name}（${w.regionName || ('区域' + w.regionId)}）`, `Y${w.builtYear ?? '?'} · ${civNameById(w.ownerCivId)}`, `${bonuses} · ${w.summary || ''}`);
      }
    }

    const dEl = $('doctrineList');
    if (dEl) {
      dEl.textContent = '';
      const docs = (data && Array.isArray(data.doctrines)) ? data.doctrines : [];
      if (docs.length === 0) setListEmpty(dEl, '尚无教派或法典');
      for (const d of docs) {
        const followerText = d.followers && typeof d.followers === 'object'
          ? (Object.entries(d.followers).map(([id, v]) => `${civNameById(id)} ${v}%`).join(' / ') || '暂无')
          : String(d.followers ?? 0);
        const meta = `${d.kind} · ${civNameById(d.ownerCivId)} · 传播 ${followerText}`;
        appendCard(dEl, d.name, meta, `${d.tenet || ''} ${d.summary ? '｜' + d.summary : ''}`);
      }
    }

    const uEl = $('unitList');
    if (uEl) {
      uEl.textContent = '';
      const units = (data && Array.isArray(data.units)) ? data.units : [];
      if (units.length === 0) setListEmpty(uEl, '尚无自定义兵种');
      for (const u of units) {
        const spec = `攻+${u.attackBonus || 0}% 防+${u.defenseBonus || 0}%${u.terrainSpecialty ? ' · 专精' + u.terrainSpecialty : ''}${u.ignoreMoveAttrition ? ' · 无视行军损耗' : ''}`;
        appendCard(uEl, u.name, `Y${u.builtYear ?? '?'} · ${civNameById(u.ownerCivId)}`, `${spec} · ${u.summary || ''}`);
      }
    }
  }

  async function submitWonder() {
    const regionId = Number($('wonderRegionId')?.value || 0);
    const name = $('wonderName')?.value.trim() || '';
    const description = $('wonderDesc')?.value.trim() || '';
    if (!regionId || !name) { B.showError('请选择己方区域并输入奇观名称'); return; }
    const btn = $('wonderForgeBtn');
    if (btn) btn.disabled = true;
    try {
      const res = await B.post('/api/creations/wonder', sessionBody({ regionId, name, description }));
      if (res && res.ok) {
        $('wonderName').value = '';
        $('wonderDesc').value = '';
        B.showNotice(res.message || `奇观【${name}】落成！`, 3500);
        await Promise.all([loadCreations(), B.refresh()]);
      } else {
        B.showError((res && (res.message || res.error)) || '奇观建造失败');
      }
    } catch (err) {
      B.showError('奇观建造失败：' + err.message);
    } finally {
      if (btn) btn.disabled = false;
    }
  }

  async function submitDoctrine() {
    const kind = $('doctrineKind')?.value || 'RELIGION';
    const name = $('doctrineName')?.value.trim() || '';
    const tenet = $('doctrineTenet')?.value.trim() || '';
    if (!name || !tenet) { B.showError('请填写名称与核心教义/条文'); return; }
    const btn = $('doctrineForgeBtn');
    if (btn) btn.disabled = true;
    try {
      const res = await B.post('/api/creations/doctrine', sessionBody({ kind, name, tenet }));
      if (res && res.ok) {
        $('doctrineName').value = '';
        $('doctrineTenet').value = '';
        B.showNotice(res.message || `【${name}】已颁行天下！`, 3500);
        await Promise.all([loadCreations(), B.refresh()]);
      } else {
        B.showError((res && (res.message || res.error)) || '创教/立法失败');
      }
    } catch (err) {
      B.showError('创教/立法失败：' + err.message);
    } finally {
      if (btn) btn.disabled = false;
    }
  }

  async function submitUnit() {
    const name = $('unitName')?.value.trim() || '';
    const concept = $('unitConcept')?.value.trim() || '';
    if (!name || !concept) { B.showError('请填写兵种名称与设计概念'); return; }
    const btn = $('unitForgeBtn');
    if (btn) btn.disabled = true;
    try {
      const res = await B.post('/api/creations/unit', sessionBody({ name, concept }));
      if (res && res.ok) {
        $('unitName').value = '';
        $('unitConcept').value = '';
        B.showNotice(res.message || `自定义兵种【${name}】整编完成！`, 3500);
        await Promise.all([loadCreations(), B.refresh()]);
      } else {
        B.showError((res && (res.message || res.error)) || '兵种审定未通过');
      }
    } catch (err) {
      B.showError('兵种研发失败：' + err.message);
    } finally {
      if (btn) btn.disabled = false;
    }
  }

  async function openForgeModal(tabKey) {
    const modal = $('forgeModal');
    if (!modal) return;
    modal.hidden = false;
    switchForgeTab(tabKey || 'wonder');
    await loadCreations();
  }

  // ==================== 事件绑定与启动 ====================

  function bindExpansion() {
    $('openIntrigueModal')?.addEventListener('click', () => openIntrigueModal('neg'));
    $('closeIntrigueModal')?.addEventListener('click', () => { $('intrigueModal').hidden = true; });
    $('intrigueModal')?.addEventListener('click', (e) => { if (e.target === $('intrigueModal')) $('intrigueModal').hidden = true; });

    $('openForgeModal')?.addEventListener('click', () => openForgeModal('wonder'));
    $('closeForgeModal')?.addEventListener('click', () => { $('forgeModal').hidden = true; });
    $('forgeModal')?.addEventListener('click', (e) => { if (e.target === $('forgeModal')) $('forgeModal').hidden = true; });

    // 从领袖外交浮层一键直达谈判桌
    $('ldpNegotiate')?.addEventListener('click', () => {
      const target = B.getDipTargetCiv && B.getDipTargetCiv();
      if (B.closeLeaderDipPopover) B.closeLeaderDipPopover();
      openIntrigueModal('neg', target ? target.id : null);
    });

    document.querySelectorAll('[data-itab]').forEach((btn) => {
      btn.addEventListener('click', () => switchIntrigueTab(btn.dataset.itab));
    });
    document.querySelectorAll('[data-ftab]').forEach((btn) => {
      btn.addEventListener('click', () => switchForgeTab(btn.dataset.ftab));
    });

    $('negTargetCiv')?.addEventListener('change', () => { renderOfferBox(null); loadIntrigueState(); });
    $('negSendBtn')?.addEventListener('click', sendNegotiation);
    $('negMessageInput')?.addEventListener('keydown', (e) => { if (e.key === 'Enter') { e.preventDefault(); sendNegotiation(); } });

    $('pactSubmitBtn')?.addEventListener('click', submitSecretPact);
    $('diaryLoadBtn')?.addEventListener('click', loadTargetDiary);

    $('spyMissionType')?.addEventListener('change', syncSpyMissionFields);
    $('spyTargetCiv')?.addEventListener('change', updateSpyIntelBadge);
    $('spyRunBtn')?.addEventListener('click', executeEspionage);

    $('wonderForgeBtn')?.addEventListener('click', submitWonder);
    $('doctrineForgeBtn')?.addEventListener('click', submitDoctrine);
    $('unitForgeBtn')?.addEventListener('click', submitUnit);

    document.addEventListener('keydown', (e) => {
      if (e.key !== 'Escape') return;
      if ($('intrigueModal') && !$('intrigueModal').hidden) $('intrigueModal').hidden = true;
      else if ($('forgeModal') && !$('forgeModal').hidden) $('forgeModal').hidden = true;
    });

    B.registerMapOverlay(renderWondersOnMap);
    refreshCreationsSilent();
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', bindExpansion);
  } else {
    bindExpansion();
  }
})();
