package com.personal.amzfilter

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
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
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var statsText: TextView
    private lateinit var aiIntentInput: EditText
    private lateinit var apiKeyInput: EditText
    private lateinit var hideSponsoredCheck: CheckBox
    private lateinit var includeInput: EditText
    private lateinit var excludeInput: EditText
    private lateinit var strictDimCheck: CheckBox

    private var lastAiSignature = ""
    private var aiApprovedAsins: Set<String>? = null

    private val speechLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val spoken = matches?.firstOrNull()?.trim().orEmpty()
            if (spoken.isNotEmpty()) {
                aiIntentInput.setText(spoken)
                triggerAiFilter(force = true)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val prefs = getSharedPreferences("AmzFilterPrefs", Context.MODE_PRIVATE)

        webView = findViewById(R.id.webView)
        statsText = findViewById(R.id.statsText)
        val jumpMatchBtn: Button = findViewById(R.id.jumpMatchBtn)
        val togglePanelBtn: Button = findViewById(R.id.togglePanelBtn)
        val filterControls: LinearLayout = findViewById(R.id.filterControls)
        aiIntentInput = findViewById(R.id.aiIntentInput)
        val voiceIntentBtn: ImageButton = findViewById(R.id.voiceIntentBtn)
        val runAiBtn: Button = findViewById(R.id.runAiBtn)
        apiKeyInput = findViewById(R.id.apiKeyInput)
        hideSponsoredCheck = findViewById(R.id.hideSponsoredCheck)
        includeInput = findViewById(R.id.includeInput)
        excludeInput = findViewById(R.id.excludeInput)
        strictDimCheck = findViewById(R.id.strictDimCheck)

        hideSponsoredCheck.isChecked = prefs.getBoolean("hideSponsored", true)
        includeInput.setText(prefs.getString("include", ""))
        excludeInput.setText(prefs.getString("exclude", ""))
        strictDimCheck.isChecked = prefs.getBoolean("strictDim", true)
        aiIntentInput.setText(prefs.getString("aiIntent", ""))
        apiKeyInput.setText(prefs.getString("geminiApiKey", ""))

        togglePanelBtn.setOnClickListener {
            filterControls.visibility = if (filterControls.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }

        voiceIntentBtn.setOnClickListener {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Describe the spirit of your search...")
            }
            try {
                speechLauncher.launch(intent)
            } catch (e: Exception) {
                Toast.makeText(this, "Voice input unavailable on this device", Toast.LENGTH_SHORT).show()
            }
        }

        runAiBtn.setOnClickListener {
            triggerAiFilter(force = true)
        }

        jumpMatchBtn.setOnClickListener {
            val incText = includeInput.text.toString().trim()
            if (incText.isEmpty()) {
                Toast.makeText(this, "Enter a 'Must include' keyword in Filters first", Toast.LENGTH_SHORT).show()
            } else {
                injectAndRunFilter()
                webView.evaluateJavascript("if (window.__jumpToNextMatch) { window.__jumpToNextMatch(); }", null)
            }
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
                aiApprovedAsins = null
                lastAiSignature = ""
                injectAndRunFilter()
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                aiApprovedAsins = null
                lastAiSignature = ""
                injectAndRunFilter()
            }
        }

        val saveAndRun = {
            prefs.edit()
                .putBoolean("hideSponsored", hideSponsoredCheck.isChecked)
                .putString("include", includeInput.text.toString())
                .putString("exclude", excludeInput.text.toString())
                .putBoolean("strictDim", strictDimCheck.isChecked)
                .putString("aiIntent", aiIntentInput.text.toString())
                .putString("geminiApiKey", apiKeyInput.text.toString().trim())
                .apply()
            if (aiIntentInput.text.toString().trim().isEmpty()) {
                aiApprovedAsins = null
            }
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
        aiIntentInput.addTextChangedListener(watcher)
        apiKeyInput.addTextChangedListener(watcher)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) webView.goBack() else finish()
            }
        })

        webView.loadUrl("https://www.amazon.com")
    }

    private fun triggerAiFilter(force: Boolean = false) {
        val intentPrompt = aiIntentInput.text.toString().trim()
        val apiKey = apiKeyInput.text.toString().trim()

        if (intentPrompt.isEmpty()) {
            aiApprovedAsins = null
            injectAndRunFilter()
            return
        }
        if (apiKey.isEmpty()) {
            if (force) {
                Toast.makeText(this, "Paste your Gemini API Key in Filters first", Toast.LENGTH_LONG).show()
            }
            return
        }

        webView.evaluateJavascript("""
            (function() {
                const items = [];
                document.querySelectorAll('[data-component-type="s-search-result"], .s-result-item[data-asin]').forEach(card => {
                    const asin = card.getAttribute('data-asin');
                    if (!asin) return;
                    const titleEl = card.querySelector('h2, .a-size-base-plus, .a-size-medium');
                    const title = (titleEl ? titleEl.innerText : card.innerText || '').replace(/\s+/g, ' ').trim().slice(0, 260);
                    if (title) items.push({ asin: asin, title: title });
                });
                return JSON.stringify(items);
            })();
        """.trimIndent()) { rawJson ->
            if (rawJson == null || rawJson == "null") return@evaluateJavascript
            val unescaped = try {
                JSONObject("{\"v\":\$rawJson}").getString("v")
            } catch (e: Exception) {
                return@evaluateJavascript
            }

            val itemsArr = try { JSONArray(unescaped) } catch (e: Exception) { return@evaluateJavascript }
            if (itemsArr.length() == 0) return@evaluateJavascript

            val signature = "\$intentPrompt|${itemsArr.length()}\vert{}${itemsArr.optJSONObject(0)?.optString("asin")}"
            if (!force && signature == lastAiSignature) return@evaluateJavascript
            lastAiSignature = signature

            statsText.text = "AI reviewing \${itemsArr.length()} items..."

            thread {
                try {
                    val approved = callGeminiIntentFilter(apiKey, intentPrompt, itemsArr)
                    runOnUiThread {
                        aiApprovedAsins = approved
                        injectAndRunFilter()
                        Toast.makeText(this, "AI kept ${approved.size} of${itemsArr.length()} items", Toast.LENGTH_SHORT).show()
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        Toast.makeText(this, "AI Error: \${e.message?.take(60)}", Toast.LENGTH_LONG).show()
                        injectAndRunFilter()
                    }
                }
            }
        }
    }

    private fun callGeminiIntentFilter(apiKey: String, userIntent: String, itemsArr: JSONArray): Set<String> {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=\$apiKey")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            doOutput = true
            connectTimeout = 15000
            readTimeout = 20000
        }

        val prompt = """
            You are a strict shopping search filter.
            User's true search intent: "\$userIntent"
            
            Review the following Amazon search result items (each has an "asin" and "title").
            Return ONLY the ASINs of items that genuinely match the spirit of what the user wants to buy.
            Exclude accessories, storage boxes, stands, replacements, or items that merely mention fitting the target item.
            
            Items:
            \$itemsArr
            
            Respond ONLY with a valid JSON array of matching ASIN strings, e.g. ["B001", "B002"]. No markdown, no explanation.
        """.trimIndent()

        val body = JSONObject().apply {
            put("contents", JSONArray().put(
                JSONObject().put("parts", JSONArray().put(
                    JSONObject().put("text", prompt)
                ))
            ))
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.0)
                put("responseMimeType", "application/json")
            })
        }

        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val respText = stream.bufferedReader().use { it.readText() }
        if (code !in 200..299) {
            throw RuntimeException("HTTP \$code")
        }

        val root = JSONObject(respText)
        val text = root.getJSONArray("candidates")
            .getJSONObject(0)
            .getJSONObject("content")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
            .trim()

        val cleaned = text.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val arr = JSONArray(cleaned)
        val result = mutableSetOf<String>()
        for (i in 0 until arr.length()) {
            result.add(arr.getString(i))
        }
        return result
    }

    private fun injectAndRunFilter() {
        val incJson = JSONObject.quote(includeInput.text.toString())
        val excJson = JSONObject.quote(excludeInput.text.toString())
        val hideSp = hideSponsoredCheck.isChecked
        val strictDim = strictDimCheck.isChecked
        val approvedJson = if (aiApprovedAsins != null) JSONArray(aiApprovedAsins!!.toList()).toString() else "null"

        val js = """
            (function() {
                window.__amzCfg = {
                    hideSponsored: $hideSp,
                    includeRaw: $incJson,
                    excludeRaw: $excJson,
                    strictDim: $strictDim,
                    aiApproved: $approvedJson
                };

                function escapeRegex(s) {
                    return s.replace(/[.*+?^${'$'}{}()|[\]\\]/g, '\\$&');
                }

                function buildTermRegex(term, strictDim) {
                    const escaped = escapeRegex(term);
                    if (strictDim && /^\d+(\.\d+)?/.test(term)) {
                        return new RegExp('(?:^|[^0-9.])(' + escaped + ')(?![0-9])', 'i');
                    }
                    return new RegExp('(' + escaped + ')', 'i');
                }

                function matchesTerm(text, term, strictDim) {
                    return buildTermRegex(term, strictDim).test(text);
                }

                function detectSponsored(card, text, lines) {
                    if (card.classList.contains('AdHolder')) return true;
                    if (card.getAttribute('data-component-type') === 'sp-sponsored-result') return true;
                    if (card.querySelector('.puis-sponsored-label-text, [data-component-type="sp-sponsored-result"], [aria-label*="Sponsored"], [data-cel-widget*="sp_"], [data-ad-feedback]')) return true;
                    if (lines.some(l => l === 'sponsored' || l === 'sponsored ad' || l.startsWith('sponsored '))) return true;
                    const collapsed = text.replace(/\s+/g, '');
                    if (collapsed.includes('sponsored') && lines.some(l => l.replace(/\s+/g, '') === 'sponsored')) return true;
                    return false;
                }

                window.__clearHighlights = function() {
                    document.querySelectorAll('mark.amz-bs-highlight').forEach(mark => {
                        const parent = mark.parentNode;
                        if (parent) {
                            parent.replaceChild(document.createTextNode(mark.textContent || ''), mark);
                            parent.normalize();
                        }
                    });
                };

                window.__highlightMatches = function(incTerms, strictDim) {
                    window.__clearHighlights();
                    if (!incTerms.length || !document.body) return;

                    const regexes = incTerms.map(t => {
                        const escaped = escapeRegex(t);
                        if (strictDim && /^\d+(\.\d+)?/.test(t)) {
                            return new RegExp('(^|[^0-9.])(' + escaped + ')(?![0-9])', 'gi');
                        }
                        return new RegExp('()(' + escaped + ')', 'gi');
                    });

                    const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT, {
                        acceptNode: function(node) {
                            if (!node.nodeValue || !node.nodeValue.trim()) return NodeFilter.FILTER_REJECT;
                            const el = node.parentElement;
                            if (!el) return NodeFilter.FILTER_REJECT;
                            const tag = el.tagName;
                            if (tag === 'SCRIPT' || tag === 'STYLE' || tag === 'NOSCRIPT' || tag === 'MARK') return NodeFilter.FILTER_REJECT;
                            if (el.offsetParent === null) return NodeFilter.FILTER_REJECT;
                            return NodeFilter.FILTER_ACCEPT;
                        }
                    });

                    const textNodes = [];
                    let n;
                    while ((n = walker.nextNode())) textNodes.push(n);

                    textNodes.forEach(node => {
                        const val = node.nodeValue;
                        for (const rx of regexes) {
                            rx.lastIndex = 0;
                            if (rx.test(val)) {
                                rx.lastIndex = 0;
                                const frag = document.createDocumentFragment();
                                let lastIdx = 0;
                                let m;
                                while ((m = rx.exec(val)) !== null) {
                                    const prefix = m[1] || '';
                                    const matched = m[2] || '';
                                    const matchStart = m.index + prefix.length;
                                    if (matchStart > lastIdx) {
                                        frag.appendChild(document.createTextNode(val.slice(lastIdx, matchStart)));
                                    }
                                    const mark = document.createElement('mark');
                                    mark.className = 'amz-bs-highlight';
                                    mark.style.cssText = 'background:#FEBD69;color:#131921;font-weight:bold;padding:1px 3px;border-radius:3px;';
                                    mark.textContent = matched;
                                    frag.appendChild(mark);
                                    lastIdx = matchStart + matched.length;
                                }
                                if (lastIdx < val.length) {
                                    frag.appendChild(document.createTextNode(val.slice(lastIdx)));
                                }
                                if (node.parentNode) {
                                    node.parentNode.replaceChild(frag, node);
                                }
                                break;
                            }
                        }
                    });
                };

                window.__matchIndex = -1;
                window.__jumpToNextMatch = function() {
                    const marks = Array.from(document.querySelectorAll('mark.amz-bs-highlight')).filter(m => m.offsetParent !== null);
                    if (!marks.length) {
                        if (window.AndroidFilter) window.AndroidFilter.notify("No visible keyword matches on this page");
                        return;
                    }
                    marks.forEach(m => {
                        m.style.outline = 'none';
                        m.style.background = '#FEBD69';
                    });
                    window.__matchIndex = (window.__matchIndex + 1) % marks.length;
                    const target = marks[window.__matchIndex];
                    target.style.background = '#FF6200';
                    target.style.color = '#FFFFFF';
                    target.style.outline = '3px solid #FEBD69';
                    target.scrollIntoView({ behavior: 'smooth', block: 'center' });
                    if (window.AndroidFilter) {
                        window.AndroidFilter.notify('Match ' + (window.__matchIndex + 1) + ' of ' + marks.length);
                    }
                };

                window.__runAmzFilter = function() {
                    const cfg = window.__amzCfg;
                    if (!cfg) return;

                    const incTerms = cfg.includeRaw.toLowerCase().split(',').map(t => t.trim()).filter(Boolean);
                    const excTerms = cfg.excludeRaw.toLowerCase().split(',').map(t => t.trim()).filter(Boolean);

                    if (cfg.hideSponsored) {
                        document.querySelectorAll('[data-cel-widget*="loom-desktop-top-slot"], [data-cel-widget*="sp_"], .s-widget-container-height-auto [aria-label*="Sponsored"]').forEach(ad => {
                            const container = ad.closest('.s-widget-container') || ad;
                            container.style.display = 'none';
                        });
                    }

                    const cards = document.querySelectorAll('[data-component-type="s-search-result"], .s-result-item[data-asin]');
                    let shown = 0;
                    let hidden = 0;

                    cards.forEach(card => {
                        const asin = card.getAttribute('data-asin');
                        if (!asin) return;

                        const text = (card.innerText || '').toLowerCase();
                        const lines = text.split('\n').map(l => l.trim());
                        const isSponsored = detectSponsored(card, text, lines);

                        let hide = false;
                        if (cfg.hideSponsored && isSponsored) hide = true;
                        if (!hide && excTerms.length > 0 && excTerms.some(t => matchesTerm(text, t, cfg.strictDim))) hide = true;
                        if (!hide && incTerms.length > 0 && !incTerms.some(t => matchesTerm(text, t, cfg.strictDim))) hide = true;
                        if (!hide && Array.isArray(cfg.aiApproved) && !cfg.aiApproved.includes(asin)) hide = true;

                        if (hide) {
                            card.style.display = 'none';
                            hidden++;
                        } else {
                            card.style.display = '';
                            shown++;
                        }
                    });

                    window.__highlightMatches(incTerms, cfg.strictDim);

                    if (window.AndroidFilter) {
                        window.AndroidFilter.updateStats(shown, hidden);
                    }
                };

                if (!window.__amzObserverAttached && document.body) {
                    window.__amzObserverAttached = true;
                    let timer = null;
                    const obs = new MutationObserver(() => {
                        clearTimeout(timer);
                        timer = setTimeout(() => window.__runAmzFilter(), 250);
                    });
                    obs.observe(document.body, { childList: true, subtree: true });
                }

                window.__runAmzFilter();
            })();
        """.trimIndent()

        webView.evaluateJavascript(js, null)
        if (aiIntentInput.text.toString().trim().isNotEmpty() && aiApprovedAsins == null) {
            triggerAiFilter(force = false)
        }
    }

    inner class FilterBridge {
        @JavascriptInterface
        fun updateStats(shown: Int, hidden: Int) {
            runOnUiThread {
                statsText.text = "Showing $shown | Hidden $hidden"
            }
        }

        @JavascriptInterface
        fun notify(msg: String) {
            runOnUiThread {
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }
}
