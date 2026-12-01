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
import org.wpewebkit.wpe.httpserver.HttpResponse;
import org.wpewebkit.wpe.httpserver.HttpServer;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** Verifies TLS handshake rejection and error reporting on untrusted HTTPS certificates. */
@RunWith(AndroidJUnit4.class)
public class WebViewTlsErrorTest {
    private static final long TIMEOUT_SECONDS = 30;

    @Rule
    public ActivityScenarioRule<WebViewTestActivity> activityRule =
        new ActivityScenarioRule<>(WebViewTestActivity.class);

    private HttpServer secureServer;
    private final BlockingQueue<Integer> errorCodes = new LinkedBlockingQueue<>();

    @Before
    public void setUp() throws Exception {
        secureServer = HttpServer.startSecure();
    }

    @After
    public void tearDown() {
        activityRule.getScenario().onActivity(activity -> activity.getWebView().destroy());
        if (secureServer != null)
            secureServer.shutdown();
    }

    @Test
    public void untrustedHttpsCertificateFailsWithTlsHandshakeError() throws Exception {
        HttpResponse response = new HttpResponse();
        response.setStatusCode(200);
        response.setStatusMessage("OK");
        response.addHeader("Content-Type", "text/html; charset=utf-8");
        response.setBodyText("sensitive");
        String httpsUrl = secureServer.setResponse("/tls-check.html", response);

        AtomicInteger tlsStatus = new AtomicInteger(0);
        activityRule.getScenario().onActivity(activity -> {
            WebView view = activity.getWebView();
            view.setWebViewClient(new WebViewClient() {
                @Override
                public void onReceivedError(@NonNull WebView webView, @NonNull WPEResourceRequest request,
                                            @NonNull WPEResourceError error) {
                    if (request.isForMainFrame()) {
                        tlsStatus.set(webView.getTLSStatus());
                        errorCodes.add(error.getErrorCode());
                    }
                }
            });
            view.loadUrl(httpsUrl);
        });

        Integer code = errorCodes.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertNotNull("Expected TLS error callback", code);
        assertEquals("Untrusted cert must fail TLS handshake", WPEResourceError.ERROR_FAILED_SSL_HANDSHAKE,
                     code.intValue());
        assertTrue("Expected native TLS failure status bit", (tlsStatus.get() & 0x10000) != 0);
    }
}
