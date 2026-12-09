package io.github.lead21pc.photoprotector

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.lead21pc.photoprotector.ui.VaultScreen
import io.github.lead21pc.photoprotector.ui.VaultViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as ProtectedPhotosApp
        setContent {
            MaterialTheme {
                val vm: VaultViewModel = viewModel(
                    factory = VaultViewModel.factory(
                        repository = app.repository,
                        recoverySummaryFlow = app.recoverySummary,
                        onDismissRecovery = app::dismissRecoverySummary
                    )
                )
                VaultScreen(
                    viewModel = vm,
                    thumbnailLoader = app.thumbnailLoader
                )
            }
        }
    }
}
