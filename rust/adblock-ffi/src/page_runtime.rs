use adblock::Engine;
use serde_json::Value;
use std::collections::HashSet;

fn string_array(val: Option<&Value>) -> Vec<String> {
    val.and_then(Value::as_array)
        .map(|arr| {
            arr.iter()
                .filter_map(|v| v.as_str().map(str::to_owned))
                .collect()
        })
        .unwrap_or_default()
}

fn batch_css_rules(selectors: &[String]) -> String {
    if selectors.is_empty() {
        return String::new();
    }
    let mut css = String::new();
    for chunk in selectors.chunks(200) {
        for (idx, sel) in chunk.iter().enumerate() {
            if idx > 0 {
                css.push(',');
            }
            css.push_str(sel);
        }
        css.push_str("{display:none!important;}\n");
    }
    css
}

pub fn build_page_css(engine: &Engine, page_url: &str) -> String {
    let res = engine.url_cosmetic_resources(page_url);
    let selectors: Vec<String> = res.hide_selectors.into_iter().collect();
    batch_css_rules(&selectors)
}

pub fn build_hidden_css_from_json(engine: &Engine, payload_json: &str) -> String {
    let Ok(query) = serde_json::from_str::<Value>(payload_json) else {
        return String::new();
    };
    let classes = string_array(query.get("classes"));
    let ids = string_array(query.get("ids"));
    let exceptions: HashSet<String> = string_array(query.get("exceptions")).into_iter().collect();
    let selectors = engine.hidden_class_id_selectors(&classes, &ids, &exceptions);
    batch_css_rules(&selectors)
}

