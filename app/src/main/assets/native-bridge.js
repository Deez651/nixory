(function () {
  if (window.__baseBridgeLoaded) return;
  window.__baseBridgeLoaded = true;

  var origFetch = window.fetch ? window.fetch.bind(window) : null;
  var reqSeq = 0;
  var browserSeq = 0;
  var buildSeq = 0;
  var pendingReqs = Object.create(null);
  var pendingBrowser = Object.create(null);
  var pendingBuild = Object.create(null);
  var blobStore = new Map();

  function getBridge() {
    return window.BaseBridge || null;
  }

  function decodeBase64(b64) {
    var bin = atob(b64);
    var len = bin.length;
    var bytes = new Uint8Array(len);
    for (var i = 0; i < len; i++) {
      bytes[i] = bin.charCodeAt(i);
    }
    return bytes;
  }

  function normalizeHeaders(input) {
    var out = {};
    if (!input) return out;
    if (typeof Headers !== 'undefined' && input instanceof Headers) {
      input.forEach(function (v, k) { out[k] = v; });
    } else if (Array.isArray(input)) {
      for (var i = 0; i < input.length; i++) {
        if (input[i] && input[i].length >= 2) {
          out[String(input[i][0])] = String(input[i][1]);
        }
      }
    } else if (typeof input === 'object') {
      var keys = Object.keys(input);
      for (var j = 0; j < keys.length; j++) {
        var key = keys[j];
        if (input[key] !== undefined && input[key] !== null) {
          out[key] = String(input[key]);
        }
      }
    }
    return out;
  }

  function isLocalHost(hostname) {
    return hostname === 'localhost' || hostname === '127.0.0.1';
  }

  function makeAbortError() {
    try {
      return new DOMException('The operation was aborted.', 'AbortError');
    } catch (e) {
      var err = new Error('The operation was aborted.');
      err.name = 'AbortError';
      return err;
    }
  }

  function handleMessage(raw) {
    var msg;
    try {
      msg = typeof raw === 'string' ? JSON.parse(raw) : raw;
    } catch (e) {
      return;
    }
    if (!msg) return;
    if (msg.type === 'download_result') {
      if (typeof window.__baseDownloadEvent === 'function') {
        try { window.__baseDownloadEvent(msg); } catch (e) {}
      }
      return;
    }
    if (
      msg.type === 'auth_state' ||
      msg.type === 'auth_cancelled' ||
      msg.type === 'auth_error' ||
      msg.type === 'cloud_chats' ||
      msg.type === 'cloud_sync_status'
    ) {
      if (typeof window.__baseCloudEvent === 'function') {
        try { window.__baseCloudEvent(msg); } catch (e) {}
      }
      return;
    }
    if (msg.type === 'browser_result') {
      var bp = pendingBrowser[msg.id];
      if (!bp) return;
      delete pendingBrowser[msg.id];
      clearTimeout(bp.timer);
      if (bp.onAbort && bp.signal) {
        try { bp.signal.removeEventListener('abort', bp.onAbort); } catch (e) {}
      }
      if (msg.ok) bp.resolve(msg.data || {});
      else bp.reject(new Error(msg.error || 'Ошибка браузера'));
      return;
    }
    if (msg.type === 'browser_state') {
      if (typeof window.__baseBrowserState === 'function') {
        try { window.__baseBrowserState(msg); } catch (e) {}
      }
      return;
    }
    if (msg.type === 'user_comment') {
      if (typeof window.__baseLiveComment === 'function') {
        try { window.__baseLiveComment(msg.text || ''); } catch (e) {}
      }
      return;
    }
    if (msg.type === 'file_build_result') {
      var fp = pendingBuild[msg.id];
      if (!fp) return;
      delete pendingBuild[msg.id];
      clearTimeout(fp.timer);
      if (msg.ok) fp.resolve(msg.data || {});
      else fp.reject(new Error((msg.data && msg.data.message) || 'Ошибка сборки файла'));
      return;
    }
    if (!msg.id) return;
    var entry = pendingReqs[msg.id];
    if (!entry) return;

    if (msg.type === 'headers') {
      var status = msg.status || 0;
      var statusText = msg.statusText || '';
      var hdrs;
      try {
        hdrs = new Headers(msg.headers || {});
      } catch (e) {
        hdrs = new Headers();
      }

      var nullBody = status === 101 || status === 204 || status === 205 || status === 304;
      if (nullBody) {
        entry.headersSent = true;
        entry.closed = true;
        delete pendingReqs[msg.id];
        entry.resolve(new Response(null, { status: status, statusText: statusText, headers: hdrs }));
        return;
      }

      var stream = new ReadableStream({
        start: function (controller) {
          entry.controller = controller;
          if (entry.queued.length) {
            for (var i = 0; i < entry.queued.length; i++) {
              controller.enqueue(entry.queued[i]);
            }
            entry.queued.length = 0;
          }
          if (entry.pendingEnd) {
            entry.closed = true;
            delete pendingReqs[msg.id];
            try { controller.close(); } catch (e) {}
          } else if (entry.pendingError) {
            entry.closed = true;
            delete pendingReqs[msg.id];
            try { controller.error(entry.pendingError); } catch (e) {}
          }
        },
        cancel: function () {
          entry.closed = true;
          delete pendingReqs[msg.id];
          var bridge = getBridge();
          if (bridge) {
            try { bridge.postMessage(JSON.stringify({ type: 'http_abort', id: msg.id })); } catch (e) {}
          }
        }
      });

      entry.headersSent = true;
      entry.resolve(new Response(stream, { status: status, statusText: statusText, headers: hdrs }));
    } else if (msg.type === 'chunk') {
      if (entry.closed) return;
      var bytes;
      try {
        bytes = decodeBase64(msg.data || '');
      } catch (e) {
        return;
      }
      if (entry.controller) {
        try { entry.controller.enqueue(bytes); } catch (e) {}
      } else {
        entry.queued.push(bytes);
      }
    } else if (msg.type === 'end') {
      if (entry.closed) return;
      if (entry.onAbort && entry.signal) {
        try { entry.signal.removeEventListener('abort', entry.onAbort); } catch (e) {}
      }
      if (entry.controller) {
        entry.closed = true;
        delete pendingReqs[msg.id];
        try { entry.controller.close(); } catch (e) {}
      } else if (entry.headersSent) {
        entry.pendingEnd = true;
      } else {
        entry.closed = true;
        delete pendingReqs[msg.id];
        entry.reject(new TypeError('Failed to fetch'));
      }
    } else if (msg.type === 'error') {
      if (entry.closed) return;
      if (entry.onAbort && entry.signal) {
        try { entry.signal.removeEventListener('abort', entry.onAbort); } catch (e) {}
      }
      var err = msg.aborted ? makeAbortError() : new TypeError(msg.message || 'Failed to fetch');
      if (!entry.headersSent) {
        entry.closed = true;
        delete pendingReqs[msg.id];
        entry.reject(err);
      } else if (entry.controller) {
        entry.closed = true;
        delete pendingReqs[msg.id];
        try { entry.controller.error(err); } catch (e) {}
      } else {
        entry.pendingError = err;
      }
    }
  }

  function attachListener() {
    var bridge = getBridge();
    if (bridge && !bridge.__listenerAttached) {
      bridge.__listenerAttached = true;
      bridge.onmessage = function (event) {
        handleMessage(event && event.data);
      };
    }
  }

  attachListener();

  function bodyToText(body) {
    if (body === undefined || body === null) return Promise.resolve(null);
    if (typeof body === 'string') return Promise.resolve(body);
    if (body instanceof URLSearchParams) return Promise.resolve(body.toString());
    if (typeof Blob !== 'undefined' && body instanceof Blob) return body.text();
    if (body instanceof ArrayBuffer || ArrayBuffer.isView(body)) {
      return Promise.resolve(new TextDecoder().decode(body));
    }
    return Promise.resolve(String(body));
  }

  window.fetch = function (input, init) {
    attachListener();
    var bridge = getBridge();
    if (!bridge) {
      return origFetch(input, init);
    }

    var rawUrl;
    var method = 'GET';
    var headers = {};
    var body = null;
    var signal = null;

    if (typeof Request !== 'undefined' && input instanceof Request) {
      rawUrl = input.url;
      method = input.method || 'GET';
      headers = normalizeHeaders(input.headers);
      signal = input.signal || null;
    } else {
      rawUrl = String(input);
    }

    if (init) {
      if (init.method) method = String(init.method);
      if (init.headers) {
        var extra = normalizeHeaders(init.headers);
        var ek = Object.keys(extra);
        for (var i = 0; i < ek.length; i++) headers[ek[i]] = extra[ek[i]];
      }
      if (init.body !== undefined) body = init.body;
      if (init.signal) signal = init.signal;
    }

    var parsed;
    try {
      parsed = new URL(rawUrl, location.href);
    } catch (e) {
      return origFetch(input, init);
    }

    // Use regular WebView fetch for local assets, blob:, and data: URLs
    if (
      (parsed.protocol !== 'https:' && parsed.protocol !== 'http:') ||
      parsed.origin === location.origin
    ) {
      return origFetch(input, init);
    }

    // Allow cleartext HTTP only for localhost / 127.0.0.1
    if (parsed.protocol === 'http:' && !isLocalHost(parsed.hostname)) {
      return Promise.reject(new TypeError('Cleartext HTTP is not permitted'));
    }

    if (signal && signal.aborted) {
      return Promise.reject(makeAbortError());
    }

    return bodyToText(body).then(function (bodyText) {
      return new Promise(function (resolve, reject) {
        var id = 'r' + (++reqSeq);
        var entry = {
          resolve: resolve,
          reject: reject,
          controller: null,
          queued: [],
          headersSent: false,
          closed: false,
          pendingEnd: false,
          pendingError: null,
          signal: signal,
          onAbort: null
        };

        if (signal) {
          entry.onAbort = function () {
            if (entry.closed) return;
            var err = makeAbortError();
            if (!entry.headersSent) {
              entry.closed = true;
              delete pendingReqs[id];
              reject(err);
            } else if (entry.controller) {
              entry.closed = true;
              delete pendingReqs[id];
              try { entry.controller.error(err); } catch (e) {}
            } else {
              entry.pendingError = err;
            }
            try { bridge.postMessage(JSON.stringify({ type: 'http_abort', id: id })); } catch (e) {}
          };
          signal.addEventListener('abort', entry.onAbort, { once: true });
        }

        pendingReqs[id] = entry;
        try {
          bridge.postMessage(JSON.stringify({
            type: 'http_start',
            id: id,
            url: parsed.href,
            method: method.toUpperCase(),
            headers: headers,
            body: bodyText
          }));
        } catch (e) {
          delete pendingReqs[id];
          reject(new TypeError('Failed to fetch'));
        }
      });
    });
  };

  // Track created blobs so <a download> intercepts blob: URLs reliably
  var origCreateObjectURL = URL.createObjectURL.bind(URL);
  var origRevokeObjectURL = URL.revokeObjectURL.bind(URL);

  URL.createObjectURL = function (obj) {
    var url = origCreateObjectURL(obj);
    if (typeof Blob !== 'undefined' && obj instanceof Blob) {
      blobStore.set(url, obj);
    }
    return url;
  };

  URL.revokeObjectURL = function (url) {
    setTimeout(function () {
      blobStore.delete(url);
      origRevokeObjectURL(url);
    }, 1500);
  };

  function reportDownloadError(msg) {
    if (typeof window.__baseDownloadEvent === 'function') {
      try { window.__baseDownloadEvent({ type: 'download_result', ok: false, message: msg }); } catch (e) {}
    }
  }

  function sendDownload(filename, dataUrl, mimeType) {
    attachListener();
    var bridge = getBridge();
    if (!bridge) {
      reportDownloadError('мост скачивания недоступен');
      return false;
    }
    var comma = dataUrl.indexOf(',');
    var base64 = comma >= 0 ? dataUrl.slice(comma + 1) : '';
    var inferredMime = mimeType || '';
    if (!inferredMime && comma > 5) {
      var header = dataUrl.slice(5, comma);
      var semi = header.indexOf(';');
      inferredMime = semi >= 0 ? header.slice(0, semi) : header;
    }
    try {
      bridge.postMessage(JSON.stringify({
        type: 'download',
        filename: filename || 'file.txt',
        mimeType: inferredMime || 'application/octet-stream',
        base64: base64
      }));
      return true;
    } catch (e) {
      reportDownloadError('ошибка передачи файла');
      return false;
    }
  }

  function interceptAnchorDownload(anchor) {
    if (!anchor) return false;
    var href = anchor.getAttribute('href') || '';
    var downloadName = anchor.getAttribute('download');
    if (downloadName === null && !href.startsWith('blob:') && !href.startsWith('data:')) {
      return false;
    }
    if (!href.startsWith('blob:') && !href.startsWith('data:')) {
      return false;
    }

    var filename = (downloadName && downloadName.trim()) ? downloadName.trim() : 'file.txt';

    if (href.startsWith('data:')) {
      return sendDownload(filename, href, '');
    }

    var blob = blobStore.get(href);
    if (blob) {
      var reader = new FileReader();
      reader.onload = function () {
        if (typeof reader.result === 'string') {
          sendDownload(filename, reader.result, blob.type || '');
        }
      };
      reader.readAsDataURL(blob);
      return true;
    }

    if (origFetch) {
      origFetch(href).then(function (r) { return r.blob(); }).then(function (b) {
        var reader = new FileReader();
        reader.onload = function () {
          if (typeof reader.result === 'string') {
            sendDownload(filename, reader.result, b.type || '');
          }
        };
        reader.readAsDataURL(b);
      }).catch(function () {});
      return true;
    }
    return false;
  }

  var origAnchorClick = HTMLAnchorElement.prototype.click;
  HTMLAnchorElement.prototype.click = function () {
    if (interceptAnchorDownload(this)) return;
    return origAnchorClick.apply(this, arguments);
  };

  document.addEventListener('click', function (e) {
    var el = e.target && e.target.closest ? e.target.closest('a[download]') : null;
    if (el && interceptAnchorDownload(el)) {
      e.preventDefault();
      return;
    }
    var a = e.target && e.target.closest ? e.target.closest('a[href]') : null;
    if (a) {
      var raw = (a.getAttribute('href') || '').trim();
      if (raw && raw[0] !== '#') {
        try {
          var u = new URL(raw, location.href);
          if (u.hostname === 'appassets.androidplatform.net' && u.pathname !== '/assets/index.html') {
            e.preventDefault();
          }
        } catch (err) {}
      }
    }
  }, true);

  function postCloud(payload) {
    attachListener();
    var bridge = getBridge();
    if (!bridge) return false;
    try {
      bridge.postMessage(JSON.stringify(payload));
      return true;
    } catch (e) {
      return false;
    }
  }

  window.BaseFiles = {
    available: function () { return !!getBridge(); },
    saveText: function (filename, content, mimeType) {
      return postCloud({
        type: 'download_text',
        filename: filename || 'file.txt',
        mimeType: mimeType || 'text/plain',
        content: String(content == null ? '' : content)
      });
    }
  };

  window.BaseBrowser = {
    available: function () { return !!getBridge(); },
    show: function () { return postCloud({ type: 'browser_show' }); },
    hide: function () { return postCloud({ type: 'browser_hide' }); },
    exec: function (action, params, signal) {
      attachListener();
      var bridge = getBridge();
      if (!bridge) return Promise.reject(new Error('Браузер ИИ недоступен в этом режиме'));
      if (signal && signal.aborted) return Promise.reject(makeAbortError());
      return new Promise(function (resolve, reject) {
        var id = 'b' + (++browserSeq);
        var entry = { resolve: resolve, reject: reject, signal: signal, onAbort: null, timer: null };
        entry.timer = setTimeout(function () {
          if (!pendingBrowser[id]) return;
          delete pendingBrowser[id];
          if (entry.onAbort && signal) {
            try { signal.removeEventListener('abort', entry.onAbort); } catch (e) {}
          }
          reject(new Error('Таймаут действия браузера'));
        }, 48000);
        if (signal) {
          entry.onAbort = function () {
            if (!pendingBrowser[id]) return;
            delete pendingBrowser[id];
            clearTimeout(entry.timer);
            reject(makeAbortError());
          };
          signal.addEventListener('abort', entry.onAbort, { once: true });
        }
        pendingBrowser[id] = entry;
        try {
          bridge.postMessage(JSON.stringify({
            type: 'browser_exec',
            id: id,
            action: String(action || ''),
            params: params || {}
          }));
        } catch (e) {
          delete pendingBrowser[id];
          clearTimeout(entry.timer);
          reject(new Error('Не удалось передать команду браузеру'));
        }
      });
    }
  };

  window.BaseFileBuilder = {
    available: function () { return !!getBridge(); },
    build: function (params, signal) {
      attachListener();
      var bridge = getBridge();
      if (!bridge) return Promise.reject(new Error('Сборка файлов недоступна'));
      if (signal && signal.aborted) return Promise.reject(makeAbortError());
      return new Promise(function (resolve, reject) {
        var id = 'f' + (++buildSeq);
        var entry = { resolve: resolve, reject: reject, timer: null };
        entry.timer = setTimeout(function () {
          if (!pendingBuild[id]) return;
          delete pendingBuild[id];
          reject(new Error('Таймаут сборки файла'));
        }, 45000);
        pendingBuild[id] = entry;
        try {
          bridge.postMessage(JSON.stringify({
            type: 'file_build',
            id: id,
            params: params || {}
          }));
        } catch (e) {
          delete pendingBuild[id];
          clearTimeout(entry.timer);
          reject(new Error('Не удалось передать запрос сборки файла'));
        }
      });
    }
  };

  window.BaseCloud = {
    available: function () { return !!getBridge(); },
    requestStatus: function () { return postCloud({ type: 'auth_status' }); },
    signIn: function () { return postCloud({ type: 'auth_sign_in' }); },
    signOut: function () { return postCloud({ type: 'auth_sign_out' }); },
    upsertChat: function (chat) { return postCloud({ type: 'cloud_upsert_chat', chat: chat }); },
    deleteChat: function (chatId) { return postCloud({ type: 'cloud_delete_chat', chatId: String(chatId || '') }); },
    clearChats: function () { return postCloud({ type: 'cloud_clear_chats' }); }
  };
})();
