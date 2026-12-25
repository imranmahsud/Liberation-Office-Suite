package com.liberation.office.tabulator

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.liberation.office.core.AutoRotateController
import com.liberation.office.core.LiberationColors
import com.liberation.office.core.LiberationTheme
import com.liberation.office.hub.LiberationOfficeActivity

class TabulatorActivity : ComponentActivity() {
    private val viewModel: TabulatorViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        AutoRotateController.applyToActivity(this)
        handleIncomingIntent(intent)

        setContent {
            LiberationTheme(accentColor = LiberationColors.TabulatorAccent) {
                TabulatorScreen(
                    viewModel = viewModel,
                    onBackToHub = {
                        startActivity(Intent(this, LiberationOfficeActivity::class.java))
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val dataUri: Uri? = intent?.data ?: intent?.getStringExtra(EXTRA_DOC_URI)?.let { Uri.parse(it) }
        if (dataUri != null) {
            viewModel.loadFromUri(this, dataUri)
        }
    }

    companion object {
        const val EXTRA_DOC_URI = "com.liberation.office.EXTRA_DOC_URI"
    }
}
