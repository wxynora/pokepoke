package app.pokepoke

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import app.pokepoke.data.ChatHistoryStore
import app.pokepoke.data.SettingsStore
import app.pokepoke.data.TouchStore
import app.pokepoke.ui.PokeColors
import app.pokepoke.ui.settings.SettingsPage
import app.pokepoke.ui.touch.TouchPage

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        val settingsStore = SettingsStore(applicationContext)
        val touchStore = TouchStore(applicationContext)
        var settings by mutableStateOf(settingsStore.load())
        val chat = ChatController(lifecycleScope, ChatHistoryStore(applicationContext)) { settings }
        setContent {
            MaterialTheme(colorScheme = PokeColors) {
                var showSettings by remember { mutableStateOf(false) }
                if (showSettings) {
                    SettingsPage(
                        initial = settings,
                        onDone = { updated ->
                            settings = updated
                            settingsStore.save(updated)
                            chat.onSettingsChanged()
                            showSettings = false
                        },
                        onClearChat = chat::clear,
                    )
                } else {
                    TouchPage(store = touchStore, names = settings.names, chat = chat, onOpenSettings = { showSettings = true })
                }
            }
        }
    }
}
