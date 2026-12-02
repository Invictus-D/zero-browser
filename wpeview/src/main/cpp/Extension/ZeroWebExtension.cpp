/**
 * Copyright (C) 2026 Zero Browser
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation; either
 * version 2.1 of the License, or (at your option) any later version.
 */

#include <algorithm>
#include <cctype>
#include <cstdint>
#include <cstring>
#include <glib-object.h>
#include <libsoup/soup.h>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <utility>
#include <wpe/webkit-web-process-extension.h>

extern "C" {
struct ZeroAdblockEngine;
struct ZeroAdblockFastResult {
    bool matched;
    char* rewritten_url;
};
ZeroAdblockEngine* zero_adblock_engine_create_from_files(const char* pathsJson, const char* datCachePath);
void zero_adblock_engine_destroy(ZeroAdblockEngine* engine);
ZeroAdblockFastResult zero_adblock_engine_check_request_fast(
    const ZeroAdblockEngine* engine, const char* url, const char* sourceUrl, const char* requestType);
ZeroAdblockFastResult zero_adblock_engine_check_request_v2(const ZeroAdblockEngine* engine, const char* url,
    const char* sourceUrl, const char* requestType, const char* httpMethod, bool aggressive);
void zero_adblock_free_fast_result(ZeroAdblockFastResult result);
}

