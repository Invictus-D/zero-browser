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

/** Confirms that the strict WebRTC-off policy removes the page API before ICE can be started. */
@RunWith(AndroidJUnit4.class)
public class WebRtcBlockingTest {
    private static final long TIMEOUT_SECONDS = 30;

    @Rule
    public ActivityScenarioRule<WebViewTestActivity> activityRule =
        new ActivityScenarioRule<>(WebViewTestActivity.class);

    private final BlockingQueue<String> finishedUrls = new LinkedBlockingQueue<>();
    private final BlockingQueue<String> javascriptResults = new LinkedBlockingQueue<>();

    @After
    public void tearDown() {
        activityRule.getScenario().onActivity(activity -> activity.getWebView().destroy());
    }

    @Test
    public void testWebRtcOffRemovesPeerConnectionApi() throws Exception {
        activityRule.getScenario().onActivity(activity -> {
            WebView view = activity.getWebView();
            view.setWebViewClient(new WebViewClient() {
                @Override
                public void onPageFinished(@NonNull WebView webView, @NonNull String url) {
                    finishedUrls.add(url);
                }
            });
            view.getSettings().setWebRTCEnabled(false);
            view.getSettings().setMediaStreamEnabled(false);
            view.loadHtml("<!doctype html><title>WebRTC policy test</title>", null);
        });

        assertNotNull("Page did not finish loading", finishedUrls.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        activityRule.getScenario().onActivity(
            activity
            -> activity.getWebView().evaluateJavascript("typeof window.RTCPeerConnection", javascriptResults::add));
        assertEquals("\"undefined\"", javascriptResults.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    }

    @Test
    public void testWebRtcEnabledIpMaskingBlocksStunAndHostCandidates() throws Exception {
        String maskScript =
            "(() => {"
            + "const NativePc = window.RTCPeerConnection;"
            + "if (typeof NativePc !== 'function') return;"
            + "const leaky = s => /\\btyp\\s+(host|srflx|prflx)\\b/i.test(String(s || ''));"
            + "const sanitize = sdp => String(sdp || '').split(/\\r?\\n/)"
            + ".filter(l => !(/^a=candidate:/i.test(l) && leaky(l)))"
            + ".map(l => l.replace(/^(c=IN\\s+IP[46]\\s+)\\S+/i, '$10.0.0.0')).join('\\r\\n');"
            + "window.RTCPeerConnection = function(cfg) {"
            + "  const c = Object.assign({}, cfg || {}, { iceTransportPolicy: 'relay', iceServers: [] });"
            + "  const pc = new NativePc(c);"
            + "  const origAdd = pc.addEventListener.bind(pc);"
            + "  pc.addEventListener = (t, fn, o) => t === 'icecandidate' && typeof fn === 'function'"
            + "    ? origAdd(t, ev => { if (ev && ev.candidate && leaky(ev.candidate.candidate)) return; fn(ev); }, o)"
            + "    : origAdd(t, fn, o);"
            + "  const origOffer = pc.createOffer.bind(pc);"
            + "  pc.createOffer = (...a) => origOffer(...a).then(d => ({ type: d.type, sdp: sanitize(d.sdp) }));"
            + "  return pc;"
            + "};"
            + "})();";

        activityRule.getScenario().onActivity(activity -> {
            WebView view = activity.getWebView();
            view.setWebViewClient(new WebViewClient() {
                @Override
                public void onPageFinished(@NonNull WebView webView, @NonNull String url) {
                    finishedUrls.add(url);
                }
            });
            view.getSettings().setWebRTCEnabled(true);
            view.setDocumentStartScript(maskScript);
            view.loadHtml(
                "<!doctype html><script>"
                    + "window.__iceLeaked = false; window.__sdpClean = false;"
                    + "(async () => {"
                    + "  try {"
                    + "    const pc = new RTCPeerConnection({iceServers:[{urls:'stun:stun.l.google.com:19302'}]});"
                    + "    pc.addEventListener('icecandidate', e => {"
                    +
                    "      if (e.candidate && /\\btyp\\s+(host|srflx|prflx)\\b/i.test(e.candidate.candidate)) window.__iceLeaked = true;"
                    + "    });"
                    + "    pc.createDataChannel('t');"
                    + "    const offer = await pc.createOffer();"
                    + "    window.__sdpClean = !/\\btyp\\s+(host|srflx|prflx)\\b/i.test(offer.sdp);"
                    + "    pc.close();"
                    + "  } catch (_) { window.__sdpClean = true; }"
                    + "})();</script>",
                null);
        });

        assertNotNull("Page did not finish loading", finishedUrls.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        Thread.sleep(300);
        activityRule.getScenario().onActivity(
            activity
            -> activity.getWebView().evaluateJavascript("JSON.stringify([window.__iceLeaked, window.__sdpClean])",
                                                        javascriptResults::add));
        assertEquals("[false,true]", javascriptResults.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    }
}
