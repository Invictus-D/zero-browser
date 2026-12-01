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

import java.io.File;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static androidx.test.platform.app.InstrumentationRegistry.getInstrumentation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Proves content blocking by checking requests received by a local HTTP server. */
@RunWith(AndroidJUnit4.class)
public class WebViewContentFilterNetworkTest {
    private static final long TIMEOUT_SECONDS = 30;

    @Rule
    public ActivityScenarioRule<WebViewTestActivity> activityRule =
        new ActivityScenarioRule<>(WebViewTestActivity.class);

    private HttpServer server;
    private File filterDirectory;
    private final BlockingQueue<String> finishedUrls = new LinkedBlockingQueue<>();
    private final BlockingQueue<Boolean> filterResults = new LinkedBlockingQueue<>();
    private final BlockingQueue<String> scriptResults = new LinkedBlockingQueue<>();

    @Before
    public void setUp() throws Exception {
        server = HttpServer.start();
        filterDirectory =
            new File(getInstrumentation().getTargetContext().getCacheDir(), "content-filter-" + System.nanoTime());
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
        if (filterDirectory != null)
            deleteRecursively(filterDirectory);
    }

    private static void deleteRecursively(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children)
                    deleteRecursively(child);
            }
        }
        file.delete();
    }

    private String serve(String path, String contentType, String body) {
        HttpResponse response = new HttpResponse();
        response.setStatusCode(200);
        response.setStatusMessage("OK");
        response.addHeader("Content-Type", contentType);
        response.setBodyText(body);
        return server.setResponse(path, response);
    }

    @Test
    public void testBlockedTrackerNeverReachesHttpServer() throws Exception {
        serve("/tracker.js", "text/javascript", "window.trackerLoaded = true;");
        serve("/allowed.js", "text/javascript", "window.allowedLoaded = true;");
        String page = serve("/page.html", "text/html; charset=utf-8",
                            "<!doctype html><script>window.trackerLoaded=false;window.allowedLoaded=false;</script>"
                                + "<script src='/tracker.js'></script><script src='/allowed.js'></script>");

        String rules = "[{\"trigger\":{\"url-filter\":\"tracker\\\\.js\"},"
                       + "\"action\":{\"type\":\"block\"}}]";
        activityRule.getScenario().onActivity(activity
                                              -> activity.getWebView().installContentFilter(
                                                  filterDirectory.getAbsolutePath(), rules, filterResults::add));

        assertEquals("Content filter did not install", Boolean.TRUE,
                     filterResults.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));

        activityRule.getScenario().onActivity(activity -> activity.getWebView().loadUrl(page));
        assertEquals("Page did not finish", page, finishedUrls.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));

        HttpRequest blockedRequest = server.getLastRequest("/tracker.js");
        HttpRequest allowedRequest = server.getLastRequest("/allowed.js");
        assertNull("Tracker request reached the HTTP server", blockedRequest);
        assertNotNull("Allowed first-party script was blocked", allowedRequest);

        activityRule.getScenario().onActivity(
            activity
            -> activity.getWebView().evaluateJavascript("JSON.stringify([window.trackerLoaded,window.allowedLoaded])",
                                                        scriptResults::add));
        assertEquals("[false,true]", scriptResults.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        assertTrue("Filter store directory was not created", filterDirectory.isDirectory());
    }

    @Test
    public void testFirstPartyCompatibilityWhenTrackersBlocked() throws Exception {
        serve("/style.css", "text/css", "body { color: rgb(1, 2, 3); }");
        serve("/app.js", "text/javascript", "window.firstPartyReady = true;");
        serve("/ads/beacon.js", "text/javascript", "window.adBeaconLoaded = true;");
        String page = serve("/app.html", "text/html; charset=utf-8",
                            "<!doctype html><link rel='stylesheet' href='/style.css'>"
                                + "<script>window.firstPartyReady=false;window.adBeaconLoaded=false;</script>"
                                + "<script src='/ads/beacon.js'></script><script src='/app.js'></script>");

        String rules = "[{\"trigger\":{\"url-filter\":\"/ads/beacon\\\\.js\"},"
                       + "\"action\":{\"type\":\"block\"}}]";
        activityRule.getScenario().onActivity(activity
                                              -> activity.getWebView().installContentFilter(
                                                  filterDirectory.getAbsolutePath(), rules, filterResults::add));

        assertEquals(Boolean.TRUE, filterResults.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        activityRule.getScenario().onActivity(activity -> activity.getWebView().loadUrl(page));
        assertEquals(page, finishedUrls.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));

        assertNull("Ad beacon reached server", server.getLastRequest("/ads/beacon.js"));
        assertNotNull("First-party CSS was blocked", server.getLastRequest("/style.css"));
        assertNotNull("First-party script was blocked", server.getLastRequest("/app.js"));

        activityRule.getScenario().onActivity(
            activity
            -> activity.getWebView().evaluateJavascript(
                "JSON.stringify([window.firstPartyReady,window.adBeaconLoaded])", scriptResults::add));
        assertEquals("[true,false]", scriptResults.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    }
}