namespace {

struct PagePrivacyFlags {
    bool sendGpc {false};
    bool sendDnt {false};
    bool stripReferrer {false};
    bool adblockEnabled {false};
    bool scriptBlockEnabled {false};
    bool cookieBlockEnabled {false};
    bool aggressiveAdblock {false};
};

struct EngineDeleter {
    void operator()(ZeroAdblockEngine* engine) const
    {
        if (engine)
            zero_adblock_engine_destroy(engine);
    }
};

std::mutex g_stateMutex; // NOLINT(cppcoreguidelines-avoid-non-const-global-variables)
WebKitWebProcessExtension* g_extension = nullptr; // NOLINT(cppcoreguidelines-avoid-non-const-global-variables)
PagePrivacyFlags g_defaultFlags {}; // NOLINT(cppcoreguidelines-avoid-non-const-global-variables)
// NOLINTNEXTLINE(cppcoreguidelines-avoid-non-const-global-variables)
std::unordered_map<guint64, PagePrivacyFlags> g_pagePolicies;
// NOLINTNEXTLINE(cppcoreguidelines-avoid-non-const-global-variables)
std::shared_ptr<ZeroAdblockEngine> g_adblockEngine;
std::string g_loadedEngineKey; // NOLINT(cppcoreguidelines-avoid-non-const-global-variables)

PagePrivacyFlags flagsForPage(guint64 pageId)
{
    std::lock_guard<std::mutex> lock(g_stateMutex);
    auto it = g_pagePolicies.find(pageId);
    return it != g_pagePolicies.end() ? it->second : g_defaultFlags;
}

std::shared_ptr<ZeroAdblockEngine> currentEngine()
{
    std::lock_guard<std::mutex> lock(g_stateMutex);
    return g_adblockEngine;
}

void reloadEngineLocked(const char* datCachePath, const char* rawPathsJson)
{
    std::string dat = datCachePath ? datCachePath : "";
    std::string raw = rawPathsJson ? rawPathsJson : "";
    if (raw.empty())
        return;

    std::string key = dat + "\n" + raw;
    if (key == g_loadedEngineKey && g_adblockEngine)
        return;

    ZeroAdblockEngine* created
        = zero_adblock_engine_create_from_files(raw.c_str(), dat.empty() ? nullptr : dat.c_str());
    if (created) {
        g_adblockEngine = std::shared_ptr<ZeroAdblockEngine>(created, EngineDeleter {});
        g_loadedEngineKey = std::move(key);
    }
}

bool asciiContainsCaseInsensitive(const char* haystack, const char* needle)
{
    if (!haystack || !needle || !*needle)
        return false;
    const size_t nedLen = std::strlen(needle);
    for (const char* p = haystack; *p; ++p) {
        if (g_ascii_strncasecmp(p, needle, nedLen) == 0)
            return true;
    }
    return false;
}

bool uriPathHasSuffix(const char* uri, const char* suffix)
{
    if (!uri || !suffix)
        return false;
    const char* end = uri;
    while (*end && *end != '?' && *end != '#')
        ++end;
    const size_t pathLen = static_cast<size_t>(end - uri);
    const size_t slen = std::strlen(suffix);
    if (pathLen < slen)
        return false;
    return g_ascii_strncasecmp(end - slen, suffix, slen) == 0;
}

const char* inferRequestTypeFromFetchDest(SoupMessageHeaders* headers)
{
    const char* fetchDest = headers ? soup_message_headers_get_one(headers, "Sec-Fetch-Dest") : nullptr;
    if (!fetchDest || !*fetchDest)
        return nullptr;

    static constexpr std::pair<const char*, const char*> kFetchDestMap[] = {
        {"script", "script"},
        {"worker", "script"},
        {"sharedworker", "script"},
        {"style", "stylesheet"},
        {"image", "image"},
        {"font", "font"},
        {"video", "media"},
        {"audio", "media"},
        {"document", "document"},
        {"iframe", "subdocument"},
        {"empty", "xmlhttprequest"},
    };
    for (const auto& entry : kFetchDestMap) {
        if (g_ascii_strcasecmp(fetchDest, entry.first) == 0)
            return entry.second;
    }
    return nullptr;
}

const char* inferRequestType(const char* reqUri, SoupMessageHeaders* headers)
{
    if (reqUri && (g_ascii_strncasecmp(reqUri, "ws://", 5) == 0 || g_ascii_strncasecmp(reqUri, "wss://", 6) == 0))
        return "websocket";
    const char* upgrade = headers ? soup_message_headers_get_one(headers, "Upgrade") : nullptr;
    if (upgrade && asciiContainsCaseInsensitive(upgrade, "websocket"))
        return "websocket";
    if (const char* mapped = inferRequestTypeFromFetchDest(headers))
        return mapped;
    const char* accept = headers ? soup_message_headers_get_one(headers, "Accept") : nullptr;
    if (accept
        && (g_ascii_strncasecmp(accept, "text/html", 9) == 0
            || g_ascii_strncasecmp(accept, "application/xhtml+xml", 21) == 0))
        return "document";
    if (uriPathHasSuffix(reqUri, ".js") || uriPathHasSuffix(reqUri, ".mjs")
        || asciiContainsCaseInsensitive(accept, "javascript"))
        return "script";
    if (uriPathHasSuffix(reqUri, ".css") || asciiContainsCaseInsensitive(accept, "text/css"))
        return "stylesheet";
    if (asciiContainsCaseInsensitive(accept, "image/") || uriPathHasSuffix(reqUri, ".png")
        || uriPathHasSuffix(reqUri, ".jpg") || uriPathHasSuffix(reqUri, ".jpeg") || uriPathHasSuffix(reqUri, ".gif")
        || uriPathHasSuffix(reqUri, ".webp") || uriPathHasSuffix(reqUri, ".svg") || uriPathHasSuffix(reqUri, ".ico"))
        return "image";
    if (asciiContainsCaseInsensitive(accept, "video/") || asciiContainsCaseInsensitive(accept, "audio/")
        || uriPathHasSuffix(reqUri, ".mp4") || uriPathHasSuffix(reqUri, ".m3u8"))
        return "media";
    if (uriPathHasSuffix(reqUri, ".woff") || uriPathHasSuffix(reqUri, ".woff2") || uriPathHasSuffix(reqUri, ".ttf")
        || uriPathHasSuffix(reqUri, ".otf"))
        return "font";
    const char* xrw = headers ? soup_message_headers_get_one(headers, "X-Requested-With") : nullptr;
    if (xrw && *xrw)
        return "xmlhttprequest";
    return "other";
}

std::string extractOrigin(const char* rawUri)
{
    if (!rawUri || !*rawUri)
        return {};
    std::string uri(rawUri);
    size_t schemeEnd = uri.find("://");
    if (schemeEnd == std::string::npos)
        return {};
    std::string scheme = uri.substr(0, schemeEnd);
    std::transform(scheme.begin(), scheme.end(), scheme.begin(), [](unsigned char c) { return std::tolower(c); });
    if (scheme != "http" && scheme != "https")
        return {};
    size_t hostStart = schemeEnd + 3;
    size_t hostEnd = uri.find_first_of("/?#", hostStart);
    std::string authority
        = hostEnd == std::string::npos ? uri.substr(hostStart) : uri.substr(hostStart, hostEnd - hostStart);
    if (authority.empty())
        return {};
    std::transform(
        authority.begin(), authority.end(), authority.begin(), [](unsigned char c) { return std::tolower(c); });
    return scheme + "://" + authority;
}

void applyStrictOriginWhenCrossOriginReferrer(SoupMessageHeaders* headers, const char* reqUri)
{
    const char* referer = soup_message_headers_get_one(headers, "Referer");
    if (!referer || !*referer)
        return;

    std::string refOrigin = extractOrigin(referer);
    std::string reqOrigin = extractOrigin(reqUri);
    if (refOrigin.empty() || reqOrigin.empty()) {
        soup_message_headers_remove(headers, "Referer");
        return;
    }

    // Never leak HTTPS referrers over plaintext HTTP requests.
    if (refOrigin.rfind("https://", 0) == 0 && reqOrigin.rfind("http://", 0) == 0) {
        soup_message_headers_remove(headers, "Referer");
        return;
    }

    // Keep full referrer on same-origin requests; trim to origin on cross-origin requests.
    if (refOrigin != reqOrigin) {
        std::string originOnly = refOrigin + "/";
        soup_message_headers_replace(headers, "Referer", originOnly.c_str());
    }
}

void reportAdblockHit(guint64 pageId, gint32 category, const char* url)
{
    WebKitWebProcessExtension* ext = nullptr;
    {
        std::lock_guard<std::mutex> lock(g_stateMutex);
        ext = g_extension;
    }
    if (!ext)
        return;
    GVariant* params = g_variant_new("(tis)", pageId, category, url ? url : "");
    g_autoptr(WebKitUserMessage) msg
        = WEBKIT_USER_MESSAGE(g_object_ref_sink(webkit_user_message_new("adblock-hit", params)));
    webkit_web_process_extension_send_message_to_context(ext, msg, nullptr, nullptr, nullptr);
}

bool asciiEndsWithCaseInsensitive(const std::string& value, const char* suffix)
{
    const size_t suffixLen = std::strlen(suffix);
    if (value.size() < suffixLen)
        return false;
    return g_ascii_strncasecmp(value.c_str() + (value.size() - suffixLen), suffix, suffixLen) == 0;
}

bool isYouTubePlaybackKeepaliveRequest(const char* reqUri)
{
    if (!reqUri || !*reqUri)
        return false;

    const char* schemeSep = std::strstr(reqUri, "://");
    if (!schemeSep)
        return false;
    const char* hostStart = schemeSep + 3;
    const char* pathStart = hostStart;
    while (*pathStart && *pathStart != '/' && *pathStart != '?' && *pathStart != '#')
        ++pathStart;
    const char* hostEnd = pathStart;
    for (const char* p = hostStart; p < pathStart; ++p) {
        if (*p == ':') {
            hostEnd = p;
            break;
        }
    }
    if (hostEnd <= hostStart)
        return false;

    std::string host(hostStart, static_cast<size_t>(hostEnd - hostStart));
    std::transform(host.begin(), host.end(), host.begin(), [](unsigned char c) { return std::tolower(c); });

    // Allow YouTube's BotGuard/PO-token attestation and playback heartbeats (~1 min watchdog)
    // without unblocking ad endpoints (/pagead/, /api/stats/ads, doubleclick, googlesyndication)
    // or allowing third-party trackers to spoof YouTube domains in query parameters.
    if (host == "jnn-pa.googleapis.com")
        return true;

    const bool isYouTubeDomain = host == "youtube.com" || asciiEndsWithCaseInsensitive(host, ".youtube.com")
        || host == "youtube-nocookie.com" || asciiEndsWithCaseInsensitive(host, ".youtube-nocookie.com");
    if (!isYouTubeDomain || *pathStart != '/')
        return false;

    static constexpr const char* kYouTubeKeepalivePaths[] = {
        "/api/stats/playback",
        "/api/stats/watchtime",
        "/api/stats/qoe",
        "/ptracking",
        "/youtubei/v1/player",
        "/youtubei/v1/next",
    };
    return std::any_of(std::begin(kYouTubeKeepalivePaths), std::end(kYouTubeKeepalivePaths),
        [pathStart](const char* prefix) { return std::strncmp(pathStart, prefix, std::strlen(prefix)) == 0; });
}

void applyRequestPrivacyHeaders(SoupMessageHeaders* headers, const PagePrivacyFlags& flags, const char* reqUri)
{
    if (!headers)
        return;
    if (flags.sendGpc)
        soup_message_headers_replace(headers, "Sec-GPC", "1");
    if (flags.sendDnt)
        soup_message_headers_replace(headers, "DNT", "1");
    if (flags.stripReferrer)
        applyStrictOriginWhenCrossOriginReferrer(headers, reqUri);
}

bool isLikelyAdRequestUrl(const char* reqUri)
{
    if (!reqUri || !*reqUri)
        return false;
    static constexpr const char* kAdTokens[] = {
        "doubleclick.",
        "googlesyndication.",
        "googleadservices.",
        "adservice.google.",
        "amazon-adsystem.",
        "adnxs.",
        "adsrvr.",
        "adform.",
        "taboola.",
        "outbrain.",
        "criteo.",
        "pubmatic.",
        "rubiconproject.",
        "openx.",
        "casalemedia.",
        "sharethrough.",
        "adcolony.",
        "applovin.",
        "unityads.",
        "vungle.",
        "chartboost.",
        "mopub.",
        "inmobi.",
        "an.yandex.",
        "yandexadexchange.",
        "adfox.",
        "begun.",
        "direct.yandex.",
        "ads-twitter.",
        "ads.yahoo.",
        "px.ads.linkedin.",
        "/pagead/",
        "/ads/",
        "/adserver/",
        "/banners/",
        "/reklama/",
        "/teaser/",
        "/popunder",
        "/ads.js",
        "/showads.js",
        "/adview",
        "/adclick",
        "/advertisement/",
        "/advert/",
    };
    return std::any_of(std::begin(kAdTokens), std::end(kAdTokens),
        [reqUri](const char* token) { return asciiContainsCaseInsensitive(reqUri, token); });
}

gint32 classifyBlockedCategory(const char* reqUri, const char* reqType)
{
    if (isLikelyAdRequestUrl(reqUri))
        return 0;
    const bool isScriptOrTrackerType = std::strcmp(reqType, "script") == 0
        || std::strcmp(reqType, "xmlhttprequest") == 0 || std::strcmp(reqType, "websocket") == 0;
    return isScriptOrTrackerType ? 1 : 0;
}

gboolean handleMatchedAdblockRequest(
    guint64 pageId, SoupMessageHeaders* headers, const PagePrivacyFlags& flags, const char* reqUri, const char* reqType)
{
    if (headers && flags.cookieBlockEnabled && soup_message_headers_get_one(headers, "Cookie")) {
        soup_message_headers_remove(headers, "Cookie");
        reportAdblockHit(pageId, 2, reqUri);
    }
    if (headers) {
        soup_message_headers_remove(headers, "Authorization");
        soup_message_headers_remove(headers, "Referer");
    }
    if (std::strcmp(reqType, "document") != 0) {
        reportAdblockHit(pageId, classifyBlockedCategory(reqUri, reqType), reqUri);
        return TRUE;
    }
    return FALSE;
}

gboolean onSendRequest(
    WebKitWebPage* page, WebKitURIRequest* request, WebKitURIResponse* /*redirectedResponse*/, gpointer /*userData*/)
{
    if (!page || !request)
        return FALSE;

    const char* reqUri = webkit_uri_request_get_uri(request);
    if (!reqUri)
        return FALSE;
    const bool isHttp = g_ascii_strncasecmp(reqUri, "http://", 7) == 0
        || g_ascii_strncasecmp(reqUri, "https://", 8) == 0;
    const bool isWs = g_ascii_strncasecmp(reqUri, "ws://", 5) == 0
        || g_ascii_strncasecmp(reqUri, "wss://", 6) == 0;
    if (!isHttp && !isWs)
        return FALSE;

    const guint64 pageId = webkit_web_page_get_id(page);
    const PagePrivacyFlags flags = flagsForPage(pageId);

    SoupMessageHeaders* headers = webkit_uri_request_get_http_headers(request);
    if (isHttp)
        applyRequestPrivacyHeaders(headers, flags, reqUri);

    if (!flags.adblockEnabled || isYouTubePlaybackKeepaliveRequest(reqUri))
        return FALSE;

    auto engine = currentEngine();
    if (!engine)
        return FALSE;

    const char* pageUri = webkit_web_page_get_uri(page);
    const char* reqType = inferRequestType(reqUri, headers);
    const bool isDocument = std::strcmp(reqType, "document") == 0;
    if (std::strcmp(reqType, "script") == 0 && !flags.scriptBlockEnabled)
        return FALSE;
    const char* sourceUri
        = (!isDocument && pageUri && *pageUri && g_ascii_strncasecmp(pageUri, "http", 4) == 0) ? pageUri : reqUri;
    const char* httpMethod = webkit_uri_request_get_http_method(request);

    const ZeroAdblockFastResult result = zero_adblock_engine_check_request_v2(
        engine.get(), reqUri, sourceUri, reqType, httpMethod ? httpMethod : "GET", flags.aggressiveAdblock);
    const bool matched = result.matched;
    std::string rewritten = result.rewritten_url ? std::string(result.rewritten_url) : std::string();
    zero_adblock_free_fast_result(result);

    if (!rewritten.empty() && rewritten != reqUri) {
        webkit_uri_request_set_uri(request, rewritten.c_str());
        reportAdblockHit(pageId, 3, reqUri);
    }

    return matched ? handleMatchedAdblockRequest(pageId, headers, flags, reqUri, reqType) : FALSE;
}

void onPageFinalized(gpointer data, GObject* /*whereTheObjectWas*/)
{
    auto* pageIdPtr = static_cast<guint64*>(data);
    if (!pageIdPtr)
        return;
    const guint64 pageId = *pageIdPtr;
    delete pageIdPtr;
    std::lock_guard<std::mutex> lock(g_stateMutex);
    g_pagePolicies.erase(pageId);
}

void onPageCreated(WebKitWebProcessExtension* /*extension*/, WebKitWebPage* page, gpointer /*userData*/)
{
    if (!page)
        return;
    g_object_weak_ref(G_OBJECT(page), onPageFinalized, new guint64(webkit_web_page_get_id(page)));
    g_signal_connect(page, "send-request", G_CALLBACK(onSendRequest), nullptr);
}

gboolean onExtensionUserMessage(
    WebKitWebProcessExtension* /*extension*/, WebKitUserMessage* message, gpointer /*userData*/)
{
    if (!message)
        return FALSE;
    const char* name = webkit_user_message_get_name(message);
    GVariant* params = webkit_user_message_get_parameters(message);
    if (!name || !params)
        return FALSE;

    if (std::strcmp(name, "set-page-policy") == 0 && g_variant_is_of_type(params, G_VARIANT_TYPE("(tbbbbbbb)"))) {
        guint64 pageId = 0;
        gboolean sendGpc = FALSE;
        gboolean sendDnt = FALSE;
        gboolean stripReferrer = FALSE;
        gboolean adblockEnabled = FALSE;
        gboolean scriptBlockEnabled = FALSE;
        gboolean cookieBlockEnabled = FALSE;
        gboolean aggressiveAdblock = FALSE;
        g_variant_get(params, "(tbbbbbbb)", &pageId, &sendGpc, &sendDnt, &stripReferrer, &adblockEnabled,
            &scriptBlockEnabled, &cookieBlockEnabled, &aggressiveAdblock);
        PagePrivacyFlags flags {sendGpc != FALSE, sendDnt != FALSE, stripReferrer != FALSE, adblockEnabled != FALSE,
            scriptBlockEnabled != FALSE, cookieBlockEnabled != FALSE, aggressiveAdblock != FALSE};
        std::lock_guard<std::mutex> lock(g_stateMutex);
        if (pageId == 0)
            g_defaultFlags = flags;
        else
            g_pagePolicies[pageId] = flags;
        return TRUE;
    }

    if (std::strcmp(name, "reload-adblock-engine") == 0 && g_variant_is_of_type(params, G_VARIANT_TYPE("(ss)"))) {
        const char* datCachePath = nullptr;
        const char* rawPathsJson = nullptr;
        g_variant_get(params, "(&s&s)", &datCachePath, &rawPathsJson);
        std::string dat = datCachePath ? datCachePath : "";
        std::string raw = rawPathsJson ? rawPathsJson : "";
        if (!raw.empty()) {
            ZeroAdblockEngine* created
                = zero_adblock_engine_create_from_files(raw.c_str(), dat.empty() ? nullptr : dat.c_str());
            if (created) {
                auto nextEngine = std::shared_ptr<ZeroAdblockEngine>(created, EngineDeleter {});
                std::lock_guard<std::mutex> lock(g_stateMutex);
                g_adblockEngine = std::move(nextEngine);
                g_loadedEngineKey = dat + "\n" + raw;
            }
        }
        return TRUE;
    }

    return FALSE;
}

} // namespace

