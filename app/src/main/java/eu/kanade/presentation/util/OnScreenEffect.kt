package eu.kanade.presentation.util

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LifecycleResumeEffect

/**
 * Garasu: runs [onShown] when this comes on screen, also when the app comes back to it, and [onHidden] when it goes.
 * It follows the activity, as the pages of the navigator have a lifecycle of their own.
 */
@Composable
fun OnScreenEffect(onHidden: () -> Unit = {}, onShown: () -> Unit) {
    val activity = LocalActivity.current as? LifecycleOwner ?: return
    LifecycleResumeEffect(activity, lifecycleOwner = activity) {
        onShown()
        onPauseOrDispose { onHidden() }
    }
}
