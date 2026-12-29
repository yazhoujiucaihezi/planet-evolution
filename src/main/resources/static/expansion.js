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
          const myName = civNameById(B.getPlayerCivId ? B.getPlayerCivId() : null);
          const isPlayer = h.fromPlayer === true
            || (h.speakerCivId && B.getPlayerCivId && Number(h.speakerCivId) === Number(B.getPlayerCivId()))
            || role === 'player' || role === 'user'
            || (myName && h.speaker === myName);
          const div = document.createElement('div');
          div.className = 'exp-msg ' + (isPlayer ? 'player' : 'ai');
          const rl = document.createElement('div');
          rl.className = 'exp-msg-role';
          rl.textContent = isPlayer
            ? (`${h.speaker || '我方使节'}`)
            : (`${h.speaker || civNameById($('negTargetCiv')?.value)}${h.mood ? ` · ${h.mood}` : ''}`);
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
            t.partyNames || `${civNameById(t.civA)} ⇄ ${civNameById(t.civB)}`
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
            (p.formedYear ?? p.createdYear) ? `Y${p.formedYear ?? p.createdYear}` : '',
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
        const cred = typeof res.credibility === 'number' ? res.credibility : null;
        const credTag = cred === null ? '' : ` · 国际信誉 ${cred}/100`;
        if (status) {
          status.textContent = `已解锁【${civNameById(civId)}】秘密日记${credTag}`;
          if (cred !== null) {
            status.style.color = cred >= 75 ? '#73d18d' : (cred >= 45 ? '#e8be6b' : '#ff6b6b');
          } else {
            status.style.color = '';
          }
        }
        if (res.consolidatedMemory && String(res.consolidatedMemory).trim()) {
          appendCard(list, '📜 长期战略档案', '记忆压缩', String(res.consolidatedMemory).trim());
        }
        const entries = Array.isArray(res.entries) ? res.entries : [];
        if (entries.length === 0 && !res.consolidatedMemory) setListEmpty(list, '对方暂无秘密日记记录');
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

  // ==================== Wave 2：#8 朝堂内阁 / #9 活人伟人 ====================

  let _routesCache = [];
  let _campaignsCache = [];

  const REGIME_LABELS = {
    AUTOCRACY: '君主专制',
    THREE_DEPARTMENTS: '三省六部',
    REPUBLIC: '议会共和',
    THEOCRACY: '神权政治',
  };
  const ROLE_LABELS = {
    GENERAL: '武将',
    CHANCELLOR: '文官',
    SCHOLAR: '学者',
    MERCHANT: '商部',
    SCIENTIST: '学者',
    GOVERNOR: '总督',
    ENVOY: '使节',
  };

  function makeMeterRow(label, value, max, cls, suffix) {
    const pct = Math.max(0, Math.min(100, (Number(value) || 0) / (max || 100) * 100));
    const row = document.createElement('div');
    row.className = 'exp-meter-row';
    const lbl = document.createElement('span');
    lbl.textContent = label;
    const track = document.createElement('div');
    track.className = 'exp-meter-track';
    const fill = document.createElement('div');
    fill.className = `exp-meter-fill ${cls}`;
    fill.style.width = `${pct}%`;
    track.appendChild(fill);
    const val = document.createElement('span');
    val.textContent = suffix || `${Math.round(Number(value) || 0)} / ${max || 100}`;
    row.appendChild(lbl);
    row.appendChild(track);
    row.appendChild(val);
    return row;
  }

  function regionNameById(id) {
    const r = (B.getLastRegions() || []).find((x) => x && x.id === Number(id));
    return r ? r.name : ('区域' + id);
  }

  function switchCourtTab(tabKey) {
    document.querySelectorAll('[data-ctab]').forEach((btn) => {
      btn.classList.toggle('active', btn.dataset.ctab === tabKey);
    });
    $('courtPaneCabinet').hidden = tabKey !== 'cabinet';
    $('courtPaneHeroes').hidden = tabKey !== 'heroes';
  }

  async function loadCourtData() {
    try {
      const data = await B.api(B.withSession('/api/court'), { cache: 'no-store' });
      renderCourt(data);
    } catch (err) {
      B.showError('加载朝堂数据失败：' + err.message);
    }
  }

  function renderCourt(data) {
    const regSel = $('courtRegimeSelect');
    if (regSel && data && data.regime) regSel.value = data.regime;
    const hint = $('courtRegimeHint');
    if (hint) {
      const rName = REGIME_LABELS[data && data.regime] || (data && data.regime) || '-';
      hint.textContent = `当前政体：${rName}${data && data.regimeDesc ? ' · ' + data.regimeDesc : ''}`;
    }

    const mGrid = $('courtMinistersGrid');
    if (mGrid) {
      mGrid.textContent = '';
      const ministers = (data && Array.isArray(data.ministers)) ? data.ministers : [];
      if (ministers.length === 0) setListEmpty(mGrid, '暂无大臣数据');
      for (const m of ministers) {
        const card = document.createElement('div');
        card.className = 'exp-subcard';
        const top = document.createElement('div');
        top.className = 'exp-item-title';
        const nm = document.createElement('span');
        nm.textContent = `${m.name || '大臣'}（${ROLE_LABELS[m.role] || m.role}）`;
        const st = document.createElement('span');
        st.className = 'exp-item-meta';
        st.textContent = m.stance || m.status || '';
        top.appendChild(nm);
        top.appendChild(st);
        card.appendChild(top);
        card.appendChild(makeMeterRow('忠诚度', m.loyalty ?? 50, 100, 'loyalty', `${m.loyalty ?? 50}%`));
        mGrid.appendChild(card);
      }
    }

    const pList = $('courtProposalsList');
    if (pList) {
      pList.textContent = '';
      const proposals = (data && Array.isArray(data.proposals)) ? data.proposals : [];
      if (proposals.length === 0) setListEmpty(pList, '当前暂无待议内阁提案（每 10 年朝会拟定）');
      for (const p of proposals) {
        const card = document.createElement('div');
        card.className = 'exp-item-card';
        const top = document.createElement('div');
        top.className = 'exp-item-title';
        const t = document.createElement('span');
        t.textContent = `${p.title || '提案'} · ${p.ministerName || ROLE_LABELS[p.ministerRole] || ''}`;
        const meta = document.createElement('span');
        meta.className = 'exp-item-meta';
        meta.textContent = p.rivalRole ? `反对方：${ROLE_LABELS[p.rivalRole] || p.rivalRole}` : '';
        top.appendChild(t);
        top.appendChild(meta);
        card.appendChild(top);
        const body = document.createElement('div');
        body.textContent = p.summary || '';
        card.appendChild(body);
        const actions = document.createElement('div');
        actions.className = 'exp-card-actions';
        const btn = document.createElement('button');
        btn.type = 'button';
        btn.className = 'btn-primary-gold';
        btn.textContent = '采纳提案';
        btn.addEventListener('click', () => adoptCabinetProposal(p));
        actions.appendChild(btn);
        card.appendChild(actions);
        pList.appendChild(card);
      }
    }
  }

  async function submitCourtRegime() {
    const regime = $('courtRegimeSelect')?.value || 'AUTOCRACY';
    try {
      const res = await B.post('/api/court/regime', sessionBody({ regime }));
      if (res && res.ok) {
        B.showNotice(res.message || `已改制为${REGIME_LABELS[regime] || regime}`, 3000);
        await Promise.all([loadCourtData(), B.refresh()]);
      } else {
        B.showError((res && (res.message || res.error)) || '改制失败');
      }
    } catch (err) {
      B.showError('改制请求失败：' + err.message);
    }
  }

  async function adoptCabinetProposal(p) {
    try {
      const res = await B.post('/api/court/proposal/adopt', sessionBody({ proposalId: p.id }));
      if (res && res.ok) {
        B.showNotice(res.message || `已采纳「${p.title}」`, 3500);
        await Promise.all([loadCourtData(), B.refresh()]);
      } else {
        B.showError((res && (res.message || res.error)) || '采纳提案失败');
      }
    } catch (err) {
      B.showError('采纳提案失败：' + err.message);
    }
  }

  async function loadHeroesData() {
    try {
      const data = await B.api(B.withSession('/api/heroes'), { cache: 'no-store' });
      renderHeroes(data);
    } catch (err) {
      B.showError('加载伟人名录失败：' + err.message);
    }
  }

  function renderHeroes(data) {
    const list = $('heroesList');
    if (!list) return;
    list.textContent = '';
    const heroes = Array.isArray(data) ? data : ((data && Array.isArray(data.heroes)) ? data.heroes : []);
    if (heroes.length === 0) {
      setListEmpty(list, '暂无伟人记录，可点击上方礼聘伟人或等待时代孕育。');
      return;
    }

    const myId = B.getPlayerCivId();
    const myRegions = (B.getLastRegions() || []).filter((r) => r && r.ownerCivId === myId);
    const otherCivs = aliveCivs(true);

    for (const h of heroes) {
      const card = document.createElement('div');
      card.className = 'exp-item-card';
      const top = document.createElement('div');
      top.className = 'exp-item-title';
      const nm = document.createElement('span');
      nm.textContent = `${h.name || '伟人'} · ${ROLE_LABELS[h.role] || h.role}${h.alive === false ? '（已陨落）' : ''}`;
      const meta = document.createElement('span');
      meta.className = 'exp-item-meta';
      const loc = h.assignedRegionId ? `驻地：${regionNameById(h.assignedRegionId)}` : (h.assignedCivId ? `出使：${civNameById(h.assignedCivId)}` : '待命');
      meta.textContent = `生于 Y${h.birthYear ?? '?'} · ${loc}`;
      top.appendChild(nm);
      top.appendChild(meta);
      card.appendChild(top);

      const bio = document.createElement('div');
      bio.textContent = `${h.traits ? '[' + h.traits + '] ' : ''}${h.biography || ''}`;
      card.appendChild(bio);

      if (h.alive !== false && (!myId || h.ownerCivId === myId)) {
        const actions = document.createElement('div');
        actions.className = 'exp-card-actions';
        const sel = document.createElement('select');
        if (h.role === 'ENVOY') {
          fillSelect(sel, otherCivs, (c) => c.id, (c) => `出使 ${c.name}`, h.assignedCivId);
        } else {
          fillSelect(sel, myRegions, (r) => r.id, (r) => `驻守 ${r.name}`, h.assignedRegionId);
        }
        const assignBtn = document.createElement('button');
        assignBtn.type = 'button';
        assignBtn.textContent = '派驻';
        assignBtn.addEventListener('click', () => {
          const val = Number(sel.value || 0);
          if (!val) return;
          const body = h.role === 'ENVOY' ? { targetCivId: val } : { regionId: val };
          assignHero(h.id, body);
        });
        actions.appendChild(sel);
        actions.appendChild(assignBtn);
        card.appendChild(actions);
      }
      list.appendChild(card);
    }
  }

  async function recruitHero() {
    const role = $('heroRecruitRole')?.value || 'GENERAL';
    try {
      const res = await B.post('/api/heroes/recruit', sessionBody({ role }));
      if (res && res.ok) {
        B.showNotice(res.message || '伟人已应召入朝！', 3500);
        await Promise.all([loadHeroesData(), B.refresh()]);
      } else {
        B.showError((res && (res.message || res.error)) || '礼聘伟人失败');
      }
    } catch (err) {
      B.showError('礼聘伟人失败：' + err.message);
    }
  }

  async function assignHero(heroId, targetBody) {
    try {
      const res = await B.post(`/api/heroes/${encodeURIComponent(heroId)}/assign`, sessionBody(targetBody));
      if (res && res.ok) {
        B.showNotice(res.message || '派驻成功', 2500);
        await loadHeroesData();
      } else {
        B.showError((res && (res.message || res.error)) || '派驻失败');
      }
    } catch (err) {
      B.showError('派驻失败：' + err.message);
    }
  }

  async function openCourtModal(tabKey) {
    const modal = $('courtModal');
    if (!modal) return;
    modal.hidden = false;
    switchCourtTab(tabKey || 'cabinet');
    await Promise.all([loadCourtData(), loadHeroesData()]);
  }

  // ==================== Wave 2：#11 丝绸之路商路 / #12 气候与超级工程 ====================

  function switchTgTab(tabKey) {
    document.querySelectorAll('[data-tgtab]').forEach((btn) => {
      btn.classList.toggle('active', btn.dataset.tgtab === tabKey);
    });
    $('tgPaneTrade').hidden = tabKey !== 'trade';
    $('tgPaneGeo').hidden = tabKey !== 'geo';
  }

  function populateTradeGeoSelectors() {
    const myId = B.getPlayerCivId();
    const allExplored = (B.getLastRegions() || []).filter((r) => r && r.explored !== false);
    const myRegions = allExplored.filter((r) => r.ownerCivId === myId);
    fillSelect($('tradeFromRegion'), myRegions, (r) => r.id, (r) => r.name);
    fillSelect($('tradeToRegion'), allExplored, (r) => r.id, (r) => `${r.name}${r.ownerCivName ? ' · ' + r.ownerCivName : ''}`);
    fillSelect($('geoRegionId'), allExplored, (r) => r.id, (r) => `${r.name}（${r.terrainLabel || r.terrain || ''}）`);
    fillSelect($('geoTargetRegionId'), allExplored, (r) => r.id, (r) => `${r.name}（${r.terrainLabel || r.terrain || ''}）`);
    syncGeoFields();
  }

  function syncGeoFields() {
    const t = $('geoProjectType')?.value || 'CANAL';
    const wrap = $('geoTargetWrap');
    if (wrap) wrap.hidden = (t === 'GREENING' || t === 'REFOREST' || t === 'CLEAN_ENERGY');
  }

  function renderTradeRoutesOnMap() {
    const layer = $('tradeRouteLayer');
    if (!layer) return;
    layer.textContent = '';
    if (!Array.isArray(_routesCache) || _routesCache.length === 0) return;

    for (const r of _routesCache) {
      if (!r || r.active === false) continue;
      const from = B.getRegionCenter(Number(r.fromRegionId));
      const to = B.getRegionCenter(Number(r.toRegionId));
      if (!from || !to) continue;
      const mx = (from.x + to.x) / 2;
      const my = (from.y + to.y) / 2;
      const dx = to.x - from.x;
      const dy = to.y - from.y;
      const len = Math.hypot(dx, dy) || 1;
      const curve = Math.min(len * 0.22, 36);
      const cx = mx + (-dy / len) * curve;
      const cy = my + (dx / len) * curve;

      const path = document.createElementNS(SVG_NS, 'path');
      path.setAttribute('class', 'trade-route-curve');
      path.setAttribute('d', `M ${from.x} ${from.y} Q ${cx} ${cy} ${to.x} ${to.y}`);
      layer.appendChild(path);
    }
  }

  async function loadTradeData() {
    try {
      const data = await B.api(B.withSession('/api/trade/routes'), { cache: 'no-store' });
      const routes = Array.isArray(data) ? data : ((data && Array.isArray(data.routes)) ? data.routes : []);
      _routesCache = routes;
      renderTradeRoutes(routes, data && data.scarcityNote);
      renderTradeRoutesOnMap();
    } catch (err) {
      B.showError('加载商路数据失败：' + err.message);
    }
  }

  function renderTradeRoutes(routes, scarcityNote) {
    const scBox = $('tradeScarcityBox');
    if (scBox) {
      if (scarcityNote) {
        scBox.textContent = String(scarcityNote);
        scBox.hidden = false;
      } else {
        scBox.hidden = true;
      }
    }

    const list = $('tradeRoutesList');
    if (!list) return;
    list.textContent = '';
    if (!routes || routes.length === 0) {
      setListEmpty(list, '暂无活跃商路');
      return;
    }

    const myId = B.getPlayerCivId();
    for (const r of routes) {
      const card = document.createElement('div');
      card.className = 'exp-item-card';
      const top = document.createElement('div');
      top.className = 'exp-item-title';
      const t = document.createElement('span');
      t.textContent = `${regionNameById(r.fromRegionId)} ⇄ ${regionNameById(r.toRegionId)}`;
      const meta = document.createElement('span');
      meta.className = 'exp-item-meta';
      meta.textContent = `${r.active === false ? '已中断' : '年收益 +' + (r.valuePerYear ?? 0)}`;
      top.appendChild(t);
      top.appendChild(meta);
      card.appendChild(top);
      const b = document.createElement('div');
      b.textContent = `经营方：${civNameById(r.ownerCivId)}${r.partnerCivId ? ' · 贸易伙伴：' + civNameById(r.partnerCivId) : ''}`;
      card.appendChild(b);

      const actions = document.createElement('div');
      actions.className = 'exp-card-actions';
      if (myId && r.ownerCivId === myId) {
        const delBtn = document.createElement('button');
        delBtn.type = 'button';
        delBtn.textContent = '撤销商路';
        delBtn.addEventListener('click', () => deleteTradeRoute(r.id));
        actions.appendChild(delBtn);
      } else if (r.active !== false) {
        const raidBtn = document.createElement('button');
        raidBtn.type = 'button';
        raidBtn.className = 'btn-war-sm';
        raidBtn.textContent = '劫掠商队';
        raidBtn.addEventListener('click', () => raidTradeRoute(r.id));
        actions.appendChild(raidBtn);
      }
      if (actions.children.length > 0) card.appendChild(actions);
      list.appendChild(card);
    }
  }

  async function createTradeRoute() {
    const fromRegionId = Number($('tradeFromRegion')?.value || 0);
    const toRegionId = Number($('tradeToRegion')?.value || 0);
    if (!fromRegionId || !toRegionId || fromRegionId === toRegionId) {
      B.showError('请选择不同的起点与终点区域');
      return;
    }
    try {
      const res = await B.post('/api/trade/route', sessionBody({ fromRegionId, toRegionId }));
      if (res && res.ok) {
        B.showNotice(res.message || '商路已开辟！', 3000);
        await Promise.all([loadTradeData(), B.refresh()]);
      } else {
        B.showError((res && (res.message || res.error)) || '开辟商路失败');
      }
    } catch (err) {
      B.showError('开辟商路失败：' + err.message);
    }
  }

  async function deleteTradeRoute(id) {
    try {
      const res = await B.api(B.withSession(`/api/trade/route/${encodeURIComponent(id)}`), { method: 'DELETE' });
      if (res && res.ok) {
        B.showNotice(res.message || '已撤销商路', 2500);
        await loadTradeData();
      } else {
        B.showError((res && (res.message || res.error)) || '撤销商路失败');
      }
    } catch (err) {
      B.showError('撤销商路失败：' + err.message);
    }
  }

  async function raidTradeRoute(id) {
    try {
      const res = await B.post('/api/trade/raid', sessionBody({ routeId: id }));
      if (res && res.ok) {
        B.showNotice(res.message || '商队劫掠成功！', 3000);
        await Promise.all([loadTradeData(), B.refresh()]);
      } else {
        B.showError((res && (res.message || res.error)) || '劫掠失败');
      }
    } catch (err) {
      B.showError('劫掠失败：' + err.message);
    }
  }

  async function loadGeoData() {
    try {
      const data = await B.api(B.withSession('/api/geo/state'), { cache: 'no-store' });
      const warming = Math.max(0, Math.min(100, Number(data && data.globalWarmingIndex) || 0));
      const bar = $('geoWarmingBar');
      const txt = $('geoWarmingText');
      if (bar) bar.style.width = `${warming}%`;
      if (txt) txt.textContent = `${warming} / 100`;
      const tEl = $('geoTempText');
      if (tEl) tEl.textContent = `${Number(data && typeof data.temperature === 'number' ? data.temperature : 15.0).toFixed(1)}°C`;
      const pEl = $('geoPhaseBadge');
      if (pEl) pEl.textContent = (data && data.climatePhaseLabel) || '气候温和';
      const cEl = $('geoCarbonText');
      if (cEl) cEl.textContent = `${Math.round(Number(data && typeof data.carbonLevel === 'number' ? data.carbonLevel : 280))} ppm`;
      const hEl = $('geoHabText');
      if (hEl) hEl.textContent = Number(data && typeof data.habitability === 'number' ? data.habitability : 1.0).toFixed(2);
      const aEl = $('geoAnomalyBadge');
      if (aEl) {
        const anom = (data && data.activeAnomaly) || '';
        const left = Number(data && data.anomalyYearsLeft) || 0;
        aEl.textContent = anom ? `活跃异象：${anom}${left > 0 ? `（剩余 ${left} 年）` : ''}` : '当前无自然气候异象';
      }
      const wb = $('geoWinterBadge');
      if (wb) {
        const yrs = Number(data && data.nuclearWinterYears) || 0;
        wb.textContent = yrs > 0 ? `☢ 核冬天持续中：剩余 ${yrs} 年（粮食减产）` : '当前无核冬天影响';
      }
      const list = $('geoProjectsList');
      if (list) {
        list.textContent = '';
        const projects = (data && Array.isArray(data.projects)) ? data.projects : [];
        if (projects.length === 0) setListEmpty(list, '尚无已竣工超级工程');
        for (const p of projects) {
          const desc = p.targetRegionId
            ? `${regionNameById(p.regionId)} ⇄ ${regionNameById(p.targetRegionId)}`
            : regionNameById(p.regionId);
          appendCard(list, `${p.type || '工程'} · ${desc}`, p.builtYear ? `Y${p.builtYear}` : '', p.summary || '');
        }
      }
    } catch (err) {
      B.showError('加载气候工程数据失败：' + err.message);
    }
  }

  async function buildGeoProject() {
    const projectType = $('geoProjectType')?.value || 'CANAL';
    const regionId = Number($('geoRegionId')?.value || 0);
    const singleRegion = projectType === 'GREENING' || projectType === 'REFOREST' || projectType === 'CLEAN_ENERGY';
    const targetRegionId = singleRegion ? null : Number($('geoTargetRegionId')?.value || 0);
    if (!regionId) { B.showError('请选择工程区域'); return; }
    if (!singleRegion && (!targetRegionId || targetRegionId === regionId)) {
      B.showError('运河/跨海大桥需要两个不同区域');
      return;
    }
    try {
      const res = await B.post('/api/geo/project', sessionBody({ projectType, regionId, targetRegionId }));
      if (res && res.ok) {
        B.showNotice(res.message || '超级工程竣工！', 3500);
        await Promise.all([loadGeoData(), B.refresh()]);
      } else {
        B.showError((res && (res.message || res.error)) || '工程立项失败');
      }
    } catch (err) {
      B.showError('工程建造失败：' + err.message);
    }
  }

  async function openTradeGeoModal(tabKey) {
    const modal = $('tradeGeoModal');
    if (!modal) return;
    modal.hidden = false;
    switchTgTab(tabKey || 'trade');
    populateTradeGeoSelectors();
    await Promise.all([loadTradeData(), loadGeoData()]);
  }

  // ==================== Wave 2：#13 战线司令部（多回合行军与围城） ====================

  function renderCampaignsOnMap() {
    const layer = $('campaignLayer');
    if (!layer) return;
    layer.textContent = '';
    if (!Array.isArray(_campaignsCache) || _campaignsCache.length === 0) return;

    for (const c of _campaignsCache) {
      if (!c || c.status !== 'ACTIVE') continue;
      const from = B.getRegionCenter(Number(c.fromRegionId));
      const to = B.getRegionCenter(Number(c.targetRegionId));
      if (!from || !to) continue;

      const path = document.createElementNS(SVG_NS, 'path');
      path.setAttribute('class', 'campaign-arrow-line');
      path.setAttribute('d', `M ${from.x} ${from.y} L ${to.x} ${to.y}`);
      layer.appendChild(path);

      const mx = (from.x + to.x) / 2;
      const my = (from.y + to.y) / 2;
      const bg = document.createElementNS(SVG_NS, 'rect');
      bg.setAttribute('x', String(mx - 10));
      bg.setAttribute('y', String(my - 4.6));
      bg.setAttribute('width', '20');
      bg.setAttribute('height', '9.2');
      bg.setAttribute('rx', '4.6');
      bg.setAttribute('class', 'campaign-badge-bg');
      layer.appendChild(bg);

      const txt = document.createElementNS(SVG_NS, 'text');
      txt.setAttribute('x', String(mx));
      txt.setAttribute('y', String(my + 1.8));
      txt.setAttribute('text-anchor', 'middle');
      txt.setAttribute('class', 'campaign-badge-txt');
      txt.textContent = `${Math.round(Number(c.siegeProgress) || 0)}%`;
      layer.appendChild(txt);
    }
  }

  function populateWarSelectors() {
    const myId = B.getPlayerCivId();
    const allExplored = (B.getLastRegions() || []).filter((r) => r && r.explored !== false);
    const myRegions = allExplored.filter((r) => r.ownerCivId === myId);
    fillSelect($('warFromRegion'), myRegions, (r) => r.id, (r) => r.name);
    fillSelect($('warTargetRegion'), allExplored.filter((r) => r.ownerCivId !== myId), (r) => r.id, (r) => `${r.name}${r.ownerCivName ? ' · ' + r.ownerCivName : ' · 无主'}`);
  }

  async function loadWarData() {
    populateWarSelectors();
    try {
      const data = await B.api(B.withSession('/api/war/campaigns'), { cache: 'no-store' });
      const list = Array.isArray(data) ? data : ((data && Array.isArray(data.campaigns)) ? data.campaigns : []);
      _campaignsCache = list;
      renderWarCampaigns(list);
      renderCampaignsOnMap();
    } catch (err) {
      B.showError('加载战线数据失败：' + err.message);
    }
  }

  function renderWarCampaigns(campaigns) {
    const list = $('warCampaignsList');
    if (!list) return;
    list.textContent = '';
    if (!campaigns || campaigns.length === 0) {
      setListEmpty(list, '当前暂无进行中或历史战线');
      return;
    }

    for (const c of campaigns) {
      const card = document.createElement('div');
      card.className = 'exp-item-card';
      const top = document.createElement('div');
      top.className = 'exp-item-title';
      const t = document.createElement('span');
      t.textContent = `${regionNameById(c.fromRegionId)} → ${regionNameById(c.targetRegionId)}`;
      const meta = document.createElement('span');
      meta.className = 'exp-item-meta';
      meta.textContent = `${c.status || 'ACTIVE'} · 始于 Y${c.startYear ?? '?'}`;
      top.appendChild(t);
      top.appendChild(meta);
      card.appendChild(top);
      card.appendChild(makeMeterRow('补给线', c.supply ?? 0, 100, 'supply', `${Math.round(Number(c.supply) || 0)}%`));
      card.appendChild(makeMeterRow('围城度', c.siegeProgress ?? 0, 100, 'siege', `${Math.round(Number(c.siegeProgress) || 0)}%`));

      if (c.status === 'ACTIVE') {
        const actions = document.createElement('div');
        actions.className = 'exp-card-actions';
        const ops = [
          { key: 'REINFORCE', label: '增援推进' },
          { key: 'CUT_SUPPLY', label: '断敌补给' },
          { key: 'SCORCHED_EARTH', label: '焦土强攻', cls: 'btn-war-sm' },
          { key: 'TRUCE', label: '停战撤军' },
        ];
        for (const op of ops) {
          const btn = document.createElement('button');
          btn.type = 'button';
          btn.textContent = op.label;
          if (op.cls) btn.className = op.cls;
          btn.addEventListener('click', () => runCampaignAction(c.id, op.key));
          actions.appendChild(btn);
        }
        card.appendChild(actions);
      }
      list.appendChild(card);
    }
  }

  async function launchCampaign() {
    const fromRegionId = Number($('warFromRegion')?.value || 0);
    const targetRegionId = Number($('warTargetRegion')?.value || 0);
    if (!fromRegionId || !targetRegionId) { B.showError('请选择出击基地与围城目标'); return; }
    try {
      const res = await B.post('/api/war/campaign', sessionBody({ fromRegionId, targetRegionId }));
      if (res && res.ok) {
        B.showNotice(res.message || '战役已发起！', 3500);
        await Promise.all([loadWarData(), B.refresh()]);
      } else {
        B.showError((res && (res.message || res.error)) || '发起战役失败');
      }
    } catch (err) {
      B.showError('发起战役失败：' + err.message);
    }
  }

  async function runCampaignAction(campaignId, action) {
    try {
      const res = await B.post(`/api/war/campaign/${encodeURIComponent(campaignId)}/action`, sessionBody({ action }));
      if (res && res.ok) {
        B.showNotice(res.message || '战线指令已执行', 3000);
        await Promise.all([loadWarData(), B.refresh()]);
      } else {
        B.showError((res && (res.message || res.error)) || '战线操作失败');
      }
    } catch (err) {
      B.showError('战线操作失败：' + err.message);
    }
  }

  async function openWarModal() {
    const modal = $('warModal');
    if (!modal) return;
    modal.hidden = false;
    await loadWarData();
  }

  async function refreshWave2OverlaysSilent() {
    try {
      const [td, wd] = await Promise.all([
        B.api(B.withSession('/api/trade/routes'), { cache: 'no-store' }).catch(() => null),
        B.api(B.withSession('/api/war/campaigns'), { cache: 'no-store' }).catch(() => null),
      ]);
      if (td) _routesCache = Array.isArray(td) ? td : ((td.routes) || []);
      if (wd) _campaignsCache = Array.isArray(wd) ? wd : ((wd.campaigns) || []);
      if (B.redrawMapOverlays) B.redrawMapOverlays();
      else { renderTradeRoutesOnMap(); renderCampaignsOnMap(); }
    } catch (e) { /* ignore */ }
  }

  // ==================== 事件绑定与启动 ====================

  function bindExpansion() {
    $('openIntrigueModal')?.addEventListener('click', () => openIntrigueModal('neg'));
    $('closeIntrigueModal')?.addEventListener('click', () => { $('intrigueModal').hidden = true; });
    $('intrigueModal')?.addEventListener('click', (e) => { if (e.target === $('intrigueModal')) $('intrigueModal').hidden = true; });

    $('openForgeModal')?.addEventListener('click', () => openForgeModal('wonder'));
    $('closeForgeModal')?.addEventListener('click', () => { $('forgeModal').hidden = true; });
    $('forgeModal')?.addEventListener('click', (e) => { if (e.target === $('forgeModal')) $('forgeModal').hidden = true; });

    $('openCourtModal')?.addEventListener('click', () => openCourtModal('cabinet'));
    $('closeCourtModal')?.addEventListener('click', () => { $('courtModal').hidden = true; });
    $('courtModal')?.addEventListener('click', (e) => { if (e.target === $('courtModal')) $('courtModal').hidden = true; });

    $('openTradeGeoModal')?.addEventListener('click', () => openTradeGeoModal('trade'));
    $('climateHudStat')?.addEventListener('click', () => openTradeGeoModal('geo'));
    $('closeTradeGeoModal')?.addEventListener('click', () => { $('tradeGeoModal').hidden = true; });
    $('tradeGeoModal')?.addEventListener('click', (e) => { if (e.target === $('tradeGeoModal')) $('tradeGeoModal').hidden = true; });

    $('openWarModal')?.addEventListener('click', openWarModal);
    $('closeWarModal')?.addEventListener('click', () => { $('warModal').hidden = true; });
    $('warModal')?.addEventListener('click', (e) => { if (e.target === $('warModal')) $('warModal').hidden = true; });

    $('ldpNegotiate')?.addEventListener('click', () => {
      const target = B.getDipTargetCiv && B.getDipTargetCiv();
      if (B.closeLeaderDipPopover) B.closeLeaderDipPopover();
      openIntrigueModal('neg', target ? target.id : null);
    });

    document.querySelectorAll('[data-itab]').forEach((btn) => btn.addEventListener('click', () => switchIntrigueTab(btn.dataset.itab)));
    document.querySelectorAll('[data-ftab]').forEach((btn) => btn.addEventListener('click', () => switchForgeTab(btn.dataset.ftab)));
    document.querySelectorAll('[data-ctab]').forEach((btn) => btn.addEventListener('click', () => switchCourtTab(btn.dataset.ctab)));
    document.querySelectorAll('[data-tgtab]').forEach((btn) => btn.addEventListener('click', () => switchTgTab(btn.dataset.tgtab)));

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

    $('courtRegimeBtn')?.addEventListener('click', submitCourtRegime);
    $('heroRecruitBtn')?.addEventListener('click', recruitHero);

    $('tradeCreateBtn')?.addEventListener('click', createTradeRoute);
    $('geoProjectType')?.addEventListener('change', syncGeoFields);
    $('geoBuildBtn')?.addEventListener('click', buildGeoProject);

  // ==================== Wave 3：#14 天道神迹 / #15 史诗天灾 / #16 四维胜利 ====================

  let _godEnabled = false;

  const VICTORY_LABELS = {
    CONQUEST: '征服胜利',
    SCIENCE: '科技胜利',
    CULTURE: '文化胜利',
    DIPLOMACY: '外交胜利',
  };

  function populateGodSelectors() {
    const regions = (B.getLastRegions() || []).filter(Boolean);
    const civs = aliveCivs(false);
    fillSelect($('godRegionId'), regions, (r) => r.id, (r) => `${r.name}${r.ownerCivName ? ' · ' + r.ownerCivName : ''}`);
    fillSelect($('godTargetCiv'), civs, (c) => c.id, (c) => c.name);
  }

  async function syncGodState() {
    try {
      const data = await B.api(B.withSession('/api/god/state'), { cache: 'no-store' });
      _godEnabled = Boolean(data && data.enabled);
      renderGodToolbar();
    } catch (e) { /* ignore */ }
  }

  function renderGodToolbar() {
    const bar = $('godToolbar');
    const toggleBtn = $('toggleGodMode');
    if (bar) bar.hidden = !_godEnabled;
    if (toggleBtn) toggleBtn.classList.toggle('active-god', _godEnabled);
    if (_godEnabled) populateGodSelectors();
  }

  async function toggleGodMode() {
    const next = !_godEnabled;
    try {
      const res = await B.post('/api/god/toggle', sessionBody({ enabled: next }));
      if (res && res.ok !== false) {
        _godEnabled = Boolean(res.enabled ?? next);
        renderGodToolbar();
        B.showNotice(_godEnabled ? '已开启天道造物主模式（点击地图区域可快捷选定目标）' : '已退出天道造物主模式', 2800);
      } else {
        B.showError((res && (res.message || res.error)) || '切换天道模式失败');
      }
    } catch (err) {
      B.showError('天道模式切换失败：' + err.message);
    }
  }

  async function castMiracle() {
    const miracleType = $('godMiracleType')?.value || 'AURA_BLESSING';
    const regionId = Number($('godRegionId')?.value || 0) || null;
    const targetCivId = Number($('godTargetCiv')?.value || 0) || null;
    const btn = $('godCastBtn');
    if (btn) btn.disabled = true;
    try {
      const res = await B.post('/api/god/miracle', sessionBody({ miracleType, regionId, targetCivId }));
      if (res && res.ok) {
        B.showNotice(res.message || '神迹已降临！', 4000);
        if (regionId) playMiracleFx(regionId, miracleType);
        await Promise.all([B.refresh(), refreshCreationsSilent(), refreshWave2OverlaysSilent(), refreshCrisisAndVictorySilent()]);
      } else {
        B.showError((res && (res.message || res.error)) || '神迹施放失败');
      }
    } catch (err) {
      B.showError('神迹请求失败：' + err.message);
    } finally {
      if (btn) btn.disabled = false;
    }
  }

  function switchCvTab(tabKey) {
    document.querySelectorAll('[data-cvtab]').forEach((btn) => {
      btn.classList.toggle('active', btn.dataset.cvtab === tabKey);
    });
    $('cvPaneCrisis').hidden = tabKey !== 'crisis';
    $('cvPaneVictory').hidden = tabKey !== 'victory';
  }

  function renderCrisisState(data) {
    const banner = $('crisisBanner');
    const bannerText = $('crisisBannerText');
    const activeText = $('crisisActiveText');
    const progWrap = $('crisisProgressWrap');
    const actions = $('crisisRespondActions');
    const betrayBtn = $('crisisBetrayBtn');

    const active = Boolean(data && (data.active || data.activeCrisis));
    const type = (data && (data.crisisType || data.type)) || '';
    const title = (data && (data.title || data.crisisName || type)) || '终局危机';
    const threat = Number(data && (data.threat ?? data.threatLevel)) || 0;
    const progress = Number(data && (data.progress ?? data.repelProgress)) || 0;
    const desc = (data && (data.description || data.message || data.summary)) || '';

    if (banner && bannerText) {
      banner.hidden = !active;
      bannerText.textContent = active ? `⚠ ${title}${threat ? ' · 威胁 ' + threat : ''}${progress ? ' · 击退 ' + progress + '%' : ''}` : '';
    }
    if (activeText) {
      activeText.textContent = active ? `${title}：${desc || '世界各国正面临生死存亡考验。'}` : '当前世界平静，尚无终局危机爆发。';
    }
    if (progWrap) {
      progWrap.textContent = '';
      progWrap.hidden = !active;
      if (active) {
        if (threat > 0) progWrap.appendChild(makeMeterRow('威胁度', threat, 100, 'crisis', `${threat}%`));
        progWrap.appendChild(makeMeterRow('击退度', progress, 100, 'victory', `${progress}%`));
      }
    }
    if (actions) actions.hidden = !active;
    if (betrayBtn) betrayBtn.hidden = type !== 'ALIEN_INVASION';
  }

  function renderVictoryState(data) {
    const winnerBox = $('victoryWinnerBox');
    const list = $('victoryTracksList');
    const shipBtn = $('launchColonyShipBtn');

    if (winnerBox) {
      winnerBox.textContent = '';
      if (data && data.winnerCivId) {
        const w = document.createElement('div');
        w.className = 'exp-offer-text';
        w.textContent = `🏆 胜者诞生：【${civNameById(data.winnerCivId)}】达成 ${data.victoryTitle || VICTORY_LABELS[data.victoryType] || data.victoryType}！`;
        winnerBox.appendChild(w);
        winnerBox.hidden = false;
      } else {
        winnerBox.hidden = true;
      }
    }

    if (list) {
      list.textContent = '';
      const tracks = (data && (data.tracks || data.progress)) || {};
      const items = Array.isArray(tracks)
        ? tracks
        : Object.keys(VICTORY_LABELS).map((k) => {
            const v = tracks[k];
            if (typeof v === 'number') return { key: k, label: VICTORY_LABELS[k], progress: v };
            if (v && typeof v === 'object') return { key: k, label: v.label || VICTORY_LABELS[k], progress: v.progress ?? 0, detail: v.detail || '' };
            return { key: k, label: VICTORY_LABELS[k], progress: Number(data && data[k.toLowerCase() + 'Progress']) || 0 };
          });
      for (const t of items) {
        const row = makeMeterRow(t.label || VICTORY_LABELS[t.key] || t.key, t.progress ?? 0, 100, 'victory', `${Math.round(Number(t.progress) || 0)}%`);
        list.appendChild(row);
        if (t.detail) {
          const hint = document.createElement('div');
          hint.className = 'exp-hint';
          hint.textContent = String(t.detail);
          list.appendChild(hint);
        }
      }
    }

    if (shipBtn) {
      const launched = Boolean(data && data.colonyShipLaunched);
      shipBtn.disabled = launched;
      shipBtn.textContent = launched ? '已发射星际殖民船' : '发射星际殖民船';
    }
  }

  async function refreshCrisisAndVictorySilent() {
    try {
      const [c, v] = await Promise.all([
        B.api(B.withSession('/api/crisis'), { cache: 'no-store' }).catch(() => null),
        B.api(B.withSession('/api/victory'), { cache: 'no-store' }).catch(() => null),
      ]);
      if (c) renderCrisisState(c);
      if (v) renderVictoryState(v);
    } catch (e) { /* ignore */ }
  }

  async function triggerCrisis(type) {
    try {
      const res = await B.post('/api/crisis/trigger', sessionBody({ type, crisisType: type }));
      if (res && res.ok !== false) {
        B.showNotice(res.message || '终局危机已降临！', 4000);
        await Promise.all([refreshCrisisAndVictorySilent(), B.refresh()]);
      } else {
        B.showError((res && (res.message || res.error)) || '触发危机失败');
      }
    } catch (err) {
      B.showError('触发危机失败：' + err.message);
    }
  }

  async function respondCrisis(response) {
    if (response === 'BETRAY_HUMANITY') {
      const ok = await B.openConfirmModal('投靠外星舰队', '确认背叛全人类成为“球奸”？全文明关系将暴跌 -80，本国民怨 +40！', '悍然投敌', '再想想');
      if (!ok) return;
    }
    try {
      const res = await B.post('/api/crisis/respond', sessionBody({ response }));
      if (res && res.ok !== false) {
        B.showNotice(res.message || '危机应对已执行！', 4000);
        await Promise.all([refreshCrisisAndVictorySilent(), B.refresh()]);
      } else {
        B.showError((res && (res.message || res.error)) || '应对失败');
      }
    } catch (err) {
      B.showError('应对危机失败：' + err.message);
    }
  }

  async function launchColonyShip() {
    try {
      const res = await B.post('/api/victory/colony-ship', sessionBody({}));
      if (res && res.ok) {
        B.showNotice(res.message || '星际殖民船已升空！', 4500);
        await Promise.all([refreshCrisisAndVictorySilent(), B.refresh()]);
      } else {
        B.showError((res && (res.message || res.error)) || '尚未达到发射条件');
      }
    } catch (err) {
      B.showError('发射殖民船失败：' + err.message);
    }
  }

  async function openCrisisVictoryModal(tabKey) {
    const modal = $('crisisVictoryModal');
    if (!modal) return;
    modal.hidden = false;
    switchCvTab(tabKey || 'crisis');
    await refreshCrisisAndVictorySilent();
  }

    $('warLaunchBtn')?.addEventListener('click', launchCampaign);

    // Wave 3 绑定
    $('toggleGodMode')?.addEventListener('click', toggleGodMode);
    $('godCloseBtn')?.addEventListener('click', toggleGodMode);
    $('godCastBtn')?.addEventListener('click', castMiracle);
    $('openCrisisVictoryModal')?.addEventListener('click', () => openCrisisVictoryModal('crisis'));
    $('crisisBannerOpenBtn')?.addEventListener('click', () => openCrisisVictoryModal('crisis'));
    $('closeCrisisVictoryModal')?.addEventListener('click', () => { $('crisisVictoryModal').hidden = true; });
    $('crisisVictoryModal')?.addEventListener('click', (e) => { if (e.target === $('crisisVictoryModal')) $('crisisVictoryModal').hidden = true; });
    document.querySelectorAll('[data-cvtab]').forEach((btn) => btn.addEventListener('click', () => switchCvTab(btn.dataset.cvtab)));
    $('triggerIceAgeBtn')?.addEventListener('click', () => triggerCrisis('ICE_AGE'));
    $('triggerAiRebellionBtn')?.addEventListener('click', () => triggerCrisis('AI_REBELLION'));
    $('triggerAlienBtn')?.addEventListener('click', () => triggerCrisis('ALIEN_INVASION'));
    $('crisisJoinCoalitionBtn')?.addEventListener('click', () => respondCrisis('JOIN_COALITION'));
    $('crisisBetrayBtn')?.addEventListener('click', () => respondCrisis('BETRAY_HUMANITY'));
    $('launchColonyShipBtn')?.addEventListener('click', launchColonyShip);

    // 天道模式下点击地图任意区域自动填选目标区域
    $('mainMap')?.addEventListener('click', (e) => {
      if (!_godEnabled) return;
      const target = e.target.closest && e.target.closest('[data-region-id]');
      if (!target || !target.dataset.regionId) return;
      const sel = $('godRegionId');
      if (sel) sel.value = String(target.dataset.regionId);
    });

  // ==================== Wave 4：#17 时光机 / #18 帝国公报 / #19 世界议会 / #20 AI 竞技场 ====================

  let _tlFrames = [];
  let _tlTimer = null;
  let _tlSpeed = 1;
  let _arenaSpectate = false;

  const COUNCIL_CODE_LABELS = {
    NUCLEAR_NON_PROLIFERATION: '核不扩散条约',
    FREE_TRADE: '全球自由贸易',
    SANCTION_HEGEMON: '联合制裁霸权国',
    CLIMATE_ACCORD: '星球气候协定',
  };

  function tlColorForCiv(civId) {
    if (!civId || civId <= 0) return null;
    if (civId === B.getPlayerCivId()) return '#c43b35';
    const palette = ['#3d7ec4', '#5869cc', '#2c93b5', '#8a5fc4', '#4b86a8', '#7a63b8'];
    return palette[Math.abs(Number(civId)) % palette.length];
  }

  function applyTimelapseFrame(index) {
    const frame = _tlFrames[index];
    if (!frame) return;
    const yr = $('tlYearLabel');
    const meta = $('tlMetaLabel');
    const slider = $('tlSlider');
    if (yr) yr.textContent = `Y${frame.year ?? 0}`;
    if (slider) slider.value = String(index);
    if (meta) meta.textContent = `${frame.era || ''} · ${frame.aliveCivs ?? 0} 国 · 人口 ${Number(frame.totalPop || 0).toLocaleString('zh-CN')}`;

    const terrainLayer = $('mapTerrainLayer');
    const tintLayer = $('mapTintLayer');
    if (!terrainLayer || !tintLayer) return;
    tintLayer.textContent = '';

    const owners = frame.regionOwners || {};
    for (const el of terrainLayer.querySelectorAll('[data-region-id]')) {
      const rid = Number(el.dataset.regionId);
      const oid = Number(owners[rid] ?? owners[String(rid)] ?? 0);
      const color = tlColorForCiv(oid);
      if (!color) continue;
      const paths = el.tagName.toLowerCase() === 'path' ? [el] : Array.from(el.querySelectorAll('path'));
      for (const p of paths) {
        const d = p.getAttribute('d');
        if (!d) continue;
        const tp = document.createElementNS(SVG_NS, 'path');
        tp.setAttribute('d', d);
        tp.setAttribute('fill', color);
        tp.setAttribute('fill-opacity', '0.62');
        tintLayer.appendChild(tp);
      }
    }
  }

  function stopTimelapsePlay() {
    if (_tlTimer !== null) {
      clearInterval(_tlTimer);
      _tlTimer = null;
    }
    const btn = $('tlPlayBtn');
    if (btn) btn.textContent = '播放';
  }

  function toggleTimelapsePlay() {
    if (_tlFrames.length === 0) return;
    if (_tlTimer !== null) { stopTimelapsePlay(); return; }
    const slider = $('tlSlider');
    const btn = $('tlPlayBtn');
    if (btn) btn.textContent = '暂停';
    const intervalMs = Math.max(160, Math.round(720 / _tlSpeed));
    _tlTimer = setInterval(() => {
      let cur = Number(slider?.value || 0);
      cur = (cur + 1) >= _tlFrames.length ? 0 : cur + 1;
      applyTimelapseFrame(cur);
    }, intervalMs);
  }

  function cycleTimelapseSpeed() {
    _tlSpeed = _tlSpeed === 1 ? 2 : (_tlSpeed === 2 ? 4 : 1);
    const btn = $('tlSpeedBtn');
    if (btn) btn.textContent = `${_tlSpeed}x`;
    if (_tlTimer !== null) { stopTimelapsePlay(); toggleTimelapsePlay(); }
  }

  async function openTimelapseBar() {
    const bar = $('timelapseBar');
    if (!bar) return;
    bar.hidden = false;
    if (B.setTimelapseActive) B.setTimelapseActive(true);
    const borderLayer = $('mapBorderLayer');
    if (borderLayer) borderLayer.style.opacity = '0.15';
    try {
      const data = await B.api('/api/history/timeline', { cache: 'no-store' });
      _tlFrames = (data && Array.isArray(data.frames)) ? data.frames : [];
      const slider = $('tlSlider');
      if (slider) {
        slider.min = '0';
        slider.max = String(Math.max(0, _tlFrames.length - 1));
        slider.value = String(Math.max(0, _tlFrames.length - 1));
      }
      if (_tlFrames.length > 0) applyTimelapseFrame(_tlFrames.length - 1);
      else if ($('tlMetaLabel')) $('tlMetaLabel').textContent = '暂无历史快照帧';
    } catch (err) {
      B.showError('加载时光机失败：' + err.message);
    }
  }

  function closeTimelapseBar() {
    stopTimelapsePlay();
    const bar = $('timelapseBar');
    if (bar) bar.hidden = true;
    if (B.setTimelapseActive) B.setTimelapseActive(false);
    const borderLayer = $('mapBorderLayer');
    if (borderLayer) borderLayer.style.opacity = '';
    if (B.invalidateMapCache) B.invalidateMapCache();
    B.refresh().catch(() => {});
  }

  function renderNewspaper(paper) {
    if (!paper) return;
    const p = paper.newspaper || paper;
    $('gazetteMeta').textContent = `第 ${p.issueNo ?? 1} 期 · Y${p.year ?? 0} · ${p.era || ''}`;
    $('gazetteHeadline').textContent = p.headline || '帝国晨报';
    $('gazetteLead').textContent = p.leadStory || '';
    $('gazetteQuote').textContent = p.quote ? `“${p.quote}”` : '';
    $('gazetteSatire').textContent = p.satire ? `【编者按】${p.satire}` : '';

    const ranksEl = $('gazetteRanks');
    ranksEl.textContent = '';
    const ranks = Array.isArray(p.topCivs) ? p.topCivs : [];
    ranks.forEach((c, i) => {
      const row = document.createElement('div');
      row.className = 'gazette-rank-row';
      const cells = [
        `#${i + 1}`,
        c.name || ('文明-' + c.id),
        `人口 ${Number(c.population || 0).toLocaleString('zh-CN')}`,
        `科技 ${c.techLevel ?? 0}`,
        `领土 ${c.regions ?? 0}`,
      ];
      for (const txt of cells) {
        const sp = document.createElement('span');
        sp.textContent = txt;
        row.appendChild(sp);
      }
      ranksEl.appendChild(row);
    });
  }

  async function openGazetteModal() {
    $('gazetteModal').hidden = false;
    try {
      const data = await B.api('/api/chronicle/newspaper', { cache: 'no-store' });
      renderNewspaper(data);
    } catch (err) {
      B.showError('加载帝国公报失败：' + err.message);
    }
  }

  async function generateNewNewspaper() {
    const btn = $('gazetteGenBtn');
    if (btn) { btn.disabled = true; btn.textContent = '排版印刷中…'; }
    try {
      const data = await B.post('/api/chronicle/newspaper/generate', {});
      renderNewspaper(data);
      B.showNotice('新一期《帝国公报》已刊发！', 2800);
    } catch (err) {
      B.showError('生成公报失败：' + err.message);
    } finally {
      if (btn) { btn.disabled = false; btn.textContent = '生成新一期公报'; }
    }
  }

  function exportChronicle(format) {
    const fmt = format === 'html' ? 'html' : 'md';
    window.open(`/api/chronicle/export?format=${encodeURIComponent(fmt)}`, '_blank', 'noopener');
  }

  function syncCouncilFields() {
    const code = $('councilCodeSelect')?.value || '';
    const wrap = $('councilTargetWrap');
    if (wrap) wrap.hidden = code !== 'SANCTION_HEGEMON';
  }

  function renderCouncil(data) {
    const polEl = $('councilPoliciesList');
    if (polEl) {
      polEl.textContent = '';
      const policies = (data && Array.isArray(data.activePolicies)) ? data.activePolicies : [];
      if (policies.length === 0) setListEmpty(polEl, '尚无已通过的全球法案');
      for (const p of policies) {
        const title = typeof p === 'string' ? (COUNCIL_CODE_LABELS[p] || p) : (COUNCIL_CODE_LABELS[p.code] || p.title || p.code);
        const body = typeof p === 'string' ? '' : (p.summary || p.description || (p.targetName ? `目标文明：${p.targetName}` : ''));
        appendCard(polEl, `✓ ${title}`, (p && p.passedYear) ? `Y${p.passedYear}` : '生效中', body);
      }
    }

    const resEl = $('councilResolutionsList');
    if (resEl) {
      resEl.textContent = '';
      const items = (data && Array.isArray(data.resolutions)) ? data.resolutions : [];
      if (items.length === 0) setListEmpty(resEl, '当前无表决中的议案');
      const otherCivs = aliveCivs(true);
      for (const r of items) {
        const card = document.createElement('div');
        card.className = 'exp-item-card';
        const top = document.createElement('div');
        top.className = 'exp-item-title';
        const nm = document.createElement('span');
        nm.textContent = COUNCIL_CODE_LABELS[r.code] || r.title || r.code;
        const meta = document.createElement('span');
        meta.className = 'exp-item-meta';
        meta.textContent = `${r.status || 'OPEN'} · 赞成 ${r.yesVotes ?? 0} / 反对 ${r.noVotes ?? 0}`;
        top.appendChild(nm);
        top.appendChild(meta);
        card.appendChild(top);
        const resDesc = r.description || r.summary;
        if (resDesc) {
          const b = document.createElement('div');
          b.textContent = resDesc;
          card.appendChild(b);
        }

        if (!r.status || r.status === 'ACTIVE' || r.status === 'OPEN' || r.status === 'VOTING') {
          const actions = document.createElement('div');
          actions.className = 'exp-card-actions';

          const yesBtn = document.createElement('button');
          yesBtn.type = 'button';
          yesBtn.className = 'btn-primary-gold';
          yesBtn.textContent = '投赞成';
          yesBtn.addEventListener('click', () => voteCouncil(r.id, true));

          const noBtn = document.createElement('button');
          noBtn.type = 'button';
          noBtn.className = 'btn-war-sm';
          noBtn.textContent = '投反对';
          noBtn.addEventListener('click', () => voteCouncil(r.id, false));

          actions.appendChild(yesBtn);
          actions.appendChild(noBtn);

          if (otherCivs.length > 0) {
            const sel = document.createElement('select');
            fillSelect(sel, otherCivs, (c) => c.id, (c) => `游说 ${c.name}`);
            const lobbyBtn = document.createElement('button');
            lobbyBtn.type = 'button';
            lobbyBtn.textContent = '拉票(10点)';
            lobbyBtn.addEventListener('click', () => lobbyCouncil(r.id, Number(sel.value)));
            actions.appendChild(sel);
            actions.appendChild(lobbyBtn);
          }
          card.appendChild(actions);
        }
        resEl.appendChild(card);
      }
    }
  }

  async function loadCouncil() {
    fillSelect($('councilTargetCiv'), aliveCivs(true), (c) => c.id, (c) => c.name);
    syncCouncilFields();
    try {
      const data = await B.api(B.withSession('/api/council'), { cache: 'no-store' });
      renderCouncil(data);
    } catch (err) {
      B.showError('加载世界议会失败：' + err.message);
    }
  }

  async function proposeCouncil() {
    const code = $('councilCodeSelect')?.value || 'FREE_TRADE';
    const targetCivId = code === 'SANCTION_HEGEMON' ? (Number($('councilTargetCiv')?.value || 0) || null) : null;
    try {
      const res = await B.post('/api/council/propose', sessionBody({ code, targetCivId }));
      if (res && res.ok !== false) {
        B.showNotice(res.message || '议案已提交世界议会！', 3000);
        await loadCouncil();
      } else {
        B.showError((res && (res.message || res.error)) || '提交议案失败');
      }
    } catch (err) {
      B.showError('提交议案失败：' + err.message);
    }
  }

  async function voteCouncil(resolutionId, support) {
    try {
      const res = await B.post('/api/council/vote', sessionBody({ resolutionId, support }));
      if (res && res.ok !== false) {
        B.showNotice(res.message || '投票已计入！', 3500);
        await Promise.all([loadCouncil(), refreshCrisisAndVictorySilent(), B.refresh()]);
      } else {
        B.showError((res && (res.message || res.error)) || '投票失败');
      }
    } catch (err) {
      B.showError('投票失败：' + err.message);
    }
  }

  async function lobbyCouncil(resolutionId, targetCivId) {
    try {
      const res = await B.post('/api/council/lobby', sessionBody({ resolutionId, targetCivId }));
      if (res && res.ok !== false) {
        B.showNotice(res.message || '拉票成功！', 3000);
        await Promise.all([loadCouncil(), B.refresh()]);
      } else {
        B.showError((res && (res.message || res.error)) || '拉票失败');
      }
    } catch (err) {
      B.showError('拉票失败：' + err.message);
    }
  }

  function renderArena(data) {
    _arenaSpectate = Boolean(data && data.spectateMode);
    const sBtn = $('arenaSpectateBtn');
    const sHint = $('arenaSpectateHint');
    if (sBtn) {
      sBtn.textContent = _arenaSpectate ? '退出纯观战模式' : '开启纯观战模式';
      sBtn.classList.toggle('btn-primary-gold', _arenaSpectate);
    }
    if (sHint) {
      sHint.textContent = _arenaSpectate ? '当前处于 LLM 纯观战竞技场模式（诸王自由博弈）' : '为不同文明绑定不同大模型，观看 AI 诸王争霸！';
    }

    const list = $('arenaBoardList');
    if (!list) return;
    list.textContent = '';

    const presets = (data && Array.isArray(data.presets)) ? data.presets : [
      { id: 'deepseek', label: 'DeepSeek', defaultFastModel: 'deepseek-chat' },
      { id: 'minimax', label: 'MiniMax', defaultFastModel: 'MiniMax-M2.5' },
      { id: 'siliconflow', label: 'SiliconFlow', defaultFastModel: 'Qwen/Qwen2.5-7B-Instruct' },
      { id: 'openai', label: 'OpenAI', defaultFastModel: 'gpt-4o-mini' },
      { id: 'ollama', label: 'Ollama', defaultFastModel: 'qwen2.5:7b' },
    ];
    const board = (data && Array.isArray(data.leaderboard)) ? data.leaderboard : [];
    if (board.length === 0) {
      setListEmpty(list, '暂无存活文明进入竞技场');
      return;
    }

    board.forEach((row, idx) => {
      const card = document.createElement('div');
      card.className = 'exp-item-card';
      const top = document.createElement('div');
      top.className = 'exp-item-title';
      const nm = document.createElement('span');
      nm.textContent = `#${idx + 1} ${row.civName || ('文明-' + row.civId)}`;
      const meta = document.createElement('span');
      meta.className = 'exp-item-meta';
      meta.textContent = `综合分 ${row.score ?? 0} · 人口 ${Number(row.population || 0).toLocaleString('zh-CN')} · 科技 ${row.techLevel ?? 0} · 领土 ${row.regions ?? 0}`;
      top.appendChild(nm);
      top.appendChild(meta);
      card.appendChild(top);

      const curBind = document.createElement('div');
      curBind.className = 'exp-hint';
      curBind.textContent = `当前模型：${row.provider || '默认'} / ${row.model || '系统默认'}`;
      card.appendChild(curBind);

      const ctrl = document.createElement('div');
      ctrl.className = 'arena-row-controls';
      const pSel = document.createElement('select');
      fillSelect(pSel, presets, (p) => p.id, (p) => p.label || p.id, row.provider);
      const mInput = document.createElement('input');
      mInput.type = 'text';
      mInput.placeholder = '模型名（可留空用预设）';
      mInput.value = row.model || '';
      pSel.addEventListener('change', () => {
        const pr = presets.find((x) => x.id === pSel.value);
        if (pr && pr.defaultFastModel) mInput.value = pr.defaultFastModel;
      });
      const bBtn = document.createElement('button');
      bBtn.type = 'button';
      bBtn.className = 'btn-primary-gold';
      bBtn.textContent = '绑定模型';
      bBtn.addEventListener('click', () => bindArenaModel(row.civId, pSel.value, mInput.value.trim()));
      ctrl.appendChild(pSel);
      ctrl.appendChild(mInput);
      ctrl.appendChild(bBtn);
      card.appendChild(ctrl);
      list.appendChild(card);
    });
  }

  async function loadArena() {
    try {
      const data = await B.api('/api/arena', { cache: 'no-store' });
      renderArena(data);
    } catch (err) {
      B.showError('加载 AI 竞技场失败：' + err.message);
    }
  }

  async function bindArenaModel(civId, providerId, model) {
    try {
      const res = await B.post('/api/arena/bind', { civId, providerId, model });
      if (res && res.ok !== false) {
        B.showNotice(res.message || '模型绑定已更新！', 2800);
        await loadArena();
      } else {
        B.showError((res && (res.message || res.error)) || '绑定失败');
      }
    } catch (err) {
      B.showError('绑定模型失败：' + err.message);
    }
  }

  async function toggleArenaSpectate() {
    try {
      const res = await B.post('/api/arena/spectate', { enabled: !_arenaSpectate });
      if (res && res.ok !== false) {
        await loadArena();
        const isSpectate = res.arena ? res.arena.spectateMode : res.spectateMode;
        B.showNotice(isSpectate ? '已开启纯观战模式' : '已退出纯观战模式', 2600);
      }
    } catch (err) {
      B.showError('切换观战模式失败：' + err.message);
    }
  }

    // Wave 4 绑定
    $('openTimelapseBar')?.addEventListener('click', openTimelapseBar);
    $('tlCloseBtn')?.addEventListener('click', closeTimelapseBar);
    $('tlPlayBtn')?.addEventListener('click', toggleTimelapsePlay);
    $('tlSpeedBtn')?.addEventListener('click', cycleTimelapseSpeed);
    $('tlSlider')?.addEventListener('input', (e) => { stopTimelapsePlay(); applyTimelapseFrame(Number(e.target.value)); });

    $('openGazetteModal')?.addEventListener('click', openGazetteModal);
    $('closeGazetteModal')?.addEventListener('click', () => { $('gazetteModal').hidden = true; });
    $('gazetteModal')?.addEventListener('click', (e) => { if (e.target === $('gazetteModal')) $('gazetteModal').hidden = true; });
    $('gazetteGenBtn')?.addEventListener('click', generateNewNewspaper);
    $('gazetteExportMdBtn')?.addEventListener('click', () => exportChronicle('md'));
    $('gazetteExportHtmlBtn')?.addEventListener('click', () => exportChronicle('html'));

    $('openCouncilModal')?.addEventListener('click', () => { $('councilModal').hidden = false; loadCouncil(); });
    $('closeCouncilModal')?.addEventListener('click', () => { $('councilModal').hidden = true; });
    $('councilModal')?.addEventListener('click', (e) => { if (e.target === $('councilModal')) $('councilModal').hidden = true; });
    $('councilCodeSelect')?.addEventListener('change', syncCouncilFields);
    $('councilProposeBtn')?.addEventListener('click', proposeCouncil);

    $('openArenaModal')?.addEventListener('click', () => { $('arenaModal').hidden = false; loadArena(); });
    $('closeArenaModal')?.addEventListener('click', () => { $('arenaModal').hidden = true; });
    $('arenaModal')?.addEventListener('click', (e) => { if (e.target === $('arenaModal')) $('arenaModal').hidden = true; });
    $('arenaSpectateBtn')?.addEventListener('click', toggleArenaSpectate);

    // ESC 统一由 app.js 弹窗栈管理（避免嵌套弹窗被连关两层）
    window.PlanetCloseTimelapse = closeTimelapseBar;

    // 自我迭代：地区详情扩展徽章卡 + 读档/新局全状态同步 + 天道神迹扩散特效
    let _heroesCache = [];

    const MIRACLE_FX_COLORS = {
      METEOR: '#ff6a33',
      PLAGUE: '#63d95f',
      VOLCANO: '#e0352b',
      AURA_BLESSING: '#5ce1e6',
      CHOSEN_HERO: '#f2ca62',
      DREAM_TECH: '#4fd1ff',
      TERRAFORM: '#48c97a',
    };

    function playMiracleFx(regionId, miracleType) {
      const fxLayer = $('fxLayer');
      const center = B.getRegionCenter(Number(regionId));
      if (!fxLayer || !center) return;
      const color = MIRACLE_FX_COLORS[miracleType] || '#e5c678';
      const isSmooth = B.getGraphicsMode && B.getGraphicsMode() === 'smooth';

      if (isSmooth) {
        const ring = document.createElementNS(SVG_NS, 'circle');
        ring.setAttribute('cx', String(center.x));
        ring.setAttribute('cy', String(center.y));
        ring.setAttribute('r', '10');
        ring.setAttribute('fill', 'none');
        ring.setAttribute('stroke', color);
        ring.setAttribute('stroke-width', '2.4');
        ring.setAttribute('opacity', '0.9');
        fxLayer.appendChild(ring);
        setTimeout(() => { ring.remove(); }, 450);
        return;
      }

      const core = document.createElementNS(SVG_NS, 'circle');
      core.setAttribute('cx', String(center.x));
      core.setAttribute('cy', String(center.y));
      core.setAttribute('r', '4');
      core.setAttribute('fill', color);
      core.setAttribute('class', 'miracle-core-anim');
      fxLayer.appendChild(core);

      const ring1 = document.createElementNS(SVG_NS, 'circle');
      ring1.setAttribute('cx', String(center.x));
      ring1.setAttribute('cy', String(center.y));
      ring1.setAttribute('r', '2');
      ring1.setAttribute('stroke', color);
      ring1.setAttribute('class', 'miracle-ring-anim');
      fxLayer.appendChild(ring1);

      const ring2 = document.createElementNS(SVG_NS, 'circle');
      ring2.setAttribute('cx', String(center.x));
      ring2.setAttribute('cy', String(center.y));
      ring2.setAttribute('r', '2');
      ring2.setAttribute('stroke', '#fff4d4');
      ring2.setAttribute('class', 'miracle-ring-anim');
      ring2.style.animationDelay = '0.18s';
      fxLayer.appendChild(ring2);

      setTimeout(() => { core.remove(); ring1.remove(); ring2.remove(); }, 1500);
    }

    async function refreshHeroesCacheSilent() {
      try {
        const hd = await B.api(B.withSession('/api/heroes'), { cache: 'no-store' });
        _heroesCache = Array.isArray(hd) ? hd : ((hd && Array.isArray(hd.heroes)) ? hd.heroes : []);
      } catch (e) { /* ignore */ }
    }

    function renderRegionExpansionBadges(detail) {
      const box = $('regionExpansionInfo');
      if (!box || !detail) return;
      const rid = Number(detail.id);
      box.textContent = '';

      const addBadge = (cls, text) => {
        const div = document.createElement('div');
        div.className = `region-exp-badge ${cls}`;
        div.textContent = text;
        box.appendChild(div);
      };

      for (const w of _wondersCache || []) {
        if (w && Number(w.regionId) === rid) {
          addBadge('wonder', `★ 奇观：${w.name}（防+${w.defenseBonus || 0}%）`);
        }
      }
      for (const h of _heroesCache || []) {
        if (h && h.alive !== false && Number(h.assignedRegionId) === rid) {
          addBadge('hero', `◆ 驻守${ROLE_LABELS[h.role] || h.role}：${h.name}`);
        }
      }
      for (const r of _routesCache || []) {
        if (r && r.active !== false && (Number(r.fromRegionId) === rid || Number(r.toRegionId) === rid)) {
          const otherId = Number(r.fromRegionId) === rid ? r.toRegionId : r.fromRegionId;
          addBadge('trade', `⇄ 商路：连通 ${regionNameById(otherId)}（年产+${r.valuePerYear ?? 0}）`);
        }
      }
      for (const c of _campaignsCache || []) {
        if (c && c.status === 'ACTIVE' && (Number(c.fromRegionId) === rid || Number(c.targetRegionId) === rid)) {
          const role = Number(c.targetRegionId) === rid ? '被围城' : '出击基地';
          addBadge('siege', `⚔ ${role}：围城 ${Math.round(Number(c.siegeProgress) || 0)}% · 补给 ${Math.round(Number(c.supply) || 0)}%`);
        }
      }
      const sabotaged = (_creationsState && _creationsState.sabotagedRegions) || {};
      const sabVal = sabotaged[rid] ?? sabotaged[String(rid)];
      if (sabVal) {
        addBadge('sabotage', `⚠ 资源受损（至 Y${sabVal}）`);
      }

      box.hidden = box.children.length === 0;
    }

    function syncAllExpansionStates() {
      refreshCreationsSilent();
      refreshWave2OverlaysSilent();
      refreshHeroesCacheSilent();
      syncGodState();
      refreshCrisisAndVictorySilent();
    }

    B.registerMapOverlay(renderWondersOnMap);
    B.registerMapOverlay(renderTradeRoutesOnMap);
    B.registerMapOverlay(renderCampaignsOnMap);
    if (B.registerRegionDetailHook) B.registerRegionDetailHook(renderRegionExpansionBadges);
    if (B.registerWorldResetHook) B.registerWorldResetHook(syncAllExpansionStates);
    if (B.registerPeriodicSyncHook) B.registerPeriodicSyncHook(syncAllExpansionStates);
    window.PlanetOpenIntrigue = (tab, targetId) => openIntrigueModal(tab || 'neg', targetId || null);
    syncAllExpansionStates();
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', bindExpansion);
  } else {
    bindExpansion();
  }
})();