extern "C" G_MODULE_EXPORT void webkit_web_process_extension_initialize_with_user_data(
    WebKitWebProcessExtension* extension, const GVariant* userData)
{
    if (!extension)
        return;

    {
        std::lock_guard<std::mutex> lock(g_stateMutex);
        g_extension = extension;
        if (userData) {
            // NOLINTNEXTLINE(cppcoreguidelines-pro-type-const-cast)
            GVariant* mutableData = const_cast<GVariant*>(userData);
            if (g_variant_is_of_type(mutableData, G_VARIANT_TYPE("(bbbbbbbss)"))) {
                gboolean sendGpc = FALSE;
                gboolean sendDnt = FALSE;
                gboolean stripReferrer = FALSE;
                gboolean adblockEnabled = FALSE;
                gboolean scriptBlockEnabled = FALSE;
                gboolean cookieBlockEnabled = FALSE;
                gboolean aggressiveAdblock = FALSE;
                const char* datCachePath = nullptr;
                const char* rawPathsJson = nullptr;
                g_variant_get(mutableData, "(bbbbbbb&s&s)", &sendGpc, &sendDnt, &stripReferrer, &adblockEnabled,
                    &scriptBlockEnabled, &cookieBlockEnabled, &aggressiveAdblock, &datCachePath, &rawPathsJson);
                g_defaultFlags = {sendGpc != FALSE, sendDnt != FALSE, stripReferrer != FALSE, adblockEnabled != FALSE,
                    scriptBlockEnabled != FALSE, cookieBlockEnabled != FALSE, aggressiveAdblock != FALSE};
                reloadEngineLocked(datCachePath, rawPathsJson);
            }
        }
    }

    g_signal_connect(extension, "page-created", G_CALLBACK(onPageCreated), nullptr);
    g_signal_connect(extension, "user-message-received", G_CALLBACK(onExtensionUserMessage), nullptr);
}
