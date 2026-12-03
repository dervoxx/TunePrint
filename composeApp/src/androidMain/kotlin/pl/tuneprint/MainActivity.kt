package pl.tuneprint

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.lifecycle.ViewModelProvider

class MainActivity : ComponentActivity() {
    private lateinit var online: OnlineGame

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (returnToWeb(intent)) {
            finish()
            return
        }
        intent.dataString?.let(SpotifyCallback::receive)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        online = ViewModelProvider(this)[OnlineGame::class.java]
        setContent {
            OnlineScreens(online) {
                startActivity(Intent(this, AboutActivity::class.java))
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!returnToWeb(intent)) intent.dataString?.let(SpotifyCallback::receive)
    }

    private fun returnToWeb(intent: Intent): Boolean {
        val link = intent.data ?: return false
        if (link.scheme != "https" || link.host != "tuneprint.mliczek.com" || link.path != "/spotify/callback" ||
            link.getQueryParameter("state")?.startsWith("web-") != true) return false
        val web = Uri.parse("https://tuneprint.mliczek.com/").buildUpon().encodedFragment(link.encodedQuery).build()
        startActivity(Intent(Intent.ACTION_VIEW, web))
        return true
    }

    override fun onResume() {
        super.onResume()
        if (::online.isInitialized) online.resume()
    }

    override fun onPause() {
        if (::online.isInitialized) online.pause()
        super.onPause()
    }
}
