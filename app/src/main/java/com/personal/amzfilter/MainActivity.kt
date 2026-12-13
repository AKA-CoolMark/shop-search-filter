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
            val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()?.trim().orEmpty()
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
                Toast.makeText(this, "Voice input unavailable", Toast.LENGTH_SHORT).show()
            }
        }

        runAiBtn.setOnClickListener {
            triggerAiFilter(force = true)
        }

        jumpMatchBtn.setOnClickListener {
            if (includeInput.text.toString().trim().isEmpty()) {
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

        val grabJs = "(function(){const items=[];document.querySelectorAll('[data-component-type=\"s-search-result\"], .s-result-item[data-asin]').forEach(c=>{const a=c.getAttribute('data-asin');if(!a)return;const h=c.querySelector('h2');const t=(h?h.innerText:c.innerText||'').replace(/\\s+/g,' ').trim().slice(0,260);if(t)items.push({asin:a,title:t});});return JSON.stringify(items);})();"
        webView.evaluateJavascript(grabJs) { rawJson ->
            if (rawJson == null || rawJson == "null") return@evaluateJavascript
            val unescaped = try { JSONObject("{\"v\":\$rawJson}").getString("v") } catch (e: Exception) { return@evaluateJavascript }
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
                        Toast.makeText(this, "AI kept ${approved.size} of${itemsArr.length()}", Toast.LENGTH_SHORT).show()
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        Toast.makeText(this, "AI Error: \${e.message?.take(50)}", Toast.LENGTH_LONG).show()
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
        val prompt = "Strict shopping filter. User intent: \"\$userIntent\". Return ONLY a JSON array of ASIN strings from these items that genuinely match what the user wants to buy (exclude boxes, stands, covers, or accessories that merely fit it): \$itemsArr"
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            .put("generationConfig", JSONObject().put("temperature", 0.0).put("responseMimeType", "application/json"))

        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val respText = (if (code in 200..299) conn.inputStream else conn.errorStream).bufferedReader().use { it.readText() }
        if (code !in 200..299) throw RuntimeException("HTTP \$code")

        val text = JSONObject(respText)
            .getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts").getJSONObject(0)
            .getString("text").trim()
            .removePrefix("```json").removePrefix("```").removeSuffix("```").trim()

        val arr = JSONArray(text)
        val res = mutableSetOf<String>()
        for (i in 0 until arr.length()) res.add(arr.getString(i))
        return res
    }

    private fun injectAndRunFilter() {
        val incJson = JSONObject.quote(includeInput.text.toString())
        val excJson = JSONObject.quote(excludeInput.text.toString())
        val hideSp = hideSponsoredCheck.isChecked
        val strictDim = strictDimCheck.isChecked
        val approvedJson = if (aiApprovedAsins != null) JSONArray(aiApprovedAsins!!.toList()).toString() else "null"

        val js = """
            (function(){
                window.__amzCfg={hideSponsored:$hideSp,includeRaw:$incJson,excludeRaw:$excJson,strictDim:$strictDim,aiApproved:$approvedJson};
                function esc(s){return s.replace(/[.*+?^\x24{}()|[\]\\]/g,'\\x24&');}
                function matchT(txt,t,sd){
                    const e=esc(t);
                    const rx=(sd&&/^\d+(\.\d+)?/.test(t))?new RegExp('(?:^|[^0-9.])('+e+')(?![0-9])','i'):new RegExp('('+e+')','i');
                    return rx.test(txt);
                }
                function isSp(c,txt,lines){
                    if(c.classList.contains('AdHolder')||c.getAttribute('data-component-type')==='sp-sponsored-result')return true;
                    if(c.querySelector('.puis-sponsored-label-text,[data-component-type="sp-sponsored-result"],[aria-label*="Sponsored"],[data-cel-widget*="sp_"]'))return true;
                    if(lines.some(l=>l==='sponsored'||l==='sponsored ad'||l.startsWith('sponsored ')))return true;
                    return lines.some(l=>l.replace(/\s+/g,'')==='sponsored');
                }
                window.__clearHighlights=function(){
                    document.querySelectorAll('mark.amz-bs-highlight').forEach(m=>{
                        if(m.parentNode){m.parentNode.replaceChild(document.createTextNode(m.textContent||''),m);m.parentNode.normalize();}
                    });
                };
                window.__highlightMatches=function(terms,sd){
                    window.__clearHighlights();
                    if(!terms.length||!document.body)return;
                    const rxs=terms.map(t=>{
                        const e=esc(t);
                        return(sd&&/^\d+(\.\d+)?/.test(t))?new RegExp('(^|[^0-9.])('+e+')(?![0-9])','gi'):new RegExp('()('+e+')','gi');
                    });
                    const w=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT,{acceptNode:n=>{
                        if(!n.nodeValue||!n.nodeValue.trim())return 2;
                        const el=n.parentElement;
                        if(!el||['SCRIPT','STYLE','NOSCRIPT','MARK'].includes(el.tagName)||el.offsetParent===null)return 2;
                        return 1;
                    }});
                    const nodes=[];let n;while((n=w.nextNode()))nodes.push(n);
                    nodes.forEach(node=>{
                        const val=node.nodeValue;
                        for(const rx of rxs){
                            rx.lastIndex=0;
                            if(rx.test(val)){
                                rx.lastIndex=0;
                                const f=document.createDocumentFragment();let last=0,m;
                                while((m=rx.exec(val))!==null){
                                    const st=m.index+(m[1]||'').length;
                                    if(st>last)f.appendChild(document.createTextNode(val.slice(last,st)));
                                    const mk=document.createElement('mark');
                                    mk.className='amz-bs-highlight';
                                    mk.style.cssText='background:#FEBD69;color:#131921;font-weight:bold;padding:1px 3px;border-radius:3px;';
                                    mk.textContent=m[2];f.appendChild(mk);last=st+m[2].length;
                                }
                                if(last<val.length)f.appendChild(document.createTextNode(val.slice(last)));
                                if(node.parentNode)node.parentNode.replaceChild(f,node);
                                break;
                            }
                        }
                    });
                };
                window.__matchIndex=-1;
                window.__jumpToNextMatch=function(){
                    const marks=Array.from(document.querySelectorAll('mark.amz-bs-highlight')).filter(m=>m.offsetParent!==null);
                    if(!marks.length){if(window.AndroidFilter)window.AndroidFilter.notify('No visible matches');return;}
                    marks.forEach(m=>{m.style.outline='none';m.style.background='#FEBD69';});
                    window.__matchIndex=(window.__matchIndex+1)%marks.length;
                    const t=marks[window.__matchIndex];
                    t.style.background='#FF6200';t.style.color='#FFF';t.style.outline='3px solid #FEBD69';
                    t.scrollIntoView({behavior:'smooth',block:'center'});
                    if(window.AndroidFilter)window.AndroidFilter.notify('Match '+(window.__matchIndex+1)+' of '+marks.length);
                };
                window.__runAmzFilter=function(){
                    const cfg=window.__amzCfg;if(!cfg)return;
                    const inc=cfg.includeRaw.toLowerCase().split(',').map(t=>t.trim()).filter(Boolean);
                    const exc=cfg.excludeRaw.toLowerCase().split(',').map(t=>t.trim()).filter(Boolean);
                    if(cfg.hideSponsored){
                        document.querySelectorAll('[data-cel-widget*="sp_"],.s-widget-container-height-auto [aria-label*="Sponsored"]').forEach(a=>{(a.closest('.s-widget-container')||a).style.display='none';});
                    }
                    let shown=0,hidden=0;
                    document.querySelectorAll('[data-component-type="s-search-result"],.s-result-item[data-asin]').forEach(c=>{
                        const asin=c.getAttribute('data-asin');if(!asin)return;
                        const txt=(c.innerText||'').toLowerCase();
                        const lines=txt.split('\n').map(l=>l.trim());
                        let hide=false;
                        if(cfg.hideSponsored&&isSp(c,txt,lines))hide=true;
                        if(!hide&&exc.length>0&&exc.some(t=>matchT(txt,t,cfg.strictDim)))hide=true;
                        if(!hide&&inc.length>0&&!inc.some(t=>matchT(txt,t,cfg.strictDim)))hide=true;
                        if(!hide&&Array.isArray(cfg.aiApproved)&&!cfg.aiApproved.includes(asin))hide=true;
                        if(hide){c.style.display='none';hidden++;}else{c.style.display='';shown++;}
                    });
                    window.__highlightMatches(inc,cfg.strictDim);
                    if(window.AndroidFilter)window.AndroidFilter.updateStats(shown,hidden);
                };
                if(!window.__amzObserverAttached&&document.body){
                    window.__amzObserverAttached=true;let tm=null;
                    new MutationObserver(()=>{clearTimeout(tm);tm=setTimeout(()=>window.__runAmzFilter(),250);}).observe(document.body,{childList:true,subtree:true});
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
            runOnUiThread { statsText.text = "Showing $shown | Hidden $hidden" }
        }

        @JavascriptInterface
        fun notify(msg: String) {
            runOnUiThread { Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show() }
        }
    }
}