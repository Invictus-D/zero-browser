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
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wpewebkit.wpe.httpserver.HttpRequest;
import org.wpewebkit.wpe.httpserver.HttpResponse;
import org.wpewebkit.wpe.httpserver.HttpServer;

import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

/** Verifies native privacy headers against requests actually received by a local HTTP server. */
@RunWith(AndroidJUnit4.class)
public class WebViewPrivacyRequestPolicyTest {
    private static final long TIMEOUT_SECONDS = 30;

    @Rule
    public ActivityScenarioRule<WebViewTestActivity> activityRule =
        new ActivityScenarioRule<>(WebViewTestActivity.class);

    private HttpServer server;
    private final BlockingQueue<String> finishedUrls = new LinkedBlockingQueue<>();

    @Before
    public void setUp() throws Exception {
        server = HttpServer.start();
        activityRule.getScenario().onActivity(activity -> activity.getWebView().setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(@NonNull WebView view, @NonNull String url) {
                finishedUrls.add(url);
            }
        }));
    }

    @After
    public void tearDown() {
        activityRule.getScenario().onActivity(activity -> activity.getWebView().destroy());
        if (server != null)
            server.shutdown();
    }

    private String serve(String path, String body) {
        HttpResponse response = new HttpResponse();
        response.setStatusCode(200);
        response.setStatusMessage("OK");
        response.addHeader("Content-Type", "text/html; charset=utf-8");
        response.setBodyText(body);
        return server.setResponse(path, response);
    }

    private void loadAndWait(String url) throws Exception {
        activityRule.getScenario().onActivity(activity -> activity.getWebView().loadUrl(url));
        String finished = finishedUrls.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertEquals("Page did not finish loading", url, finished);
    }

    private static String header(HttpRequest request, String name) {
        for (Map.Entry<String, String> entry : request.getHeaders().entrySet()) {
            if (entry.getKey().equalsIgnoreCase(name))
                return entry.getValue();
        }
        return null;
    }

    @Test
    public void testNativeGpcDntAndReferrerPolicy() throws Exception {
        String target = serve("/target.html", "target");
        String source = serve("/source.html", "source");
        activityRule.getScenario().onActivity(
            activity -> activity.getWebView().setPrivacyRequestPolicy(true, true, true));

        loadAndWait(source);
        activityRule.getScenario().onActivity(
            activity -> activity.getWebView().evaluateJavascript("window.location.href = '" + target + "'", null));
        String finished = finishedUrls.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertEquals("Navigation to target did not finish", target, finished);

        HttpRequest request = server.getLastRequest("/target.html");
        assertNotNull("Local server did not receive target request", request);
        assertEquals("1", header(request, "Sec-GPC"));
        assertEquals("1", header(request, "DNT"));
        assertFalse("Referer must be stripped by native policy",
                    request.getHeaders().keySet().stream().anyMatch(key -> key.equalsIgnoreCase("Referer")));
    }

    @Test
    public void testNativePolicyAppliesToCrossOriginSubresources() throws Exception {
        HttpResponse subresourceResponse = new HttpResponse();
        subresourceResponse.setStatusCode(200);
        subresourceResponse.setStatusMessage("OK");
        subresourceResponse.addHeader("Content-Type", "text/javascript");
        subresourceResponse.setBodyText("window.crossOriginLoaded = true;");
        String subresource =
            server.setResponse("/cross-origin.js", subresourceResponse).replace("localhost", "127.0.0.1");
        String page = serve("/with-subresource.html", "<script>window.crossOriginLoaded=false;</script><script src='" +
                                                          subresource + "'></script>");
        activityRule.getScenario().onActivity(
            activity -> activity.getWebView().setPrivacyRequestPolicy(true, true, true));
        loadAndWait(page);

        HttpRequest request = server.getLastRequest("/cross-origin.js");
        assertNotNull("Cross-origin script did not reach the local server", request);
        assertEquals("1", header(request, "Sec-GPC"));
        assertEquals("1", header(request, "DNT"));
        assertNull("Cross-origin request leaked Referer", header(request, "Referer"));
    }

    @Test
    public void testNativePolicySurvivesServerRedirects() throws Exception {
        HttpResponse redirectResponse = new HttpResponse();
        redirectResponse.setStatusCode(302);
        redirectResponse.setStatusMessage("Found");
        redirectResponse.addHeader("Location", "/redirect-target.html");
        redirectResponse.setBodyText("");
        String redirect = server.setResponse("/redirect.html", redirectResponse);
        String target = serve("/redirect-target.html", "target");
        activityRule.getScenario().onActivity(activity -> {
            activity.getWebView().setPrivacyRequestPolicy(true, true, true);
            activity.getWebView().loadUrl(redirect);
        });
        assertEquals("Redirect target did not finish", target, finishedUrls.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));

        HttpRequest request = server.getLastRequest("/redirect-target.html");
        assertNotNull("Redirect target was not requested", request);
        assertEquals("1", header(request, "Sec-GPC"));
        assertEquals("1", header(request, "DNT"));
        assertNull("Redirect target leaked Referer", header(request, "Referer"));
    }

    @Test
    public void testFetchCrossOriginKeepsPrivacyHeadersAndStripsReferer() throws Exception {
        HttpResponse apiResponse = new HttpResponse();
        apiResponse.setStatusCode(200);
        apiResponse.setStatusMessage("OK");
        apiResponse.addHeader("Content-Type", "application/json");
        apiResponse.addHeader("Access-Control-Allow-Origin", "*");
        apiResponse.setBodyText("{\"ok\":true}");
        String apiUrl = server.setResponse("/api/data.json", apiResponse).replace("localhost", "127.0.0.1");
        String page = serve("/fetch-host.html", "<script>window.fetchDone=false;fetch('" + apiUrl + "')"
                                                    + ".then(() => { window.fetchDone=true; });</script>");
        activityRule.getScenario().onActivity(
            activity -> activity.getWebView().setPrivacyRequestPolicy(true, true, true));
        loadAndWait(page);

        HttpRequest request = server.getLastRequest("/api/data.json");
        for (int i = 0; i < 40 && request == null; i++) {
            Thread.sleep(50);
            request = server.getLastRequest("/api/data.json");
        }
        assertNotNull("Cross-origin fetch request did not reach server", request);
        assertEquals("1", header(request, "Sec-GPC"));
        assertEquals("1", header(request, "DNT"));
        assertNull("Cross-origin fetch leaked Referer", header(request, "Referer"));
    }

    @Test
    public void testNativePrivacyRequestPolicyCanBeDisabled() throws Exception {
        String url = serve("/disabled.html", "disabled");
        activityRule.getScenario().onActivity(
            activity -> activity.getWebView().setPrivacyRequestPolicy(false, false, false));
        loadAndWait(url);

        HttpRequest request = server.getLastRequest("/disabled.html");
        assertNotNull("Local server did not receive request", request);
        assertEquals(null, header(request, "Sec-GPC"));
        assertEquals(null, header(request, "DNT"));
    }
}
