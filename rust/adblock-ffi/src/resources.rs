use adblock::resources::{MimeType, PermissionMask, Resource, ResourceType};
use base64::{Engine as _, prelude::BASE64_STANDARD};

fn js_scriptlet(name: &str, aliases: &[&str], code: &str) -> Resource {
    Resource {
        name: name.to_string(),
        aliases: aliases.iter().map(|s| (*s).to_string()).collect(),
        kind: ResourceType::Mime(MimeType::ApplicationJavascript),
        content: BASE64_STANDARD.encode(code.trim()),
        dependencies: vec![],
        permission: PermissionMask::default(),
    }
}

fn redirect_resource(name: &str, aliases: &[&str], mime: MimeType, bytes: &[u8]) -> Resource {
    Resource {
        name: name.to_string(),
        aliases: aliases.iter().map(|s| (*s).to_string()).collect(),
        kind: ResourceType::Mime(mime),
        content: BASE64_STANDARD.encode(bytes),
        dependencies: vec![],
        permission: PermissionMask::default(),
    }
}

/// Returns built-in uBlock Origin-compatible scriptlets and surrogate redirect resources
/// for `adblock::Engine::use_resources`.
pub fn builtin_resources() -> Vec<Resource> {
    vec![
        js_scriptlet(
            "abort-on-property-read.js",
            &["aopr.js", "abort-on-property-read", "aopr"],
            r#"
function abortOnPropertyRead(chain = '') {
    if (!chain) return;
    const parts = chain.split('.');
    let owner = window;
    const magic = '__zero_aopr_' + Math.random().toString(36).slice(2);
    const abort = () => { throw new ReferenceError(magic); };
    const origOnError = window.onerror;
    window.onerror = function(msg) {
        if (typeof msg === 'string' && msg.includes(magic)) return true;
        if (origOnError) return origOnError.apply(this, arguments);
        return false;
    };
    const trap = (obj, idx) => {
        if (!obj || (typeof obj !== 'object' && typeof obj !== 'function')) return;
        const prop = parts[idx];
        if (idx === parts.length - 1) {
            const desc = Object.getOwnPropertyDescriptor(obj, prop);
            if (!desc || desc.configurable) {
                Object.defineProperty(obj, prop, { get: abort, set() {}, configurable: true });
            }
            return;
        }
        let val = obj[prop];
        if (val && typeof val === 'object') {
            trap(val, idx + 1);
            return;
        }
        const desc = Object.getOwnPropertyDescriptor(obj, prop);
        if (!desc || desc.configurable) {
            Object.defineProperty(obj, prop, {
                get() { return val; },
                set(v) { val = v; if (v && typeof v === 'object') trap(v, idx + 1); },
                configurable: true
            });
        }
    };
    trap(owner, 0);
}
"#,
        ),
        js_scriptlet(
            "abort-on-property-write.js",
            &["aopw.js", "abort-on-property-write", "aopw"],
            r#"
function abortOnPropertyWrite(chain = '') {
    if (!chain) return;
    const parts = chain.split('.');
    const magic = '__zero_aopw_' + Math.random().toString(36).slice(2);
    const abort = () => { throw new ReferenceError(magic); };
    const origOnError = window.onerror;
    window.onerror = function(msg) {
        if (typeof msg === 'string' && msg.includes(magic)) return true;
        if (origOnError) return origOnError.apply(this, arguments);
        return false;
    };
    const trap = (obj, idx) => {
        if (!obj || (typeof obj !== 'object' && typeof obj !== 'function')) return;
        const prop = parts[idx];
        if (idx === parts.length - 1) {
            let cur = obj[prop];
            const desc = Object.getOwnPropertyDescriptor(obj, prop);
            if (!desc || desc.configurable) {
                Object.defineProperty(obj, prop, { get() { return cur; }, set: abort, configurable: true });
            }
            return;
        }
        let val = obj[prop];
        if (val && typeof val === 'object') {
            trap(val, idx + 1);
            return;
        }
        const desc = Object.getOwnPropertyDescriptor(obj, prop);
        if (!desc || desc.configurable) {
            Object.defineProperty(obj, prop, {
                get() { return val; },
                set(v) { val = v; if (v && typeof v === 'object') trap(v, idx + 1); },
                configurable: true
            });
        }
    };
    trap(window, 0);
}
"#,
        ),
        js_scriptlet(
            "abort-current-inline-script.js",
            &["acis.js", "abort-current-inline-script", "acis"],
            r#"
function abortCurrentInlineScript(target = '', search = '') {
    if (!target) return;
    const parts = target.split('.');
    const magic = '__zero_acis_' + Math.random().toString(36).slice(2);
    const re = search ? (search.startsWith('/') && search.endsWith('/') ? new RegExp(search.slice(1, -1)) : new RegExp(search.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'))) : null;
    const origOnError = window.onerror;
    window.onerror = function(msg) {
        if (typeof msg === 'string' && msg.includes(magic)) return true;
        if (origOnError) return origOnError.apply(this, arguments);
        return false;
    };
    const shouldAbort = () => {
        const cs = document.currentScript;
        if (!cs || cs.src) return false;
        if (!re) return true;
        return re.test(cs.textContent || '');
    };
    let owner = window;
    for (let i = 0; i < parts.length - 1; i++) {
        owner = owner && owner[parts[i]];
        if (!owner) return;
    }
    const prop = parts[parts.length - 1];
    let val = owner[prop];
    const desc = Object.getOwnPropertyDescriptor(owner, prop);
    if (!desc || desc.configurable) {
        Object.defineProperty(owner, prop, {
            get() { if (shouldAbort()) throw new ReferenceError(magic); return val; },
            set(v) { if (shouldAbort()) throw new ReferenceError(magic); val = v; },
            configurable: true
        });
    }
}
"#,
        ),
        js_scriptlet(
            "set-constant.js",
            &["set.js", "set-constant", "set"],
            r#"
function setConstant(chain = '', rawValue = '') {
    if (!chain) return;
    let value;
    if (rawValue === 'undefined') value = undefined;
    else if (rawValue === 'false') value = false;
    else if (rawValue === 'true') value = true;
    else if (rawValue === 'null') value = null;
    else if (rawValue === 'emptyObj') value = {};
    else if (rawValue === 'emptyArr') value = [];
    else if (rawValue === 'emptyStr') value = '';
    else if (rawValue === 'noopFunc') value = function() {};
    else if (rawValue === 'trueFunc') value = function() { return true; };
    else if (rawValue === 'falseFunc') value = function() { return false; };
    else if (rawValue === 'throwFunc') value = function() { throw ''; };
    else if (rawValue === 'NaN') value = NaN;
    else if (/^-?\d+$/.test(rawValue)) value = parseInt(rawValue, 10);
    else value = rawValue;

    const parts = chain.split('.');
    const apply = (obj, idx) => {
        if (!obj || (typeof obj !== 'object' && typeof obj !== 'function')) return;
        const prop = parts[idx];
        if (idx === parts.length - 1) {
            const desc = Object.getOwnPropertyDescriptor(obj, prop);
            if (!desc || desc.configurable) {
                Object.defineProperty(obj, prop, {
                    get() { return value; },
                    set() {},
                    configurable: true
                });
            }
            return;
        }
        let cur = obj[prop];
        if (cur && typeof cur === 'object') {
            apply(cur, idx + 1);
            return;
        }
        const desc = Object.getOwnPropertyDescriptor(obj, prop);
        if (!desc || desc.configurable) {
            Object.defineProperty(obj, prop, {
                get() { return cur; },
                set(v) { cur = v; if (v && typeof v === 'object') apply(v, idx + 1); },
                configurable: true
            });
        }
    };
    apply(window, 0);
}
"#,
        ),
        js_scriptlet(
            "no-setTimeout-if.js",
            &["nostif.js", "setTimeout-defuser.js", "nostif", "setTimeout-defuser"],
            r#"
function noSetTimeoutIf(needle = '', delay = '') {
    const orig = window.setTimeout;
    const matchDelay = delay !== '' ? parseInt(delay, 10) : null;
    const re = needle ? (needle.startsWith('/') && needle.endsWith('/') ? new RegExp(needle.slice(1, -1)) : new RegExp(needle.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'))) : null;
    window.setTimeout = function(fn, ms, ...rest) {
        try {
            const code = typeof fn === 'function' ? fn.toString() : String(fn || '');
            const needleHit = !re || re.test(code);
            const delayHit = matchDelay === null || Number(ms) === matchDelay;
            if (needleHit && delayHit) {
                return orig.call(this, () => {}, ms);
            }
        } catch (_) {}
        return orig.call(this, fn, ms, ...rest);
    };
}
"#,
        ),
        js_scriptlet(
            "no-setInterval-if.js",
            &["nosiif.js", "setInterval-defuser.js", "nosiif", "setInterval-defuser"],
            r#"
function noSetIntervalIf(needle = '', delay = '') {
    const orig = window.setInterval;
    const matchDelay = delay !== '' ? parseInt(delay, 10) : null;
    const re = needle ? (needle.startsWith('/') && needle.endsWith('/') ? new RegExp(needle.slice(1, -1)) : new RegExp(needle.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'))) : null;
    window.setInterval = function(fn, ms, ...rest) {
        try {
            const code = typeof fn === 'function' ? fn.toString() : String(fn || '');
            const needleHit = !re || re.test(code);
            const delayHit = matchDelay === null || Number(ms) === matchDelay;
            if (needleHit && delayHit) {
                return 0;
            }
        } catch (_) {}
        return orig.call(this, fn, ms, ...rest);
    };
}
"#,
        ),
        js_scriptlet(
            "no-fetch-if.js",
            &["prevent-fetch.js", "no-fetch-if"],
            r#"
function noFetchIf(needle = '', responseBody = '') {
    if (!window.fetch) return;
    const orig = window.fetch;
    const re = needle ? (needle.startsWith('/') && needle.endsWith('/') ? new RegExp(needle.slice(1, -1)) : new RegExp(needle.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'))) : null;
    window.fetch = function(input, init) {
        try {
            const url = typeof input === 'string' ? input : (input && input.url) || '';
            if (!re || re.test(url)) {
                const body = responseBody === 'emptyObj' ? '{}' : responseBody === 'emptyArr' ? '[]' : '';
                return Promise.resolve(new Response(body, { status: 200, statusText: 'OK' }));
            }
        } catch (_) {}
        return orig.apply(this, arguments);
    };
}
"#,
        ),
        js_scriptlet(
            "no-xhr-if.js",
            &["prevent-xhr.js", "no-xhr-if"],
            r#"
function noXhrIf(needle = '') {
    const re = needle ? (needle.startsWith('/') && needle.endsWith('/') ? new RegExp(needle.slice(1, -1)) : new RegExp(needle.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'))) : null;
    const origOpen = XMLHttpRequest.prototype.open;
    const origSend = XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.open = function(method, url) {
        this.__zeroBlocked = !re || re.test(String(url || ''));
        return origOpen.apply(this, arguments);
    };
    XMLHttpRequest.prototype.send = function() {
        if (this.__zeroBlocked) {
            Object.defineProperty(this, 'readyState', { value: 4, configurable: true });
            Object.defineProperty(this, 'status', { value: 200, configurable: true });
            Object.defineProperty(this, 'responseText', { value: '', configurable: true });
            Object.defineProperty(this, 'response', { value: '', configurable: true });
            setTimeout(() => {
                this.dispatchEvent(new Event('readystatechange'));
                this.dispatchEvent(new Event('load'));
                this.dispatchEvent(new Event('loadend'));
            }, 0);
            return;
        }
        return origSend.apply(this, arguments);
    };
}
"#,
        ),
        js_scriptlet(
            "json-prune.js",
            &["json-prune", "json-prune-fetch-response.js", "json-prune-xhr-response.js"],
            r#"
function jsonPrune(paths = '', requiredPaths = '') {
    const rawPaths = paths ? paths.split(/\s+/).filter(Boolean) : [];
    const reqPaths = requiredPaths ? requiredPaths.split(/\s+/).filter(Boolean) : [];
    const prune = (obj) => {
        if (!obj || typeof obj !== 'object') return obj;
        if (reqPaths.length) {
            for (const rp of reqPaths) {
                let cur = obj;
                let ok = true;
                for (const seg of rp.split('.')) {
                    if (!cur || typeof cur !== 'object' || !(seg in cur)) { ok = false; break; }
                    cur = cur[seg];
                }
                if (!ok) return obj;
            }
        }
        for (const p of rawPaths) {
            const parts = p.split('.');
            let cur = obj;
            for (let i = 0; i < parts.length - 1; i++) {
                if (!cur || typeof cur !== 'object') { cur = null; break; }
                cur = cur[parts[i]];
            }
            if (cur && typeof cur === 'object') {
                delete cur[parts[parts.length - 1]];
            }
        }
        return obj;
    };
    const origParse = JSON.parse;
    JSON.parse = function() {
        const res = origParse.apply(this, arguments);
        return prune(res);
    };
    if (window.Response && Response.prototype.json) {
        const origJson = Response.prototype.json;
        Response.prototype.json = function() {
            return origJson.apply(this, arguments).then(prune);
        };
    }
}
"#,
        ),
        js_scriptlet(
            "addEventListener-defuser.js",
            &["aeld.js", "prevent-addEventListener.js", "aeld", "prevent-addEventListener"],
            r#"
function addEventListenerDefuser(type = '', needle = '') {
    const orig = EventTarget.prototype.addEventListener;
    const typeRe = type ? new RegExp(type.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')) : null;
    const needleRe = needle ? (needle.startsWith('/') && needle.endsWith('/') ? new RegExp(needle.slice(1, -1)) : new RegExp(needle.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'))) : null;
    EventTarget.prototype.addEventListener = function(evType, listener, options) {
        try {
            if ((!typeRe || typeRe.test(String(evType))) && (!needleRe || needleRe.test(String(listener || '')))) {
                return;
            }
        } catch (_) {}
        return orig.call(this, evType, listener, options);
    };
}
"#,
        ),
        js_scriptlet(
            "no-window-open-if.js",
            &["nowoif.js", "window.open-defuser.js", "nowoif", "window.open-defuser"],
            r#"
function noWindowOpenIf(needle = '') {
    const orig = window.open;
    const re = needle ? (needle.startsWith('/') && needle.endsWith('/') ? new RegExp(needle.slice(1, -1)) : new RegExp(needle.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'))) : null;
    window.open = function(url) {
        try {
            if (!re || re.test(String(url || ''))) return null;
        } catch (_) {}
        return orig.apply(this, arguments);
    };
}
"#,
        ),
        js_scriptlet(
            "remove-attr.js",
            &["ra.js", "remove-attr", "ra"],
            r#"
function removeAttr(attrs = '', selector = '') {
    if (!attrs) return;
    const list = attrs.split('|').filter(Boolean);
    const run = () => {
        const nodes = selector ? document.querySelectorAll(selector) : document.querySelectorAll('[' + list.join('],[') + ']');
        nodes.forEach(el => list.forEach(a => el.removeAttribute(a)));
    };
    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', run, { once: true });
    } else {
        run();
    }
    new MutationObserver(run).observe(document.documentElement || document, { childList: true, subtree: true, attributes: true });
}
"#,
        ),
        js_scriptlet(
            "remove-class.js",
            &["rc.js", "remove-class", "rc"],
            r#"
function removeClass(classes = '', selector = '') {
    if (!classes) return;
    const list = classes.split('|').filter(Boolean);
    const run = () => {
        const q = selector || list.map(c => '.' + CSS.escape(c)).join(',');
        document.querySelectorAll(q).forEach(el => list.forEach(c => el.classList.remove(c)));
    };
    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', run, { once: true });
    } else {
        run();
    }
    new MutationObserver(run).observe(document.documentElement || document, { childList: true, subtree: true, attributes: true });
}
"#,
        ),
        js_scriptlet(
            "nobab.js",
            &["bab-defuser.js", "nobab", "nofab.js", "fuckadblock.js-3.2.0"],
            r#"
function nobab() {
    const noop = () => {};
    const fab = function() {};
    fab.prototype = { onDetected: () => fab, onNotDetected: (cb) => { try { cb(); } catch (_) {} return fab; }, check: noop, emitEvent: noop, setOption: noop };
    Object.defineProperty(window, 'BlockAdBlock', { value: fab, writable: false, configurable: true });
    Object.defineProperty(window, 'blockAdBlock', { value: new fab(), writable: false, configurable: true });
    Object.defineProperty(window, 'FuckAdBlock', { value: fab, writable: false, configurable: true });
    Object.defineProperty(window, 'fuckAdBlock', { value: new fab(), writable: false, configurable: true });
}
"#,
        ),
        js_scriptlet(
            "cookie-remover.js",
            &["cookie-remover"],
            r#"
function cookieRemover(needle = '') {
    const re = needle ? (needle.startsWith('/') && needle.endsWith('/') ? new RegExp(needle.slice(1, -1)) : new RegExp(needle.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'))) : null;
    const clean = () => {
        const cookies = (document.cookie || '').split(';');
        for (const c of cookies) {
            const name = c.split('=')[0].trim();
            if (!name) continue;
            if (!re || re.test(name)) {
                document.cookie = name + '=; Max-Age=0; path=/';
                document.cookie = name + '=; Max-Age=0; path=/; domain=' + location.hostname;
            }
        }
    };
    clean();
    setInterval(clean, 2000);
}
"#,
        ),
        redirect_resource(
            "noopjs",
            &[
                "noop.js",
                "googlesyndication_ads.js",
                "googlesyndication-adsbygoogle.js",
                "googletagmanager_gtm.js",
                "google-analytics_analytics.js",
                "google-analytics_ga.js",
                "doubleclick_instream_ad_status.js",
                "scorecardresearch_beacon.js",
                "amazon_ads.js",
                "amazon_apstag.js",
                "chartbeat.js",
                "outbrain-widget.js",
            ],
            MimeType::ApplicationJavascript,
            b"(function(){})();",
        ),
        redirect_resource("noop.txt", &["nooptext"], MimeType::TextPlain, b""),
        redirect_resource("noop.html", &["noopframe"], MimeType::TextHtml, b"<!doctype html><html></html>"),
        redirect_resource("noop.css", &[], MimeType::TextCss, b""),
        redirect_resource(
            "1x1.gif",
            &["1x1-transparent.gif"],
            MimeType::ImageGif,
            b"GIF89a\x01\x00\x01\x00\x80\x00\x00\xff\xff\xff\x00\x00\x00!\xf9\x04\x01\x00\x00\x00\x00,\x00\x00\x00\x00\x01\x00\x01\x00\x00\x02\x02D\x01\x00;",
        ),
        redirect_resource(
            "2x2.png",
            &[],
            MimeType::ImagePng,
            b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR\x00\x00\x00\x02\x00\x00\x00\x02\x08\x06\x00\x00\x00\x72\xb6\x0d\x24\x00\x00\x00\x0bIDAT\x08\xd7c\x60\x00\x02\x00\x00\x05\x00\x01\xe2\x26\x05\x9b\x00\x00\x00\x00IEND\xaeB`\x82",
        ),
    ]
}