pub fn build_page_script(
    engine: &Engine,
    page_url: &str,
    enable_scriptlets: bool,
    enable_cosmetics: bool,
    enable_script_block: bool,
) -> String {
    let res = engine.url_cosmetic_resources(page_url);
    let mut out = String::new();

    if enable_scriptlets && !res.injected_script.trim().is_empty() {
        out.push_str("(function(){\n");
        out.push_str(&res.injected_script);
        out.push_str("\n})();\n");
    }

    if enable_script_block {
        out.push_str(
            r#"(() => {
  if (window.__zeroSwGuardInstalled) return;
  window.__zeroSwGuardInstalled = true;
  const handler = window.webkit && window.webkit.messageHandlers && window.webkit.messageHandlers.zeroAdblock;
  if (handler && window.navigator && navigator.serviceWorker && typeof navigator.serviceWorker.register === 'function') {
    const nativeRegister = navigator.serviceWorker.register.bind(navigator.serviceWorker);
    navigator.serviceWorker.register = function(scriptURL, options) {
      let absUrl = '';
      try { absUrl = new URL(String(scriptURL), location.href).href; } catch (_) { absUrl = String(scriptURL || ''); }
      if (!absUrl || (!absUrl.startsWith('http://') && !absUrl.startsWith('https://'))) {
        return nativeRegister(scriptURL, options);
      }
      return handler.postMessage('R:script\n' + location.href + '\n' + absUrl).then((raw) => {
        try {
          const parsed = typeof raw === 'string' ? JSON.parse(raw) : raw;
          if (parsed && parsed.matched) {
            return Promise.reject(new DOMException('ServiceWorker blocked by Zero Adblock', 'SecurityError'));
          }
        } catch (_) {}
        return nativeRegister(scriptURL, options);
      }, () => nativeRegister(scriptURL, options));
    };
  }
})();
"#,
        );
    }

    if enable_cosmetics {
        let procedural_json =
            serde_json::to_string(&res.procedural_actions.into_iter().collect::<Vec<_>>())
                .unwrap_or_else(|_| "[]".to_string());
        let exceptions_json =
            serde_json::to_string(&res.exceptions.into_iter().collect::<Vec<_>>())
                .unwrap_or_else(|_| "[]".to_string());
        let generic_hide = res.generichide;

        out.push_str("(() => {\n");
        out.push_str("  if (window.__zeroAdblockInstalled) return;\n");
        out.push_str("  window.__zeroAdblockInstalled = true;\n");
        out.push_str("  const handler = window.webkit && window.webkit.messageHandlers && window.webkit.messageHandlers.zeroAdblock;\n");

        if enable_cosmetics {
            out.push_str(&format!(
                "  const proceduralRaw = {procedural_json};\n  const cosmeticExceptions = {exceptions_json};\n  const genericHide = {generic_hide};\n"
            ));
        out.push_str(
            r#"  const proceduralRules = [];
  for (const raw of proceduralRaw) {
    try {
      const rule = typeof raw === 'string' ? JSON.parse(raw) : raw;
      if (!rule || !Array.isArray(rule.selector) || !rule.selector.length) continue;
      for (const op of rule.selector) {
        if (op && op.type === 'has-text') {
          const pattern = String(op.arg || '');
          if (pattern.startsWith('/') && pattern.lastIndexOf('/') > 0) {
            const last = pattern.lastIndexOf('/');
            try { op._re = new RegExp(pattern.slice(1, last), pattern.slice(last + 1)); } catch (_) { op._re = null; }
          } else {
            op._txt = pattern;
          }
        }
      }
      proceduralRules.push(rule);
    } catch (_) {}
  }
  const processedProcedural = new WeakSet();
  const matchText = (el, op) => {
    const txt = (el.textContent || '');
    if (op._re) return op._re.test(txt);
    if (op._re === null) return false;
    return txt.includes(op._txt || '');
  };
  const applyProcedural = () => {
    for (const rule of proceduralRules) {
      let candidates = [document];
      for (const op of rule.selector) {
        const next = [];
        if (op.type === 'css-selector') {
          for (const root of candidates) {
            try {
              const list = root.querySelectorAll(op.arg);
              for (const el of list) next.push(el);
            } catch (_) {}
          }
        } else if (op.type === 'has') {
          for (const el of candidates) {
            try { if (el.querySelector && el.querySelector(op.arg)) next.push(el); } catch (_) {}
          }
        } else if (op.type === 'not') {
          for (const el of candidates) {
            try { if (!el.matches || !el.matches(op.arg)) next.push(el); } catch (_) {}
          }
        } else if (op.type === 'has-text') {
          for (const el of candidates) {
            if (matchText(el, op)) next.push(el);
          }
        } else if (op.type === 'upward') {
          const arg = String(op.arg || '');
          const n = parseInt(arg, 10);
          for (const el of candidates) {
            if (!isNaN(n) && n > 0) {
              let p = el;
              for (let i = 0; i < n && p; i++) p = p.parentElement;
              if (p) next.push(p);
            } else if (el.closest) {
              try { const p = el.closest(arg); if (p) next.push(p); } catch (_) {}
            }
          }
        }
        candidates = next;
        if (!candidates.length) break;
      }
      for (const el of candidates) {
        if (!el || !el.style || processedProcedural.has(el)) continue;
        processedProcedural.add(el);
        const act = rule.action;
        if (!act) {
          el.style.setProperty('display', 'none', 'important');
        } else if (act.type === 'style') {
          el.setAttribute('style', (el.getAttribute('style') || '') + ';' + act.arg);
        } else if (act.type === 'remove') {
          el.remove();
        } else if (act.type === 'remove-attr') {
          el.removeAttribute(act.arg);
        } else if (act.type === 'remove-class') {
          el.classList.remove(act.arg);
        }
      }
    }
  };
  const seenClasses = new Set();
  const seenIds = new Set();
  const injectedCss = new Set();
  let styleBatchCount = 0;
  let scanTimer = null;
  let idleHandle = null;
  let initialScanDone = false;
  let pendingMutationScan = false;
  const pendingRoots = [];
  const collectTokensFromElement = (el, newClasses, newIds) => {
    if (!el || el.nodeType !== 1) return;
    if (el.id && newIds.length < 200 && !seenIds.has(el.id)) {
      seenIds.add(el.id);
      newIds.push(el.id);
    }
    if (el.classList && el.classList.length && newClasses.length < 400) {
      for (const c of el.classList) {
        if (!seenClasses.has(c)) {
          seenClasses.add(c);
          newClasses.push(c);
          if (newClasses.length >= 400) break;
        }
      }
    }
  };
  const flushTokens = () => {
    scanTimer = null;
    idleHandle = null;
    if (!genericHide && handler && typeof handler.postMessage === 'function') {
      const newClasses = [];
      const newIds = [];
      if (!initialScanDone) {
        initialScanDone = true;
        const all = document.querySelectorAll('[class],[id]');
        for (const el of all) {
          collectTokensFromElement(el, newClasses, newIds);
          if (newClasses.length >= 400 && newIds.length >= 200) break;
        }
        pendingRoots.length = 0;
      } else if (pendingRoots.length) {
        const roots = pendingRoots.splice(0, 48);
        pendingRoots.length = 0;
        for (const root of roots) {
          collectTokensFromElement(root, newClasses, newIds);
          if (newClasses.length >= 400 && newIds.length >= 200) break;
          if (root.querySelectorAll) {
            const sub = root.querySelectorAll('[class],[id]');
            for (const el of sub) {
              collectTokensFromElement(el, newClasses, newIds);
              if (newClasses.length >= 400 && newIds.length >= 200) break;
            }
          }
          if (newClasses.length >= 400 && newIds.length >= 200) break;
        }
      }
      if (newClasses.length || newIds.length) {
        handler.postMessage('C:' + JSON.stringify({
          classes: newClasses,
          ids: newIds,
          exceptions: cosmeticExceptions
        })).then(css => {
          if (typeof css === 'string' && css && styleBatchCount < 24 && !injectedCss.has(css)) {
            injectedCss.add(css);
            styleBatchCount++;
            const styleEl = document.createElement('style');
            styleEl.setAttribute('data-zero-adblock', '1');
            styleEl.textContent = css;
            (document.head || document.documentElement).appendChild(styleEl);
          }
        }).catch(() => {});
      }
    }
    if (proceduralRules.length && (pendingMutationScan || !initialScanDone)) {
      pendingMutationScan = false;
      applyProcedural();
    }
  };
  const scheduleScan = (mutations) => {
    if (Array.isArray(mutations)) {
      let added = 0;
      for (const m of mutations) {
        if (!m.addedNodes) continue;
        for (const node of m.addedNodes) {
          if (node && node.nodeType === 1) {
            added++;
            if (pendingRoots.length < 48) pendingRoots.push(node);
          }
        }
      }
      if (added === 0) return;
      pendingMutationScan = true;
    }
    if (scanTimer !== null || idleHandle !== null) return;
    if (typeof window.requestIdleCallback === 'function') {
      idleHandle = window.requestIdleCallback(flushTokens, { timeout: 1200 });
    } else {
      scanTimer = setTimeout(flushTokens, 750);
    }
  };
  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', () => {
      pendingMutationScan = true;
      flushTokens();
    }, { once: true });
  } else {
    pendingMutationScan = true;
    scheduleScan();
  }
  if (window === window.top || proceduralRules.length) {
    try {
      new MutationObserver(scheduleScan).observe(document.documentElement || document, {
        childList: true,
        subtree: true
      });
    } catch (_) {}
  }
"#,
        );
        }

        out.push_str("})();\n");
    }

    out
}
