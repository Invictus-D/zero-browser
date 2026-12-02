mod page_runtime;
mod resources;

use adblock::Engine;
use adblock::lists::{FilterSet, ParseOptions, parse_filter};
use adblock::regex_manager::RegexManagerDiscardPolicy;
use adblock::request::Request;
use serde_json::json;
use std::collections::HashSet;
use std::ffi::{CStr, CString};
use std::fs;
use std::os::raw::c_char;
use std::panic::{AssertUnwindSafe, catch_unwind};
use std::path::Path;
use std::time::Duration;

pub struct ZeroAdblockEngine {
    engine: Engine,
}

fn cstr_to_str<'a>(ptr: *const c_char) -> Option<&'a str> {
    if ptr.is_null() {
        return None;
    }
    unsafe { CStr::from_ptr(ptr) }.to_str().ok()
}

fn string_to_c_char(value: String) -> *mut c_char {
    CString::new(value)
        .ok()
        .map(CString::into_raw)
        .unwrap_or(std::ptr::null_mut())
}

fn build_engine_from_texts(texts: Vec<String>) -> Engine {
    let mut filter_set = FilterSet::new(false);
    for text in texts {
        if !text.trim().is_empty() {
            filter_set.add_filter_list(text, ParseOptions::default());
        }
    }
    let mut engine = Engine::new_with_filter_set(filter_set);
    engine.use_resources(resources::builtin_resources());
    engine.set_regex_discard_policy(RegexManagerDiscardPolicy {
        cleanup_interval: Duration::from_secs(60),
        discard_unused_time: Duration::from_secs(180),
    });
    engine
}

fn convert_filter_text_parts(text: &str) -> Option<(serde_json::Value, serde_json::Value)> {
    let options = ParseOptions::default();
    let lines: Vec<&str> = text.lines().collect();

    let input_lines = lines
        .iter()
        .filter(|line| {
            let line = line.trim();
            !line.is_empty()
                && !line.starts_with('!')
                && !line.starts_with("[Adblock")
                && !(line.starts_with('#') && line[1..].starts_with(char::is_whitespace))
        })
        .count();

    let parsed = lines
        .iter()
        .filter(|line| parse_filter(line, true, options).is_ok())
        .count();

    let mut filter_set = FilterSet::new(true);
    filter_set.add_filter_list(text.to_owned(), options);

    let (rules, converted_rules) = filter_set.into_content_blocking().ok()?;
    let converted = converted_rules.len();
    let unconverted = parsed.saturating_sub(converted);

    let cosmetic_input = lines
        .iter()
        .filter(|line| {
            let line = line.trim();
            line.contains("##")
                || line.contains("#@#")
                || line.contains("#$#")
                || line.contains("#?#")
                || line.contains("#%#")
        })
        .count();
    let cosmetic_converted = converted_rules
        .iter()
        .filter(|line| {
            line.contains("##")
                || line.contains("#@#")
                || line.contains("#$#")
                || line.contains("#?#")
                || line.contains("#%#")
        })
        .count();
    let cosmetic_skipped = cosmetic_input.saturating_sub(cosmetic_converted);

    let output_rules = serde_json::to_value(rules).ok()?;
    let output_array = output_rules.as_array()?;

    let script_input_rules = lines
        .iter()
        .filter(|line| {
            line.split_once('$').is_some_and(|(_, options)| {
                options.split(',').any(|option| {
                    option
                        .trim()
                        .split('=')
                        .next()
                        .is_some_and(|name| name.trim().eq_ignore_ascii_case("script"))
                })
            })
        })
        .count();

    let script_rules = output_array
        .iter()
        .filter(|rule| {
            rule.get("trigger")
                .and_then(|trigger| trigger.get("resource-type"))
                .and_then(serde_json::Value::as_array)
                .is_some_and(|types| types.iter().any(|kind| kind == "script"))
        })
        .count();

    let stats = json!({
        "input_lines": input_lines,
        "parsed": parsed,
        "converted": converted,
        "unconverted": unconverted,
        "script_input_rules": script_input_rules,
        "script_rules": script_rules,
        "cosmetic_converted": cosmetic_converted,
        "cosmetic_skipped": cosmetic_skipped,
        "webkit_rules": output_array.len()
    });

    Some((output_rules, stats))
}

fn convert_filter_text(text: &str) -> Option<String> {
    let (output_rules, mut stats) = convert_filter_text_parts(text)?;
    if let Some(obj) = stats.as_object_mut() {
        obj.insert("rules".to_string(), output_rules);
    }
    Some(stats.to_string())
}

