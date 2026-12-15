package com.example.privacyguardian

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.privacyguardian.ui.navigation.DeepLinks
import com.example.privacyguardian.ui.navigation.PrivacyGuardianRoot
import com.example.privacyguardian.ui.theme.PrivacyGuardianTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    /** Package whose profile should open next (from a notification tap); null when nothing is pending. */
    private val pendingAppLink = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Only on a fresh start: after rotation the NavController has already restored the screen.
        if (savedInstanceState == null) pendingAppLink.value = DeepLinks.packageFrom(intent)
        setContent {
            val appLink by pendingAppLink.collectAsStateWithLifecycle()
            PrivacyGuardianTheme {
                PrivacyGuardianRoot(
                    pendingAppLink = appLink,
                    onAppLinkHandled = { pendingAppLink.value = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        DeepLinks.packageFrom(intent)?.let { pendingAppLink.value = it }
    }
}
