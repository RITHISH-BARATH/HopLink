package com.hoplink

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hoplink.network.MeshRadioStatus
import com.hoplink.ui.navigation.HopLinkNavHost
import com.hoplink.ui.theme.HopLinkTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val app = application as HopLinkApp
        val identityRepo = app.identityRepository

        setContent {
            val identity by identityRepo.identity.collectAsStateWithLifecycle()

            HopLinkTheme {
                HopLinkNavHost(
                    identity = identity,
                    radioStatus = MeshRadioStatus(),
                    onCompleteOnboarding = { name -> identityRepo.completeOnboarding(name) },
                    onUpdateDisplayName = { name -> identityRepo.updateDisplayName(name) }
                )
            }
        }
    }
}
