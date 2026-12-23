package app.exopdf

import app.exopdf.books.isBook
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import app.exopdf.editor.EditorScreen
import app.exopdf.editor.EditorSource
import app.exopdf.editor.EditorViewModel
import app.exopdf.editor.StartAction
import app.exopdf.home.MainTabs
import app.exopdf.pdf.newId
import app.exopdf.ui.ExoTheme

enum class Tab { HOME, FILES, TOOLS, STARRED }

data class EditorRoute(val source: EditorSource, val action: StartAction, val key: Long = newId())

class AppViewModel(app: Application) : androidx.lifecycle.AndroidViewModel(app) {
    var tab by mutableStateOf(Tab.HOME)
    var editor by mutableStateOf<EditorRoute?>(null)
        private set

    /** An eBook or comic being read. */
    var book by mutableStateOf<Uri?>(null)
        private set

    fun open(uri: Uri, action: StartAction = StartAction.NONE) {
        if (action == StartAction.NONE && getApplication<Application>().isBook(uri)) { book = uri; return }
        editor = EditorRoute(EditorSource.Open(uri), action)
    }
    fun newBlank() { editor = EditorRoute(EditorSource.Blank, StartAction.NONE) }
    fun close() { editor = null }
    fun closeBook() { book = null }
}

class MainActivity : ComponentActivity() {
    private val appVm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            val store = app.exopdf.data.Store.get(this)
            val dark = when (store.appearance) {
                "dark" -> true
                "light" -> false
                else -> androidx.compose.foundation.isSystemInDarkTheme()
            }
            ExoTheme(dark, amoled = dark && store.amoled) { AppRoot(appVm) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        intent ?: return
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_VIEW, Intent.ACTION_EDIT -> intent.data
            Intent.ACTION_SEND -> if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
            else -> null
        }
        if (uri != null) appVm.open(uri)
    }
}

@Composable
fun AppRoot(appVm: AppViewModel) {
    appVm.book?.let { u -> key(u) { app.exopdf.books.BookReaderScreen(u, onClose = { appVm.closeBook() }) }; return }
    val route = appVm.editor
    if (route == null) {
        MainTabs(appVm)
        return
    }
    key(route.key) {
        val app = LocalContext.current.applicationContext as Application
        // Each opened document gets its own ViewModel store, cleared when the editor closes.
        val owner = remember { object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() } }
        DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
        val vm: EditorViewModel = viewModel(viewModelStoreOwner = owner, key = "editor") {
            EditorViewModel(app, route.source, route.action)
        }
        EditorScreen(vm, onClose = { appVm.close() })
    }
}
