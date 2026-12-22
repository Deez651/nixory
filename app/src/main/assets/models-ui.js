(() => {
  'use strict';

  // =========================================================================
  // 1. ORIGINAL PROVIDER ICONS & MODEL METADATA PARSER
  // =========================================================================
  const PROVIDERS = {
    openai: {
      label: 'OpenAI',
      color: '#f5f5f5',
      bg: 'rgba(255,255,255,0.08)',
      img: 'icons/openai.png',
      svg: '<path d="M12 3.2c2.2 0 4.1 1.4 4.8 3.4 2.1.2 3.9 1.7 4.4 3.8.6 2.3-.4 4.7-2.4 6 .1 2.2-1 4.3-3 5.2-2.1 1-4.5.7-6.3-.8-2 .9-4.4.6-6-.9-1.7-1.6-2.2-4-1.3-6.1-1.3-1.8-1.5-4.3-.4-6.3 1.1-2 3.3-3.1 5.5-2.8C8.3 3.7 10.1 3.2 12 3.2z" stroke="currentColor" stroke-width="1.5" fill="none"/><circle cx="12" cy="12" r="2.7" stroke="currentColor" stroke-width="1.5" fill="none"/>'
    },
    claude: {
      label: 'Claude',
      color: '#e59a6a',
      bg: 'transparent',
      img: 'icons/claude.png',
      svg: '<path d="M12 3v18M4.2 7.5l15.6 9M19.8 7.5l-15.6 9" stroke="currentColor" stroke-width="2.1" stroke-linecap="round"/>'
    },
    gemini: {
      label: 'Gemini',
      color: '#6ca8ff',
      bg: 'transparent',
      img: 'icons/gemini.png',
      svg: '<path d="M12 2.5C12.7 7.6 16.4 11.3 21.5 12C16.4 12.7 12.7 16.4 12 21.5C11.3 16.4 7.6 12.7 2.5 12C7.6 11.3 11.3 7.6 12 2.5Z" fill="currentColor"/>'
    },
    deepseek: {
      label: 'DeepSeek',
      color: '#4d6bfe',
      bg: 'transparent',
      img: 'icons/deepseek.png',
      svg: '<path d="M4 13.5c1.8-4.2 6-6.5 10.6-5.6 2.1.4 3.8 1.5 4.9 3.1.9-.6 1.8-.9 2.5-.8-.2 1.8-1 3.3-2.2 4.3-.9 3.2-4.1 5.3-7.7 5.3-4.6 0-8.1-2.6-8.1-6.3z" fill="currentColor"/>'
    },
    llama: {
      label: 'Meta',
      color: '#8da4ff',
      bg: 'rgba(141,164,255,0.15)',
      svg: '<path d="M4.2 12c0-2.6 1.6-4.5 3.6-4.5 2.1 0 3.3 2.1 4.2 4.5.9 2.4 2.1 4.5 4.2 4.5 2 0 3.6-1.9 3.6-4.5s-1.6-4.5-3.6-4.5c-2.1 0-3.3 2.1-4.2 4.5-.9 2.4-2.1 4.5-4.2 4.5-2 0-3.6-1.9-3.6-4.5z" stroke="currentColor" stroke-width="2" fill="none" stroke-linejoin="round"/>'
    },
    mistral: {
      label: 'Mistral',
      color: '#ff9640',
      bg: 'rgba(255,150,64,0.16)',
      svg: '<rect x="3" y="4" width="4" height="4" fill="currentColor"/><rect x="17" y="4" width="4" height="4" fill="currentColor"/><rect x="3" y="8.2" width="7.8" height="3.8" fill="currentColor" opacity=".88"/><rect x="13.2" y="8.2" width="7.8" height="3.8" fill="currentColor" opacity=".88"/><rect x="3" y="12.2" width="18" height="3.6" fill="currentColor" opacity=".76"/><rect x="3" y="16" width="4" height="4" fill="currentColor"/><rect x="10" y="16" width="4" height="4" fill="currentColor"/><rect x="17" y="16" width="4" height="4" fill="currentColor"/>'
    },
    qwen: {
      label: 'Qwen',
      color: '#9c82ff',
      bg: 'transparent',
      img: 'icons/qwen.png',
      svg: '<path d="M12 3L20 7.6v8.8L12 21l-8-4.6V7.6L12 3z" stroke="currentColor" stroke-width="1.8" fill="none" stroke-linejoin="round"/>'
    },
    grok: {
      label: 'Grok',
      color: '#e2e2e8',
      bg: 'rgba(226,226,232,0.14)',
      svg: '<circle cx="12" cy="12" r="7.5" stroke="currentColor" stroke-width="1.8" fill="none"/><path d="M6.2 18.2L17.8 5.8" stroke="currentColor" stroke-width="2.1" stroke-linecap="round"/>'
    },
    kimi: {
      label: 'Kimi',
      color: '#5eead4',
      bg: 'rgba(94,234,212,0.14)',
      svg: '<path d="M15.8 4.4A8.2 8.2 0 1 0 19.6 15.8 6.4 6.4 0 1 1 15.8 4.4Z" fill="currentColor"/><circle cx="17.8" cy="7.2" r="1.5" fill="currentColor"/>'
    },
    perplexity: {
      label: 'Perplexity',
      color: '#46c6d9',
      bg: 'rgba(70,198,217,0.15)',
      svg: '<path d="M12 3v18M5.5 7.5v9L12 12l6.5 4.5v-9L12 12 5.5 7.5z" stroke="currentColor" stroke-width="1.7" fill="none" stroke-linejoin="round"/><path d="M7 5l5 7 5-7M7 19l5-7 5 7" stroke="currentColor" stroke-width="1.4" fill="none" stroke-linejoin="round"/>'
    },
    cohere: {
      label: 'Cohere',
      color: '#f487a4',
      bg: 'rgba(244,135,164,0.15)',
      svg: '<rect x="3.5" y="6.5" width="13" height="6" rx="3" fill="currentColor" opacity=".92"/><rect x="8.5" y="13.5" width="12" height="4.8" rx="2.4" fill="currentColor" opacity=".62"/><circle cx="5.6" cy="15.9" r="2.1" fill="currentColor"/>'
    },
    glm: {
      label: 'GLM',
      color: '#60a5fa',
      bg: 'rgba(96,165,250,0.15)',
      svg: '<path d="M5 7h14L5 17h14" stroke="currentColor" stroke-width="2.3" stroke-linecap="round" stroke-linejoin="round" fill="none"/>'
    },
    other: {
      label: 'AI',
      color: '#b8b5ad',
      bg: 'rgba(184,181,173,0.14)',
      svg: '<path d="M12 3.5l7.5 4.3v8.4L12 20.5l-7.5-4.3V7.8L12 3.5z" stroke="currentColor" stroke-width="1.6" fill="none" stroke-linejoin="round"/><circle cx="12" cy="12" r="2.4" fill="currentColor"/>'
    }
  };

  function detectProvider(modelId) {
    const s = String(modelId || '').toLowerCase();
    if (/claude|anthropic|opus|sonnet|haiku/.test(s)) return 'claude';
    if (/gemini|gemma|google|palm|imagen/.test(s)) return 'gemini';
    if (/deepseek/.test(s)) return 'deepseek';
    if (/gpt|openai|o1\b|o3\b|o4\b|o1-|o3-|o4-|chatgpt|davinci|whisper/.test(s)) return 'openai';
    if (/llama|meta-/.test(s)) return 'llama';
    if (/mistral|mixtral|codestral|pixtral|ministral/.test(s)) return 'mistral';
    if (/qwen|qwq|alibaba/.test(s)) return 'qwen';
    if (/grok|xai|x-ai/.test(s)) return 'grok';
    if (/kimi|moonshot/.test(s)) return 'kimi';
    if (/perplexity|sonar|pplx/.test(s)) return 'perplexity';
    if (/cohere|command-/.test(s)) return 'cohere';
    if (/glm|zhipu|chatglm/.test(s)) return 'glm';
    return 'other';
  }

  function prettifyName(raw) {
    let base = String(raw || '').trim();
    if (!base) return { name: 'Модель', tag: '' };
    if (base.includes('/')) base = base.split('/').pop() || base;
    let tag = '';
    const colon = base.indexOf(':');
    if (colon > 0) {
      tag = base.slice(colon + 1);
      base = base.slice(0, colon);
    }
    // Strip verbose trailing date stamps like -1214 or -20250120 for clean chip display
    const pretty = base
      .replace(/-\d{8}$/, '')
      .replace(/-\d{4}$/, '')
      .replace(/_/g, ' ')
      .replace(/-/g, ' ')
      .replace(/\s+/g, ' ')
      .trim()
      .split(' ')
      .map(tok => {
        if (/^(gpt|ai|xl|vl|glm|o1|o3|o4)$/i.test(tok)) return tok.toUpperCase();
        if (/^v\d/i.test(tok) || /^\d/.test(tok)) return tok;
        return tok.charAt(0).toUpperCase() + tok.slice(1);
      })
      .join(' ');
    return { name: pretty || base, tag };
  }

  function hashHue(str) {
    let h = 0;
    for (let i = 0; i < str.length; i++) h = (h * 31 + str.charCodeAt(i)) | 0;
    return Math.abs(h) % 360;
  }

  window.modelMeta = function (modelId) {
    const id = String(modelId || '').trim();
    const provider = detectProvider(id);
    const p = PROVIDERS[provider] || PROVIDERS.other;
    const { name, tag } = prettifyName(id);
    let color = p.color;
    let bg = p.bg;
    if (provider === 'other' && id) {
      const hue = hashHue(id);
      color = 'hsl(' + hue + ', 68%, 70%)';
      bg = 'hsla(' + hue + ', 68%, 60%, 0.15)';
    }
    return {
      id,
      provider,
      providerLabel: p.label,
      shortName: name,
      tag,
      color,
      bg,
      img: p.img || '',
      svg: p.svg
    };
  };

  window.modelIcon = function (modelId, size) {
    const px = size || 22;
    const meta = window.modelMeta(modelId);
    if (meta.img) {
      const imgPx = Math.round(px * (meta.provider === 'deepseek' ? 0.98 : meta.provider === 'openai' ? 0.88 : 0.92));
      return '<span class="m-ic m-ic-img" style="width:' + px + 'px;height:' + px + 'px;background:transparent" aria-hidden="true">' +
        '<img src="' + meta.img + '" alt="" width="' + imgPx + '" height="' + imgPx + '" draggable="false">' +
        '</span>';
    }
    const inner = Math.round(px * 0.62);
    const r = Math.max(5, Math.round(px * 0.3));
    return '<span class="m-ic" style="width:' + px + 'px;height:' + px + 'px;border-radius:' + r + 'px;color:' + meta.color + ';background:' + meta.bg + '" aria-hidden="true">' +
      '<svg width="' + inner + '" height="' + inner + '" viewBox="0 0 24 24" fill="none">' + meta.svg + '</svg>' +
      '</span>';
  };

  // =========================================================================
  // 2. SHARED STYLES FOR MODEL ICONS, MODEL SHEET & EFFORT SLIDER SHEET
  // =========================================================================
  function injectUiStyles() {
    if (document.getElementById('modelsUiStyle')) return;
    const style = document.createElement('style');
    style.id = 'modelsUiStyle';
    style.textContent = `
      .m-ic{display:inline-flex;align-items:center;justify-content:center;flex-shrink:0;vertical-align:middle}
      .m-ic svg{display:block;flex-shrink:0}
      .m-ic-img img{display:block;object-fit:contain;pointer-events:none;user-select:none}

      .bs-scrim{position:fixed;inset:0;z-index:55;background:rgba(0,0,0,.74);display:none;align-items:flex-end;justify-content:center;opacity:0;transition:opacity .18s ease}
      .bs-scrim.open{display:flex;opacity:1}
      .bs-sheet{width:100%;max-width:520px;max-height:78dvh;background:var(--bg2);border:1px solid var(--line2);border-bottom:0;border-radius:22px 22px 0 0;display:flex;flex-direction:column;overflow:hidden;box-shadow:0 -18px 48px rgba(0,0,0,.55);transform:translateY(14px);transition:transform .2s cubic-bezier(.22,1,.36,1)}
      .bs-scrim.open .bs-sheet{transform:translateY(0)}
      .bs-grab{width:38px;height:4px;border-radius:99px;background:var(--line2);margin:8px auto 4px;flex-shrink:0}
      .bs-head{display:flex;align-items:center;gap:8px;padding:6px 14px 10px;flex-shrink:0}
      .bs-head h3{font-size:14px;font-weight:600;color:var(--fg);margin:0}
      .bs-cnt{font-size:11px;color:var(--mute);background:var(--bg);border:1px solid var(--line);border-radius:99px;padding:2px 8px}
      .bs-x{margin-left:auto;width:34px;height:34px;border-radius:99px;display:flex;align-items:center;justify-content:center;color:var(--dim);background:var(--bg);border:1px solid var(--line)}
      .bs-x:hover{color:var(--fg);border-color:var(--acc)}

      .ms-sr{display:flex;align-items:center;gap:8px;margin:0 12px 8px;padding:0 12px;background:var(--bg);border:1px solid var(--line);border-radius:var(--r-pill);flex-shrink:0}
      .ms-sr:focus-within{border-color:var(--acc)}
      .ms-sr .ico{width:14px;height:14px;color:var(--mute)}
      .ms-sr input{flex:1;min-width:0;border:0;outline:0;background:none;padding:9px 0;font-size:12.5px;color:var(--fg)}
      .ms-filters{display:flex;gap:6px;overflow-x:auto;padding:0 12px 8px;flex-shrink:0;scrollbar-width:none}
      .ms-filters::-webkit-scrollbar{display:none}
      .ms-chip{display:inline-flex;align-items:center;gap:5px;padding:5px 10px;min-height:30px;border-radius:99px;background:var(--bg);border:1px solid var(--line);font-size:11.5px;color:var(--dim);white-space:nowrap;flex-shrink:0}
      .ms-chip.on{color:var(--fg);background:var(--acc-soft);border-color:var(--acc)}
      .ms-list{flex:1;overflow-y:auto;padding:4px 10px calc(12px + env(safe-area-inset-bottom,0px));display:flex;flex-direction:column;gap:3px}
      .ms-row{display:flex;align-items:center;gap:10px;width:100%;padding:8px 10px;min-height:46px;border-radius:var(--r-sm);text-align:left;background:transparent;border:1px solid transparent;color:var(--fg)}
      .ms-row:hover{background:var(--bg3)}
      .ms-row.sel{background:var(--acc-soft);border-color:var(--acc-b)}
      .ms-info{flex:1;min-width:0;display:flex;flex-direction:column;gap:1px}
      .ms-name{display:flex;align-items:center;gap:6px;font-size:12.5px;font-weight:500;color:var(--fg);min-width:0}
      .ms-name .t{overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
      .ms-tag{font-size:10px;color:var(--dim);background:var(--bg);border:1px solid var(--line);border-radius:6px;padding:1px 5px;flex-shrink:0}
      .ms-id{font-size:10.5px;color:var(--mute);overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
      .ms-chk{color:var(--acc);font-weight:700;font-size:13px;flex-shrink:0}
      .ms-empty{text-align:center;font-size:12px;color:var(--mute);padding:20px 12px}
      .ms-foot{border-top:1px solid var(--line);padding:10px 12px calc(10px + env(safe-area-inset-bottom,0px));display:flex;align-items:center;justify-content:center;gap:7px;font-size:12px;color:var(--dim);background:var(--bg);flex-shrink:0;width:100%;border-radius:0}
      .ms-foot:hover{color:var(--acc);background:var(--bg3)}

      /* Effort Slider Sheet with flying stars */
      .ef-body{position:relative;padding:6px 18px calc(18px + env(safe-area-inset-bottom,0px));overflow:hidden}
      .ef-stars{position:absolute;inset:0;width:100%;height:100%;pointer-events:none;z-index:0}
      .ef-content{position:relative;z-index:1;display:flex;flex-direction:column;gap:14px}
      .ef-top{display:flex;align-items:center;justify-content:space-between;gap:10px}
      .ef-val{font-size:18px;font-weight:600;color:var(--fg);display:flex;align-items:center;gap:7px}
      .ef-val.max{color:var(--acc);text-shadow:0 0 18px var(--acc-b)}
      .ef-desc{font-size:12px;color:var(--dim);line-height:1.45}
      .ef-track-wrap{position:relative;padding:12px 0 6px}
      .ef-range{-webkit-appearance:none;appearance:none;width:100%;height:10px;border-radius:99px;background:var(--bg);border:1px solid var(--line2);outline:none;cursor:pointer;position:relative;z-index:2}
      .ef-range.is-max{box-shadow:0 0 22px var(--acc-b);border-color:var(--acc)}
      .ef-range::-webkit-slider-thumb{-webkit-appearance:none;appearance:none;width:26px;height:26px;border-radius:50%;background:var(--fg);border:3px solid var(--acc);box-shadow:0 2px 10px rgba(0,0,0,.5);cursor:pointer;transition:transform .12s ease,box-shadow .18s ease}
      .ef-range.is-max::-webkit-slider-thumb{background:#fff;border-color:var(--acc);transform:scale(1.12);box-shadow:0 0 0 5px var(--acc-soft),0 0 24px var(--acc)}
      .ef-range::-moz-range-thumb{width:26px;height:26px;border-radius:50%;background:var(--fg);border:3px solid var(--acc);box-shadow:0 2px 10px rgba(0,0,0,.5);cursor:pointer}
      .ef-steps{display:grid;grid-template-columns:repeat(4,1fr);gap:6px}
      .ef-step{padding:7px 4px;min-height:36px;border-radius:var(--r-sm);background:var(--bg);border:1px solid var(--line);font-size:11.5px;color:var(--dim);text-align:center}
      .ef-step.on{color:var(--fg);background:var(--acc-soft);border-color:var(--acc);font-weight:600}
      .ef-step.is-max.on{color:var(--acc);box-shadow:0 0 14px var(--acc-soft)}
      @keyframes sparklePulse{0%,100%{transform:scale(1);opacity:.9}50%{transform:scale(1.22);opacity:1}}
      .ef-spark{display:inline-block;color:var(--acc);animation:sparklePulse 1.1s ease-in-out infinite}
    `;
    document.head.appendChild(style);
  }

  // =========================================================================
  // 3. GORGEOUS BOTTOM-SHEET MODEL PICKER
  // =========================================================================
  let msEl = null;
  let msOpts = null;
  let msFilter = 'all';
  let msBusy = false;

  function ensureModelSheet() {
    if (msEl) return msEl;
    injectUiStyles();
    const scrim = document.createElement('div');
    scrim.id = 'modelSheet';
    scrim.className = 'bs-scrim';
    scrim.innerHTML = `
      <div class="bs-sheet" role="dialog" aria-modal="true">
        <div class="bs-grab"></div>
        <div class="bs-head">
          <h3 id="msTitle">Выбор модели</h3>
          <span class="bs-cnt" id="msCnt">0</span>
          <button class="bs-x" id="msClose" type="button" aria-label="Закрыть">${ic('x')}</button>
        </div>
        <div class="ms-sr">
          <svg class="ico" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><circle cx="11" cy="11" r="7"/><path d="M20 20l-3.5-3.5" stroke-linecap="round"/></svg>
          <input id="msSearch" placeholder="Найти или вписать Model ID" autocomplete="off" spellcheck="false">
        </div>
        <div class="ms-filters" id="msFilters"></div>
        <div class="ms-list" id="msList"></div>
        <button class="ms-foot" id="msSettings" type="button">${ic('sliders')} Настройки подключения</button>
      </div>
    `;
    document.body.appendChild(scrim);
    msEl = scrim;

    scrim.addEventListener('click', e => { if (e.target === scrim) window.closeModelSheet(); });
    scrim.querySelector('#msClose').onclick = window.closeModelSheet;
    scrim.querySelector('#msSearch').addEventListener('input', renderMsList);
    scrim.querySelector('#msSearch').addEventListener('keydown', e => {
      if (e.key === 'Enter') {
        e.preventDefault();
        const first = scrim.querySelector('.ms-row');
        if (first) first.click();
      }
    });
    scrim.querySelector('#msSettings').onclick = () => {
      window.closeModelSheet();
      if (typeof openSettings === 'function') openSettings();
    };
    return scrim;
  }

  function renderMsFilters(allModels) {
    const host = msEl.querySelector('#msFilters');
    const counts = new Map();
    allModels.forEach(id => {
      const p = window.modelMeta(id).provider;
      counts.set(p, (counts.get(p) || 0) + 1);
    });
    const keys = [...counts.keys()].sort((a, b) => (counts.get(b) || 0) - (counts.get(a) || 0));
    if (keys.length <= 1) { host.innerHTML = ''; host.hidden = true; return; }
    host.hidden = false;
    const mk = (id, label, iconHtml) => {
      const b = document.createElement('button');
      b.type = 'button';
      b.className = 'ms-chip' + (msFilter === id ? ' on' : '');
      b.innerHTML = (iconHtml || '') + esc(label);
      b.onclick = () => { msFilter = id; renderMsFilters(allModels); renderMsList(); };
      return b;
    };
    host.innerHTML = '';
    host.appendChild(mk('all', 'Все ' + allModels.length, ''));
    keys.forEach(k => {
      const p = PROVIDERS[k] || PROVIDERS.other;
      const mini = p.img
        ? '<img src="' + p.img + '" alt="" width="13" height="13" style="object-fit:contain;display:block;flex-shrink:0" draggable="false">'
        : '<svg width="12" height="12" viewBox="0 0 24 24" fill="none" style="color:' + p.color + '">' + p.svg + '</svg>';
      host.appendChild(mk(k, p.label, mini));
    });
  }

  function renderMsList() {
    if (!msEl) return;
    const all = Array.isArray(models) ? models.filter(Boolean) : [];
    const curSel = (msOpts && msOpts.selected) || '';
    const q = msEl.querySelector('#msSearch').value.trim();
    const ql = q.toLowerCase();
    const filtered = all.filter(id => {
      const meta = window.modelMeta(id);
      if (msFilter !== 'all' && meta.provider !== msFilter) return false;
      if (!ql) return true;
      return id.toLowerCase().includes(ql) || meta.shortName.toLowerCase().includes(ql) || meta.providerLabel.toLowerCase().includes(ql);
    }).slice(0, 300);

    msEl.querySelector('#msCnt').textContent = String(all.length);
    const list = msEl.querySelector('#msList');
    list.innerHTML = '';

    filtered.forEach(id => {
      const meta = window.modelMeta(id);
      const isSel = id === curSel;
      const row = document.createElement('button');
      row.type = 'button';
      row.className = 'ms-row' + (isSel ? ' sel' : '');
      row.innerHTML = window.modelIcon(id, 30)
        + '<span class="ms-info">'
        + '<span class="ms-name"><span class="t">' + esc(meta.shortName) + '</span>' + (meta.tag ? '<span class="ms-tag">' + esc(meta.tag) + '</span>' : '') + '</span>'
        + '<span class="ms-id">' + esc(id) + '</span>'
        + '</span>'
        + (isSel ? '<span class="ms-chk">✓</span>' : '');
      row.onclick = () => {
        const cb = msOpts && msOpts.onSelect;
        window.closeModelSheet();
        if (typeof cb === 'function') cb(id);
      };
      list.appendChild(row);
    });

    if (q && !all.includes(q)) {
      const custom = document.createElement('button');
      custom.type = 'button';
      custom.className = 'ms-row';
      custom.innerHTML = window.modelIcon(q, 30)
        + '<span class="ms-info"><span class="ms-name"><span class="t">Использовать «' + esc(q) + '»</span></span><span class="ms-id">Ввести вручную</span></span>';
      custom.onclick = () => {
        const cb = msOpts && msOpts.onSelect;
        window.closeModelSheet();
        if (typeof cb === 'function') cb(q);
      };
      list.appendChild(custom);
    }

    if (!list.children.length) {
      const em = document.createElement('div');
      em.className = 'ms-empty';
      em.textContent = msBusy ? 'Загружаю список моделей…' : 'Ничего не найдено. Введите Model ID вручную.';
      list.appendChild(em);
    }
  }

  window.openModelSheet = async function (opts) {
    const el = ensureModelSheet();
    msOpts = opts || {};
    msFilter = 'all';
    el.querySelector('#msTitle').textContent = msOpts.title || 'Выбор модели';
    el.querySelector('#msSettings').hidden = msOpts.hideSettings === true;
    el.querySelector('#msSearch').value = '';
    if (typeof window.closeEffortSheet === 'function') window.closeEffortSheet();
    el.classList.add('open');

    const curModels = Array.isArray(models) ? models.filter(Boolean) : [];
    renderMsFilters(curModels);
    msBusy = !curModels.length && !!(settings && settings.apiKey);
    renderMsList();

    if (settings && settings.apiKey && typeof fetchModels === 'function') {
      try {
        const fresh = await fetchModels(settings.apiKey);
        if (Array.isArray(fresh) && fresh.length) {
          models = fresh;
          LS.set('base.models', models);
        }
      } catch (e) {}
      msBusy = false;
      if (el.classList.contains('open')) {
        renderMsFilters(models);
        renderMsList();
      }
    }
  };

  window.closeModelSheet = function () {
    if (msEl) msEl.classList.remove('open');
  };

  window.isModelSheetOpen = function () {
    return !!(msEl && msEl.classList.contains('open'));
  };

  // =========================================================================
  // 4. EFFORT SLIDER BOTTOM SHEET WITH FLYING STARS AT MAX
  // =========================================================================
  const EFFORT_STEPS = [
    { val: '', label: 'Авто', desc: 'По умолчанию модели — без принудительного параметра' },
    { val: 'low', label: 'Low', desc: 'Быстрый и экономичный ответ с короткими размышлениями' },
    { val: 'medium', label: 'Med', desc: 'Баланс скорости и глубины рассуждений' },
    { val: 'high', label: 'Max', desc: 'Максимум глубины и точности — модель думает на полную' }
  ];

  let efEl = null;
  let efRaf = 0;
  let efStars = [];
  let efLastVal = '';

  function spawnStars(canvas, count, burst) {
    const w = canvas.clientWidth || 360;
    const h = canvas.clientHeight || 180;
    const acc = getComputedStyle(document.documentElement).getPropertyValue('--acc').trim() || '#ff6b35';
    const colors = [acc, '#ffffff', '#ffe08a', acc];
    for (let i = 0; i < count; i++) {
      const fromThumb = burst ? (0.72 + Math.random() * 0.25) : Math.random();
      efStars.push({
        x: w * fromThumb,
        y: burst ? (h * 0.56 + (Math.random() - 0.5) * 20) : (h * 0.48 + Math.random() * h * 0.4),
        vx: (Math.random() - 0.5) * (burst ? 4.2 : 1.6),
        vy: -(burst ? (1.8 + Math.random() * 3.4) : (0.9 + Math.random() * 1.9)),
        size: burst ? (3.5 + Math.random() * 5.2) : (2.2 + Math.random() * 4),
        rot: Math.random() * Math.PI,
        vr: (Math.random() - 0.5) * 0.14,
        life: 0,
        maxLife: 38 + Math.random() * 42,
        color: colors[Math.floor(Math.random() * colors.length)]
      });
    }
    if (efStars.length > 90) efStars.splice(0, efStars.length - 90);
  }

  function drawStarShape(ctx, cx, cy, r, rot) {
    ctx.save();
    ctx.translate(cx, cy);
    ctx.rotate(rot);
    ctx.beginPath();
    for (let i = 0; i < 4; i++) {
      const a = (i * Math.PI) / 2;
      const b = a + Math.PI / 4;
      const ox = Math.cos(a) * r;
      const oy = Math.sin(a) * r;
      const ix = Math.cos(b) * (r * 0.28);
      const iy = Math.sin(b) * (r * 0.28);
      if (i === 0) ctx.moveTo(ox, oy); else ctx.lineTo(ox, oy);
      ctx.lineTo(ix, iy);
    }
    ctx.closePath();
    ctx.fill();
    ctx.restore();
  }

  function tickEffortStars() {
    if (!efEl || !efEl.classList.contains('open')) { efRaf = 0; return; }
    const canvas = efEl.querySelector('#efStarsCanvas');
    const ctx = canvas.getContext('2d');
    const dpr = Math.min(2, window.devicePixelRatio || 1);
    const w = canvas.clientWidth || 360;
    const h = canvas.clientHeight || 180;
    if (canvas.width !== Math.round(w * dpr) || canvas.height !== Math.round(h * dpr)) {
      canvas.width = Math.round(w * dpr);
      canvas.height = Math.round(h * dpr);
    }
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, w, h);

    const isMax = efLastVal === 'high';
    if (isMax && Math.random() < 0.42) spawnStars(canvas, 1, false);

    for (let i = efStars.length - 1; i >= 0; i--) {
      const s = efStars[i];
      s.life += 1;
      if (s.life >= s.maxLife) { efStars.splice(i, 1); continue; }
      s.x += s.vx;
      s.y += s.vy;
      s.vy *= 0.99;
      s.rot += s.vr;
      const t = s.life / s.maxLife;
      const alpha = t < 0.15 ? (t / 0.15) : Math.max(0, 1 - ((t - 0.15) / 0.85));
      ctx.globalAlpha = alpha;
      ctx.fillStyle = s.color;
      drawStarShape(ctx, s.x, s.y, s.size * (0.75 + 0.35 * (1 - t)), s.rot);
    }
    ctx.globalAlpha = 1;

    if (isMax || efStars.length > 0) {
      efRaf = requestAnimationFrame(tickEffortStars);
    } else {
      efRaf = 0;
    }
  }

  function ensureStarLoop() {
    if (!efRaf) efRaf = requestAnimationFrame(tickEffortStars);
  }

  function updateEffortSheetUi(val, triggerBurst) {
    if (!efEl) return;
    const idx = Math.max(0, EFFORT_STEPS.findIndex(s => s.val === val));
    const step = EFFORT_STEPS[idx];
    const isMax = step.val === 'high';
    const range = efEl.querySelector('#efRange');
    range.value = String(idx);
    const pct = (idx / 3) * 100;
    range.style.background = isMax
      ? 'linear-gradient(90deg, var(--acc) 0%, #ffe08a 75%, #ffffff 100%)'
      : 'linear-gradient(90deg, var(--acc) 0%, var(--acc) ' + pct + '%, var(--bg) ' + pct + '%)';
    range.classList.toggle('is-max', isMax);

    const valEl = efEl.querySelector('#efVal');
    valEl.classList.toggle('max', isMax);
    valEl.innerHTML = esc(step.label) + (isMax ? ' <span class="ef-spark">✦</span>' : '');
    efEl.querySelector('#efDesc').textContent = step.desc;
    efEl.querySelectorAll('.ef-step').forEach((b, i) => b.classList.toggle('on', i === idx));

    const prev = efLastVal;
    efLastVal = step.val;
    if (isMax && (triggerBurst || prev !== 'high')) {
      spawnStars(efEl.querySelector('#efStarsCanvas'), 22, true);
      ensureStarLoop();
    } else if (isMax) {
      ensureStarLoop();
    }
  }

  function ensureEffortSheet() {
    if (efEl) return efEl;
    injectUiStyles();
    const scrim = document.createElement('div');
    scrim.id = 'effortSheet';
    scrim.className = 'bs-scrim';
    scrim.innerHTML = `
      <div class="bs-sheet" role="dialog" aria-modal="true">
        <div class="bs-grab"></div>
        <div class="bs-head">
          <h3>Глубина размышлений</h3>
          <button class="bs-x" id="efClose" type="button" aria-label="Закрыть">${ic('x')}</button>
        </div>
        <div class="ef-body">
          <canvas class="ef-stars" id="efStarsCanvas"></canvas>
          <div class="ef-content">
            <div class="ef-top">
              <div class="ef-val" id="efVal">Авто</div>
            </div>
            <div class="ef-desc" id="efDesc"></div>
            <div class="ef-track-wrap">
              <input class="ef-range" id="efRange" type="range" min="0" max="3" step="1" value="0" aria-label="Effort">
            </div>
            <div class="ef-steps">
              <button class="ef-step" type="button" data-idx="0">Авто</button>
              <button class="ef-step" type="button" data-idx="1">Low</button>
              <button class="ef-step" type="button" data-idx="2">Med</button>
              <button class="ef-step is-max" type="button" data-idx="3">Max ✦</button>
            </div>
          </div>
        </div>
      </div>
    `;
    document.body.appendChild(scrim);
    efEl = scrim;

    scrim.addEventListener('click', e => { if (e.target === scrim) window.closeEffortSheet(); });
    scrim.querySelector('#efClose').onclick = window.closeEffortSheet;

    const applyIdx = (i, burst) => {
      const step = EFFORT_STEPS[Math.max(0, Math.min(3, i))];
      if (typeof setEffort === 'function') setEffort(step.val, false);
      updateEffortSheetUi(step.val, burst);
    };

    scrim.querySelector('#efRange').addEventListener('input', e => {
      applyIdx(Number(e.target.value), Number(e.target.value) === 3);
    });
    scrim.querySelectorAll('.ef-step').forEach(b => {
      b.onclick = () => applyIdx(Number(b.dataset.idx), Number(b.dataset.idx) === 3);
    });
    return scrim;
  }

  window.openEffortSheet = function () {
    const el = ensureEffortSheet();
    window.closeModelSheet();
    el.classList.add('open');
    efStars = [];
    efLastVal = (settings && settings.effort) || '';
    updateEffortSheetUi(efLastVal, efLastVal === 'high');
  };

  window.closeEffortSheet = function () {
    if (efEl) efEl.classList.remove('open');
    if (efRaf) { cancelAnimationFrame(efRaf); efRaf = 0; }
    efStars = [];
  };

  window.isEffortSheetOpen = function () {
    return !!(efEl && efEl.classList.contains('open'));
  };

  injectUiStyles();
})();