fn convert_filter_files_to_json_file(paths_json: &str, out_path: &str) -> Option<String> {
    let paths: Vec<String> = serde_json::from_str(paths_json).ok()?;
    let mut combined = String::new();
    for path in paths {
        if let Ok(content) = fs::read_to_string(&path) {
            combined.push_str(&content);
            combined.push('\n');
        }
    }
    if combined.trim().is_empty() {
        return None;
    }

    let (output_rules, stats) = convert_filter_text_parts(&combined)?;
    let rules_json = serde_json::to_string(&output_rules).ok()?;

    let out = Path::new(out_path);
    if let Some(parent) = out.parent() {
        fs::create_dir_all(parent).ok()?;
    }
    let tmp = out.with_extension("json.tmp");
    fs::write(&tmp, rules_json.as_bytes()).ok()?;
    fs::rename(&tmp, out).ok()?;

    Some(stats.to_string())
}

fn latest_source_mtime(paths: &[String]) -> Option<std::time::SystemTime> {
    paths
        .iter()
        .filter_map(|p| fs::metadata(p).ok().and_then(|m| m.modified().ok()))
        .max()
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn zero_adblock_convert(input: *const c_char) -> *mut c_char {
    let Some(text) = cstr_to_str(input) else {
        return std::ptr::null_mut();
    };

    let result = catch_unwind(AssertUnwindSafe(|| convert_filter_text(text)));
    result
        .ok()
        .flatten()
        .map(string_to_c_char)
        .unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn zero_adblock_convert_files_to_json(
    paths_json: *const c_char,
    out_json_path: *const c_char,
) -> *mut c_char {
    let (Some(paths), Some(out_path)) = (cstr_to_str(paths_json), cstr_to_str(out_json_path))
    else {
        return std::ptr::null_mut();
    };

    let result = catch_unwind(AssertUnwindSafe(|| {
        convert_filter_files_to_json_file(paths, out_path)
    }));
    result
        .ok()
        .flatten()
        .map(string_to_c_char)
        .unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn zero_adblock_engine_create(
    rules_text: *const c_char,
) -> *mut ZeroAdblockEngine {
    let Some(text) = cstr_to_str(rules_text) else {
        return std::ptr::null_mut();
    };

    let result = catch_unwind(AssertUnwindSafe(|| {
        let engine = build_engine_from_texts(vec![text.to_owned()]);
        Box::into_raw(Box::new(ZeroAdblockEngine { engine }))
    }));

    result.unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn zero_adblock_engine_create_from_files(
    paths_json: *const c_char,
    dat_cache_path: *const c_char,
) -> *mut ZeroAdblockEngine {
    let Some(paths_str) = cstr_to_str(paths_json) else {
        return std::ptr::null_mut();
    };
    let dat_path_opt = cstr_to_str(dat_cache_path).filter(|s| !s.is_empty());

    let result = catch_unwind(AssertUnwindSafe(|| -> Option<*mut ZeroAdblockEngine> {
        let paths: Vec<String> = serde_json::from_str(paths_str).ok()?;
        let src_mtime = latest_source_mtime(&paths);

        if let Some(dat_path) = dat_path_opt
            && let Ok(dat_meta) = fs::metadata(dat_path)
            && let Ok(dat_mtime) = dat_meta.modified()
            && src_mtime.is_none_or(|st| dat_mtime >= st)
            && let Ok(bytes) = fs::read(dat_path)
        {
            let mut engine = Engine::default();
            if engine.deserialize(&bytes).is_ok() {
                engine.use_resources(resources::builtin_resources());
                engine.set_regex_discard_policy(RegexManagerDiscardPolicy {
                    cleanup_interval: Duration::from_secs(60),
                    discard_unused_time: Duration::from_secs(180),
                });
                return Some(Box::into_raw(Box::new(ZeroAdblockEngine { engine })));
            }
        }

        let texts: Vec<String> = paths
            .iter()
            .filter_map(|p| fs::read_to_string(p).ok())
            .collect();
        if texts.is_empty() {
            return None;
        }

        let engine = build_engine_from_texts(texts);

        if let Some(dat_path) = dat_path_opt {
            let dat = Path::new(dat_path);
            if let Some(parent) = dat.parent() {
                let _ = fs::create_dir_all(parent);
            }
            let tmp = dat.with_extension(format!("dat.{}.tmp", std::process::id()));
            if fs::write(&tmp, engine.serialize()).is_ok() {
                let _ = fs::rename(&tmp, dat);
            }
        }

        Some(Box::into_raw(Box::new(ZeroAdblockEngine { engine })))
    }));

    result.ok().flatten().unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn zero_adblock_engine_destroy(engine: *mut ZeroAdblockEngine) {
    if !engine.is_null() {
        let _ = catch_unwind(AssertUnwindSafe(|| {
            drop(unsafe { Box::from_raw(engine) });
        }));
    }
}

#[repr(C)]
#[derive(Clone, Copy)]
pub struct ZeroAdblockFastResult {
    pub matched: bool,
    pub rewritten_url: *mut c_char,
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn zero_adblock_engine_check_request_fast(
    engine: *const ZeroAdblockEngine,
    url: *const c_char,
    source_url: *const c_char,
    request_type: *const c_char,
) -> ZeroAdblockFastResult {
    let empty = ZeroAdblockFastResult {
        matched: false,
        rewritten_url: std::ptr::null_mut(),
    };
    if engine.is_null() {
        return empty;
    }
    let (Some(url_str), Some(source_str), Some(type_str)) = (
        cstr_to_str(url),
        cstr_to_str(source_url),
        cstr_to_str(request_type),
    ) else {
        return empty;
    };

    let result = catch_unwind(AssertUnwindSafe(|| -> ZeroAdblockFastResult {
        let engine_ref = unsafe { &(*engine).engine };
        let Ok(req) = Request::new(url_str, source_str, type_str, "get") else {
            return empty;
        };
        let blocker = engine_ref.check_network_request(&req);
        let matched = blocker.should_block();
        let rewritten_url = blocker
            .rewritten_url
            .map(string_to_c_char)
            .unwrap_or(std::ptr::null_mut());
        ZeroAdblockFastResult {
            matched,
            rewritten_url,
        }
    }));

    result.unwrap_or(empty)
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn zero_adblock_engine_check_request_v2(
    engine: *const ZeroAdblockEngine,
    url: *const c_char,
    source_url: *const c_char,
    request_type: *const c_char,
    http_method: *const c_char,
    aggressive: bool,
) -> ZeroAdblockFastResult {
    let empty = ZeroAdblockFastResult {
        matched: false,
        rewritten_url: std::ptr::null_mut(),
    };
    if engine.is_null() {
        return empty;
    }
    let (Some(url_str), Some(source_str), Some(type_str)) = (
        cstr_to_str(url),
        cstr_to_str(source_url),
        cstr_to_str(request_type),
    ) else {
        return empty;
    };
    let method_str = cstr_to_str(http_method)
        .filter(|m| !m.trim().is_empty())
        .unwrap_or("get");

    let result = catch_unwind(AssertUnwindSafe(|| -> ZeroAdblockFastResult {
        let engine_ref = unsafe { &(*engine).engine };
        let Ok(req) = Request::new(url_str, source_str, type_str, method_str) else {
            return empty;
        };
        let blocker = engine_ref.check_network_request(&req);
        let mut matched = blocker.should_block();
        if matched && !aggressive && !blocker.important && !req.is_third_party {
            matched = false;
        }
        let rewritten_url = blocker
            .rewritten_url
            .map(string_to_c_char)
            .unwrap_or(std::ptr::null_mut());
        ZeroAdblockFastResult {
            matched,
            rewritten_url,
        }
    }));

    result.unwrap_or(empty)
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn zero_adblock_free_fast_result(result: ZeroAdblockFastResult) {
    if !result.rewritten_url.is_null() {
        unsafe { zero_adblock_free_string(result.rewritten_url) };
    }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn zero_adblock_engine_check_request(
    engine: *const ZeroAdblockEngine,
    url: *const c_char,
    source_url: *const c_char,
    request_type: *const c_char,
) -> *mut c_char {
    if engine.is_null() {
        return std::ptr::null_mut();
    }
    let (Some(url_str), Some(source_str), Some(type_str)) = (
        cstr_to_str(url),
        cstr_to_str(source_url),
        cstr_to_str(request_type),
    ) else {
        return std::ptr::null_mut();
    };

    let result = catch_unwind(AssertUnwindSafe(|| -> Option<String> {
        let engine_ref = unsafe { &(*engine).engine };
        let req = Request::new(url_str, source_str, type_str, "get").ok()?;
        let blocker = engine_ref.check_network_request(&req);
        let csp = if matches!(type_str, "document" | "main_frame" | "subdocument" | "sub_frame") {
            engine_ref.get_csp_directives(&req)
        } else {
            None
        };
        let payload = json!({
            "matched": blocker.should_block(),
            "third_party": req.is_third_party,
            "important": blocker.important,
            "redirect": blocker.redirect,
            "exception": blocker.exception.as_ref().map(|e| e.to_string()),
            "rewritten_url": blocker.rewritten_url,
            "csp": csp
        });
        Some(payload.to_string())
    }));

    result
        .ok()
        .flatten()
        .map(string_to_c_char)
        .unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn zero_adblock_engine_cosmetic_resources(
    engine: *const ZeroAdblockEngine,
    page_url: *const c_char,
) -> *mut c_char {
    if engine.is_null() {
        return std::ptr::null_mut();
    }
    let Some(url_str) = cstr_to_str(page_url) else {
        return std::ptr::null_mut();
    };

    let result = catch_unwind(AssertUnwindSafe(|| -> Option<String> {
        let engine_ref = unsafe { &(*engine).engine };
        let res = engine_ref.url_cosmetic_resources(url_str);
        let hide_selectors: Vec<&String> = res.hide_selectors.iter().collect();
        let procedural_actions: Vec<&String> = res.procedural_actions.iter().collect();
        let exceptions: Vec<&String> = res.exceptions.iter().collect();

        let payload = json!({
            "hide_selectors": hide_selectors,
            "procedural_actions": procedural_actions,
            "exceptions": exceptions,
            "injected_script": res.injected_script,
            "generichide": res.generichide
        });
        Some(payload.to_string())
    }));

    result
        .ok()
        .flatten()
        .map(string_to_c_char)
        .unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn zero_adblock_engine_hidden_selectors(
    engine: *const ZeroAdblockEngine,
    classes_json: *const c_char,
    ids_json: *const c_char,
    exceptions_json: *const c_char,
) -> *mut c_char {
    if engine.is_null() {
        return std::ptr::null_mut();
    }
    let (Some(classes_str), Some(ids_str), Some(exc_str)) = (
        cstr_to_str(classes_json),
        cstr_to_str(ids_json),
        cstr_to_str(exceptions_json),
    ) else {
        return std::ptr::null_mut();
    };

    let result = catch_unwind(AssertUnwindSafe(|| -> Option<String> {
        let engine_ref = unsafe { &(*engine).engine };
        let classes: Vec<String> = serde_json::from_str(classes_str).unwrap_or_default();
        let ids: Vec<String> = serde_json::from_str(ids_str).unwrap_or_default();
        let exceptions: HashSet<String> = serde_json::from_str(exc_str).unwrap_or_default();
        let selectors = engine_ref.hidden_class_id_selectors(&classes, &ids, &exceptions);
        serde_json::to_string(&selectors).ok()
    }));

    result
        .ok()
        .flatten()
        .map(string_to_c_char)
        .unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn zero_adblock_engine_hidden_css(
    engine: *const ZeroAdblockEngine,
    payload_json: *const c_char,
) -> *mut c_char {
    if engine.is_null() {
        return std::ptr::null_mut();
    }
    let Some(payload) = cstr_to_str(payload_json) else {
        return std::ptr::null_mut();
    };

    let result = catch_unwind(AssertUnwindSafe(|| {
        let engine_ref = unsafe { &(*engine).engine };
        page_runtime::build_hidden_css_from_json(engine_ref, payload)
    }));

    result
        .ok()
        .map(string_to_c_char)
        .unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn zero_adblock_engine_page_css(
    engine: *const ZeroAdblockEngine,
    page_url: *const c_char,
) -> *mut c_char {
    if engine.is_null() {
        return std::ptr::null_mut();
    }
    let Some(url_str) = cstr_to_str(page_url) else {
        return std::ptr::null_mut();
    };

    let result = catch_unwind(AssertUnwindSafe(|| {
        let engine_ref = unsafe { &(*engine).engine };
        page_runtime::build_page_css(engine_ref, url_str)
    }));

    result
        .ok()
        .map(string_to_c_char)
        .unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn zero_adblock_engine_page_script(
    engine: *const ZeroAdblockEngine,
    page_url: *const c_char,
    enable_scriptlets: bool,
    enable_cosmetics: bool,
    enable_script_block: bool,
) -> *mut c_char {
    if engine.is_null() {
        return std::ptr::null_mut();
    }
    let Some(url_str) = cstr_to_str(page_url) else {
        return std::ptr::null_mut();
    };

    let result = catch_unwind(AssertUnwindSafe(|| {
        let engine_ref = unsafe { &(*engine).engine };
        page_runtime::build_page_script(
            engine_ref,
            url_str,
            enable_scriptlets,
            enable_cosmetics,
            enable_script_block,
        )
    }));

    result
        .ok()
        .map(string_to_c_char)
        .unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn zero_adblock_free_string(ptr: *mut c_char) {
    if !ptr.is_null() {
        drop(unsafe { CString::from_raw(ptr) });
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::Value;

    #[test]
    fn converts_network_and_script_filters() {
        let input = "||ads.example^$script\n||tracker.example^$xmlhttprequest";
        let output = convert_filter_text(input).expect("conversion should succeed");
        let json: Value = serde_json::from_str(&output).expect("valid JSON response");

        assert_eq!(json["parsed"].as_u64(), Some(2));
        assert_eq!(json["script_input_rules"].as_u64(), Some(1));
        assert!(json["converted"].as_u64().unwrap_or_default() >= 1);
        assert!(json["rules"].is_array());
        assert!(json["script_rules"].as_u64().is_some());
    }

    #[test]
    fn empty_filter_list_returns_an_empty_rule_array() {
        let output = convert_filter_text("").expect("empty input should be handled");
        let json: Value = serde_json::from_str(&output).expect("valid JSON response");

        assert_eq!(json["parsed"].as_u64(), Some(0));
        assert_eq!(json["converted"].as_u64(), Some(0));
        assert_eq!(json["rules"].as_array().map(Vec::len), Some(0));
    }

    #[test]
    fn cosmetic_filter_input_is_reported_without_manual_rule_injection() {
        let input = "example.com##.advert\nexample.com#@#.advert";
        let output = convert_filter_text(input).expect("conversion should succeed");
        let json: Value = serde_json::from_str(&output).expect("valid JSON response");

        assert!(json["cosmetic_converted"].as_u64().is_some());
        assert!(json["cosmetic_skipped"].as_u64().is_some());
        assert!(json["rules"].is_array());
    }

    #[test]
    fn engine_blocks_scripts_strips_params_and_injects_ublock_scriptlets() {
        let rules = [
            "||ads.example.com^$script",
            "||example.org^$removeparam=fbclid",
            "||doubleclick.net/instream.js$script,redirect=noopjs",
            "example.org##.ad-banner",
            "example.org##+js(set-constant, ytInitialPlayerResponse.adPlacements, undefined)",
            "example.org##+js(nobab)",
            "##.sponsored-card",
        ]
        .join("\n");

        let engine = build_engine_from_texts(vec![rules]);

        let script_req = Request::new(
            "https://ads.example.com/ad.js",
            "https://example.org/",
            "script",
            "get",
        )
        .unwrap();
        let script_res = engine.check_network_request(&script_req);
        assert!(script_res.should_block());
        assert!(script_req.is_third_party);

        let clean_req = Request::new(
            "https://example.org/watch?v=1&fbclid=abc123",
            "https://example.org/",
            "document",
            "get",
        )
        .unwrap();
        let clean_res = engine.check_network_request(&clean_req);
        assert!(!clean_res.should_block());
        assert_eq!(
            clean_res.rewritten_url.as_deref(),
            Some("https://example.org/watch?v=1")
        );

        let redir_req = Request::new(
            "https://doubleclick.net/instream.js",
            "https://example.org/",
            "script",
            "get",
        )
        .unwrap();
        let redir_res = engine.check_network_request(&redir_req);
        assert!(redir_res.should_block());
        assert!(redir_res.redirect.is_some());

        let cosmetic = engine.url_cosmetic_resources("https://example.org/page");
        assert!(cosmetic.hide_selectors.contains(".ad-banner"));
        assert!(cosmetic.injected_script.contains("setConstant"));
        assert!(cosmetic.injected_script.contains("nobab"));

        let generic = engine.hidden_class_id_selectors(
            ["sponsored-card"],
            std::iter::empty::<&str>(),
            &cosmetic.exceptions,
        );
        assert!(generic.iter().any(|s| s == ".sponsored-card"));
    }

    #[test]
    fn engine_serializes_and_deserializes_with_resources() {
        let rules = "example.com##+js(aopr, adsBlocked)\n||tracker.net^".to_string();
        let engine = build_engine_from_texts(vec![rules]);
        let bytes = engine.serialize();

        let mut restored = Engine::default();
        restored.deserialize(&bytes).expect("deserialize should succeed");
        restored.use_resources(resources::builtin_resources());

        let cosmetic = restored.url_cosmetic_resources("https://example.com/");
        assert!(cosmetic.injected_script.contains("abortOnPropertyRead"));

        let css = page_runtime::build_page_css(
            &build_engine_from_texts(vec!["example.com##.ad-box".to_string()]),
            "https://example.com/",
        );
        assert!(css.contains(".ad-box{display:none!important;}"));

        let js = page_runtime::build_page_script(&restored, "https://example.com/", true, true, true);
        assert!(js.contains("abortOnPropertyRead"));
        assert!(js.contains("zeroAdblock"));
    }

    #[test]
    fn standard_vs_aggressive_and_websocket_filtering() {
        let rules = [
            "||example.com/ads.js$script",
            "||tracker.example^$websocket",
            "||example.com/important-ad.js$script,important",
        ]
        .join("\n");
        let engine_ptr = unsafe {
            zero_adblock_engine_create(CString::new(rules).unwrap().as_ptr())
        };
        assert!(!engine_ptr.is_null());

        let first_party_url = CString::new("https://example.com/ads.js").unwrap();
        let source_url = CString::new("https://example.com/index.html").unwrap();
        let script_type = CString::new("script").unwrap();
        let get_method = CString::new("GET").unwrap();

        // Standard mode: first-party non-important rule is not blocked
        let std_res = unsafe {
            zero_adblock_engine_check_request_v2(
                engine_ptr,
                first_party_url.as_ptr(),
                source_url.as_ptr(),
                script_type.as_ptr(),
                get_method.as_ptr(),
                false,
            )
        };
        assert!(!std_res.matched);
        unsafe { zero_adblock_free_fast_result(std_res) };

        // Aggressive mode: first-party rule is blocked
        let agg_res = unsafe {
            zero_adblock_engine_check_request_v2(
                engine_ptr,
                first_party_url.as_ptr(),
                source_url.as_ptr(),
                script_type.as_ptr(),
                get_method.as_ptr(),
                true,
            )
        };
        assert!(agg_res.matched);
        unsafe { zero_adblock_free_fast_result(agg_res) };

        // Important rule is blocked even in Standard mode
        let imp_url = CString::new("https://example.com/important-ad.js").unwrap();
        let imp_res = unsafe {
            zero_adblock_engine_check_request_v2(
                engine_ptr,
                imp_url.as_ptr(),
                source_url.as_ptr(),
                script_type.as_ptr(),
                get_method.as_ptr(),
                false,
            )
        };
        assert!(imp_res.matched);
        unsafe { zero_adblock_free_fast_result(imp_res) };

        // WebSocket filtering
        let ws_url = CString::new("wss://tracker.example/socket").unwrap();
        let ws_type = CString::new("websocket").unwrap();
        let ws_res = unsafe {
            zero_adblock_engine_check_request_v2(
                engine_ptr,
                ws_url.as_ptr(),
                source_url.as_ptr(),
                ws_type.as_ptr(),
                get_method.as_ptr(),
                false,
            )
        };
        assert!(ws_res.matched);
        unsafe { zero_adblock_free_fast_result(ws_res) };

        // Public-suffix-aware third-party check: ads.evil.co.uk on bank.co.uk must still be blocked in Standard mode
        let psl_rules = "||ads.evil.co.uk^$script";
        let psl_engine = unsafe {
            zero_adblock_engine_create(CString::new(psl_rules).unwrap().as_ptr())
        };
        assert!(!psl_engine.is_null());
        let psl_url = CString::new("https://ads.evil.co.uk/track.js").unwrap();
        let psl_source = CString::new("https://bank.co.uk/").unwrap();
        let psl_res = unsafe {
            zero_adblock_engine_check_request_v2(
                psl_engine,
                psl_url.as_ptr(),
                psl_source.as_ptr(),
                script_type.as_ptr(),
                get_method.as_ptr(),
                false,
            )
        };
        assert!(psl_res.matched);
        unsafe {
            zero_adblock_free_fast_result(psl_res);
            zero_adblock_engine_destroy(psl_engine);
            zero_adblock_engine_destroy(engine_ptr);
        };
    }
}
