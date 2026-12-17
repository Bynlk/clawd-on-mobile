package dev.clawd.companion

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.Window
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.*
import androidx.activity.ComponentDialog
import androidx.activity.addCallback
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.round
import androidx.core.view.WindowCompat

private fun Window.place(bounds: IntRect) {
    if (attributes.x == bounds.left && attributes.y == bounds.top &&
        attributes.width == bounds.width && attributes.height == bounds.height) return
    attributes = attributes.apply {
        gravity = Gravity.TOP or Gravity.LEFT
        x = bounds.left
        y = bounds.top
        width = bounds.width
        height = bounds.height
    }
}

/** Keep sensitive buffers in a separate window, secure from creation through dismissal. */
@Composable
internal fun SecureSessionPane(onClose: () -> Unit = {}, content: @Composable () -> Unit) {
    val host = LocalActivityResultRegistryOwner.current as? Activity ?: return
    val parent = rememberCompositionContext()
    val latestContent by rememberUpdatedState(content)
    val latestClose by rememberUpdatedState(onClose)
    var bounds by remember { mutableStateOf<IntRect?>(null) }
    Box(Modifier.fillMaxSize().onGloballyPositioned { layout ->
        bounds = IntRect(layout.positionInWindow().round(), layout.size).takeUnless { it.isEmpty }
    })
    val area = bounds ?: return
    val dialog = remember(host, parent) {
        ComponentDialog(host, android.R.style.Theme_Material_Light_Dialog_NoActionBar).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCanceledOnTouchOutside(false)
            onBackPressedDispatcher.addCallback { latestClose() }
        }
    }
    val window = dialog.window ?: return
    DisposableEffect(dialog) {
        // Use the Activity's coordinate space even for an offset task or split screen.
        val parentToken = host.window.decorView.windowToken
        window.setType(TYPE_APPLICATION_PANEL)
        window.attributes = window.attributes.apply { token = parentToken }
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.setElevation(0f)
        window.setWindowAnimations(0)
        window.clearFlags(FLAG_DIM_BEHIND or FLAG_LAYOUT_IN_SCREEN)
        window.addFlags(FLAG_SECURE or FLAG_NOT_TOUCH_MODAL)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.place(area)
        val view = ComposeView(dialog.context)
        if (parentToken != null && !host.isFinishing && !host.isDestroyed &&
            window.attributes.flags and FLAG_SECURE != 0) {
            view.setParentCompositionContext(parent)
            view.setContent {
                if (window.attributes.flags and FLAG_SECURE != 0) latestContent()
            }
            dialog.setContentView(view)
            try {
                dialog.show()
            } catch (_: WindowManager.BadTokenException) {
                // The Activity can be detached between measuring the pane and showing it.
                latestClose()
            }
        } else latestClose()
        onDispose {
            dialog.dismiss()
            view.disposeComposition()
        }
    }
    SideEffect { window.place(area) }
}
