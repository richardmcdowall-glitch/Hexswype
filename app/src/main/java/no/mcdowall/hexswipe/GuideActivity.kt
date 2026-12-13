package no.mcdowall.hexswipe

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.webkit.WebView

/** The interactive guide: animated lessons with "try it" boxes (assets/guide.html). */
class GuideActivity : Activity() {
    private lateinit var web: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this).apply {
            setBackgroundColor(Color.rgb(11, 11, 13))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true     // remembers which lessons you've mastered
            loadUrl("file:///android_asset/guide.html")
        }
        setContentView(web)
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }
}
