package com.liberation.office.hub

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.liberation.office.core.*
import com.liberation.office.presenter.PresenterActivity
import com.liberation.office.tabulator.TabulatorActivity
import com.liberation.office.worder.WorderActivity

class LiberationOfficeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        AutoRotateController.applyToActivity(this)

        setContent {
            LiberationTheme(accentColor = LiberationColors.SuiteCyan) {
                HubScreen()
            }
        }
    }
}

@Composable
private fun HubScreen() {
    val context = LocalContext.current
    val activity = context as Activity
    val autoRotate by AutoRotateController.autoRotateEnabled.collectAsState()
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var recents by remember { mutableStateOf(RecentFilesRepository.list(context)) }

    val openAnyLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val ext = DocumentIoManager.resolveExtension(context, uri)
            val targetCls = when (ext) {
                in SupportedFormats.tabulatorExtensions -> TabulatorActivity::class.java
                in SupportedFormats.presenterExtensions -> PresenterActivity::class.java
                SupportedFormats.PDF_EXTENSION -> PdfViewerActivity::class.java
                in SupportedFormats.worderExtensions -> WorderActivity::class.java
                "" -> {
                    val mime = context.contentResolver.getType(uri).orEmpty().lowercase()
                    when {
                        mime.contains("spreadsheet") || mime.contains("excel") || mime.contains("csv") -> TabulatorActivity::class.java
                        mime.contains("presentation") || mime.contains("powerpoint") -> PresenterActivity::class.java
                        mime.contains("pdf") -> PdfViewerActivity::class.java
                        else -> WorderActivity::class.java
                    }
                }
                else -> null
            }
            if (targetCls == null) {
                android.widget.Toast.makeText(context, "Unsupported file format", android.widget.Toast.LENGTH_SHORT).show()
            } else {
                context.startActivity(Intent(context, targetCls).apply {
                    data = uri
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                })
            }
        }
    }

    Scaffold(
        containerColor = LiberationColors.SlateBg,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(LiberationColors.SlateSurface)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Liberation Office Suite",
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Fixed A4 Layout • Galaxy S25 Ultra Optimized",
                        color = LiberationColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
                AutoRotatePill(
                    autoRotateEnabled = autoRotate,
                    isLandscapeNow = isLandscape,
                    onToggleAutoRotate = { AutoRotateController.toggleAutoRotate(activity) },
                    onFlipLockedOrientation = { AutoRotateController.flipLockedOrientation(activity) }
                )
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SuiteAppCard(
                    title = "Tabulator",
                    subtitle = ".xlsx / .xls / .ods\nA4 Portrait",
                    accent = LiberationColors.TabulatorAccent,
                    icon = Icons.Default.TableChart,
                    modifier = Modifier.weight(1f),
                    onClick = { context.startActivity(Intent(context, TabulatorActivity::class.java)) }
                )
                SuiteAppCard(
                    title = "Worder",
                    subtitle = ".docx / .doc / .odt\nA4 Portrait",
                    accent = LiberationColors.WorderAccent,
                    icon = Icons.Default.Description,
                    modifier = Modifier.weight(1f),
                    onClick = { context.startActivity(Intent(context, WorderActivity::class.java)) }
                )
                SuiteAppCard(
                    title = "Presenter",
                    subtitle = ".pptx / .ppt / .odp\nA4 Landscape",
                    accent = LiberationColors.PresenterAccent,
                    icon = Icons.Default.Slideshow,
                    modifier = Modifier.weight(1f),
                    onClick = { context.startActivity(Intent(context, PresenterActivity::class.java)) }
                )
            }

            Button(
                onClick = { openAnyLauncher.launch(SupportedFormats.allPickerMimes) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Default.FolderOpen, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Open Office File from Device Storage")
            }

            Button(
                onClick = { RecentFilesRepository.clear(context) },
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = LiberationColors.SlateCard,
                    contentColor = LiberationColors.TextPrimary
                )
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.DeleteSweep, contentDescription = null, tint = LiberationColors.TextPrimary)
                    Spacer(Modifier.width(8.dp))
                    Text("Clear Recent")
                }
            }

            Text(
                text = "Recent & Pre-Seeded A4 Documents",
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold
            )

            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(recents) { item ->
                    val accent = when (item.type) {
                        SuiteDocumentType.TABULATOR -> LiberationColors.TabulatorAccent
                        SuiteDocumentType.WORDER -> LiberationColors.WorderAccent
                        SuiteDocumentType.PRESENTER -> LiberationColors.PresenterAccent
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(LiberationColors.SlateCard)
                            .border(1.dp, LiberationColors.SlateBorder, RoundedCornerShape(12.dp))
                            .clickable {
                                val cls = when (item.type) {
                                    SuiteDocumentType.TABULATOR -> TabulatorActivity::class.java
                                    SuiteDocumentType.WORDER -> WorderActivity::class.java
                                    SuiteDocumentType.PRESENTER -> PresenterActivity::class.java
                                }
                                context.startActivity(Intent(context, cls).apply {
                                    putExtra("com.liberation.office.EXTRA_DOC_URI", item.uriString)
                                    data = Uri.parse(item.uriString)
                                })
                            }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(accent.copy(alpha = 0.2f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = item.extension.uppercase(),
                                color = accent,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.displayName, color = Color.White, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                            Text(item.pageSummary, color = LiberationColors.TextSecondary, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SuiteAppCard(
    title: String,
    subtitle: String,
    accent: Color,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(LiberationColors.SlateCard)
            .border(1.dp, accent.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(icon, contentDescription = title, tint = accent, modifier = Modifier.size(28.dp))
        Text(title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        Text(subtitle, color = LiberationColors.TextSecondary, fontSize = 11.sp, lineHeight = 14.sp)
    }
}
