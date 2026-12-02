/**
 * Copyright (C) 2026 Zero Browser
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation; either
 * version 2.1 of the License, or (at your option) any later version.
 */

#pragma once

#include <cstdint>
#include <string>
#include <wpe/webkit.h>

namespace WebKit {

struct WebKitWebViewBridge;

void setWebProcessExtensionsDirectory(const std::string& directory);
void updateExtensionPagePolicy(WebKitWebContext* context, guint64 pageId, bool sendGpc, bool sendDnt,
    bool stripReferrer, bool adblockEnabled, bool scriptBlockEnabled, bool cookieBlockEnabled,
    bool aggressiveAdblock = false);
void notifyAllContextsAdblockEngine(const std::string& datCachePath, const std::string& rawPathsJson);
void registerExtensionWebViewBridge(guint64 pageId, WebKitWebViewBridge* bridge);
void unregisterExtensionWebViewBridge(guint64 pageId, const WebKitWebViewBridge* bridge);
bool lookupExtensionWebViewBridge(guint64 pageId, WebKitWebViewBridge** outBridge);
void deliverExtensionAdblockHit(guint64 pageId, int32_t category, const char* url);

} // namespace WebKit
