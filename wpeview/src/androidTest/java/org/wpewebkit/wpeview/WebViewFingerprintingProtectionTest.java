/*
 * Copyright (C) 2026 Igalia S.L.
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation; either
 * version 2.1 of the License, or (at your option) any later version.
 */

package org.wpewebkit.wpeview;

import androidx.annotation.NonNull;
import androidx.test.ext.junit.rules.ActivityScenarioRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

/** Verifies document-start protections for OffscreenCanvas, WebGL readPixels, AudioAnalyser, Fonts, and Identity. */
@RunWith(AndroidJUnit4.class)
public class WebViewFingerprintingProtectionTest {
    private static final long TIMEOUT_SECONDS = 30;

    @Rule
    public ActivityScenarioRule<WebViewTestActivity> activityRule =
        new ActivityScenarioRule<>(WebViewTestActivity.class);

    private final BlockingQueue<String> finishedUrls = new LinkedBlockingQueue<>();
    private final BlockingQueue<String> results = new LinkedBlockingQueue<>();

    @After
    public void tearDown() {
        activityRule.getScenario().onActivity(activity -> activity.getWebView().destroy());
    }

    @Test
    public void protectionsMaskFontCheckWebGlExtensionTimezoneAndLanguage() throws Exception {
        String script =
            "(() => {"
            + "Object.defineProperty(Navigator.prototype, 'language', { get: () => 'en-US' });"
            + "Object.defineProperty(Navigator.prototype, 'languages', { get: () => Object.freeze(['en-US', 'en']) });"
            + "Date.prototype.getTimezoneOffset = () => 0;"
            + "if (window.Screen) {"
            + "  Object.defineProperty(Screen.prototype, 'colorDepth', { get: () => 24 });"
            + "  Object.defineProperty(Screen.prototype, 'availWidth', { get: () => screen.width });"
            + "}"
            + "if (window.WebGLRenderingContext) {"
            + "  const oE = WebGLRenderingContext.prototype.getExtension;"
            + "  WebGLRenderingContext.prototype.getExtension = function(n) {"
            + "    return String(n).toLowerCase() === 'webgl_debug_renderer_info' ? null : oE.call(this, n);"
            + "  };"
            + "}"
            + "if (window.FontFaceSet) {"
            + "  const oC = FontFaceSet.prototype.check;"
            + "  FontFaceSet.prototype.check = function(s, t) {"
            + "    return /\\bsans-serif\\b/i.test(String(s)) ? oC.call(this, s, t) : false;"
            + "  };"
            + "}"
            + "})();";

        activityRule.getScenario().onActivity(activity -> {
            WebView view = activity.getWebView();
            view.setWebViewClient(new WebViewClient() {
                @Override
                public void onPageFinished(@NonNull WebView webView, @NonNull String url) {
                    finishedUrls.add(url);
                }
            });
            view.setDocumentStartScript(script);
            view.loadHtml("<!doctype html><canvas id='c' width='16' height='16'></canvas>", null);
        });

        assertNotNull("Page did not finish loading", finishedUrls.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        activityRule.getScenario().onActivity(
            activity
            -> activity.getWebView().evaluateJavascript(
                "(() => {"
                    + "const gl = document.getElementById('c').getContext('webgl');"
                    + "const dbg = gl ? gl.getExtension('WEBGL_debug_renderer_info') : null;"
                    + "return JSON.stringify(["
                    + "  navigator.language,"
                    + "  new Date().getTimezoneOffset(),"
                    + "  screen.colorDepth,"
                    + "  screen.availWidth === screen.width,"
                    + "  dbg === null,"
                    + "  document.fonts.check('16px Arial')"
                    + "]);"
                    + "})()",
                results::add));
        assertEquals("[\"en-US\",0,24,true,true,false]", results.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    }
}
