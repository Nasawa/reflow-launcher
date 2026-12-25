package dev.nasawa.configlauncher

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.nasawa.configlauncher.ui.HomeScreen
import dev.nasawa.configlauncher.ui.HomeViewModel

class MainActivity : ComponentActivity() {
    // #220: build the ViewModel from this activity's own Application. The default factory goes through
    // AndroidViewModelFactory.getInstance(app), whose static keeps the first Application it sees; in a
    // Robolectric JVM (a new Application per test) that pinned later tests to the first test's store.
    private val vm: HomeViewModel by viewModels { viewModelFactory { initializer { HomeViewModel(application) } } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Launcher: back on home does nothing. Compose BackHandlers (drawer, dialogs) still take priority.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {}
        })
        setContent { HomeScreen(vm) }
        // #509 / #511: every key-down and finger-down the window gets is counted before anything handles it, so focus that moves
        // with no key or touch in between (the framework's or a widget's doing, not the user's) can be told apart. Public
        // Window.Callback, delegating everything else to the activity (ComponentActivity.dispatchKeyEvent is restricted API).
        val activityCallback = window.callback
        window.callback = object : android.view.Window.Callback by activityCallback {
            override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
                if (event.action == android.view.KeyEvent.ACTION_DOWN) dev.nasawa.configlauncher.ui.UserInput.pulse("key")
                // Recheck 22 slice 5: remember which activation keys are held, so a prompt that opens during the hold
                // can ignore that press's repeats and up.
                dev.nasawa.configlauncher.ui.HeldActivationKeys.note(event)
                return activityCallback.dispatchKeyEvent(event)
            }
            override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
                if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN || event.actionMasked == android.view.MotionEvent.ACTION_POINTER_DOWN) dev.nasawa.configlauncher.ui.UserInput.pulse("touch")
                return activityCallback.dispatchTouchEvent(event)
            }
            // Grace #520 nit: spelled out, so these reach the activity even if the delegation above ever changes.
            override fun onProvideKeyboardShortcuts(data: MutableList<android.view.KeyboardShortcutGroup>?, menu: android.view.Menu?, deviceId: Int) {
                activityCallback.onProvideKeyboardShortcuts(data, menu, deviceId)
            }
            override fun onPointerCaptureChanged(hasCapture: Boolean) {
                activityCallback.onPointerCaptureChanged(hasCapture)
            }
        }
    }

    // singleTask: the Home key while we're in front arrives here (leave edit mode, go to page 1).
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (intent.hasCategory(android.content.Intent.CATEGORY_HOME)) vm.homePresses.tryEmit(Unit)
    }

    // Poll immediately when the user comes home, then every 2 s while visible (ARCHITECTURE.md §4).
    // #299: hosted widgets get updates only while home is visible (no polling).
    override fun onStart() { super.onStart(); (application as ConfigLauncherApp).widgetHost.start(); vm.store.start(); vm.refreshWidgets() }
    // #301: bind and configure screens start only while home is resumed; their answers come back here.
    override fun onResume() { super.onResume(); val w = (application as ConfigLauncherApp).widgets; w.activity = this; w.flow.resumed = true }
    override fun onPause() { val w = (application as ConfigLauncherApp).widgets; w.flow.resumed = false; if (w.activity === this) w.activity = null; super.onPause() }
    @Deprecated("AppWidgetHost.startAppWidgetConfigureActivityForResult answers through onActivityResult")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        (application as ConfigLauncherApp).widgets.onActivityResult(this, requestCode, resultCode)
    }
    override fun onStop() { vm.store.stop(); (application as ConfigLauncherApp).widgetHost.stop(); super.onStop() }

}
