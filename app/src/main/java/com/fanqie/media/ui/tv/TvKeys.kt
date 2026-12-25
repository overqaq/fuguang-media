package com.fanqie.media.ui.tv
import androidx.compose.ui.input.key.Key
enum class TvKeyAction {
    DpadUp,
    DpadDown,
    DpadLeft,
    DpadRight,
    Confirm,
    Back,
    PlayPause,
    Menu,
    Guide,
    Search,
    Unmapped,
}
fun tvKeyActionOf(key: Key): TvKeyAction = when (key) {
    Key.DirectionUp -> TvKeyAction.DpadUp
    Key.DirectionDown -> TvKeyAction.DpadDown
    Key.DirectionLeft -> TvKeyAction.DpadLeft
    Key.DirectionRight -> TvKeyAction.DpadRight
    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> TvKeyAction.Confirm
    Key.Back -> TvKeyAction.Back
    Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause -> TvKeyAction.PlayPause
    Key.Menu -> TvKeyAction.Menu
    Key(android.view.KeyEvent.KEYCODE_CHANNEL_UP) -> TvKeyAction.DpadDown
    Key(android.view.KeyEvent.KEYCODE_CHANNEL_DOWN) -> TvKeyAction.DpadUp
    Key(android.view.KeyEvent.KEYCODE_GUIDE) -> TvKeyAction.Guide
    Key(84) -> TvKeyAction.Search
    else -> TvKeyAction.Unmapped
}
class TvBackDispatcher {
    private data class Layer(val name: String, val close: () -> Unit)
    private val layers = mutableListOf<Layer>()
    val depth: Int get() = layers.size
    fun push(name: String, close: () -> Unit) {
        layers.removeAll { it.name == name }
        layers.add(Layer(name, close))
    }
    fun drop(name: String) {
        layers.removeAll { it.name == name }
    }
    fun dispatch(): String {
        val top = layers.removeLastOrNull() ?: return PAGE_EXIT
        top.close()
        return top.name
    }
    companion object {
        const val PAGE_EXIT = "page-exit"
        const val LAYER_DETAIL = "detail-overlay"
        const val LAYER_MENU = "menu-overlay"
    }
}
