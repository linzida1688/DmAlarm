package com.dmalarm.app

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import java.util.concurrent.Executors

class SharePageExtractor(private val hostContainer: ViewGroup) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val fastExecutor = Executors.newSingleThreadExecutor()
    private var activeWebView: WebView? = null
    private var timeoutRunnable: Runnable? = null
    private var settled = false
    @Volatile
    private var requestSeq = 0

    fun extractParsed(
        shareUrl: String,
        onParsed: (ParsedActivity) -> Unit,
        onError: (String) -> Unit
    ) {
        cancel()
        val seq = ++requestSeq
        val token = WebSyncParser.extractShareToken(shareUrl)
        if (token.isNotEmpty()) {
            fastExecutor.execute {
                val apiParsed = try {
                    WebPortalHttp().fetchApph5ShareContent(shareUrl)
                } catch (_: Exception) {
                    null
                }
                mainHandler.post {
                    if (seq != requestSeq) return@post
                    if (apiParsed != null && (apiParsed.dateStr.isNotEmpty() || apiParsed.activityStartMs > 0L)) {
                        onParsed(apiParsed)
                    } else {
                        extract(
                            shareUrl = shareUrl,
                            onSuccess = { text -> onParsed(ShareTextParser.parseRenderedShareText(text, shareUrl)) },
                            onError = onError
                        )
                    }
                }
            }
        } else {
            extract(
                shareUrl = shareUrl,
                onSuccess = { text -> onParsed(ShareTextParser.parseRenderedShareText(text, shareUrl)) },
                onError = onError
            )
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun extract(
        shareUrl: String,
        onSuccess: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        cancel()
        settled = false

        val webView = WebView(hostContainer.context).apply {
            layoutParams = FrameLayout.LayoutParams(390, 800)
            alpha = 0f
            isFocusable = false
            isClickable = false
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            settings.userAgentString =
                "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
        }

        fun cleanup() {
            timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
            timeoutRunnable = null
            activeWebView?.let { wv ->
                try {
                    wv.stopLoading()
                    hostContainer.removeView(wv)
                    wv.destroy()
                } catch (_: Exception) {
                }
            }
            activeWebView = null
        }

        fun finishOk(text: String) {
            mainHandler.post {
                if (settled) return@post
                settled = true
                cleanup()
                if (text.contains("报名时间") || text.contains("活动时间")) {
                    onSuccess(text)
                } else {
                    onError("页面未能完整加载出报名时间，请确认链接有效或改用手动录入")
                }
            }
        }

        fun finishErr(msg: String) {
            mainHandler.post {
                if (settled) return@post
                settled = true
                cleanup()
                onError(msg)
            }
        }

        val bridge = object {
            @JavascriptInterface
            fun onExtracted(text: String?) {
                finishOk(text.orEmpty())
            }
        }

        webView.addJavascriptInterface(bridge, "DmkjBridge")
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val pollJs = """
                    (function() {
                        if (window.__dmkjInjected) return;
                        window.__dmkjInjected = true;
                        var tries = 0;
                        var timer = setInterval(function() {
                            tries++;
                            var txt = document.body ? (document.body.innerText || '') : '';
                            if ((txt.indexOf('报名时间') !== -1 && txt.indexOf('活动时间') !== -1) || tries >= 26) {
                                clearInterval(timer);
                                if (window.DmkjBridge && window.DmkjBridge.onExtracted) {
                                    window.DmkjBridge.onExtracted(txt.slice(0, 3000));
                                }
                            }
                        }, 350);
                    })();
                """.trimIndent()
                view?.evaluateJavascript(pollJs, null)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    val desc = error?.description?.toString().orEmpty()
                    finishErr(if (desc.isNotEmpty()) "网页加载失败（$desc），请检查网络或使用手动录入" else "网页加载失败，请检查网络连接")
                }
            }
        }

        activeWebView = webView
        hostContainer.addView(webView)

        val timeout = Runnable {
            finishErr("解析超时，请检查网络连接或使用手动录入")
        }
        timeoutRunnable = timeout
        mainHandler.postDelayed(timeout, 12_000L)

        webView.loadUrl(shareUrl)
    }

    fun cancel() {
        requestSeq++
        settled = true
        timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        timeoutRunnable = null
        activeWebView?.let { wv ->
            try {
                wv.stopLoading()
                hostContainer.removeView(wv)
                wv.destroy()
            } catch (_: Exception) {
            }
        }
        activeWebView = null
    }
}
