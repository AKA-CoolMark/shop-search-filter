package com.personal.amzfilter

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var statsText: TextView
    private lateinit var hideSponsoredCheck: CheckBox
    private lateinit var includeInput: EditText
    private lateinit var excludeInput: EditText
    private lateinit var strictDimCheck: CheckBox

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val prefs = getSharedPreferences("AmzFilterPrefs", Context.MODE_PRIVATE)

        webView = findViewById(R.id.webView)
        statsText = findViewById(R.id.statsText)
        val togglePanelBtn: Button = findViewById(R.id.togglePanelBtn)
        val filterControls: LinearLayout = findViewById(R.id.filterControls)
        hideSponsoredCheck = findViewById(R.id.hideSponsoredCheck)
        includeInput = findViewById(R.id.includeInput)
        excludeInput = findViewById(R.id.excludeInput)
        strictDimCheck = findViewById(R.id.strictDimCheck)

        hideSponsoredCheck.isChecked = prefs.getBoolean("hideSponsored", true)
        includeInput.setText(prefs.getString("include", ""))
        excludeInput.setText(prefs.getString("exclude", ""))
        strictDimCheck.isChecked = prefs.getBoolean("strictDim", true)

        togglePanelBtn.setOnClickListener {
            filterControls.visibility = if (filterControls.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            userAgentString = "Mozilla/5.0 (Linux; Android 14; SM-S926U) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
        }

        webView.addJavascriptInterface(FilterBridge(), "AndroidFilter")

        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                injectAndRunFilter()
            }
        }

        val saveAndRun = {
            prefs.edit()
                .putBoolean("hideSponsored", hideSponsoredCheck.isChecked)
                .putString("include", includeInput.text.toString())
                .putString("exclude", excludeInput.text.toString())
                .putBoolean("strictDim", strictDimCheck.isChecked)
                .apply()
            injectAndRunFilter()
        }

        hideSponsoredCheck.setOnCheckedChangeListener { _, _ -> saveAndRun() }
        strictDimCheck.setOnCheckedChangeListener { _, _ -> saveAndRun() }

        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { saveAndRun() }
        }
        includeInput.addTextChangedListener(watcher)
        excludeInput.addTextChangedListener(watcher)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) webView.goBack() else finish()
            }
        })

        webView.loadUrl("https://www.amazon.com")
    }

    private fun injectAndRunFilter() {
        val incJson = JSONObject.quote(includeInput.text.toString())
        val excJson = JSONObject.quote(excludeInput.text.toString())
        val hideSp = hideSponsoredCheck.isChecked
        val strictDim = strictDimCheck.isChecked

        val js = """
            (function() {
                window.__amzCfg = {
                    hideSponsored: $hideSp,
                    includeRaw: $incJson,
                    excludeRaw: $excJson,
                    strictDim: $strictDim
                };

                function escapeRegex(s) {
                    return s.replace(/[.*+?^${'$'}{}()|[\]\\]/g, '\\$&');
                }

                function matchesTerm(text, term, strictDim) {
                    if (!strictDim) return text.includes(term);
                    const hasNumber = /^\d+(\.\d+)?/.test(term);
                    if (hasNumber) {
                        const pattern = new RegExp('(?:^|[^0-9.])' + escapeRegex(term) + '(?![0-9])', 'i');
                        return pattern.test(text);
                    }
                    return text.includes(term);
                }

                window.__runAmzFilter = function() {
                    const cfg = window.__amzCfg;
                    if (!cfg) return;

                    const incTerms = cfg.includeRaw.toLowerCase().split(',').map(t => t.trim()).filter(Boolean);
                    const excTerms = cfg.excludeRaw.toLowerCase().split(',').map(t => t.trim()).filter(Boolean);

                    const cards = document.querySelectorAll('[data-component-type="s-search-result"], .s-result-item[data-asin]');
                    let shown = 0;
                    let hidden = 0;

                    cards.forEach(card => {
                        const asin = card.getAttribute('data-asin');
                        if (!asin) return;

                        const text = (card.innerText || '').toLowerCase();
                        const lines = text.split('\n').map(l => l.trim());
                        const isSponsored = card.classList.contains('AdHolder') ||
                            lines.includes('sponsored') ||
                            Boolean(card.querySelector('.puis-sponsored-label-text, [data-component-type="sp-sponsored-result"]'));

                        let hide = false;
                        if (cfg.hideSponsored && isSponsored) hide = true;
                        if (!hide && excTerms.length > 0 && excTerms.some(t => matchesTerm(text, t, cfg.strictDim))) hide = true;
                        if (!hide && incTerms.length > 0 && !incTerms.some(t => matchesTerm(text, t, cfg.strictDim))) hide = true;

                        if (hide) {
                            card.style.display = 'none';
                            hidden++;
                        } else {
                            card.style.display = '';
                            shown++;
                        }
                    });

                    if (window.AndroidFilter) {
                        window.AndroidFilter.updateStats(shown, hidden);
                    }
                };

                if (!window.__amzObserverAttached && document.body) {
                    window.__amzObserverAttached = true;
                    const obs = new MutationObserver(() => window.__runAmzFilter());
                    obs.observe(document.body, { childList: true, subtree: true });
                }

                window.__runAmzFilter();
            })();
        """.trimIndent()

        webView.evaluateJavascript(js, null)
    }

    inner class FilterBridge {
        @JavascriptInterface
        fun updateStats(shown: Int, hidden: Int) {
            runOnUiThread {
                statsText.text = "Showing $shown | Hidden $hidden"
            }
        }
    }
}
