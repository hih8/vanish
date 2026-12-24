package com.vanish.writer

import android.content.res.Configuration
import android.os.Bundle
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.SideEffect

class MainActivity : AppCompatActivity() {
    private val viewModel: WriterViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            // Hides drafts from the recent apps preview and from screenshots while a folder is open.
            val isSecret = viewModel.library.folders.any { it.protection == Protection.UNLOCKED }
            SideEffect {
                window.setFlags(if (isSecret) FLAG_SECURE else 0, FLAG_SECURE)
            }
            VanishTheme {
                VanishApp(viewModel)
            }
        }
    }

    /**
     * Language and theme changes arrive here instead of rebuilding the activity, which would
     * flash. Compose redraws itself once its view is told; the window needs help with the rest.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val current = resources.configuration
        enableEdgeToEdge()
        window.setBackgroundDrawableResource(R.color.window_background)
        window.decorView.layoutDirection = current.layoutDirection
        // AppCompat calls this method directly, without telling the views.
        window.decorView.dispatchConfigurationChanged(current)
    }

    override fun onStart() {
        super.onStart()
        viewModel.checkBackup()
    }

    override fun onStop() {
        super.onStop()
        viewModel.persist()
        if (!isChangingConfigurations) {
            viewModel.lockAllFolders()
        }
    }
}
