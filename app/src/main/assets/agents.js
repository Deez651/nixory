(() => {
  'use strict';

  const AGENTS_CFG_KEY = 'base.agents.cfg';
  const AGENTS_LOG_KEY = 'base.agents.log';
  const AGENT_COLORS = ['#ff6b35', '#6cb8ff', '#8fd18a', '#c9a0ff', '#ffd166'];
  const MAX_AGENTS = 5;
  const MIN_AGENTS = 2;

  const PRESETS = {
    code: [
      { role: 'Архитектор', effort: 'high' },
      { role: 'Разработчик', effort: 'medium' },
      { role: 'Ревьюер', effort: 'medium' }
    ],
    debate: [
      { role: 'Тезис', effort: 'medium' },
      { role: 'Оппонент', effort: 'medium' },
      { role: 'Судья', effort: 'high' }
    ],
    research: [
      { role: 'Исследователь', effort: 'medium' },
      { role: 'Аналитик', effort: 'high' },
      { role: 'Редактор', effort: 'low' }
    ]
  };

  function safeModelList() {
    try {
      const list = Array.isArray(models) ? models.filter(Boolean) : [];
      const cur = settings && settings.model ? [settings.model] : [];
      return [...new Set(cur.concat(list))];
    } catch (e) {
      return [];
    }
  }

  function defaultAgents() {
    const avail = safeModelList();
    const pick = i => avail[i] || avail[0] || '';
    return [
      { id: uid(), role: 'Архитектор', model: pick(0), effort: '', color: AGENT_COLORS[0] },
      { id: uid(), role: 'Разработчик', model: pick(1), effort: '', color: AGENT_COLORS[1] },
      { id: uid(), role: 'Критик', model: pick(2), effort: '', color: AGENT_COLORS[2] }
    ];
  }

  function loadCfg() {
    const saved = LS.get(AGENTS_CFG_KEY, null);
    if (saved && Array.isArray(saved.agents) && saved.agents.length >= MIN_AGENTS) {
      return {
        agents: saved.agents.slice(0, MAX_AGENTS).map((a, i) => ({
          id: a.id || uid(),
          role: String(a.role || ('Агент ' + (i + 1))).slice(0, 40),
          model: String(a.model || ''),
          effort: ['low', 'medium', 'high'].includes(a.effort) ? a.effort : '',
          color: a.color || AGENT_COLORS[i % AGENT_COLORS.length]
        })),
        rounds: Math.max(1, Math.min(8, Number(saved.rounds) || 3)),
        useTools: saved.useTools !== false,
        synthesize: saved.synthesize !== false,
        task: String(saved.task || '')
      };
    }
    return {
      agents: defaultAgents(),
      rounds: 3,
      useTools: true,
      synthesize: true,
      task: ''
    };
  }

  function saveCfg() {
    LS.set(AGENTS_CFG_KEY, roomCfg);
  }

  function loadLog() {
    const saved = LS.get(AGENTS_LOG_KEY, null);
    if (!saved || !Array.isArray(saved.messages)) return [];
    return saved.messages.slice(-80);
  }

  function saveLog() {
    LS.set(AGENTS_LOG_KEY, {
      updated: Date.now(),
      messages: roomLog.slice(-80).map(m => ({
        id: m.id,
        kind: m.kind,
        role: m.role,
        model: m.model,
        color: m.color,
        roundLabel: m.roundLabel,
        content: m.content,
        activity: (m.activity || []).slice(-16).map(a => ({
          type: a.type, label: a.label, q: a.q, info: a.info, done: true, failed: !!a.failed
        })),
        error: m.error || '',
        t: m.t || Date.now()
      }))
    });
  }

  // Helper: collect base tools (NO nested sub-agents to prevent recursion)
  function collectWorkerTools(allowTools) {
    if (!allowTools) return [];
    const list = [];
    if (Array.isArray(TOOLS)) list.push(...TOOLS);
    if (typeof hasBrowser === 'function' && hasBrowser() && Array.isArray(BROWSER_TOOLS)) {
      list.push(...BROWSER_TOOLS);
    }
    if (typeof hasFileBuilder === 'function' && hasFileBuilder() && Array.isArray(FILE_TOOLS)) {
      list.push(...FILE_TOOLS);
    }
    return list;
  }

  // Shared autonomous worker runner used by both Sub-Agents and Multi-Agent Room
  async function runModelLoop(opts) {
    const {
      model,
      effort,
      systemPromptText,
      messages,
      useTools,
      maxSteps = 8,
      signal,
      onContent,
      onActivity,
      onSource,
      onLiveComments,
      canOpen,
      discoveredUrls,
      el,
      parentAi
    } = opts;

    const targetModel = String(model || (settings && settings.model) || '').trim();
    if (!targetModel) throw new Error('не указана модель');
    if (!settings || !settings.apiKey) throw new Error('не указан API ключ в настройках');

    const toolList = collectWorkerTools(useTools);
    let toolsActive = toolList.length > 0 && !(typeof noTools === 'object' && noTools && noTools[targetModel]);
    let streamOk = true;
    let sendEffort = !!(effort || settings.effort);
    const chosenEffort = effort || settings.effort || '';
    let maxTok = Number(settings.maxTokens) || 0;
    let visionOk = true;
    let apiMsgs = [{ role: 'system', content: systemPromptText }, ...messages.map(m => ({ ...m }))];

    const fakeAi = {
      id: 'wrk_' + uid(),
      activity: [],
      sources: parentAi && Array.isArray(parentAi.sources) ? parentAi.sources : []
    };
    const pushLive = () => {
      if (typeof onActivity === 'function') onActivity(fakeAi.activity);
    };

    const urlSet = discoveredUrls || new Set();
    const allowUrl = typeof canOpen === 'function'
      ? canOpen
      : (u => {
        const sn = normSearchUrl(u);
        return !!sn && (urlSet.has(sn) || fakeAi.sources.some(x => normSearchUrl(x.url) === sn));
      });

    let fullPrefix = '';
    let finalContent = '';

    for (let step = 0; step < maxSteps; step++) {
      if (signal && signal.aborted) {
        const ab = new Error('остановлено'); ab.name = 'AbortError'; throw ab;
      }
      if (typeof onLiveComments === 'function') {
        const extra = onLiveComments();
        if (extra && extra.length) {
          apiMsgs.push({ role: 'user', content: '[Комментарий пользователя во время работы]:\n' + extra.join('\n') });
        }
      }
      const body = {
        model: targetModel,
        messages: apiMsgs,
        stream: streamOk,
        temperature: +settings.temperature
      };
      if (sendEffort && chosenEffort) body.reasoning_effort = chosenEffort;
      if (maxTok > 0) body.max_tokens = maxTok;
      if (toolsActive) { body.tools = toolList; body.tool_choice = 'auto'; }

      let cur = '';
      let r = null;
      const onDelta = d => {
        if (d.content) {
          cur += d.content;
          finalContent = fullPrefix + cur;
          if (typeof onContent === 'function') onContent(finalContent, true);
        }
      };

      try {
        try {
          r = await streamChat(body, signal, onDelta);
        } catch (e) {
          if (e.name === 'AbortError' || cur || !isNet(e) || !body.stream) throw e;
          body.stream = false;
          r = await streamChat(body, signal, onDelta);
          streamOk = false;
        }
      } catch (e) {
        if (!cur && (e.status === 400 || e.status === 422)) {
          const msg = String(e.message || '');
          if (visionOk && /image|vision|multimodal|content.*array/i.test(msg)) {
            visionOk = false;
            apiMsgs = apiMsgs.map(m => Array.isArray(m.content)
              ? { role: m.role, content: m.content.filter(p => p.type === 'text').map(p => p.text).join('\n') || '[скриншот браузера]' }
              : m);
            step--; continue;
          }
          if (sendEffort && /reasoning|effort|unknown|unrecognized|unsupported/i.test(msg)) {
            sendEffort = false;
            step--; continue;
          }
          if (maxTok > 0 && /max_tokens|max_completion|too large|exceed|limit|range|<=|maximum/i.test(msg)) {
            maxTok = maxTok > 8192 ? 8192 : 0;
            step--; continue;
          }
        }
        if (toolsActive && step === 0 && !cur && e.status >= 400 && e.status < 500 && ![401, 403, 404, 429].includes(e.status)) {
          if (typeof noTools === 'object' && noTools) { noTools[targetModel] = true; LS.set('base.noTools', noTools); }
          toolsActive = false;
          step = -1; continue;
        }
        throw e;
      }

      if (r && r.toolCalls && r.toolCalls.length && toolsActive) {
        const calls = r.toolCalls.map(tc => ({
          id: tc.id || ('call_' + uid()),
          type: 'function',
          function: { name: tc.function.name, arguments: tc.function.arguments || '{}' }
        }));
        apiMsgs.push({ role: 'assistant', content: r.content || null, tool_calls: calls });
        const pendingImages = [];
        for (const tc of calls) {
          const tcName = tc.function.name;
          if (tcName === 'run_sub_agent' || tcName === 'run_sub_agents_parallel') {
            apiMsgs.push({ role: 'tool', tool_call_id: tc.id, content: 'Рекурсивный запуск суб-агентов отключён.' });
            continue;
          }
          const out = await runTool(tc, fakeAi, pushLive, allowUrl, el || document.body, signal, urlSet, pendingImages);
          apiMsgs.push({ role: 'tool', tool_call_id: tc.id, content: out });
          if (typeof onSource === 'function' && fakeAi.sources.length) {
            fakeAi.sources.forEach(s => onSource(s));
          }
        }
        if (pendingImages.length && visionOk) {
          apiMsgs.push({
            role: 'user',
            content: [
              { type: 'text', text: '[Скриншот браузера — изучи изображение]' },
              ...pendingImages.map(im => ({ type: 'image_url', image_url: { url: im.url } }))
            ]
          });
        }
        fullPrefix = finalContent ? finalContent + '\n\n' : '';
        continue;
      }
      break;
    }

    fakeAi.activity.forEach(a => { a.done = true; });
    pushLive();
    const cleaned = splitThink(finalContent).content || finalContent;
    if (typeof onContent === 'function') onContent(cleaned, false);
    return {
      content: cleaned.trim(),
      model: targetModel,
      activity: fakeAi.activity,
      sources: fakeAi.sources
    };
  }

  // =========================================================================
  // 1. SUB-AGENT TOOLS FOR MAIN CHAT
  // =========================================================================
  const SUB_AGENT_TOOLS = [
    {
      type: 'function',
      function: {
        name: 'run_sub_agent',
        description: 'Запустить автономного суб-агента с отдельной ролью и задачей. Подходит для глубокого исследования, написания/проверки кода, альтернативного мнения или распараллеливания работы.',
        parameters: {
          type: 'object',
          properties: {
            role: { type: 'string', description: 'Короткая роль или имя суб-агента (например: Исследователь, Кодер, Критик)' },
            task: { type: 'string', description: 'Чёткая задача для суб-агента со всем нужным контекстом' },
            model: { type: 'string', description: 'Необязательный Model ID (по умолчанию используется текущая модель)' },
            use_tools: { type: 'boolean', description: 'Дать ли суб-агенту веб-поиск, браузер и create_file (по умолчанию true)' },
            effort: { type: 'string', enum: ['', 'low', 'medium', 'high'], description: 'Необязательная глубина размышлений' },
            max_steps: { type: 'integer', description: 'Максимум шагов с инструментами (1–10, по умолчанию 6)' }
          },
          required: ['role', 'task']
        }
      }
    },
    {
      type: 'function',
      function: {
        name: 'run_sub_agents_parallel',
        description: 'Запустить несколько суб-агентов параллельно (до 5 одновременно) и получить все результаты сразу.',
        parameters: {
          type: 'object',
          properties: {
            agents: {
              type: 'array',
              description: 'Список суб-агентов для параллельного выполнения',
              items: {
                type: 'object',
                properties: {
                  role: { type: 'string' },
                  task: { type: 'string' },
                  model: { type: 'string' },
                  use_tools: { type: 'boolean' },
                  effort: { type: 'string', enum: ['', 'low', 'medium', 'high'] }
                },
                required: ['role', 'task']
              }
            }
          },
          required: ['agents']
        }
      }
    }
  ];

  async function executeSingleSubAgent(spec, ctx) {
    const role = String((spec && spec.role) || 'Суб-агент').trim().slice(0, 48);
    const task = String((spec && spec.task) || '').trim();
    const model = String((spec && spec.model) || (settings && settings.model) || '').trim();
    const useTools = spec && spec.use_tools !== undefined ? !!spec.use_tools : true;
    const effort = spec && ['low', 'medium', 'high'].includes(spec.effort) ? spec.effort : '';
    const maxSteps = Math.max(1, Math.min(10, Number(spec && spec.max_steps) || 6));

    const act = {
      type: 'subagent',
      label: 'Суб-агент · ' + role,
      q: model,
      info: 'запуск…',
      preview: '',
      done: false,
      failed: false
    };
    ctx.ai.activity.push(act);
    ctx.live();

    if (!task) {
      act.done = true; act.failed = true; act.info = 'пустая задача'; ctx.live();
      return { role, model, ok: false, error: 'Не передан текст задачи.' };
    }

    const sys = [
      'Ты суб-агент с ролью: ' + role + '.',
      'Выполни задачу точно и верни структурированный результат для главного агента. Без лишней воды.',
      useTools ? 'Доступны web_search, open_url, create_file и браузер (если активны).' : 'Работай без внешних инструментов.'
    ].join('\n');

    let latestText = '';
    try {
      const res = await runModelLoop({
        model,
        effort,
        systemPromptText: sys,
        messages: [{ role: 'user', content: task }],
        useTools,
        maxSteps,
        signal: ctx.signal,
        canOpen: ctx.canOpen,
        discoveredUrls: ctx.discoveredUrls,
        el: ctx.el,
        parentAi: ctx.ai,
        onSource: s => { if (typeof addSource === 'function') addSource(ctx.ai, s); },
        onActivity: subActs => {
          const running = subActs.filter(x => !x.done).pop();
          if (running) {
            act.info = running.label + (running.q ? ' · ' + running.q : '');
            ctx.live();
          }
        },
        onContent: (txt, isLive) => {
          latestText = txt;
          act.preview = txt.slice(-3000);
          if (isLive) {
            act.info = 'пишет · ' + num(txt.length) + ' симв.';
            ctx.live();
          }
        }
      });
      act.done = true;
      act.failed = false;
      act.preview = res.content.slice(0, 6000);
      act.info = 'готово · ' + num(res.content.length) + ' симв.';
      ctx.live();
      return {
        role,
        model: res.model,
        ok: true,
        result: res.content,
        sources: (res.sources || []).slice(0, 8).map(s => ({ title: s.title, url: s.url }))
      };
    } catch (e) {
      if (e.name === 'AbortError') {
        act.done = true; act.failed = true; act.info = 'остановлено'; ctx.live();
        throw e;
      }
      act.done = true; act.failed = true;
      act.info = e.message || 'ошибка';
      if (latestText) act.preview = latestText.slice(0, 4000);
      ctx.live();
      return { role, model, ok: false, error: e.message || 'ошибка выполнения суб-агента' };
    }
  }

  window.getSubAgentTools = () => SUB_AGENT_TOOLS;

  window.handleSubAgentTool = async (name, args, ctx) => {
    if (name === 'run_sub_agent') {
      const res = await executeSingleSubAgent(args || {}, ctx);
      return {
        ok: res.ok,
        info: res.ok ? (res.role + ' · готово') : (res.error || 'ошибка'),
        text: JSON.stringify(res)
      };
    }
    if (name === 'run_sub_agents_parallel') {
      const raw = Array.isArray(args && args.agents) ? args.agents.slice(0, MAX_AGENTS) : [];
      if (!raw.length) {
        return { ok: false, info: 'пустой список суб-агентов', text: JSON.stringify({ ok: false, error: 'agents пуст' }) };
      }
      const results = await Promise.all(raw.map(spec => executeSingleSubAgent(spec, ctx)));
      const okCount = results.filter(r => r.ok).length;
      return {
        ok: okCount > 0,
        info: 'готово: ' + okCount + '/' + results.length,
        text: JSON.stringify({ ok: okCount > 0, total: results.length, completed: okCount, results })
      };
    }
    return null;
  };

  // =========================================================================
  // 2. MULTI-AGENT ROOM OVERLAY UI
  // =========================================================================
  let roomCfg = loadCfg();
  let roomLog = loadLog();
  let roomController = null;
  let roomLiveComments = [];
  let roomCfgOpen = roomLog.length === 0;
  let roomEl = null;

  function injectStyles() {
    if (document.getElementById('agentsRoomStyle')) return;
    const style = document.createElement('style');
    style.id = 'agentsRoomStyle';
    style.textContent = `
      .agents-pill{display:inline-flex;align-items:center;gap:6px;min-height:40px;padding:0 12px;border-radius:var(--r-pill);background:var(--bg2);border:1px solid var(--line);color:var(--fg);font-size:12.5px;white-space:nowrap}
      .agents-pill .ico{color:var(--acc);width:15px;height:15px}
      .agents-pill:hover,.agents-pill:active{border-color:var(--acc);background:var(--bg3)}
      .agents-pill.live{border-color:var(--acc);background:var(--acc-soft);color:var(--acc)}
      @media(max-width:520px){.agents-pill .alb{display:none}.agents-pill{width:40px;padding:0;justify-content:center}}

      details.sa-prev{margin:4px 0 8px 16px;font-size:12px;background:var(--bg2);border:1px solid var(--line);border-radius:var(--r-sm);overflow:hidden}
      details.sa-prev summary{cursor:pointer;padding:8px 12px;color:var(--dim);list-style:none;display:flex;align-items:center;gap:6px;min-height:36px}
      details.sa-prev summary::-webkit-details-marker{display:none}
      details.sa-prev summary::before{content:"▸";color:var(--acc)}
      details.sa-prev[open] summary::before{content:"▾"}
      details.sa-prev div{padding:10px 12px;border-top:1px solid var(--line);white-space:pre-wrap;max-height:220px;overflow:auto;color:var(--fg);line-height:1.55}

      .ar-overlay{position:fixed;inset:0;z-index:45;background:var(--bg);display:none;flex-direction:column;height:100dvh}
      .ar-overlay.open{display:flex;animation:fadeUp .16s ease}
      .ar-head{height:60px;flex-shrink:0;display:flex;align-items:center;gap:10px;padding:0 14px;border-bottom:1px solid var(--line);background:rgba(11,11,10,.96)}
      .ar-title{font-weight:600;font-size:14.5px;display:flex;align-items:center;gap:7px;white-space:nowrap}
      .ar-status{font-size:11.5px;color:var(--mute);padding:4px 10px;border-radius:var(--r-pill);background:var(--bg2);border:1px solid var(--line);overflow:hidden;text-overflow:ellipsis;white-space:nowrap;max-width:44vw}
      .ar-status.run{color:var(--acc);border-color:rgba(255,107,53,.45);background:var(--acc-soft)}
      .ar-hright{margin-left:auto;display:flex;align-items:center;gap:6px}

      .ar-cfg{flex-shrink:0;background:var(--bg2);border-bottom:1px solid var(--line);padding:12px 14px;max-height:46dvh;overflow-y:auto;display:flex;flex-direction:column;gap:10px}
      .ar-cfg[hidden]{display:none!important}
      .ar-roster{display:flex;flex-direction:column;gap:8px}
      .ar-row{display:grid;grid-template-columns:12px minmax(100px,.9fr) minmax(130px,1.5fr) 76px 36px;gap:8px;align-items:center;background:var(--bg);border:1px solid var(--line);border-radius:var(--r-md);padding:8px 10px}
      @media(max-width:640px){
        .ar-row{grid-template-columns:10px 1fr 36px;gap:6px}
        .ar-row .ar-model{grid-column:2/4}
        .ar-row .ar-eff{grid-column:2/3}
        .ar-row .ar-del{grid-column:3/4;grid-row:1/2}
      }
      .ar-dot{width:10px;height:10px;border-radius:50%;flex-shrink:0}
      .ar-inp,.ar-sel{width:100%;min-width:0;min-height:38px;padding:6px 10px;font-size:12.5px;background:var(--bg2);border:1px solid var(--line);border-radius:var(--r-sm);color:var(--fg);outline:0}
      .ar-inp:focus,.ar-sel:focus{border-color:var(--acc)}
      .ar-del{width:36px;height:36px;border-radius:var(--r-pill);color:var(--mute);display:flex;align-items:center;justify-content:center}
      .ar-del:hover:not(:disabled){color:var(--err);background:rgba(255,109,109,.12)}
      .ar-del:disabled{opacity:.3;cursor:default}

      .ar-opts{display:flex;flex-wrap:wrap;align-items:center;gap:8px}
      .ar-opt{display:inline-flex;align-items:center;gap:6px;padding:6px 11px;min-height:36px;border-radius:var(--r-pill);background:var(--bg);border:1px solid var(--line);font-size:12px;color:var(--dim)}
      .ar-opt input[type=checkbox]{accent-color:var(--acc);width:15px;height:15px}
      .ar-opt select{background:transparent;border:0;color:var(--fg);font:inherit;outline:0}
      .ar-presets{display:flex;flex-wrap:wrap;gap:6px;align-items:center}
      .ar-presets span{font-size:11px;color:var(--mute);margin-right:2px}
      .ar-pbtn{padding:5px 10px;min-height:32px;border-radius:var(--r-pill);background:var(--bg);border:1px solid var(--line);font-size:11.5px;color:var(--dim)}
      .ar-pbtn:hover{border-color:var(--acc);color:var(--acc)}

      .ar-feed{flex:1;overflow-y:auto;padding:16px 14px 20px;display:flex;flex-direction:column;gap:12px}
      .ar-feed-inner{width:100%;max-width:860px;margin:0 auto;display:flex;flex-direction:column;gap:12px}
      .ar-empty{margin:32px auto;max-width:480px;text-align:center;padding:24px 20px;border:1px dashed var(--line2);border-radius:var(--r-lg);background:var(--bg2);color:var(--dim);font-size:13px;line-height:1.65}
      .ar-empty b{display:block;color:var(--fg);font-size:15px;margin-bottom:8px}

      .ar-msg{background:var(--bg2);border:1px solid var(--line);border-left:3px solid var(--acc);border-radius:var(--r-md);padding:12px 14px;display:flex;flex-direction:column;gap:8px;animation:fadeUp .16s ease}
      .ar-msg.user{background:var(--bg3);border-left-color:var(--fg)}
      .ar-msg.comment{background:var(--acc-soft);border-color:rgba(255,107,53,.35);border-left-color:var(--acc)}
      .ar-mhead{display:flex;align-items:center;gap:8px;flex-wrap:wrap;font-size:12px}
      .ar-mrole{font-weight:600;color:var(--fg)}
      .ar-mmod{color:var(--mute);font-size:11.5px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;max-width:220px}
      .ar-mtag{margin-left:auto;font-size:11px;padding:2px 8px;border-radius:var(--r-pill);background:var(--bg);border:1px solid var(--line);color:var(--dim)}
      .ar-mlog{display:flex;flex-direction:column;gap:3px;font-size:11.5px;color:var(--dim);background:var(--bg);border:1px solid var(--line);border-radius:var(--r-sm);padding:7px 10px}
      .ar-mlog:empty{display:none}
      .ar-macts{display:flex;gap:6px;flex-wrap:wrap;align-items:center}
      .ar-macts button{font-size:11.5px;padding:5px 10px;min-height:32px;border-radius:var(--r-pill);background:var(--bg);border:1px solid var(--line);color:var(--dim);display:inline-flex;align-items:center;gap:5px}
      .ar-macts button:hover{border-color:var(--acc);color:var(--fg)}

      .ar-foot-bar{flex-shrink:0;display:flex;align-items:center;gap:8px;flex-wrap:wrap;padding:6px 14px;border-top:1px solid var(--line);background:var(--bg2);justify-content:center}
      .ar-foot-bar[hidden]{display:none!important}
      .ar-dock-wrap{flex-shrink:0;padding:10px 14px calc(10px + env(safe-area-inset-bottom,0px));background:var(--bg);border-top:1px solid var(--line)}
      .ar-dock{max-width:860px;margin:0 auto;display:flex;flex-direction:column;gap:8px;background:var(--bg2);border:1px solid var(--line2);border-radius:var(--r-lg);padding:10px 12px}
      .ar-dock textarea{width:100%;background:none;border:0;outline:0;resize:none;color:var(--fg);font-size:13.5px;line-height:1.5;min-height:42px;max-height:130px;padding:2px 4px}
      .ar-dock-row{display:flex;align-items:center;gap:8px;justify-content:flex-end;flex-wrap:wrap}
      .ar-dock-hint{margin-right:auto;font-size:11.5px;color:var(--mute)}
    `;
    document.head.appendChild(style);
  }

  function buildRoomDom() {
    if (roomEl) return roomEl;
    injectStyles();

    const wrap = document.createElement('div');
    wrap.id = 'agentsRoom';
    wrap.className = 'ar-overlay';
    wrap.innerHTML = `
      <header class="ar-head">
        <span class="ar-title"><span class="acc">✻</span> Комната агентов</span>
        <span class="ar-status" id="arStatus">Готово</span>
        <div class="ar-hright">
          <button class="ibtn" id="arToggleCfg" type="button">Состав</button>
          <button class="ibtn ico-only" id="arClose" type="button" title="Закрыть">${ic('x')}</button>
        </div>
      </header>
      <datalist id="arModelsList"></datalist>
      <section class="ar-cfg" id="arCfg">
        <div class="ar-roster" id="arRoster"></div>
        <div class="ar-opts">
          <button class="btn-ghost" id="arAddAgent" type="button">${ic('plus')} Агент</button>
          <label class="ar-opt">Раунды:
            <select id="arRounds">
              <option value="1">1</option>
              <option value="2">2</option>
              <option value="3">3</option>
              <option value="4">4</option>
              <option value="5">5</option>
              <option value="6">6</option>
              <option value="8">8</option>
            </select>
          </label>
          <label class="ar-opt"><input type="checkbox" id="arUseTools"> Инструменты</label>
          <label class="ar-opt"><input type="checkbox" id="arSynth"> Финальный итог</label>
        </div>
        <div class="ar-presets">
          <span>Пресеты:</span>
          <button class="ar-pbtn" type="button" data-preset="code">Код</button>
          <button class="ar-pbtn" type="button" data-preset="debate">Дебаты</button>
          <button class="ar-pbtn" type="button" data-preset="research">Анализ</button>
        </div>
      </section>
      <div class="ar-feed" id="arFeed">
        <div class="ar-feed-inner" id="arFeedInner"></div>
      </div>
      <div class="ar-foot-bar" id="arFootBar" hidden>
        <button class="tbtn" id="arCopyAll" type="button">${ic('copy')} Копировать диалог</button>
        <button class="tbtn" id="arToChat" type="button">${ic('send')} В основной чат</button>
        <button class="tbtn" id="arClear" type="button">${ic('trash')} Очистить</button>
      </div>
      <div class="ar-dock-wrap">
        <div class="ar-dock">
          <textarea id="arInput" rows="2" placeholder="Опишите задачу — выбранные модели обсудят и сделают её вместе…"></textarea>
          <div class="ar-dock-row">
            <span class="ar-dock-hint" id="arHint">Модели видят сообщения друг друга в реальном времени</span>
            <button class="comment-btn" id="arCommentBtn" type="button" hidden>Коммент</button>
            <button class="btn stop" id="arStopBtn" type="button" hidden>${ic('stop')} Стоп</button>
            <button class="btn" id="arRunBtn" type="button">${ic('send')} Запустить</button>
          </div>
        </div>
      </div>
    `;
    document.body.appendChild(wrap);
    roomEl = wrap;

    wrap.querySelector('#arClose').onclick = closeAgentsRoom;
    wrap.querySelector('#arToggleCfg').onclick = () => {
      roomCfgOpen = !roomCfgOpen;
      renderCfgVisibility();
    };
    wrap.querySelector('#arAddAgent').onclick = () => {
      if (roomCfg.agents.length >= MAX_AGENTS) { note('максимум ' + MAX_AGENTS + ' агентов'); return; }
      const avail = safeModelList();
      const idx = roomCfg.agents.length;
      roomCfg.agents.push({
        id: uid(),
        role: 'Агент ' + (idx + 1),
        model: avail[idx % Math.max(1, avail.length)] || settings.model || '',
        effort: '',
        color: AGENT_COLORS[idx % AGENT_COLORS.length]
      });
      saveCfg();
      renderRoster();
    };
    wrap.querySelector('#arRounds').onchange = e => {
      roomCfg.rounds = Math.max(1, Math.min(8, Number(e.target.value) || 3));
      saveCfg();
    };
    wrap.querySelector('#arUseTools').onchange = e => {
      roomCfg.useTools = !!e.target.checked;
      saveCfg();
    };
    wrap.querySelector('#arSynth').onchange = e => {
      roomCfg.synthesize = !!e.target.checked;
      saveCfg();
    };
    wrap.querySelectorAll('[data-preset]').forEach(btn => {
      btn.onclick = () => {
        const p = PRESETS[btn.dataset.preset];
        if (!p) return;
        const avail = safeModelList();
        roomCfg.agents = p.map((item, i) => ({
          id: uid(),
          role: item.role,
          model: (roomCfg.agents[i] && roomCfg.agents[i].model) || avail[i % Math.max(1, avail.length)] || settings.model || '',
          effort: item.effort,
          color: AGENT_COLORS[i % AGENT_COLORS.length]
        }));
        saveCfg();
        renderRoster();
      };
    });

    const inputEl = wrap.querySelector('#arInput');
    if (roomCfg.task && !roomLog.length) inputEl.value = roomCfg.task;
    inputEl.addEventListener('input', () => {
      roomCfg.task = inputEl.value;
      saveCfg();
    });
    inputEl.addEventListener('keydown', e => {
      if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) {
        e.preventDefault();
        if (roomController) sendRoomComment(); else startRoom();
      }
    });

    wrap.querySelector('#arRunBtn').onclick = startRoom;
    wrap.querySelector('#arStopBtn').onclick = () => { if (roomController) roomController.abort(); };
    wrap.querySelector('#arCommentBtn').onclick = sendRoomComment;
    wrap.querySelector('#arCopyAll').onclick = () => copyText(buildTranscriptText());
    wrap.querySelector('#arToChat').onclick = pushRoomToMainChat;
    wrap.querySelector('#arClear').onclick = () => {
      if (roomController) roomController.abort();
      roomLog = [];
      saveLog();
      renderFeed();
      setRoomStatus('Готово', false);
    };

    renderModelsDatalist();
    renderRoster();
    renderCfgVisibility();
    renderFeed();
    return wrap;
  }

  function renderModelsDatalist() {
    if (!roomEl) return;
    const dl = roomEl.querySelector('#arModelsList');
    const list = safeModelList();
    dl.innerHTML = list.map(m => '<option value="' + esc(m) + '"></option>').join('');
  }

  function renderCfgVisibility() {
    if (!roomEl) return;
    roomEl.querySelector('#arCfg').hidden = !roomCfgOpen;
    roomEl.querySelector('#arToggleCfg').classList.toggle('on', roomCfgOpen);
  }

  function renderRoster() {
    if (!roomEl) return;
    roomEl.querySelector('#arRounds').value = String(roomCfg.rounds);
    roomEl.querySelector('#arUseTools').checked = !!roomCfg.useTools;
    roomEl.querySelector('#arSynth').checked = !!roomCfg.synthesize;

    const host = roomEl.querySelector('#arRoster');
    host.innerHTML = '';
    roomCfg.agents.forEach((ag, i) => {
      const row = document.createElement('div');
      row.className = 'ar-row';
      row.innerHTML = `
        <span class="ar-dot" style="background:${esc(ag.color)}"></span>
        <input class="ar-inp ar-role" type="text" maxlength="40" value="${esc(ag.role)}" placeholder="Роль">
        <input class="ar-inp ar-model" type="text" list="arModelsList" value="${esc(ag.model)}" placeholder="Model ID">
        <select class="ar-sel ar-eff" title="Effort">
          <option value="" ${ag.effort === '' ? 'selected' : ''}>Авто</option>
          <option value="low" ${ag.effort === 'low' ? 'selected' : ''}>Low</option>
          <option value="medium" ${ag.effort === 'medium' ? 'selected' : ''}>Med</option>
          <option value="high" ${ag.effort === 'high' ? 'selected' : ''}>High</option>
        </select>
        <button class="ar-del" type="button" title="Удалить" ${roomCfg.agents.length <= MIN_AGENTS ? 'disabled' : ''}>${ic('x')}</button>
      `;
      row.querySelector('.ar-role').oninput = e => { ag.role = e.target.value; saveCfg(); };
      row.querySelector('.ar-model').oninput = e => { ag.model = e.target.value.trim(); saveCfg(); };
      row.querySelector('.ar-eff').onchange = e => { ag.effort = e.target.value; saveCfg(); };
      row.querySelector('.ar-del').onclick = () => {
        if (roomCfg.agents.length <= MIN_AGENTS) return;
        roomCfg.agents.splice(i, 1);
        saveCfg();
        renderRoster();
      };
      host.appendChild(row);
    });
    roomEl.querySelector('#arAddAgent').disabled = roomCfg.agents.length >= MAX_AGENTS;
  }

  function setRoomStatus(text, running) {
    if (!roomEl) return;
    const st = roomEl.querySelector('#arStatus');
    st.textContent = text;
    st.classList.toggle('run', !!running);
    const pill = document.getElementById('agentsBtn');
    if (pill) pill.classList.toggle('live', !!running);
    roomEl.querySelector('#arRunBtn').hidden = !!running;
    roomEl.querySelector('#arStopBtn').hidden = !running;
    roomEl.querySelector('#arCommentBtn').hidden = !running;
    roomEl.querySelector('#arInput').placeholder = running
      ? 'Комментарий в эфир — модели учтут без остановки…'
      : 'Опишите задачу — выбранные модели обсудят и сделают её вместе…';
    roomEl.querySelector('#arHint').textContent = running
      ? 'Живой режим: пишите правки, работа не прерывается'
      : 'Модели видят сообщения друг друга в реальном времени';
  }

  function renderMsgCard(m, isLive) {
    const card = document.createElement('div');
    card.className = 'ar-msg ' + (m.kind || 'agent');
    card.dataset.id = m.id;
    if (m.color) card.style.borderLeftColor = m.color;
    updateMsgCard(card, m, isLive);
    return card;
  }

  function updateMsgCard(card, m, isLive) {
    let head = card.querySelector('.ar-mhead');
    if (!head) {
      card.innerHTML = '<div class="ar-mhead"></div><div class="ar-mlog"></div><div class="md"></div><div class="ar-macts"></div>';
      head = card.querySelector('.ar-mhead');
    }
    const dot = m.kind === 'agent' && m.color
      ? '<span class="ar-dot" style="background:' + esc(m.color) + '"></span>'
      : '';
    head.innerHTML = dot
      + '<span class="ar-mrole">' + esc(m.role || 'Модель') + '</span>'
      + (m.model ? '<span class="ar-mmod">' + esc(m.model) + '</span>' : '')
      + (m.roundLabel ? '<span class="ar-mtag">' + esc(m.roundLabel) + '</span>' : '');

    const logBox = card.querySelector('.ar-mlog');
    const acts = m.activity || [];
    if (acts.length) {
      let html = acts.map(a => {
        const cls = !a.done ? 'run' : a.failed ? 'fail' : 'ok';
        const res = !a.done ? (a.info || 'выполняется') : (a.info || (a.failed ? 'ошибка' : 'готово'));
        return '<div class="ti ' + cls + '"><span class="b">●</span><span class="tn">' + esc(a.label || 'Шаг') + '</span><span class="ta">' + esc(a.q || '') + '</span> — ' + esc(res) + '</div>';
      }).join('');
      if (acts.some(a => a.type === 'browser') && typeof hasBrowser === 'function' && hasBrowser()) {
        html += '<div class="log-bar"><span>Среда браузера ИИ</span><button class="watch-btn" type="button" data-watch="1">' + ic('globe') + 'Смотреть браузер</button></div>';
      }
      logBox.innerHTML = html;
      const wb = logBox.querySelector('[data-watch]');
      if (wb) wb.onclick = () => { if (window.BaseBrowser) window.BaseBrowser.show(); };
    } else {
      logBox.innerHTML = '';
    }

    const md = card.querySelector('.md');
    if (m.content) {
      renderContent(md, m.content, !!isLive);
    } else if (isLive) {
      md.innerHTML = '<span style="color:var(--mute)">…думает</span>';
    } else {
      md.innerHTML = '';
    }
    if (m.error) {
      const errEl = document.createElement('div');
      errEl.className = 'err';
      errEl.textContent = '⎿  ' + m.error;
      md.appendChild(errEl);
    }

    const foot = card.querySelector('.ar-macts');
    if (!isLive && m.content) {
      if (!foot.dataset.ready) {
        foot.dataset.ready = '1';
        foot.innerHTML = '<button type="button" data-copy="1">' + ic('copy') + 'Копировать</button>';
        foot.querySelector('[data-copy]').onclick = () => copyText(m.content);
      }
    } else {
      foot.innerHTML = '';
      foot.dataset.ready = '';
    }
  }

  function scrollFeedIfNearBottom(force) {
    if (!roomEl) return;
    const feed = roomEl.querySelector('#arFeed');
    const near = feed.scrollHeight - feed.scrollTop - feed.clientHeight < 140;
    if (force || near) feed.scrollTop = feed.scrollHeight;
  }

  function renderFeed() {
    if (!roomEl) return;
    const inner = roomEl.querySelector('#arFeedInner');
    inner.innerHTML = '';
    roomEl.querySelector('#arFootBar').hidden = roomLog.length === 0;
    if (!roomLog.length) {
      inner.innerHTML = '<div class="ar-empty"><b>Живая работа нескольких моделей</b>Выберите 2–5 моделей и роли наверху, опишите задачу и нажмите «Запустить». Модели будут обсуждать, проверять друг друга, искать в сети, собирать файлы и отвечать в прямом эфире.</div>';
      return;
    }
    roomLog.forEach(m => inner.appendChild(renderMsgCard(m, false)));
    scrollFeedIfNearBottom(true);
  }

  function sendRoomComment() {
    if (!roomEl || !roomController) return;
    const inputEl = roomEl.querySelector('#arInput');
    const txt = inputEl.value.trim();
    if (!txt) { inputEl.focus(); return; }
    inputEl.value = '';
    roomCfg.task = '';
    saveCfg();
    roomLiveComments.push(txt);
    const cm = {
      id: uid(),
      kind: 'comment',
      role: 'Ваш комментарий',
      model: '',
      color: '#ff6b35',
      roundLabel: 'В эфир',
      content: txt,
      activity: [],
      t: Date.now()
    };
    roomLog.push(cm);
    roomEl.querySelector('#arFeedInner').appendChild(renderMsgCard(cm, false));
    roomEl.querySelector('#arFootBar').hidden = false;
    scrollFeedIfNearBottom(true);
    saveLog();
    note('комментарий передан моделям');
  }

  function buildTranscriptText() {
    return roomLog.map(m => {
      const head = m.kind === 'user' ? '[ЗАДАЧА]' : m.kind === 'comment' ? '[КОММЕНТАРИЙ ПОЛЬЗОВАТЕЛЯ]' : ('[' + m.role + (m.model ? ' · ' + m.model : '') + ' | ' + (m.roundLabel || '') + ']');
      return head + '\n' + (m.content || m.error || '');
    }).join('\n\n---\n\n');
  }

  function pushRoomToMainChat() {
    if (!roomLog.length) return;
    let chat = currentChat();
    if (!chat) {
      chat = { id: uid(), title: 'Комната агентов', messages: [], created: Date.now(), updated: Date.now() };
      chats.unshift(chat);
      currentId = chat.id;
    }
    const lastAgent = [...roomLog].reverse().find(m => m.kind === 'agent' && m.content && !m.error);
    const taskMsg = roomLog.find(m => m.kind === 'user');
    chat.messages.push({
      id: uid(),
      role: 'user',
      t: Date.now(),
      content: 'Итог комнаты агентов' + (taskMsg ? (': ' + taskMsg.content.slice(0, 140)) : ''),
      attachments: []
    });
    chat.messages.push({
      id: uid(),
      role: 'assistant',
      t: Date.now(),
      content: (lastAgent ? lastAgent.content : '') + '\n\n<details>\n<summary>Полный диалог (' + roomLog.length + ' сообщ.)</summary>\n\n' + buildTranscriptText() + '\n\n</details>',
      reasoning: '',
      activity: [],
      sources: [],
      model: lastAgent ? lastAgent.model : settings.model
    });
    chat.updated = Date.now();
    if (!chat.title) chat.title = 'Комната агентов';
    saveChats();
    renderList();
    renderThread();
    closeAgentsRoom();
    note('результат добавлен в чат');
  }

  function formatHistoryForAgent(agent, history, taskText) {
    const lines = history.map(m => {
      if (m.kind === 'user') return '[Задача пользователя]:\n' + m.content;
      if (m.kind === 'comment') return '[ЖИВОЙ КОММЕНТАРИЙ ПОЛЬЗОВАТЕЛЯ]:\n' + m.content;
      const who = m.role + (m.model ? ' (' + m.model + ')' : '');
      return '[' + who + ' · ' + (m.roundLabel || '') + ']:\n' + (m.content || '');
    }).join('\n\n');
    return 'Общая задача: ' + taskText + '\n\nХод обсуждения:\n' + lines + '\n\nТвоя очередь ответить как «' + agent.role + '».';
  }

  async function startRoom() {
    if (roomController) return;
    if (!settings || !settings.apiKey) {
      closeAgentsRoom();
      openSettings();
      note('укажите API ключ');
      return;
    }
    const inputEl = roomEl.querySelector('#arInput');
    const task = inputEl.value.trim();
    if (!task) { note('введите задачу'); inputEl.focus(); return; }

    const activeAgents = roomCfg.agents.filter(a => a.role.trim() && (a.model.trim() || settings.model));
    if (activeAgents.length < MIN_AGENTS) {
      note('нужно минимум ' + MIN_AGENTS + ' агента с указанными моделями');
      return;
    }
    activeAgents.forEach(a => { if (!a.model.trim()) a.model = settings.model; });
    saveCfg();

    roomController = new AbortController();
    const signal = roomController.signal;
    roomLiveComments = [];
    roomCfgOpen = false;
    renderCfgVisibility();
    inputEl.value = '';
    roomCfg.task = '';
    saveCfg();

    const inner = roomEl.querySelector('#arFeedInner');
    if (!roomLog.length) inner.innerHTML = '';

    const userEntry = {
      id: uid(),
      kind: 'user',
      role: 'Задача',
      model: '',
      color: '#eceae4',
      roundLabel: 'Старт',
      content: task,
      activity: [],
      t: Date.now()
    };
    roomLog.push(userEntry);
    inner.appendChild(renderMsgCard(userEntry, false));
    roomEl.querySelector('#arFootBar').hidden = false;
    scrollFeedIfNearBottom(true);
    saveLog();

    const discoveredUrls = new Set();
    const urlMatches = task.match(/https?:\/\/[^\s<>"'`]+/g) || [];
    urlMatches.forEach(u => discoveredUrls.add(normSearchUrl(u)));
    const allowUrl = u => {
      const sn = normSearchUrl(u);
      return !!sn && discoveredUrls.has(sn);
    };

    const totalRounds = roomCfg.rounds;
    const rosterNames = activeAgents.map(a => a.role + ' (' + a.model + ')').join(', ');

    try {
      const runTurn = async (agent, roundLabel, isSynth) => {
        if (signal.aborted) { const ab = new Error('остановлено'); ab.name = 'AbortError'; throw ab; }
        setRoomStatus(roundLabel + ' · ' + agent.role, true);

        const entry = {
          id: uid(),
          kind: 'agent',
          role: agent.role,
          model: agent.model,
          color: agent.color,
          roundLabel,
          content: '',
          activity: [],
          t: Date.now()
        };
        roomLog.push(entry);
        const card = renderMsgCard(entry, true);
        inner.appendChild(card);
        scrollFeedIfNearBottom(true);

        const sys = [
          'Ты участник командной комнаты ИИ-моделей. Твоя роль: ' + agent.role + '.',
          'Состав команды: ' + rosterNames + '.',
          isSynth
            ? 'Подведи финальный итог всей работы команды: собери лучшее решение, устрани противоречия и выведи готовые файлы блоком ```file:имя.расширение или через create_file.'
            : 'Внимательно читай сообщения коллег, дополняй, спорь по делу, исправляй ошибки и продвигай задачу к готовому результату. Пиши кратко и по сути. Файлы выводи блоком ```file:имя.расширение или через create_file.',
          roomCfg.useTools
            ? 'Доступны инструменты: web_search, open_url (offset/limit), create_file' + (typeof hasBrowser === 'function' && hasBrowser() ? ' и ПК-среда браузера browser_*.' : '.')
            : 'Работай без инструментов, только рассуждением и кодом/текстом.'
        ].join('\n');

        let raf = 0;
        const scheduleCard = (isLive) => {
          if (raf) return;
          raf = requestAnimationFrame(() => {
            raf = 0;
            updateMsgCard(card, entry, isLive);
            scrollFeedIfNearBottom(false);
          });
        };

        const historyBefore = roomLog.slice(0, -1);
        try {
          const res = await runModelLoop({
            model: agent.model,
            effort: agent.effort,
            systemPromptText: sys,
            messages: [{ role: 'user', content: formatHistoryForAgent(agent, historyBefore, task) }],
            useTools: roomCfg.useTools,
            maxSteps: roomCfg.useTools ? 8 : 1,
            signal,
            canOpen: allowUrl,
            discoveredUrls,
            el: card,
            onLiveComments: () => roomLiveComments.length ? roomLiveComments.splice(0, roomLiveComments.length) : null,
            onActivity: acts => {
              entry.activity = acts.slice();
              scheduleCard(true);
            },
            onContent: (txt, isLive) => {
              entry.content = txt;
              scheduleCard(isLive);
            }
          });
          if (raf) { cancelAnimationFrame(raf); raf = 0; }
          entry.content = res.content || '_Пустой ответ._';
          entry.activity.forEach(a => { a.done = true; });
          updateMsgCard(card, entry, false);
        } catch (e) {
          if (raf) { cancelAnimationFrame(raf); raf = 0; }
          if (e.name === 'AbortError') {
            entry.content = entry.content || '_Остановлено._';
            updateMsgCard(card, entry, false);
            throw e;
          }
          entry.error = humanError ? humanError(e) : (e.message || 'ошибка');
          updateMsgCard(card, entry, false);
        }
        saveLog();
      };

      for (let r = 1; r <= totalRounds; r++) {
        for (const agent of activeAgents) {
          await runTurn(agent, 'Раунд ' + r + '/' + totalRounds, false);
        }
      }
      if (roomCfg.synthesize && !signal.aborted) {
        await runTurn(activeAgents[0], 'Итог', true);
      }
      setRoomStatus('Готово', false);
      note('комната агентов завершила работу');
    } catch (e) {
      if (e.name === 'AbortError') {
        setRoomStatus('Остановлено', false);
        note('остановлено');
      } else {
        setRoomStatus('Ошибка', false);
        note(e.message || 'ошибка в комнате агентов');
      }
    } finally {
      roomController = null;
      saveLog();
    }
  }

  window.openAgentsRoom = () => {
    const el = buildRoomDom();
    renderModelsDatalist();
    el.classList.add('open');
    scrollFeedIfNearBottom(true);
  };

  window.closeAgentsRoom = () => {
    if (roomEl) roomEl.classList.remove('open');
  };

  window.isAgentsRoomOpen = () => !!(roomEl && roomEl.classList.contains('open'));

  // Inject styles immediately and bind top-bar button
  injectStyles();
  const ab = document.getElementById('agentsBtn');
  if (ab) ab.onclick = window.openAgentsRoom;
})();
