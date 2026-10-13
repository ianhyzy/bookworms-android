package gay.ian.bookworms

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import gay.ian.bookworms.ui.BookwormsApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        val container = (application as BookwormsApplication).container
        setContent { BookwormsApp(container.repository, container.artwork, container.hardcoverLink) }
        // The content covers the whole window in every state, so the theme background only serves the
        // starting window; left under the content, it adds a full-screen fill to every frame.
        window.setBackgroundDrawable(null)
    }
}
