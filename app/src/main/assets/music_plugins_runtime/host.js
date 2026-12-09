(() => {
  const native = window.SongPluginNative;
  const waiting = new Map();
  let sequence = 0;
  const abortError = () => new DOMException('Aborted', 'AbortError');
  const request = (op, args = {}, signal) => new Promise((resolve, reject) => {
    if (signal?.aborted) { reject(abortError()); return; }
    const id = String(++sequence);
    const onAbort = () => {
      if (!waiting.delete(id)) return;
      signal.removeEventListener('abort', onAbort);
      native.post(JSON.stringify({id, op: 'cancel'}));
      reject(abortError());
    };
    const cleanup = () => signal?.removeEventListener('abort', onAbort);
    waiting.set(id, {resolve, reject, cleanup});
    signal?.addEventListener('abort', onAbort, {once: true});
    try { native.post(JSON.stringify({id, op, args})); }
    catch (error) { waiting.delete(id); cleanup(); reject(error); }
  });
  window.__songNativeResult = result => {
    const item = waiting.get(result.id);
    if (!item) return;
    waiting.delete(result.id);
    item.cleanup();
    if (result.error) {
      const error = new Error(result.error.message);
      error.code = result.error.code;
      item.reject(error);
    } else item.resolve(result.value);
  };
  const sync = (op, args) => {
    const result = JSON.parse(native.sync(JSON.stringify({op, args})));
    if (result.error) {
      const error = new Error(result.error.message);
      error.code = result.error.code || 'plugin';
      throw error;
    }
    return result.value;
  };
  const config = JSON.parse(native.config());
  // Source scripts sometimes log request failures. Keep account-bearing messages inside the bridge.
  for (const method of ['log', 'warn', 'error', 'info', 'debug', 'trace']) console[method] = () => {};
  window.host = {
    platform: 'android', arch: config.arch, dir: '', dataDir: '',
    language: () => 'zh-CN',
    setting: key => sync('setting', {key}),
    t: (text, values = {}) => Object.entries(values).reduce(
      (result, [key, value]) => result.split(`{${key}}`).join(String(value)),
      config.translations[text] || text),
    storage: {
      get: key => sync('storageGet', {key}),
      set: (key, value) => sync('storageSet', {key, value}),
      remove: key => sync('storageRemove', {key}),
    },
    crypto: {
      md5: text => sync('md5', {text}),
      aesEcbEncrypt: (key, text) => sync('aesEcbEncrypt', {key, text}),
    },
    signInPrompt: prompt => request('signInPrompt', prompt),
    openURL: url => request('openURL', {url}),
    spawn: () => { const e = new Error('此插件的桌面辅助程序需要 Android 适配'); e.code = 'unsupported'; throw e; },
    waitForRedirect: () => Promise.reject(new Error('此插件的本机回调登录需要 Android 适配')),
  };
  if (config.webSignIn) host.webSignIn = options => request('webSignIn', options);
  window.fetch = async (input, options = {}) => {
    const original = input instanceof Request ? input : null;
    const url = original ? original.url : String(input);
    const suppliedHeaders = new Headers(original?.headers || {});
    new Headers(options.headers || {}).forEach((value, key) => suppliedHeaders.set(key, value));
    const headers = Object.fromEntries(suppliedHeaders.entries());
    const method = options.method || original?.method || 'GET';
    const signal = options.signal || original?.signal;
    let bodyValue = options.body;
    if (bodyValue === undefined && original && !['GET', 'HEAD'].includes(method.toUpperCase())) {
      bodyValue = await original.clone().arrayBuffer();
    }
    if (options.body instanceof URLSearchParams && !headers['content-type']) {
      headers['content-type'] = 'application/x-www-form-urlencoded;charset=UTF-8';
    }
    let body = bodyValue == null ? null : String(bodyValue);
    let bodyBase64;
    if (bodyValue instanceof Blob) bodyValue = await bodyValue.arrayBuffer();
    if (bodyValue instanceof ArrayBuffer || ArrayBuffer.isView(bodyValue)) {
      const bytes = bodyValue instanceof ArrayBuffer ? new Uint8Array(bodyValue)
        : new Uint8Array(bodyValue.buffer, bodyValue.byteOffset, bodyValue.byteLength);
      let binary = '';
      for (let offset = 0; offset < bytes.length; offset += 8192) {
        binary += String.fromCharCode(...bytes.subarray(offset, offset + 8192));
      }
      bodyBase64 = btoa(binary);
      body = null;
    }
    const response = await request('fetch', {url, method, headers, body, bodyBase64}, signal);
    if (signal?.aborted) throw abortError();
    const bytes = Uint8Array.from(atob(response.body), ch => ch.charCodeAt(0));
    const result = new Response([101, 204, 205, 304].includes(response.status) ? null : bytes,
      {status: response.status, statusText: response.statusText, headers: response.headers});
    Object.defineProperty(result, 'url', {value: response.url});
    result.headers.getSetCookie = () => response.cookies || [];
    return result;
  };
  let plugin;
  window.__songCall = async (id, method, args) => {
    try {
      const name = method === 'stream' && typeof plugin.__songAndroidStream === 'function'
        ? '__songAndroidStream' : method;
      if (typeof plugin[name] !== 'function') throw new Error('插件未提供此功能');
      const value = await plugin[name](args);
      native.post(JSON.stringify({op: 'result', id, value: value ?? null}));
    } catch (e) {
      native.post(JSON.stringify({op: 'result', id, error: {code: e.code || 'plugin', message: e.message || '插件调用失败'}}));
    }
  };
  import(config.entry).then(module => {
    plugin = module;
    native.post(JSON.stringify({op: 'ready', value: Object.keys(module).filter(key => typeof module[key] === 'function' && !key.startsWith('__song'))}));
  }).catch(e => native.post(JSON.stringify({op: 'ready', error: {message: e.message || '插件加载失败'}})));
})();
